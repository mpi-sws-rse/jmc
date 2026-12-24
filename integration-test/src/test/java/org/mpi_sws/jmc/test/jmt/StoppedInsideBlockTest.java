package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A task stopped by the strategy while inside a {@code synchronized} block must leave the block.
 * Needs the agent option {@code readValues} (task {@code testReadValues}).
 *
 * <p>Main waits for a notification that never comes, so the strategy ends the execution and stops
 * main inside its block. The exit of the block reports a release, and the strategy can stop main
 * again there, so that the exit throws. If javac's handler covered its own exit, it would catch
 * that throw and run the exit again, for ever. These tests check that the run ends. They do not
 * check how it ends: the strategy may report the release of a monitor that a waiting task no
 * longer holds.
 */
@JmcIgnoreInstrumentation
public class StoppedInsideBlockTest {

    private static void assertRunEnds(String strategy) throws Exception {
        for (long seed = 1; seed <= 5; seed++) {
            JmcCheckerConfiguration config =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType(strategy)
                            .numIterations(20)
                            .seed(seed)
                            .build();
            assertTimeoutPreemptively(
                    Duration.ofSeconds(60),
                    () -> {
                        try {
                            new JmcModelChecker(config)
                                    .check(
                                            new JmcFunctionalTestTarget(
                                                    "stopped-inside-block",
                                                    // created inside the run, as its code needs it
                                                    () ->
                                                            new StoppedInsideBlockProgram()
                                                                    .waitWithoutNotification()));
                        } catch (JmcCheckerException e) {
                            // The run has ended; the report is not the subject of this test.
                        }
                    },
                    strategy + " seed " + seed + ": the run did not end");
        }
    }

    @Test
    public void waitWithoutNotificationEndsUnderJmt() throws Exception {
        assertRunEnds("jmt");
    }

    @Test
    public void waitWithoutNotificationEndsUnderJmtBlocked() throws Exception {
        assertRunEnds("jmt-blocked");
    }
}
