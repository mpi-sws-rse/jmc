package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.released;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** The life of the solver, runs one after the other, and a cutoff run beside it. S3-TESTS, sections 10 and 14. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3InvariantTest {

    private static final S3Support.Prog R2 = prog("I/R2", c -> {
        c.eval(X.gt(0));
        c.eval(X.gt(1));
    });

    /** A choice, a send, and a receive that it revisits: (4,0). */
    private static final S3Support.Prog PLAIN = prog("I/plain", c -> c.tryRecv(), c -> {
        c.choose(2);
        c.send(0, SymInt.of(1));
    });

    /** This JVM has made no solver before, so nothing of JavaSMT may be loaded either. */
    @Test
    void i2_withoutASolver_nothingOfItIsThere() {
        for (String solver : new String[] {"off", null, "OFF"}) {
            S3Support.Run r = count(PLAIN, new S3Support.Setup().solver(solver), 4, 0);
            assertEquals(0, r.madeBy.size(), r.text());
        }
        assertNull(System.getProperty(S2Support.JAVASMT_PROPERTY));
    }

    @Test
    void i2_withZ3_oneSolver() {
        S3Support.Run r = count(PLAIN, new S3Support.Setup(), 4, 0);
        assertEquals(1, r.solvers.size(), r.text());
        assertEquals(0, r.questions, r.text());
        assertEquals(0, r.startedWhenMade, "made before the program runs");
        assertSame(Thread.currentThread(), r.madeBy.get(0), "made on the thread of the check");
    }

    @Test
    void i5_theLimitOfIterations() {
        S3Support.Run r = run(R2, new S3Support.Setup().iterations(1));
        assertNull(r.thrown, r.text());
        assertEquals(1, r.s.distinctCompleteGraphs(), r.text());
        assertFalse(r.s.exhausted(), r.text());
        assertNull(r.s.unknown(), r.text());
        released(r);
    }

    /** S1MustInternalsTest asks for it: the view of a split run refuses the stack item of a condition. */
    @Test
    void i7_theViewOfASplitRunRefusesTheItem() throws Exception {
        S3Support.Run r = run(prog("I7", c -> c.eval(X.gt(0))), new S3Support.Setup().iterations(1));
        Field stack = MustStrategy.class.getDeclaredField("stack");
        stack.setAccessible(true);
        assertEquals(1, ((Collection<?>) stack.get(r.s)).size(), "the other side waits: " + r.text());
        Method view = MustStrategy.class.getDeclaredMethod("splitView");
        view.setAccessible(true);
        Throwable t = assertThrows(InvocationTargetException.class, () -> view.invoke(r.s)).getCause();
        assertTrue(t instanceof IllegalStateException && t.getMessage().contains("symbolic condition"), "" + t);
        Constructor<?> made = MustStrategy.LevelSnapshot.class.getDeclaredConstructors()[0];
        made.setAccessible(true);
        MustStrategy.LevelSnapshot level = (MustStrategy.LevelSnapshot) made.newInstance(List.of(),
                List.copyOf((Collection<?>) stack.get(r.s)));
        assertThrows(IllegalStateException.class, level::variants);
        assertThrows(IllegalStateException.class, () -> r.s.viewOf(level));
    }

    @Test
    void i6_oneRunAfterTheOther() {
        for (int i = 0; i < 5; i++) {
            count(R2, 3, 0, 3);
            count(prog("I/other", c -> c.eval(X.lt(0))), new S3Support.Setup().base(X.le(0)), 2, 0);
        }
    }

    // ---- P8

    private static String cutoffRun(boolean condition) {
        CutoffRun.Result r = CutoffRun.run(() -> MpProcess.create("p").start(() -> {
            Nondet.chooseIndex(2);
            if (condition) {
                Symbolic.eval(X.gt(0));
            }
        }), CutoffRun.Options.defaults().withReportPath(S3Support.REPORT + "/cutoff"));
        return r.verdict().kind() + (r.verdict().reason() == null ? "" : " " + r.verdict().reason());
    }

    /** One JVM with the runs named in the argument, in their order. */
    static final class Both {
        private Both() {}

        /**
         * Prints the results.
         *
         * @param args the runs, separated by commas
         */
        public static void main(String[] args) {
            StringBuilder out = new StringBuilder();
            for (String s : args[0].split(",")) {
                String one;
                try {
                    one = switch (s) {
                        case "must" -> {
                            S3Support.Run r = run(R2, new S3Support.Setup());
                            released(r);
                            yield r.thrown != null || !r.s.exhausted() ? r.text()
                                    : "(" + r.s.distinctCompleteGraphs() + "," + r.s.distinctBlockedGraphs() + ")";
                        }
                        case "plain" -> count(PLAIN, new S3Support.Setup().solver("off"), 4, 0).counts();
                        case "cutoff" -> cutoffRun(false);
                        case "solver" -> "" + new PathSolver(JmcRefusal::ownThread).sat();
                        case "condition" -> cutoffRun(true);
                        default -> throw new IllegalArgumentException(s);
                    };
                } catch (Throwable t) {
                    one = "threw " + S3Support.chain(t);
                }
                out.append(one).append("; ");
            }
            System.out.println("\nS1-CUTOFF " + out + "threads " + S3Support.solverThreads());
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    @Test
    void p8b_aConditionInTheCutoffMode() throws Exception {
        assertEquals("UNKNOWN FOREIGN_EVENT; threads []", S1RefusalTest.cutoff(Both.class, "condition"));
        assertEquals("SAFE; threads []", S1RefusalTest.cutoff(Both.class, "cutoff"));
    }

    /** A cutoff run refuses a JVM in which a check ran, with or without a solver: there is no verdict to disturb. */
    @Test
    void p8c_mustThenCutoff() throws Exception {
        String refused = "threw IllegalStateException: a JMC check ran in this JVM before | ; threads []";
        assertEquals("(3,0); " + refused, S1RefusalTest.cutoff(Both.class, "must,cutoff"));
        assertEquals("(4,0); " + refused, S1RefusalTest.cutoff(Both.class, "plain,cutoff"));
    }

    /** A solver of someone else lives when the cutoff run begins: its thread is not one of the program. */
    @Test
    void p8d_aSolverMadeBeforeACutoffRun() throws Exception {
        assertEquals("SAT; SAFE; threads [jmc-path-solver]", S1RefusalTest.cutoff(Both.class, "solver,cutoff"));
    }

    @Test
    void p8c_cutoffThenMust() throws Exception {
        assertEquals("SAFE; (3,0); threads []", S1RefusalTest.cutoff(Both.class, "cutoff,must"));
        assertEquals("UNKNOWN FOREIGN_EVENT; (3,0); threads []",
                S1RefusalTest.cutoff(Both.class, "condition,must"));
    }
}
