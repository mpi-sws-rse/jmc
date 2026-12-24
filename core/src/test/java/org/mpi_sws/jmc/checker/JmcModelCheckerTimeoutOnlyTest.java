package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.HaltExecutionException;

/**
 * Tests of {@link JmcModelChecker#check} on an iteration that asks to be executed again, which
 * the checker does not count against the iteration budget.
 *
 * <p>The tests run a target without concurrency with the strategy {@code random}; no agent is
 * needed.
 */
class JmcModelCheckerTimeoutOnlyTest {

    /** A target whose first run asks to be executed again. */
    private static JmcFunctionalTestTarget firstRunAgain(int[] runs) {
        return new JmcFunctionalTestTarget(
                "again",
                () -> {
                    if (runs[0]++ == 0) {
                        throw HaltExecutionException.reexecutionNeeded();
                    }
                });
    }

    /**
     * Without an iteration budget only the timeout ends the checking. A run that is executed
     * again must not end it. The timeout leaves time for the start of the checker and the first
     * run, which is the one executed again.
     */
    @Test
    void reexecutionDoesNotEndACheckWithATimeoutOnly() throws Exception {
        int[] runs = {0};
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .seed(1L)
                        .timeout(2000L)
                        .build();
        JmcModelCheckerReport report = new JmcModelChecker(config).check(firstRunAgain(runs));
        assertTrue(runs[0] > 1, "runs: " + runs[0]);
        assertTrue(
                String.valueOf(report.getErrorMessage()).contains("timeout"),
                String.valueOf(report.getErrorMessage()));
    }

    /** With an iteration budget the run that is executed again is one run more. */
    @Test
    void reexecutionIsNotCountedAgainstTheBudget() throws Exception {
        int[] runs = {0};
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .seed(1L)
                        .numIterations(3)
                        .build();
        new JmcModelChecker(config).check(firstRunAgain(runs));
        assertEquals(4, runs[0]);
    }
}
