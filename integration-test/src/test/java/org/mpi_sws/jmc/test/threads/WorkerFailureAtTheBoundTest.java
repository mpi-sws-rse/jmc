package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A thread other than main, a worker, in an execution that is ended for its number of events:
 *
 * <ul>
 *   <li>a failure of the worker before the bound is passed is the one the check reports;
 *   <li>the end of the execution is no failure of the worker, nor is anything the worker throws
 *       on its way out: the check is reported as incomplete;
 *   <li>so it is if no worker fails.
 * </ul>
 */
@JmcIgnoreInstrumentation
public class WorkerFailureAtTheBoundTest {

    /** Iterations under random and pct; trust ends by itself. */
    private static final int ITERATIONS = 10;

    /** The largest number of events of an execution. */
    private static final long MAX_EVENTS = 500;

    /** The time limit of a check. */
    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** Runs a check of the program with the bound; the program is created inside the run. */
    private static JmcModelCheckerReport check(
            String strategy, Consumer<WorkerFailureAtTheBoundProgram> body) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .maxEvents(MAX_EVENTS)
                                .build());
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "bound", () -> body.accept(new WorkerFailureAtTheBoundProgram()));
        return assertTimeoutPreemptively(LIMIT, () -> checker.check(target));
    }

    /** The check fails in its first iteration with the very error of the worker (task 2). */
    private static void reportsWorker(
            String strategy,
            AssertionError failure,
            Consumer<WorkerFailureAtTheBoundProgram> body) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, body));
        String message = thrown.getMessage();
        assertTrue(message.startsWith("Task 2 failed in iteration 0: "), "message: " + message);
        assertTrue(message.contains(failure.getMessage()), "message: " + message);
        assertSame(failure, thrown.getCause());
    }

    /** The check ends as incomplete, without a cause; {@code task} is a pattern of a number. */
    private static void reportsBound(
            String strategy, String task, Consumer<WorkerFailureAtTheBoundProgram> body) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, body));
        String message = thrown.getMessage();
        assertTrue(
                message.matches(
                        "The check is incomplete: an execution has more than "
                                + MAX_EVENTS
                                + " events, \\d+ of them of thread .*\\(task "
                                + task
                                + "\\)\\. Does this thread end\\? The bound is the parameter"
                                + " maxEvents, its default the system property"
                                + " jmc\\.maxEvents\\."),
                "message: " + message);
        assertNull(thrown.getCause(), "the cause");
    }

    // The worker fails before the bound is passed.

    /** Main joins the failed worker and then loops until the bound. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void failureOfAJoinedWorkerBeforeTheBound(String strategy) {
        AssertionError failure = new AssertionError("of the worker");
        reportsWorker(strategy, failure, p -> p.workerFailsAndMainLoops(failure, true));
    }

    /**
     * Main loops without a join. No such row for pct: with a higher priority than the worker,
     * main passes the bound before the worker runs.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void failureOfAnUnjoinedWorkerBeforeTheBound(String strategy) {
        AssertionError failure = new AssertionError("of the worker");
        reportsWorker(strategy, failure, p -> p.workerFailsAndMainLoops(failure, false));
    }

    /** What main makes of its halt at the bound does not take the place of the failure. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void failureOfTheWorkerAndAHaltThatMainTurnsIntoAFailure(String strategy) {
        AssertionError failure = new AssertionError("of the worker");
        reportsWorker(
                strategy, failure, p -> p.workerFailsAndMainTurnsItsHaltIntoAFailure(failure));
    }

    // The worker is ended by the bound.

    /** The worker and main loop until the bound; either can have the most events. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void workerAndMainLoopUntilTheBound(String strategy) {
        reportsBound(strategy, "[12]", WorkerFailureAtTheBoundProgram::bothLoop);
    }

    /**
     * Under random an execution ends with main, here before the bound: the looping worker is
     * stopped, and the check passes. No such row for pct, where the worker can pass the bound before
     * main ends.
     */
    @Test
    public void workerLoopsAfterTheEndOfMainRandom() throws Exception {
        JmcModelCheckerReport report =
                check("random", WorkerFailureAtTheBoundProgram::workerLoopsAndMainEnds);
        assertEquals(ITERATIONS, report.getTotalIterations(), "iterations");
    }

    /** Under trust the worker runs on after main has ended, as in Java, until the bound. */
    @Test
    public void workerLoopsAfterTheEndOfMainTrust() {
        reportsBound("trust", "2", WorkerFailureAtTheBoundProgram::workerLoopsAndMainEnds);
    }

    /**
     * The check ends as incomplete, and the worker, which has the most events, leaves its loop
     * only after the bound: it fails on its way out, beside the checker.
     */
    private static void reportsBoundAndWorkerLeaves(
            String strategy, BiConsumer<WorkerFailureAtTheBoundProgram, Runnable> body)
            throws Exception {
        CountDownLatch left = new CountDownLatch(1);
        reportsBound(strategy, "2", p -> body.accept(p, left::countDown));
        assertTrue(left.await(10, TimeUnit.SECONDS), "the worker has not left its loop");
    }

    /** The worker fails in a {@code finally} block when it is ended. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void workerThatFailsInFinallyOnItsWayOut(String strategy) throws Exception {
        reportsBoundAndWorkerLeaves(
                strategy, WorkerFailureAtTheBoundProgram::workerFailsInFinally);
    }

    /** The worker catches what ends it and fails. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void workerThatFailsInCatchOnItsWayOut(String strategy) throws Exception {
        reportsBoundAndWorkerLeaves(strategy, WorkerFailureAtTheBoundProgram::workerFailsInCatch);
    }

    // No worker fails, and main passes the bound.

    /** The worker has ended normally. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void mainLoopsAfterTheEndOfTheWorker(String strategy) {
        reportsBound(strategy, "1", WorkerFailureAtTheBoundProgram::workerEndsAndMainLoops);
    }

    /** The worker has ended by an exception, which is no failure of the check. */
    @Test
    public void mainLoopsAfterAnExceptionOfTheWorker() {
        reportsBound(
                "random",
                "1",
                p -> p.workerThrowsAndMainLoops(new IllegalStateException("of the worker")));
    }
}
