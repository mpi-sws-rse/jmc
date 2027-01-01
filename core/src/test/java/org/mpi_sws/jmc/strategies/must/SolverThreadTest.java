package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

/**
 * The thread of a path solver when JMC looks, at the end of a check, for threads that it does not control. Each check
 * runs in a JVM of its own without a test engine: JMC leaves out the threads of one.
 */
class SolverThreadTest {

    private static final String RESULT = "SOLVER-THREAD ";
    private static final String REPORT = "build/test-results/solver-thread";
    private static final String LEFT = "not supported: a thread that JMC does not control still runs at the end of the"
            + " check (java.lang.Thread \"jmc-path-solver\"";

    private static String run(String name) throws Exception {
        String line = PlainThreadTest.run(Child.class, RESULT, name);
        assertTrue(line.startsWith(RESULT), line);
        return line.substring(RESULT.length());
    }

    /**
     * The solver of {@code must} still works when the strategy has closed it: the close waits for 5 s only. It is a
     * thread of JMC, so the check passes, and so does the next one, which uses no solver.
     */
    @Test
    void solverThatOutlivesItsClose_isLeftOut() throws Exception {
        assertEquals("passed 2, solver lives; next passed 2, solver lives", run("outlives"));
    }

    /** A solver that a user makes without naming its thread to JMC is a plain thread. */
    @Test
    void solverOfTheUser_isRefusedByName() throws Exception {
        for (String name : new String[] {"user", "userWithALimit"}) {
            String line = run(name);
            assertTrue(line.contains(LEFT), line);
            assertTrue(line.endsWith(", solver lives"), line);
        }
    }

    @Test
    void solverOfTheUser_namedToJmc_isLeftOut() throws Exception {
        assertEquals("passed 2, solver lives", run("named"));
    }

    /** What gets the thread must not start it. If it does, the constructor fails and the thread ends. */
    @Test
    void threadStartedByTheOwner_ends() throws Exception {
        Thread[] made = new Thread[1];
        assertThrows(IllegalThreadStateException.class, () -> new PathSolver(t -> {
            made[0] = t;
            t.start();
        }));
        made[0].join(30_000);
        assertFalse(made[0].isAlive());
    }

    static final class Child {

        /** The solver under test. */
        private static volatile PathSolver solver;

        /** Its solver is the usual one: the seam {@code newSolver} is not used. */
        private static final class Slow extends MustStrategy {
            Slow() {
                super(1L, REPORT);
                setSolver("z3");
            }

            @Override
            public void teardown(JmcModelCheckerReport report) {
                CountDownLatch works = new CountDownLatch(1);
                solver = (PathSolver) S3Support.field(MustStrategy.class, this, "solver");
                ((SolverService) S3Support.field(PathSolver.class, solver, "service")).post(() -> {
                    works.countDown();
                    long end = System.nanoTime() + 12_000_000_000L;
                    for (long left = 1; left > 0; left = end - System.nanoTime()) {
                        try {
                            Thread.sleep(Math.max(1, left / 1_000_000));
                        } catch (InterruptedException e) {
                            // goes on, as a call of Z3 does
                        }
                    }
                });
                try {
                    // a solver that is closed first drops the work
                    works.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                super.teardown(report);
            }
        }

        private static String check(MustStrategy must, Runnable program) {
            String out;
            try {
                JmcModelCheckerReport r = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                        .strategyConstructor(c -> must).numIterations(100).reportPath(REPORT).build())
                        .check(new JmcFunctionalTestTarget("solver-thread", program::run));
                out = "passed " + r.getTotalIterations();
            } catch (Throwable t) {
                out = "threw " + t.getMessage();
            }
            return out + ", solver " + (solver.terminated() ? "ended" : "lives");
        }

        private static String beside(Supplier<PathSolver> maker) {
            solver = maker.get();
            return check(new MustStrategy(1L, REPORT), Child::choice);
        }

        private static void choice() {
            MpProcess.runMain(() -> Nondet.chooseIndex(2));
        }

        /**
         * Prints how the check ends.
         *
         * @param args the name of the case
         */
        public static void main(String[] args) {
            String out;
            try {
                out = switch (args[0]) {
                    case "outlives" -> check(new Slow(),
                            () -> MpProcess.runMain(() -> MpProcess.spawn(
                                    () -> Symbolic.eval(SymInt.variable("x").gt(0))).await()))
                            + "; next " + check(new MustStrategy(1L, REPORT), Child::choice);
                    case "user" -> beside(PathSolver::new);
                    case "userWithALimit" -> beside(() -> new PathSolver(60_000));
                    case "named" -> beside(() -> new PathSolver(JmcRefusal::ownThread));
                    default -> throw new IllegalArgumentException(args[0]);
                };
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
