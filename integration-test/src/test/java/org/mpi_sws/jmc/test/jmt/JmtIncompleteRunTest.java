package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;
import org.mpi_sws.jmc.util.ExceptionUtil;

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

    /**
     * After the failure of the main thread the other thread does not terminate. The strategy
     * stops the run at its bound of events, and the check ends with an error that names the
     * failure and does not report it as a failure of the program.
     */
    @Test
    public void runThatDoesNotEndAfterAFailureEndsTheCheckWithAnError() {
        String before = System.setProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, "200");
        try {
            JmcCheckerException thrown =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    check(
                                            JmtIncompleteRunProgram
                                                    ::failsThenOtherThreadDoesNotTerminate));
            String message = String.valueOf(thrown.getMessage());
            assertTrue(message.contains("stopped a run that did not end"), thrown.toString());
            assertTrue(message.contains("read y = 1 before the loop"), thrown.toString());
            assertTrue(message.contains("more than 200 further events"), thrown.toString());
            assertTrue(message.contains("not reported as a failure of the program"), message);
            assertFalse(message.contains("Assertion error"), thrown.toString());
            // The failure is kept, inside a cause that is not taken for an assertion failure.
            Throwable cause = thrown.getCause();
            assertFalse(ExceptionUtil.isAssertionError(cause), String.valueOf(cause));
            assertTrue(cause.getCause() instanceof AssertionError, String.valueOf(cause));
        } finally {
            if (before == null) {
                System.clearProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY);
            } else {
                System.setProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, before);
            }
        }
    }

    /**
     * The failure of the main thread is of a class of the program whose text reads a field. The
     * strategy must not run that code: the error of the bound names the failure by its class,
     * and keeps the failure itself.
     */
    @Test
    public void errorOfTheBoundDoesNotRunTheTextOfAFailureOfTheProgram() {
        JmcCheckerException thrown =
                errorOfTheBound(JmtIncompleteRunProgram::failsWithOwnFailureBeforeALoop);
        assertTrue(thrown.getMessage().contains("ReadingFailure"), thrown.getMessage());
        assertTrue(
                thrown.getCause().getCause() instanceof JmtIncompleteRunProgram.ReadingFailure,
                String.valueOf(thrown.getCause()));
    }

    /**
     * As before, with the failure of the program inside a failure of JUnit that builds its text
     * from the texts of the failures it holds.
     */
    @Test
    public void errorOfTheBoundDoesNotRunTheTextOfAFailureHeldByAnother() {
        JmcCheckerException thrown =
                errorOfTheBound(JmtIncompleteRunProgram::failsWithFailuresTogetherBeforeALoop);
        assertTrue(thrown.getMessage().contains("MultipleFailuresError"), thrown.getMessage());
    }

    /** The error of a check that the bound of 200 events ends, without the text of the failure. */
    private JmcCheckerException errorOfTheBound(
            java.util.function.Consumer<JmtIncompleteRunProgram> body) {
        String before = System.setProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, "200");
        try {
            JmcCheckerException thrown =
                    assertThrows(JmcCheckerException.class, () -> check(body));
            String message = String.valueOf(thrown.getMessage());
            assertTrue(message.contains("stopped a run that did not end"), thrown.toString());
            assertFalse(message.contains("text with z"), message);
            return thrown;
        } finally {
            if (before == null) {
                System.clearProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY);
            } else {
                System.setProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, before);
            }
        }
    }

    /**
     * The loop of the thread that does not terminate has five events in a round, two of which
     * do not stop a task. With five bounds in a row the bound is passed at each of them once,
     * and the check has to end each time.
     */
    @Test
    public void runIsStoppedWhereverInALoopWithNotificationsTheBoundIsPassed() {
        String before = System.getProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY);
        try {
            for (int bound = 200; bound < 205; bound++) {
                System.setProperty(
                        JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, String.valueOf(bound));
                JmcCheckerException thrown =
                        assertThrows(
                                JmcCheckerException.class,
                                () ->
                                        check(
                                                JmtIncompleteRunProgram
                                                        ::failsThenOtherThreadNotifiesWithoutEnd),
                                "bound " + bound);
                String message = String.valueOf(thrown.getMessage());
                assertTrue(
                        message.contains("more than " + bound + " further events"),
                        bound + ": " + thrown);
            }
        } finally {
            if (before == null) {
                System.clearProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY);
            } else {
                System.setProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, before);
            }
        }
    }

    /**
     * A failure of the program that an earlier run has shown for certain is what the check ends
     * with, also if a later run does not end and is stopped at the bound. Which of the two
     * values of the program is explored first is not fixed here; both are tested.
     */
    @Test
    public void certainFailureIsReportedThoughALaterRunDoesNotEnd() {
        String before = System.setProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, "200");
        try {
            for (int failing : new int[] {0, 1}) {
                JmcCheckerException thrown =
                        assertThrows(
                                JmcCheckerException.class,
                                () -> check(p -> p.failsForCertainAndBeforeALoop(failing)),
                                "c = " + failing);
                String message = String.valueOf(thrown.getMessage());
                assertTrue(message.contains("Assertion error"), failing + ": " + thrown);
                assertTrue(message.contains("certain with c = " + failing), thrown.toString());
            }
        } finally {
            if (before == null) {
                System.clearProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY);
            } else {
                System.setProperty(JmtStrategy.EVENTS_AFTER_FAILURE_PROPERTY, before);
            }
        }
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
