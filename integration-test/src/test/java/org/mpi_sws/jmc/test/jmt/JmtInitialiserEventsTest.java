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
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The strategy {@code jmt} and the two events around a static initialiser
 * ({@link JmtInitialiserEventsProgram}). It accepts them if the first says that the
 * initialiser runs at the first use of its class in every run, and goes on to explore the
 * program; in every other form it rejects them. It also rejects such an initialiser that
 * begins while another thread runs, and the start of a thread from inside one.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtInitialiserEventsTest {

    /** Checks a program and returns the message of the error the check ends with. */
    private static String messageOf(Consumer<JmtInitialiserEventsProgram> program)
            throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(100000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "initialiser-events",
                        () -> program.accept(new JmtInitialiserEventsProgram()));
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(120),
                                        () -> new JmcModelChecker(config).check(target)));
        return String.valueOf(thrown.getMessage());
    }

    private static void reports(String text, Consumer<JmtInitialiserEventsProgram> program)
            throws Exception {
        String message = messageOf(program);
        assertTrue(message.contains(text), message);
    }

    /**
     * After an initialiser that is run in every run the program is explored: the execution in
     * which both threads read 0, which only the memory model allows, is reported.
     */
    @Test
    public void anInitialiserOfEveryRunIsAccepted() throws Exception {
        reports("both read 0", p -> p.initialiserThatNamesItsClass(1));
    }

    /** The same with an initialiser inside another: the strategy counts the ends. */
    @Test
    public void anInitialiserInsideAnotherIsAccepted() throws Exception {
        reports("both read 0", p -> p.initialiserThatNamesItsClass(2));
    }

    /**
     * The initialisers are accepted in every run of a check, and one that a run does not end
     * is forgotten before the next: the failure of this program needs a run after the first.
     */
    @Test
    public void anInitialiserIsAcceptedInLaterRuns() throws Exception {
        reports("the first read 1", JmtInitialiserEventsProgram::failureOfLaterRun);
    }

    /** After the end of an inner initialiser the task is still inside the outer one. */
    @Test
    public void startOfThreadInsideTheOuterIsRejected() throws Exception {
        reports(
                "START_EVENT is not supported by the strategy jmt inside a static initialiser",
                JmtInitialiserEventsProgram::startOfThreadInsideTheOuter);
    }

    /** An initialiser that says that it runs in every run and names no class. */
    @Test
    public void anInitialiserOfEveryRunWithoutClassIsRejected() throws Exception {
        reports(
                "START_STATIC_INIT_EVENT is not supported by the strategy jmt",
                JmtInitialiserEventsProgram::initialiserOfEveryRunWithoutClass);
    }

    /** An initialiser that names its class and does not say that it runs in every run. */
    @Test
    public void anInitialiserThatRunsOnceIsRejected() throws Exception {
        reports(
                "START_STATIC_INIT_EVENT is not supported by the strategy jmt",
                JmtInitialiserEventsProgram::initialiserThatRunsOnce);
    }

    /** While main is the only task, an initialiser may write a volatile field. */
    @Test
    public void volatileWriteInsideInMainAloneIsAccepted() throws Exception {
        reports("both read 0", p -> p.insideInMainAlone(p::volatileWrite));
    }

    /** While main is the only task, an initialiser may lock a monitor. */
    @Test
    public void lockInsideInMainAloneIsAccepted() throws Exception {
        reports("both read 0", p -> p.insideInMainAlone(p::lock));
    }

    /** Main is alone again once the threads it started have finished. */
    @Test
    public void anInitialiserAfterTheThreadsHaveFinishedIsAccepted() throws Exception {
        reports("both read 0", p -> p.insideInMainAfterTheThreads(p::volatileWrite));
    }

    /** A thread started from inside an initialiser would wait for its end. */
    @Test
    public void startOfThreadInsideIsRejected() throws Exception {
        reports(
                "START_EVENT is not supported by the strategy jmt inside a static initialiser",
                p -> p.insideInMainAlone(p::startOfThread));
    }

    /**
     * An initialiser that begins in a thread while main and another thread have not finished:
     * nothing would order it before their uses of the class.
     */
    @Test
    public void anInitialiserInThreadWhileOthersRunIsRejected() throws Exception {
        reports(
                "START_STATIC_INIT_EVENT is not supported by the strategy jmt while another"
                        + " thread has not finished",
                p -> p.insideInThread(p::plainWrite));
    }

    /** An initialiser that names no class is rejected, as before. */
    @Test
    public void anInitialiserThatNamesNoClassIsRejected() throws Exception {
        reports(
                "START_STATIC_INIT_EVENT is not supported by the strategy jmt",
                JmtInitialiserEventsProgram::initialiserThatNamesNoClass);
    }

    /** The end of an initialiser that has not begun is rejected. */
    @Test
    public void endWithoutBeginningIsRejected() throws Exception {
        reports(
                "END_STATIC_INIT_EVENT is not supported by the strategy jmt",
                JmtInitialiserEventsProgram::endWithoutBeginning);
    }

    /** A second end after one beginning is rejected. */
    @Test
    public void oneEndTooManyIsRejected() throws Exception {
        reports(
                "END_STATIC_INIT_EVENT is not supported by the strategy jmt",
                JmtInitialiserEventsProgram::oneEndTooMany);
    }
}
