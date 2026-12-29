package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/** The report of mp-state says if the bound on iterations has ended the check with decisions left to take. */
class StateBoundEndsTheCheckTest {

    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void boundTooSmall_isReported() throws Exception {
        check(1, 1, "the bound of 1 iteration ended the exploration");
        check(3, 3, "the bound of 3 iterations ended the exploration");
    }

    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void boundLargeEnough_isNotReported() throws Exception {
        check(4, 4, null);
        check(9, 4, null);
    }

    /** The program has four executions: main takes two choices of two values each. */
    private static void check(int bound, int iterations, String incomplete) throws Exception {
        JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyType("mp-state").numIterations(bound).seed(1L)
                .reportPath("build/test-results/state-bound").build())
                .check(new JmcFunctionalTestTarget("bound", () -> MpProcess.runMain(() -> {
                    Nondet.chooseBoolean();
                    Nondet.chooseBoolean();
                })));
        assertEquals(incomplete, report.getIncomplete());
        assertEquals(iterations, report.getTotalIterations());
    }
}
