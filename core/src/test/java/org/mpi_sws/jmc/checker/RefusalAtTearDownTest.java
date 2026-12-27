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
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;

/**
 * A refusal that is recorded after the last reset, while the runtime is torn down, ends the check as
 * any other: a scheduling step can still be in progress then.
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
