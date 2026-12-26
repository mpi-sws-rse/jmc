package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.concurrent.CompletableFuture;

/** When {@link JmcRuntime#schedulerFailed()} is true. */
@Timeout(60)
class SchedulerFailedTest {

    /** Schedules main, or throws. */
    private static final class Strategy implements SchedulingStrategy {
        private volatile boolean fails;

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {}

        @Override
        public void updateEvent(JmcRuntimeEvent event) {}

        @Override
        public SchedulingChoice<?> nextTask() {
            if (fails) {
                throw new IllegalStateException("the strategy fails");
            }
            return SchedulingChoice.task(1L);
        }

        @Override
        public void resetIteration(int iteration) {}

        @Override
        public void teardown(JmcModelCheckerReport report) {}
    }

    private static JmcModelCheckerReport start(Strategy strategy) {
        JmcRuntime.setup(
                new JmcRuntimeConfiguration.Builder()
                        .strategy(strategy)
                        .schedulerTries(1)
                        .schedulerTrySleepTimeNanos(0L)
                        .build());
        JmcModelCheckerReport report =
                new JmcModelCheckerReport("build/test-results/jmc-report");
        JmcRuntime.initIteration(0, report);
        return report;
    }

    @Test
    void fromTheStepThatThrowsToTheNextCheck() throws Exception {
        Strategy strategy = new Strategy();
        JmcModelCheckerReport report = start(strategy);
        // The step runs on this thread, which would then wait to be scheduled.
        Thread main = new Thread(JmcRuntime::yield);
        main.setDaemon(true);
        try {
            JmcRuntime.yield();
            assertFalse(JmcRuntime.schedulerFailed(), "no step has thrown");

            strategy.fails = true;
            main.start();
            while (!JmcRuntime.schedulerFailed()) {
                Thread.sleep(1);
            }
            assertTrue(
                    CompletableFuture.supplyAsync(JmcRuntime::schedulerFailed).get(),
                    "another thread");
            JmcRuntime.resetIteration(0);
            assertTrue(JmcRuntime.schedulerFailed(), "a later execution of the check");
        } finally {
            JmcRuntime.tearDown(report);
            main.join(10_000);
        }
        assertFalse(main.isAlive(), "the waiting thread has ended");
        assertTrue(JmcRuntime.schedulerFailed(), "after the check");

        report = start(new Strategy());
        try {
            assertFalse(JmcRuntime.schedulerFailed(), "the next check");
        } finally {
            JmcRuntime.tearDown(report);
        }
    }
}
