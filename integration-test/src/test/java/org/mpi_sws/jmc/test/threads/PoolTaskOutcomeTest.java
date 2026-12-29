package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** A failure of the strategy on an event of a pool task fails the check, although the task's future has it as well. */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PoolTaskOutcomeTest {

    /** Random, but an event of a task other than main fails: a write of the marked value, or its start or end. */
    @JmcIgnoreInstrumentation
    private static final class FailsAt extends RandomSchedulingStrategy {
        private final String type;

        FailsAt(String type) {
            super(1L, "build/test-results/pool-task-failure");
            this.type = type;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            boolean fails =
                    event.getType().name().equals(type)
                            && event.getTaskId() > 1
                            && (!type.equals("WRITE_EVENT")
                                    || Integer.valueOf(4711).equals(event.getParam("newValue")));
            if (!fails || type.equals("FINISH_EVENT")) {
                // It notes the end of a task before it fails: otherwise a join would wait for ever.
                super.updateEvent(event);
            }
            if (fails) {
                throw new IllegalStateException("the strategy is broken");
            }
        }
    }

    static final class Cell {
        int value;
    }

    /** Runs the task and waits for its end. The program looks at no failure. */
    private static void run(String kind, Runnable task) {
        try {
            switch (kind) {
                case "submit" -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.submit(task).get();
                }
                case "call" -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.submit(
                                    () -> {
                                        task.run();
                                        return 1;
                                    })
                            .get();
                }
                case "execute" -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.execute(task);
                    pool.shutdown();
                    pool.awaitTermination(1, TimeUnit.DAYS);
                }
                case "schedule" -> {
                    ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
                    pool.schedule(task, 1, TimeUnit.MILLISECONDS).get();
                }
                case "no pool" -> {
                    Thread thread = new Thread(task);
                    thread.start();
                    thread.join();
                }
                case "thread" -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.submit(new Thread(task)).get();
                }
                default -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.execute(new Thread(task));
                    pool.shutdown();
                    pool.awaitTermination(1, TimeUnit.DAYS);
                }
            }
        } catch (ExecutionException e) {
            // goes on
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JmcCheckerConfiguration.Builder configuration() {
        return new JmcCheckerConfiguration.Builder()
                .numIterations(3)
                .seed(1L)
                .reportPath("build/test-results/pool-task-failure");
    }

    /** Also a plain thread, for comparison. */
    @ParameterizedTest
    @CsvSource({
        "submit, WRITE_EVENT", "submit, START_EVENT", "submit, FINISH_EVENT",
        "call, WRITE_EVENT", "call, START_EVENT", "call, FINISH_EVENT",
        "execute, WRITE_EVENT", "execute, START_EVENT", "execute, FINISH_EVENT",
        "schedule, WRITE_EVENT", "schedule, START_EVENT", "schedule, FINISH_EVENT",
        "thread, WRITE_EVENT", "thread, START_EVENT", "thread, FINISH_EVENT",
        "execute thread, WRITE_EVENT", "execute thread, START_EVENT", "execute thread, FINISH_EVENT",
        "no pool, WRITE_EVENT", "no pool, START_EVENT", "no pool, FINISH_EVENT"
    })
    void aFailureOfTheStrategyIsReported(String kind, String type) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                configuration().strategyConstructor(c -> new FailsAt(type)).build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "pool",
                                                        () -> {
                                                            Cell cell = new Cell();
                                                            run(kind, () -> cell.value = 4711);
                                                        })));
        assertTrue(e.getMessage().contains("the strategy is broken"), e.getMessage());
    }

    @ParameterizedTest
    @CsvSource({"submit", "call", "execute", "schedule", "thread", "execute thread"})
    void aFailedAssertionOfATaskIsReported(String kind) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(configuration().strategyType("random").build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "pool",
                                                        () ->
                                                                run(
                                                                        kind,
                                                                        () -> {
                                                                            throw new AssertionError("in the task");
                                                                        }))));
        assertTrue(e.getMessage().contains("in the task"), e.getMessage());
    }

    private static void check(String strategy, Runnable program) throws Exception {
        new JmcModelChecker(configuration().numIterations(50).strategyType(strategy).build())
                .check(new JmcFunctionalTestTarget("pool", program::run));
    }

    /** As in Java, an exception is a result: the program gets it if it asks. */
    @ParameterizedTest
    @CsvSource({"submit", "call", "execute", "schedule", "thread", "execute thread"})
    void anExceptionOfATaskIsNoFailure(String kind) throws Exception {
        check(
                "random",
                () ->
                        run(
                                kind,
                                () -> {
                                    throw new IllegalStateException("a result");
                                }));
    }

    /** An execution in which an assumption does not hold counts for nothing, also what main does with the result. */
    @ParameterizedTest
    @CsvSource({"random", "pct", "fair-pct", "trust"})
    void anAssumptionInATaskFailsNothing(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    Future<Integer> future =
                            pool.submit(
                                    () -> {
                                        JmcAssume.assume(false);
                                        return 1;
                                    });
                    try {
                        future.get();
                    } catch (ExecutionException | InterruptedException e) {
                        throw new AssertionError("no result of the program", e);
                    }
                    throw new AssertionError("not reached");
                });
    }

    /** The worker goes on after a task that throws. */
    @ParameterizedTest
    @CsvSource({"random", "pct", "fair-pct", "trust"})
    void theNextTaskRunsAfterAnException(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.execute(
                            new Thread(
                                    () -> {
                                        throw new IllegalStateException("a result");
                                    }));
                    try {
                        if (pool.submit(() -> 7).get() != 7) {
                            throw new AssertionError("another result");
                        }
                    } catch (ExecutionException | InterruptedException e) {
                        throw new AssertionError("no result", e);
                    }
                });
    }

    /** The program gives its own thread to the pool. Java makes no other one, so the values of a thread are copied once. */
    @ParameterizedTest
    @CsvSource({"random", "pct", "fair-pct", "trust"})
    void aThreadGivenToThePoolIsNotCopied(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    int[] copies = {0};
                    InheritableThreadLocal<Integer> local =
                            new InheritableThreadLocal<>() {
                                @Override
                                protected Integer childValue(Integer value) {
                                    copies[0]++;
                                    return value;
                                }
                            };
                    try {
                        pool.submit(() -> 1).get();
                        local.set(1);
                        if (pool.submit(new Thread(() -> {})).get() != null) {
                            throw new AssertionError("a result");
                        }
                    } catch (ExecutionException | InterruptedException e) {
                        throw new AssertionError("no result", e);
                    } finally {
                        local.remove();
                    }
                    if (copies[0] != 1) {
                        throw new AssertionError("copies: " + copies[0]);
                    }
                });
    }
}
