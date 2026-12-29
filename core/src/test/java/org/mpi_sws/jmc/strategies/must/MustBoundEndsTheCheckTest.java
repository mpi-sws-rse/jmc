package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/** The report of must says if the bound on iterations has ended the check with executions left. */
class MustBoundEndsTheCheckTest {

    @Test
    void theBoundIsTooSmall() throws Exception {
        check(CHOICES, 1, 1, "the bound of 1 iteration ended the exploration");
        check(CHOICES, 3, 3, "the bound of 3 iterations ended the exploration");
    }

    @Test
    void theBoundIsLargeEnough() throws Exception {
        check(CHOICES, 4, 4, null);
        check(CHOICES, 9, 4, null);
    }

    /** The stack still holds the second write placed before the first, which is no execution. */
    @Test
    void whatIsLeftIsNoExecution() throws Exception {
        String old = System.setProperty("jmc.must.memory", "true");
        try {
            Runnable twoWrites = SharedMemoryWitnessTest.twoWritesOfOneProcess();
            check(twoWrites, 1, 1, null);
            check(twoWrites, 2, 1, null);
            // Two executions: the writes of two processes in either order.
            Runnable race = SharedMemoryWitnessTest.PROGRAMS.get("K12");
            check(race, 1, 1, "the bound of 1 iteration ended the exploration");
            check(race, 2, 2, null);
        } finally {
            if (old == null) {
                System.clearProperty("jmc.must.memory");
            } else {
                System.setProperty("jmc.must.memory", old);
            }
        }
    }

    /** Four executions. */
    private static final Runnable CHOICES =
            () ->
                    MpProcess.runMain(
                            () -> {
                                Nondet.chooseBoolean();
                                Nondet.chooseBoolean();
                            });

    private static void check(Runnable program, int bound, int iterations, String incomplete) throws Exception {
        String path = "build/test-results/must-bound";
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType("must")
                                        .strategyConstructor(c -> new MustStrategy(1L, path))
                                        .numIterations(bound)
                                        .seed(1L)
                                        .reportPath(path)
                                        .build())
                        .check(new JmcFunctionalTestTarget("bound", program::run));
        assertEquals(incomplete, report.getIncomplete());
        assertEquals(iterations, report.getTotalIterations());
    }
}
