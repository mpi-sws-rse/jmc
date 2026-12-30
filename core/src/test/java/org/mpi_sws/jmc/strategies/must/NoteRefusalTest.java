package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.strategies.mp.ApiCallers;

/**
 * {@link ApiCallers#noteRefusal}: a refusal that the run is told of is its verdict, whoever tells it and whatever fails
 * afterwards. The program calls the method itself, in place of JMC's runtime. Each case runs in a JVM of its own.
 */
class NoteRefusalTest {

    private static final String RESULT = "NOTED ";
    private static final String TEXT = "not supported: x";

    private static void expect(String name, String result) throws Exception {
        assertEquals(RESULT + result, PlainThreadTest.run(Child.class, RESULT, name), name);
    }

    @Test
    void refusalOfAProcess_isTheVerdict() throws Exception {
        expect("process/fails", "UNKNOWN REFUSED " + TEXT);
        expect("process/ok", "UNKNOWN REFUSED " + TEXT);
    }

    @Test
    void refusalOfAPlainThread_isTheVerdict() throws Exception {
        expect("thread/fails", "UNKNOWN REFUSED " + TEXT);
        expect("thread/ok", "UNKNOWN REFUSED " + TEXT);
    }

    /** The control: without a refusal the verdict is conclusive. */
    @Test
    void withoutARefusal_theVerdictIsConclusive() throws Exception {
        expect("none/fails", "UNSAFE");
        expect("none/ok", "SAFE");
    }

    /** No run watches before the first one, and the call leaves nothing behind for it. */
    @Test
    void withoutARun_nothingHappens() throws Exception {
        expect("before/fails", "UNSAFE");
        expect("before/ok", "SAFE");
    }

    /** The first verdict stays (R7). The refusal comes at the tear-down, when the failure is latched. */
    @Test
    void failureBefore_staysUnsafe() throws Exception {
        expect("late/fails", "UNSAFE");
    }

    /** The control of the case above: the call at the tear-down is made, and it counts if nothing is latched. */
    @Test
    void refusalAtTheTearDown_isTheVerdict() throws Exception {
        expect("late/ok", "UNKNOWN REFUSED " + TEXT);
    }

    /** A refusal without a text counts as well, and the call does not throw. */
    @Test
    void refusalWithoutAText_isTheVerdict() throws Exception {
        expect("null/fails", "UNKNOWN REFUSED null");
        expect("null/ok", "UNKNOWN REFUSED null");
    }

    static final class Child {

        public static void main(String[] args) {
            String[] c = args[0].split("/");
            String out;
            try {
                if (c[0].equals("before")) {
                    ApiCallers.noteRefusal(TEXT);
                }
                CutoffRun.Options options =
                        CutoffRun.Options.defaults().withReportPath("build/test-results/cutoff-note-refusal");
                Verdict v = CutoffRun.run(() -> MpProcess.create("p").start(() -> {
                    Nondet.chooseIndex(2);
                    if (c[0].equals("process")) {
                        ApiCallers.noteRefusal(TEXT);
                    } else if (c[0].equals("null")) {
                        ApiCallers.noteRefusal(null);
                    } else if (c[0].equals("thread")) {
                        Thread t = new Thread(() -> ApiCallers.noteRefusal(TEXT), "plain");
                        t.start();
                        try {
                            t.join();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    JmcAssert.check(c[1].equals("ok"));
                }), options, control -> new MustStrategy(control) {
                    @Override
                    public void teardown(org.mpi_sws.jmc.checker.JmcModelCheckerReport report) {
                        if (c[0].equals("late")) {
                            ApiCallers.noteRefusal(TEXT);
                        }
                        super.teardown(report);
                    }
                }).verdict();
                out = v.kind() + (v.reason() == null ? "" : " " + v.reason() + " " + v.detail());
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
