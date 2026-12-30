package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;

/**
 * A refusal that is recorded after the last reset, while the runtime is torn down, or during a reset
 * that fails, ends the check as any other: a scheduling step can still be in progress then.
 */
class RefusalAtTearDownTest {

    @TempDir Path reportPath;

    /** Records a refusal at the tear-down, as a step does that the last reset did not wait out. */
    private static final class RefusesAtTearDown extends RandomSchedulingStrategy
            implements ReplayableSchedulingStrategy {

        RefusesAtTearDown(Path reportPath) {
            super(1L, reportPath.toString());
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            super.teardown(report);
            JmcRefusal.record("a late call");
        }

        @Override
        public void recordTrace() {}

        @Override
        public void replayRecordedTrace() {}
    }

    /** Records a refusal during the reset, as a delivery does that the reset waits for, and then fails. */
    private static final class RefusesAtReset extends RandomSchedulingStrategy {

        private final RuntimeException failure;

        RefusesAtReset(Path reportPath, RuntimeException failure) {
            super(1L, reportPath.toString());
            this.failure = failure;
        }

        @Override
        public void resetIteration(int iteration) {
            super.resetIteration(iteration);
            JmcRefusal.record("a late call");
            throw failure;
        }
    }

    private void refusedAtReset(RuntimeException failure) throws Exception {
        int[] runs = {0};
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(3)
                                .reportPath(reportPath.toString())
                                .strategyConstructor(config -> new RefusesAtReset(reportPath, failure))
                                .build());
        assertRefused(
                assertThrows(JmcCheckerException.class, () -> checker.check(target(() -> runs[0]++))));
        assertEquals(1, runs[0], "no further iteration");
    }

    @Test
    void beforeTheResetFails() throws Exception {
        refusedAtReset(new IllegalStateException("of the reset"));
    }

    @Test
    void beforeTheStrategyEndsTheCheckingAtTheReset() throws Exception {
        refusedAtReset(HaltCheckerException.ok());
        refusedAtReset(HaltCheckerException.error("of the reset"));
    }

    private JmcModelChecker checker(JmcCheckerConfiguration.Builder configuration) throws Exception {
        return new JmcModelChecker(
                configuration
                        .reportPath(reportPath.toString())
                        .strategyConstructor(config -> new RefusesAtTearDown(reportPath))
                        .build());
    }

    private static JmcFunctionalTestTarget target(Runnable body) {
        return new JmcFunctionalTestTarget("tear-down", body::run);
    }

    private static void assertRefused(JmcCheckerException thrown) {
        assertEquals("not supported: a late call", thrown.getMessage());
        assertInstanceOf(JmcUnsupportedFeatureException.class, thrown.getCause());
        assertNull(JmcRefusal.refused(), "the record is closed");
    }

    @Test
    void afterTheLastIteration() throws Exception {
        JmcModelChecker checker = checker(new JmcCheckerConfiguration.Builder().numIterations(3));
        assertRefused(
                assertThrows(JmcCheckerException.class, () -> checker.check(target(() -> {}))));
    }

    @Test
    void afterTheTimeout() throws Exception {
        JmcModelChecker checker =
                checker(new JmcCheckerConfiguration.Builder().timeout(Duration.ofMillis(5)));
        assertRefused(
                assertThrows(JmcCheckerException.class, () -> checker.check(target(() -> {}))));
    }

    private static final class Replays extends RandomSchedulingStrategy implements ReplayableSchedulingStrategy {

        Replays(Path reportPath) {
            super(1L, reportPath.toString());
        }

        @Override
        public void recordTrace() {}

        @Override
        public void replayRecordedTrace() {}
    }

    /** A replay looks for threads that are left as a check does, unless it has a failure. */
    @Test
    void aReplayWithAThreadThatIsLeft() throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(1)
                                .reportPath(reportPath.toString())
                                .strategyConstructor(config -> new Replays(reportPath))
                                .build());
        Thread left =
                new Thread(
                        () -> {
                            try {
                                Thread.sleep(60_000);
                            } catch (InterruptedException e) {
                                // ends
                            }
                        },
                        "left");
        checker.replay(target(() -> {}));
        left.start();
        try {
            String message =
                    assertThrows(JmcCheckerException.class, () -> checker.replay(target(() -> {}))).getMessage();
            assertTrue(
                    message.contains(
                            "still runs at the end of the check (java.lang.Thread \"left\" in "
                                    + RefusalAtTearDownTest.class.getName()),
                    message);
            checker.replay(
                    target(
                            () -> {
                                throw new AssertionError("of the program");
                            }));
        } finally {
            left.interrupt();
            left.join();
        }
    }

    /** The failure came first, in an iteration without a refusal. */
    @Test
    void aFailureOfTheProgramStaysTheOneReported() throws Exception {
        JmcModelChecker checker = checker(new JmcCheckerConfiguration.Builder().numIterations(3));
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                checker.check(
                                        target(
                                                () -> {
                                                    throw new AssertionError("of the program");
                                                })));
        assertTrue(thrown.getMessage().contains("of the program"), thrown.getMessage());
    }

    @Test
    void inAReplay() throws Exception {
        JmcModelChecker checker = checker(new JmcCheckerConfiguration.Builder().numIterations(1));
        assertRefused(
                assertThrows(JmcCheckerException.class, () -> checker.replay(target(() -> {}))));
    }
}
