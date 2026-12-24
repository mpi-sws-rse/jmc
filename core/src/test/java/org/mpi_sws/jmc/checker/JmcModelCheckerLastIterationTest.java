package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/**
 * Tests that {@link JmcModelChecker#check} lets a strategy report what it holds for the last
 * iteration, where the checker ends the checking at the iteration budget or at the timeout.
 *
 * <p>A strategy that implements {@link ExecutionReportingStrategy} reports the result of an
 * iteration when the next one starts. After the last iteration the checker starts none, so it has
 * to ask the strategy.
 *
 * <p>The tests run a target without concurrency through the checker with a strategy written for
 * them; no agent is needed.
 */
class JmcModelCheckerLastIterationTest {

    /** A strategy without results that are reported later. */
    private static class HoldsNothing extends RandomSchedulingStrategy
            implements ExecutionReportingStrategy {

        int iterations;

        HoldsNothing(Path reportPath) {
            super(1L, reportPath.toString());
        }

        @Override
        public void resetIteration(int iteration) {
            super.resetIteration(iteration);
            iterations++;
        }

        @Override
        public boolean deferFailure(Throwable failure) {
            return false;
        }

        @Override
        public int exploredExecutions() {
            return iterations;
        }
    }

    /**
     * A strategy that learns at the reset of one iteration that the iteration is a failure, and
     * reports it when the next iteration starts or when the checker asks after the last one.
     */
    private static class HoldsFailure extends HoldsNothing {

        /** The iteration that is a failure; none if negative. */
        private final int failing;

        private String held;

        int asked;

        HoldsFailure(int failing, Path reportPath) {
            super(reportPath);
            this.failing = failing;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report)
                throws HaltCheckerException {
            super.initIteration(iteration, report);
            report();
        }

        @Override
        public void resetIteration(int iteration) {
            super.resetIteration(iteration);
            if (iteration == failing) {
                held = "failure held for iteration " + iteration;
            }
        }

        @Override
        public void reportLastIteration() throws HaltCheckerException {
            asked++;
            report();
        }

        private void report() throws HaltCheckerException {
            if (held != null) {
                throw HaltCheckerException.error(held);
            }
        }
    }

    /** Where the strategy and the checker write the trace of a failed iteration. */
    @TempDir Path reportPath;

    private JmcCheckerConfiguration.Builder with(HoldsNothing strategy) {
        return new JmcCheckerConfiguration.Builder()
                .reportPath(reportPath.toString())
                .strategyConstructor(config -> strategy);
    }

    private static JmcFunctionalTestTarget target(Runnable body) {
        return new JmcFunctionalTestTarget("last-iteration", body::run);
    }

    /** Lets more time pass than the timeout of the tests below. */
    private static void pass20Milliseconds() {
        long end = System.nanoTime() + 20_000_000L;
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }

    private static void assertReported(JmcCheckerException thrown, int iteration) {
        assertTrue(
                String.valueOf(thrown.getMessage())
                        .contains("failure held for iteration " + iteration),
                String.valueOf(thrown));
    }

    @Test
    void failureOfTheOnlyIterationOfTheBudgetIsReported() throws Exception {
        HoldsFailure strategy = new HoldsFailure(0, reportPath);
        JmcModelChecker checker = new JmcModelChecker(with(strategy).numIterations(1).build());
        assertReported(
                assertThrows(JmcCheckerException.class, () -> checker.check(target(() -> {}))), 0);
        assertEquals(1, strategy.iterations);
    }

    @Test
    void failureOfTheLastOfSeveralIterationsIsReported() throws Exception {
        HoldsFailure strategy = new HoldsFailure(2, reportPath);
        JmcModelChecker checker = new JmcModelChecker(with(strategy).numIterations(3).build());
        assertReported(
                assertThrows(JmcCheckerException.class, () -> checker.check(target(() -> {}))), 2);
        assertEquals(3, strategy.iterations);
    }

    /** Reported from the start of the next iteration; the checker does not ask. */
    @Test
    void failureOfAnEarlierIterationIsReportedOnce() throws Exception {
        HoldsFailure strategy = new HoldsFailure(1, reportPath);
        JmcModelChecker checker = new JmcModelChecker(with(strategy).numIterations(3).build());
        assertReported(
                assertThrows(JmcCheckerException.class, () -> checker.check(target(() -> {}))), 1);
        assertEquals(0, strategy.asked);
    }

    @Test
    void failureOfTheIterationThatReachesTheTimeoutIsReported() throws Exception {
        HoldsFailure strategy = new HoldsFailure(0, reportPath);
        JmcModelChecker checker = new JmcModelChecker(with(strategy).timeout(1L).build());
        assertReported(
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                checker.check(
                                        target(
                                                JmcModelCheckerLastIterationTest
                                                        ::pass20Milliseconds))),
                0);
        assertEquals(1, strategy.iterations);
    }

    @Test
    void budgetEndsTheCheckingIfNothingIsHeld() throws Exception {
        HoldsFailure strategy = new HoldsFailure(-1, reportPath);
        JmcModelCheckerReport report =
                new JmcModelChecker(with(strategy).numIterations(3).build())
                        .check(target(() -> {}));
        assertEquals(3, report.getTotalIterations());
        assertEquals(null, report.getErrorMessage());
        assertEquals(1, strategy.asked);
    }

    @Test
    void timeoutEndsTheCheckingIfNothingIsHeld() throws Exception {
        HoldsFailure strategy = new HoldsFailure(-1, reportPath);
        JmcModelCheckerReport report =
                new JmcModelChecker(with(strategy).timeout(1L).build())
                        .check(target(JmcModelCheckerLastIterationTest::pass20Milliseconds));
        assertEquals(1, report.getTotalIterations());
        assertTrue(String.valueOf(report.getErrorMessage()).contains("timeout"));
        assertEquals(1, strategy.asked);
    }

    /** The strategy does not say how to report after the last iteration. */
    @Test
    void budgetEndsTheCheckingForAStrategyThatReportsNothingLater() throws Exception {
        HoldsNothing strategy = new HoldsNothing(reportPath);
        JmcModelCheckerReport report =
                new JmcModelChecker(with(strategy).numIterations(3).build())
                        .check(target(() -> {}));
        assertEquals(3, report.getTotalIterations());
        assertEquals(null, report.getErrorMessage());
    }

    /** An iteration that failed is reported by the checker; the strategy is not asked. */
    @Test
    void strategyIsNotAskedAfterAFailedIteration() throws Exception {
        HoldsFailure strategy = new HoldsFailure(0, reportPath);
        JmcModelChecker checker = new JmcModelChecker(with(strategy).numIterations(1).build());
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                checker.check(
                                        target(
                                                () -> {
                                                    throw new AssertionError("of the program");
                                                })));
        boolean ofTheProgram = false;
        for (Throwable t = thrown; t != null && !ofTheProgram; t = t.getCause()) {
            ofTheProgram = String.valueOf(t.getMessage()).contains("of the program");
        }
        assertTrue(ofTheProgram, String.valueOf(thrown));
        assertEquals(0, strategy.asked);
    }
}
