package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of the strategy {@code jmt} on runs in which the main thread fails an assertion while a
 * thread it has started has not finished.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtIncompleteRunTest {

    /** The number of runs of the last check that ended with an assertion failure. */
    private int failedRuns;

    private JmcModelCheckerReport check(Consumer<JmtIncompleteRunProgram> program)
            throws Exception {
        failedRuns = 0;
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "incomplete-run",
                        () -> {
                            try {
                                program.accept(new JmtIncompleteRunProgram());
                            } catch (AssertionError e) {
                                failedRuns++;
                                throw e;
                            }
                        });
        return assertTimeoutPreemptively(
                Duration.ofSeconds(60), () -> new JmcModelChecker(config).check(target));
    }

    /**
     * A run in which a read takes a value the strategy has chosen for it is not known to be an
     * execution before its end. An assertion failure of such a run, while another thread has not
     * finished, must not end the check: here no execution of the program fails.
     */
    @Test
    public void failureOfARunThatIsNoExecutionIsNotReported() throws Exception {
        JmcModelCheckerReport report = check(JmtIncompleteRunProgram::failsInNoExecution);
        assertTrue(report.getTotalIterations() > 0, "executions: " + report.getTotalIterations());
        // Without such a run the test would show nothing.
        assertTrue(failedRuns > 0, "no run failed the assertion");
    }

    /** The same shape of run, where the failure is one of an execution: it is reported. */
    @Test
    public void failureOfAnExecutionIsReportedThoughAThreadHasNotFinished() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(JmtIncompleteRunProgram::failsInAnExecution));
        assertTrue(String.valueOf(thrown.getMessage()).contains("read y = 1"), thrown.toString());
    }

    /**
     * After the failure of the main thread the other threads wait at joins of each other. The
     * run is an execution like every run in which no thread can go on, and the check ends with
     * the failure of the program, not with an error of the strategy.
     */
    @Test
    public void failureIsReportedIfTheOtherThreadsWaitAtJoinsAfterIt() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(JmtIncompleteRunProgram::failsThenOthersJoinEachOther));
        String message = String.valueOf(thrown.getMessage());
        assertTrue(message.contains("read y = 1 before the joins"), thrown.toString());
        assertTrue(message.contains("Assertion error"), thrown.toString());
    }

    /** A failure of a run in which no read takes a chosen value is reported as before. */
    @Test
    public void failureWithoutAChosenValueIsReportedThoughAThreadHasNotFinished() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(JmtIncompleteRunProgram::failsBeforeTheJoin));
        assertTrue(
                String.valueOf(thrown.getMessage()).contains("before the join"),
                thrown.toString());
    }
}
