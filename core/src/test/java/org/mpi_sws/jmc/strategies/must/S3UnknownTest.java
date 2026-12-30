package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.failed;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;
import static org.mpi_sws.jmc.strategies.must.S3Support.unknown;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** A question that the solver does not answer: the verdict is "unknown", never a count. S3-TESTS, sections 9 and 14. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3UnknownTest {

    private static final S3Support.Prog R2 = prog("U/R2", c -> {
        c.eval(X.gt(0));
        c.eval(X.gt(1));
    });

    private static S3Support.Setup at(int question) {
        return new S3Support.Setup().faultAt(question, new IllegalStateException("injected"));
    }

    private static void everyQuestion(Throwable fault) {
        int[] complete = {0, 0, 0, 0, 2, 2};
        for (int k = 1; k <= 6; k++) {
            S3Support.Run r = unknown(run(R2, new S3Support.Setup().faultAt(k, fault)));
            assertTrue(r.questions == k || r.questions == k + 1, "no further question: " + r.text());
            assertEquals(complete[k - 1], r.s.distinctCompleteGraphs(), "at " + k + ": " + r.text());
        }
        S3Support.Run clean = count(R2, 3, 0, 3);
        assertNull(clean.s.unknown(), clean.text());
    }

    @Test
    void u1_u9_atEveryQuestion() {
        everyQuestion(new IllegalStateException("injected"));
    }

    @Test
    void u3_u9_anErrorInTheSolverThread() {
        everyQuestion(new Error("injected"));
    }

    @Test
    void u2_theBase() {
        for (Throwable t : List.of(new IllegalStateException("injected"), new Error("injected"))) {
            S3Support.Run r = unknown(run(R2, new S3Support.Setup().base(X.gt(0)).faultAt(1, t)));
            assertEquals(0, r.started, r.text());
            assertEquals(0, r.s.iterations(), r.text());
        }
    }

    @Test
    void u4_theProgramCatchesIt() {
        for (int k = 1; k <= 2; k++) {
            S3Support.Run r = unknown(run(prog("U4", c -> {
                try {
                    c.eval(X.gt(0));
                } catch (Throwable t) {
                    // the program goes on
                }
            }), at(k)));
            assertEquals(0, r.s.distinctCompleteGraphs(), r.text());
        }
    }

    /** The program catches it and then fails: the reason of the check may be either, the verdict is unknown. */
    @Test
    void u4b_theProgramCatchesItAndFails() {
        S3Support.Run r = failed(run(prog("U4b", c -> {
            try {
                c.eval(X.gt(0));
            } catch (Throwable t) {
                JmcAssert.check(false, "after");
            }
        }), at(1)));
        assertNotNull(r.s.unknown(), r.text());
    }

    @Test
    void u5_u6_u7_u8_insteadOfAnotherVerdict() {
        S3Support.Prog v2 = prog("U5", c -> {
            if (c.eval(X.gt(0))) {
                JmcAssert.check(false, "pos");
            }
        });
        S3Support.Run r = unknown(run(v2, at(1)));
        assertTrue(!S3Support.chain(r.thrown).contains("pos"), r.text());
        failed(run(v2, new S3Support.Setup()), "pos");
        S3Support.Proc p = c -> c.eval(X.gt(0));
        unknown(run(prog("U6", p, p), at(3)));
        S3Support.Run u7 = unknown(run(prog("U7", c -> {
            c.assume(X.gt(0));
            c.eval(X.lt(0));
        }), at(1)));
        assertEquals(0, u7.s.distinctBlockedGraphs(), u7.text());
        for (int k = 1; k <= 2; k++) {
            unknown(run(prog("U8", c -> c.eval(X.lt(X.plus(1)))), at(k)));
        }
    }

    /** A real time-out: the question takes longer than its limit, and ends within the grace time. */
    @Test
    void u10_theTimeLimit() {
        for (int k = 1; k <= 3; k++) {
            int slow = k;
            int[] asked = new int[1];
            S3Support.Run r = run(prog("U10", c -> {
                c.eval(X.gt(0));
                c.eval(X.gt(1));
            }), new S3Support.Setup().solverMaker(
                    () -> new PathSolver(2_000, 20_000, JmcRefusal::ownThread)).configure(s -> {
                var inner = s.newSolver;
                s.newSolver = () -> {
                    PathSolver p = inner.get();
                    p.beforeQuery(() -> {
                        if (++asked[0] == slow) {
                            Thread.sleep(3_000);
                        }
                    });
                    return p;
                };
            }));
            unknown(r);
            assertTrue(r.s.unknown().contains(" " + X.gt(slow <= 2 ? 0 : 1) + ":"), "which condition: " + r.text());
            assertTrue(r.s.unknown().contains("the time limit of 2000 ms"), "why: " + r.text());
            assertEquals(slow <= 2 ? 2 : 4, asked[0], "both sides are asked, then no more: " + r.text());
        }
    }

    // ---- P2: the solver cannot start

    @Test
    void p2_theSolverCannotStart() {
        for (boolean withBase : new boolean[] {false, true}) {
            for (S3Support.Prog p : List.of(R2, prog("P2/choice", c -> c.choose(2)))) {
                S3Support.Setup u = new S3Support.Setup().solverMaker(() -> {
                    PathSolver closed = new PathSolver(JmcRefusal::ownThread);
                    closed.close();
                    closed.sat(); // throws Failure
                    throw new AssertionError("a closed solver answered");
                });
                if (withBase) {
                    u.base(X.gt(0));
                }
                S3Support.Run r = unknown(run(p, u));
                assertEquals(0, r.started, r.text());
                assertEquals(0, r.s.iterations(), r.text());
            }
        }
    }

    /** The same with a JVM that finds no library of the solver. */
    @Test
    void p2_noLibrary() throws Exception {
        ProcessBuilder b = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-Djava.library.path=/nonexistent", "-cp", System.getProperty("java.class.path"),
                NoLibrary.class.getName()).redirectErrorStream(true);
        b.environment().put("LD_LIBRARY_PATH", "/nonexistent");
        String out = S1RefusalTest.output(b.start());
        System.out.println(out);
        assertTrue(out.contains("S3-CHILD unknown started=0 iterations=0"), out);
    }

    /** One check in a JVM without the library. */
    static final class NoLibrary {
        private NoLibrary() {}

        /**
         * Prints the verdict.
         *
         * @param args unused
         */
        public static void main(String[] args) {
            S3Support.Run r = run(prog("P2/library", c -> c.choose(2)), new S3Support.Setup());
            System.out.println("\nS3-CHILD " + (r.s.unknown() != null && r.thrown != null ? "unknown" : "other")
                    + " started=" + r.started + " iterations=" + r.s.iterations());
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
