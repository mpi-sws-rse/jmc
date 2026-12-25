package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of a program whose main thread fails with a failure whose text is code of the program,
 * while the run is live: the checker asks for the text, the text waits for a monitor that no
 * thread gives back, and the run is ended. The check ends with the failure of the program.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtHeldMonitorTextTest {

    // What the last check did. Fields of this class, which is not instrumented.
    private volatile String stage;
    private volatile Throwable thrown;

    /** Runs a check on one thread and records what it did within the limit. */
    private void check(Consumer<JmtHeldMonitorTextProgram> program) {
        stage = "check not ended";
        thrown = null;
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "held-monitor-text",
                        () -> program.accept(new JmtHeldMonitorTextProgram()));
        try {
            assertTimeoutPreemptively(
                    Duration.ofSeconds(60),
                    () -> {
                        try {
                            new JmcModelChecker(
                                            new JmcCheckerConfiguration.Builder()
                                                    .strategyType("jmt")
                                                    .numIterations(10000)
                                                    .seed(1L)
                                                    .build())
                                    .check(target);
                        } catch (JmcCheckerException e) {
                            thrown = e;
                        }
                        stage = "check ended";
                    });
        } catch (AssertionError notEnded) {
            stage = "check not ended: " + notEnded.getClass().getName();
        }
    }

    private static Throwable causeOfClass(Throwable thrown, Class<?> type) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return t;
            }
        }
        return null;
    }

    /**
     * The main thread fails with a failure whose text takes a monitor that another thread
     * holds and does not give back. The check ends with that failure of the program, named by
     * its class, not with another error in its place.
     *
     * <p>The program also has failing executions in which the monitor is given back and the
     * text returns. In a run of such an execution the other threads have finished when the
     * main thread fails, and {@code jmt} keeps the failure until it has performed all runs
     * without pinned reads. One of these is a run in which the monitor stays taken, and it
     * ends the check.
     */
    @Test
    public void failureWhoseTextWaitsForAMonitorIsReported() {
        check(JmtHeldMonitorTextProgram::failsWithATextThatTakesAHeldMonitor);
        assertEquals("check ended", stage);
        assertNotNull(thrown, "the check reported no failure");
        // The message of the check is tested before the failure is looked for: nothing here
        // asks the failure for its text, which is instrumented code.
        String message = String.valueOf(thrown.getMessage());
        Throwable failure =
                causeOfClass(thrown, JmtHeldMonitorTextProgram.LockingFailure.class);
        assertNotNull(
                failure,
                "reported in place of the failure of the program: "
                        + thrown.getClass().getName()
                        + " with cause "
                        + (thrown.getCause() == null
                                ? "none"
                                : thrown.getCause().getClass().getName())
                        + " and message: "
                        + message);
        assertSame(failure, thrown.getCause());
        assertTrue(
                message.contains(JmtHeldMonitorTextProgram.LockingFailure.class.getName()),
                message);
    }

    /**
     * The same program with a failure whose text is a string: the check ends with that
     * failure and its text. It shows that the test before it depends on the text.
     */
    @Test
    public void failureWithAPlainTextWhileAMonitorIsHeldIsReported() {
        check(JmtHeldMonitorTextProgram::failsWithAPlainTextWhileAMonitorIsHeld);
        assertEquals("check ended", stage);
        assertNotNull(thrown, "the check reported no failure");
        assertTrue(
                String.valueOf(thrown.getMessage()).contains("monitor held"), thrown.getMessage());
    }
}
