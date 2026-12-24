package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/**
 * Tests that {@link JmcModelChecker#check} does not take a halt of the checker for an assertion
 * failure of the iteration, when the halt has an assertion failure in its chain of causes.
 *
 * <p>The tests run a target without concurrency through the checker with a strategy written for
 * them; no agent is needed.
 */
class JmcModelCheckerHaltNotDeferredTest {

    /**
     * A strategy that ends the checking when the second iteration starts, with a failure whose
     * cause is an assertion failure, and that takes over every failure the checker offers.
     */
    private static class EndsWithFailure extends RandomSchedulingStrategy
            implements ExecutionReportingStrategy {

        final AssertionError failure = new AssertionError("outer", new AssertionError("inner"));

        int offered;

        EndsWithFailure(Path reportPath) {
            super(1L, reportPath.toString());
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report)
                throws HaltCheckerException {
            super.initIteration(iteration, report);
            if (iteration == 1) {
                throw HaltCheckerException.error("ended by the strategy", failure);
            }
            if (iteration > 1) {
                throw new IllegalStateException("an iteration after the end of the checking");
            }
        }

        @Override
        public boolean deferFailure(Throwable failure) {
            offered++;
            return true;
        }

        @Override
        public int exploredExecutions() {
            return 0;
        }
    }

    @TempDir Path reportPath;

    private void endsWithTheFailure(int iterations) throws Exception {
        EndsWithFailure strategy = new EndsWithFailure(reportPath);
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .reportPath(reportPath.toString())
                        .strategyConstructor(c -> strategy)
                        .numIterations(iterations)
                        .build();
        JmcFunctionalTestTarget target = new JmcFunctionalTestTarget("halt", () -> {});
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(30),
                                        () -> new JmcModelChecker(config).check(target)));
        assertTrue(
                String.valueOf(thrown.getMessage()).contains("ended by the strategy"),
                String.valueOf(thrown));
        assertSame(strategy.failure, thrown.getCause());
        assertEquals(0, strategy.offered);
    }

    /** The budget ends with the iteration from whose start the strategy ends the checking. */
    @Test
    void haltIsNotOfferedToTheStrategyAtTheBudget() throws Exception {
        endsWithTheFailure(2);
    }

    /** The budget leaves iterations, which must not start. */
    @Test
    void haltIsNotOfferedToTheStrategyBeforeTheBudget() throws Exception {
        endsWithTheFailure(5);
    }
}
