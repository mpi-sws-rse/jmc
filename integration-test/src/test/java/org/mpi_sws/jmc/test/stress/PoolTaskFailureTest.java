package org.mpi_sws.jmc.test.stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tasks of thread pools that fail: an error or a refused operation fails the check, however the task was
 * given to the pool and whatever the program does with its future, and the worker goes on.
 */
public class PoolTaskFailureTest {

    /** The failing task is followed by one that main waits for. */
    private static void failInExecute(ExecutorService pool) throws Exception {
        pool.execute(() -> {
            throw new AssertionError("in the task");
        });
        assertEquals(1, pool.submit(() -> 1).get());
        pool.shutdown();
    }

    /** The failing task is the last one, and main waits only for the termination. */
    private static void failInLastExecute(ExecutorService pool) throws Exception {
        pool.execute(() -> {
            throw new AssertionError("in the task");
        });
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void failureBeforeSubmit() throws Exception {
        failInExecute(Executors.newFixedThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "pct", seed = 1)
    @JmcExpectAssertionFailure
    public void failureBeforeSubmitPct() throws Exception {
        failInExecute(Executors.newFixedThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000, strategy = "trust")
    @JmcExpectAssertionFailure
    public void failureBeforeSubmitTrust() throws Exception {
        failInExecute(Executors.newFixedThreadPool(2));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void failureBeforeSubmitScheduledPool() throws Exception {
        failInExecute(Executors.newScheduledThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void failureInLastExecute() throws Exception {
        failInLastExecute(Executors.newFixedThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000, strategy = "trust")
    @JmcExpectAssertionFailure
    public void failureInLastExecuteTrust() throws Exception {
        failInLastExecute(Executors.newFixedThreadPool(1));
    }

    /** A Thread object used as a task. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void failureInExecuteOfAThread() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.execute(new Thread(() -> {
            throw new AssertionError("in the task");
        }));
        assertEquals(1, pool.submit(() -> 1).get());
    }

    /** A task that would fail follows one that an assumption has halted, which keeps its worker. */
    private static void failAfterAHaltedTask(ExecutorService pool) throws Exception {
        pool.execute(() -> JmcAssume.assume(false));
        pool.execute(() -> {
            throw new AssertionError("in the task");
        });
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
    }

    /** The only worker is taken, so the failing task cannot run. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    public void noWorkerAfterAHaltedTask() throws Exception {
        failAfterAHaltedTask(Executors.newFixedThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    public void noWorkerAfterAHaltedTaskScheduledPool() throws Exception {
        failAfterAHaltedTask(Executors.newScheduledThreadPool(1));
    }

    /** The second worker runs the failing task. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void anotherWorkerAfterAHaltedTask() throws Exception {
        failAfterAHaltedTask(Executors.newFixedThreadPool(2));
    }

    /** What a task throws on its way out after its own halt is no failure. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    public void errorOfAHaltedTaskIsNoFailure() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.execute(() -> {
            try {
                JmcAssume.assume(false);
            } finally {
                throw new AssertionError("on the way out");
            }
        });
        assertEquals(1, pool.submit(() -> 1).get());
        pool.shutdown();
    }

    /** Submits a failing task, in one of the ways that return a future. */
    private interface Submission {
        Future<?> submit(Runnable task);
    }

    /**
     * The program catches the exception of {@code get()} and goes on, and so does the worker. The check
     * still fails with the error of the task, as it does for a thread.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void caughtByTheProgram(String strategy) {
        caught(strategy, () -> Executors.newFixedThreadPool(1), pool -> pool::submit);
        caught(strategy, () -> Executors.newFixedThreadPool(1), pool -> t -> pool.submit(new Thread(t)));
        caught(strategy, () -> Executors.newScheduledThreadPool(1), pool -> pool::submit);
        caught(
                strategy,
                () -> Executors.newScheduledThreadPool(1),
                pool ->
                        t ->
                                ((ScheduledExecutorService) pool)
                                        .schedule(t, 1, TimeUnit.MILLISECONDS));
    }

    private static void caught(
            String strategy,
            Supplier<ExecutorService> create,
            Function<ExecutorService, Submission> kind) {
        AssertionError error = new AssertionError("in the task");
        List<Object> seen = Collections.synchronizedList(new ArrayList<>());
        JmcFunctionalTestTarget target =
                target(
                        () -> {
                            ExecutorService pool = create.get();
                            Future<?> failing =
                                    kind.apply(pool)
                                            .submit(
                                                    () -> {
                                                        throw error;
                                                    });
                            try {
                                failing.get();
                            } catch (ExecutionException e) {
                                seen.add(e.getCause());
                            }
                            seen.add(pool.submit(() -> 1).get());
                        });
        failsWith("in the task", strategy, target);
        assertEquals(List.of(error, 1), seen, strategy);
    }

    /** Whoever waits for a halted task is halted, whatever the task throws or returns after that. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void waitsForAHaltedTask(String strategy) throws Exception {
        List<Runnable> tasks =
                List.of(
                        () -> JmcAssume.assume(false),
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                throw new AssertionError("on the way out");
                            }
                        },
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } catch (RuntimeException e) {
                                // returns
                            }
                        },
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                throw new CancellationException("on the way out");
                            }
                        });
        for (Runnable task : tasks) {
            passes(strategy, () -> waitForAHaltedTask(Executors.newFixedThreadPool(1), task, false));
            passes(strategy, () -> waitForAHaltedTask(Executors.newFixedThreadPool(1), task, true));
            passes(
                    strategy,
                    () -> waitForAHaltedTask(Executors.newScheduledThreadPool(1), task, false));
        }
    }

    private static void waitForAHaltedTask(ExecutorService pool, Runnable task, boolean timed)
            throws Exception {
        Future<?> future = pool.submit(task);
        try {
            if (timed) {
                future.get(1, TimeUnit.SECONDS);
            } else {
                future.get();
            }
        } catch (ExecutionException | CancellationException e) {
            throw new AssertionError("no result of the program", e);
        }
        throw new AssertionError("not reached");
    }

    private static void passes(String strategy, Program program) {
        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () -> {
                    checker(strategy).check(target(program));
                });
    }

    /** Explores a program with an operation that random refuses; the check has to fail with it. */
    private static void refused(JmcFunctionalTestTarget target) {
        failsWith("ND_EVENT is not supported", "random", target);
    }

    private static void failsWith(String text, String strategy, JmcFunctionalTestTarget target) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(30),
                                        () -> {
                                            checker(strategy).check(target);
                                        }));
        assertTrue(e.toString().contains(text), e.toString());
    }

    private static JmcModelChecker checker(String strategy) throws Exception {
        return new JmcModelChecker(
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(20)
                        .seed(1L)
                        .reportPath(Files.createTempDirectory("jmc-pool-task").toString())
                        .debug(false)
                        .build());
    }

    private static JmcFunctionalTestTarget target(Program program) {
        return new JmcFunctionalTestTarget(
                "pool-task",
                () -> {
                    try {
                        program.run();
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    /** A program that may throw. */
    private interface Program {
        void run() throws Exception;
    }

    /** The worker goes on after a refused operation in a Thread object, and the check fails. */
    @Test
    public void refusedInAThread() {
        refused(target(() -> refuseInAThread(Executors.newFixedThreadPool(1))));
        refused(target(() -> refuseInAThread(Executors.newScheduledThreadPool(1))));
    }

    private static void refuseInAThread(ExecutorService pool) throws Exception {
        pool.execute(new Thread(() -> Nondet.chooseIndex(2)));
        assertEquals(1, pool.submit(() -> 1).get());
        pool.shutdown();
    }

    /** Nobody asks for the result of the task in which the operation is refused. */
    @Test
    public void refusedInASubmittedTask() {
        refused(target(() -> refuseInASubmittedTask(Executors.newFixedThreadPool(1))));
        refused(target(() -> refuseInASubmittedTask(Executors.newScheduledThreadPool(1))));
        refused(target(PoolTaskFailureTest::refuseInAScheduledTask));
    }

    private static void refuseInASubmittedTask(ExecutorService pool) throws Exception {
        pool.submit(() -> Nondet.chooseIndex(2));
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
    }

    private static void refuseInAScheduledTask() throws Exception {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        pool.schedule(() -> Nondet.chooseIndex(2), 1, TimeUnit.MILLISECONDS);
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
    }

    /** The result of a thread is null, or the one given with it, and no second thread is made. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void resultOfAThread(String strategy) {
        passes(strategy, () -> resultsOfThreads(Executors.newFixedThreadPool(1)));
        passes(strategy, () -> resultsOfThreads(Executors.newScheduledThreadPool(1)));
    }

    private static void resultsOfThreads(ExecutorService pool) throws Exception {
        Object none = pool.submit(new Thread(() -> {})).get();
        Object given = pool.submit(new Thread(() -> {}), 7).get();
        if (none != null || !Integer.valueOf(7).equals(given)) {
            throw new AssertionError("results " + none + ", " + given);
        }
    }

    /** A CancellationException that the task throws is its result, as any other exception. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void cancellationThrownByTheTask(String strategy) {
        passes(strategy, () -> cancellationIsAResult(Executors.newFixedThreadPool(1)));
        passes(strategy, () -> cancellationIsAResult(Executors.newScheduledThreadPool(1)));
    }

    private static void cancellationIsAResult(ExecutorService pool) throws Exception {
        Future<?> future = pool.submit(() -> {
            throw new CancellationException("a result");
        });
        try {
            future.get();
            throw new AssertionError("no exception");
        } catch (ExecutionException e) {
            // expected
        }
    }

    /** The caller has cancelled the task that an assumption halts later: get() ends at once. */
    @Test
    public void cancelledBeforeItIsHalted() {
        failsWith("reached", "random", target(PoolTaskFailureTest::cancelThenHalt));
    }

    private static void cancelThenHalt() throws Exception {
        Cell c = new Cell();
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        Future<?> future = pool.schedule(() -> {
            c.x = 1;
            JmcAssume.assume(false);
        }, 1, TimeUnit.MILLISECONDS);
        if (c.x == 1 && future.cancel(false)) {
            try {
                future.get();
            } catch (CancellationException e) {
                throw new AssertionError("reached");
            }
        }
    }

    /** A shared location, initially 0. */
    static final class Cell {
        int x;
    }

    /** Main runs a removed task itself, which an assumption halts: main is halted too. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    public void removedTaskRunByTheProgramIsHalted(String strategy) {
        passes(strategy, PoolTaskFailureTest::runRemovedTasks);
    }

    private static void runRemovedTasks() throws Exception {
        Cell c = new Cell();
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        pool.execute(() -> {});
        pool.execute(() -> {
            c.x = 1;
            JmcAssume.assume(false);
        });
        for (Runnable r : pool.shutdownNow()) {
            int before = c.x;
            r.run();
            if (c.x != before) {
                throw new AssertionError("not reached");
            }
        }
    }

    /** What the submitter has done happens before the body of a thread that another task created. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void submitterHappensBeforeAThread(String strategy) {
        passes(strategy, () -> submitThreadOfAnother(false));
        passes(strategy, () -> submitThreadOfAnother(true));
    }

    private static void submitThreadOfAnother(boolean submit) throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Thread body = new Thread(() -> {
            if (c.x != 1) {
                throw new AssertionError("the write of the submitter is lost");
            }
        });
        Thread submitter = new Thread(() -> {
            c.x = 1;
            if (submit) {
                pool.submit(body);
            } else {
                pool.execute(body);
            }
        });
        submitter.start();
        submitter.join();
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
    }

    /** The program runs a removed task itself; its error fails the check too. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void removedTaskRunByTheProgramFails() throws Exception {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        pool.submit(() -> {
            pool.execute(() -> {
                throw new AssertionError("in the task");
            });
            for (Runnable r : pool.shutdownNow()) {
                r.run();
            }
        }).get();
    }
}
