package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * JMC refuses an operation that is no event, and the program goes on. A failure of a process afterwards can come from
 * the refusal, so it is no verdict. Each case runs in a JVM of its own.
 */
class ToldRefusalTest {

    private static final String RESULT = "TOLD ";

    private static void expect(String name, String result) throws Exception {
        assertEquals(RESULT + result, PlainThreadTest.run(Child.class, RESULT, name), name);
    }

    /** JMC's exception is caught. In {@code holds} the assertion holds in Java. */
    @Test
    void caughtRefusal_isTheVerdict() throws Exception {
        for (String end : new String[] {"ok", "fails", "holds"}) {
            expect("process/" + end, "UNKNOWN REFUSED not supported: the operation of this test");
        }
    }

    /** JMC's exception leaves the process: the reason is the refusal, with its text, and not an undeclared failure. */
    @Test
    void refusalThatLeavesTheProcess_isTheVerdict() throws Exception {
        expect("leaves/ok", "UNKNOWN REFUSED not supported: the operation of this test");
    }

    /** The process does not end after the caught exception: the reason is not the limit of the iteration. */
    @Test
    void refusalBeforeAnEndlessLoop_isTheVerdict() throws Exception {
        expect("process/loops", "UNKNOWN REFUSED not supported: the operation of this test");
    }

    /**
     * After the caught exception the process makes another request than in Java, under a state that is declared in
     * another execution too: no difference of the program.
     */
    @Test
    void refusalInADeclarationCheck_isNoInconsistency() throws Exception {
        expect("check/refused", "INCOMPLETE REFUSED not supported: the operation of this test");
        expect("check/none", "NONE_FOUND");
    }

    /** A thread that lived before the run gets no exception. */
    @Test
    void refusedThread_isTheVerdict() throws Exception {
        for (String end : new String[] {"ok", "fails"}) {
            expect("thread/" + end, "UNKNOWN REFUSED not supported: code of the program on a thread that JMC does not"
                    + " control (java.lang.Thread \"pool\")");
        }
    }

    /** The verdict that is latched first stays (R7): the refusal comes after the failure of the process. */
    @Test
    void failureBefore_staysUnsafe() throws Exception {
        expect("late/fails", "UNSAFE");
    }

    @Test
    void withoutARefusal_theVerdictIsConclusive() throws Exception {
        expect("none/holds", "SAFE");
        expect("none/fails", "UNSAFE");
    }

    static final class Child {

        public static void main(String[] args) {
            String[] c = args[0].split("/");
            ExecutorService pool = Executors.newFixedThreadPool(1, r -> {
                Thread t = new Thread(r, "pool");
                t.setDaemon(true);
                return t;
            });
            pool.execute(() -> { });
            String out;
            try {
                CutoffRun.Options defaults = CutoffRun.Options.defaults();
                CutoffRun.Options options = new CutoffRun.Options(defaults.setupMillis(),
                        c[1].equals("loops") ? 2_000 : defaults.iterationMillis(), defaults.drainMillis(),
                        defaults.totalMillis(), defaults.failures(), "build/test-results/cutoff-told-refusal",
                        defaults.maxEvents());
                if (c[0].equals("check")) {
                    DeclarationCheck d = CutoffRun.checkDeclarations(() -> MpProcess.create("p").start(() -> {
                        boolean asInJava = Nondet.chooseIndex(2) == 0 || c[1].equals("none") || goesOn();
                        MpProcess.checkpoint("the same state");
                        Nondet.chooseIndex(asInJava ? 2 : 3);
                    }), options, 4);
                    report(d.outcome() + (d.stop() == null ? "" : " " + d.stop().reason() + " " + d.stop().detail()));
                }
                Verdict v = CutoffRun.run(() -> MpProcess.create("p").start(() -> {
                    Nondet.chooseIndex(2);
                    boolean done = !c[0].equals("process") || goesOn();
                    if (c[0].equals("thread")) {
                        refuse(pool);
                    } else if (c[0].equals("leaves")) {
                        JmcRefusal.refuse("the operation of this test");
                    }
                    while (c[1].equals("loops")) {
                        Thread.onSpinWait();
                    }
                    JmcAssert.check(c[1].equals("ok") || c[1].equals("holds") && done);
                }), options,
                        control -> new MustStrategy(control) {
                            @Override
                            public void teardown(org.mpi_sws.jmc.checker.JmcModelCheckerReport report) {
                                if (c[0].equals("late")) {
                                    refuse(pool);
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

        private static boolean goesOn() {
            try {
                JmcRefusal.refuse("the operation of this test");
                return true;
            } catch (RuntimeException e) {
                return false;
            }
        }

        /** JMC asks this for a lock or a static field. */
        private static void refuse(ExecutorService pool) {
            try {
                if (!pool.submit(JmcRuntime::refusesCaller).get()) {
                    throw new IllegalStateException("the thread was not refused");
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
