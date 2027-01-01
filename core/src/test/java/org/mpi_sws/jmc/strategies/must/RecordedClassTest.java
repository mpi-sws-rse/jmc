package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/**
 * What a Java agent records of classes, in a run that began without an agent. The run cannot see that an agent was
 * attached later, but what such an agent has recorded makes it inconclusive. The program calls the methods of the agent
 * itself. Each case runs in a JVM of its own, since the record is one of the JVM.
 */
class RecordedClassTest {

    private static final String RESULT = "RECORDED ";
    private static final String TEXT = "UNKNOWN REFUSED not supported: class x.Y could not be instrumented";

    private static void expect(String name, String result) throws Exception {
        assertEquals(RESULT + result, PlainThreadTest.run(Child.class, RESULT, name), name);
    }

    @Test
    void recordBeforeAFailure_isTheVerdict() throws Exception {
        expect("record/fails", TEXT);
    }

    @Test
    void recordInARunWithoutAFailure_isTheVerdict() throws Exception {
        expect("record/ok", TEXT);
    }

    /**
     * Nor is a difference of two segments, which the check of the declarations would report. The class is recorded in
     * the execution that shows the difference: after an earlier one the checker would end the check.
     */
    @Test
    void recordInADeclarationCheck_isNoInconsistency() throws Exception {
        expect("record/differs", TEXT.replace("UNKNOWN", "INCOMPLETE"));
        expect("none/differs", "INCONSISTENT");
    }

    /** The agent finds the class only when JMC asks for the record. */
    @Test
    void lookOfTheAgent_isMadeBeforeTheVerdict() throws Exception {
        expect("look/fails", TEXT);
        expect("look/ok", TEXT);
    }

    /** The verdict that is latched first stays (R7). */
    @Test
    void recordAfterAFailure_changesNothing() throws Exception {
        expect("late/fails", "UNSAFE");
    }

    @Test
    void withoutARecord_theVerdictIsConclusive() throws Exception {
        expect("none/fails", "UNSAFE");
        expect("none/ok", "SAFE");
    }

    static final class Child {

        public static void main(String[] args) {
            String[] c = args[0].split("/");
            String out;
            try {
                CutoffRun.Options options =
                        CutoffRun.Options.defaults().withReportPath("build/test-results/cutoff-recorded-class");
                if (c[1].equals("differs")) {
                    DeclarationCheck d = CutoffRun.checkDeclarations(() -> MpProcess.create("p").start(() -> {
                        int answer = Nondet.chooseIndex(2);
                        if (answer == 1 && c[0].equals("record")) {
                            JmcRefusal.classNotInstrumented("x.Y");
                        }
                        MpProcess.checkpoint("the same state");
                        Nondet.chooseIndex(2 + answer);
                    }), options, 4);
                    report(d.outcome() + (d.stop() == null ? "" : " " + d.stop().reason() + " " + d.stop().detail()));
                }
                Verdict v = CutoffRun.run(() -> MpProcess.create("p").start(() -> {
                    Nondet.chooseIndex(2);
                    if (c[0].equals("record")) {
                        JmcRefusal.classNotInstrumented("x.Y");
                    } else if (c[0].equals("look")) {
                        JmcRefusal.beforeTheRecordIsRead(() -> JmcRefusal.classNotInstrumented("x.Y"));
                    }
                    JmcAssert.check(c[1].equals("ok"));
                }), options, control -> new MustStrategy(control) {
                    @Override
                    public void teardown(org.mpi_sws.jmc.checker.JmcModelCheckerReport report) {
                        if (c[0].equals("late")) {
                            JmcRefusal.classNotInstrumented("x.Y");
                        }
                        super.teardown(report);
                    }
                }).verdict();
                out = v.kind() + (v.reason() == null ? "" : " " + v.reason() + " " + v.detail());
            } catch (Throwable t) {
                out = "threw " + t;
            }
            report(out);
        }

        private static void report(String out) {
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
