package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.estimation.EstimationStrategy;

/** What the clean-up of main throws after an assumption has stopped main is no failure. */
class MainCleanUpTest {

    private static final int ITERATIONS = 20;

    private static JmcModelCheckerReport run(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .reportPath("build/test-results/main-clean-up")
                                .build())
                .check(new JmcFunctionalTestTarget("clean-up", program::run));
    }

    private static void assertSameAsWithoutCleanUp(String strategy, JmcModelCheckerReport report)
            throws Exception {
        JmcModelCheckerReport plain = run(strategy, () -> JmcAssume.assume(false));
        assertEquals(plain.getTotalIterations(), report.getTotalIterations(), "executions");
        assertEquals(plain.getBlockedIterations(), report.getBlockedIterations(), "blocked");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anExceptionOfTheCleanUpIsNoFailure(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                throwException();
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anAssertionOfTheCleanUpIsNoFailure(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                throwError();
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    /** It says nothing about the program, but JMC itself may not have come to its end. */
    @ParameterizedTest
    @CsvSource({"random, true", "random, false", "pct, true", "pct, false", "trust, true", "trust, false"})
    void anErrorOfTheVirtualMachineInTheCleanUpFailsTheCheck(String strategy, boolean wrapped) {
        Error error = new StackOverflowError("in the clean-up");
        // The checker passes the error itself on if it has no wrapper.
        Throwable e =
                assertThrows(
                        Throwable.class,
                        () ->
                                run(
                                        strategy,
                                        () -> {
                                            try {
                                                JmcAssume.assume(false);
                                            } finally {
                                                throwIt(wrapped ? new RuntimeException(error) : error);
                                            }
                                        }));
        assertTrue(isInTheCauses(error, e), "the error is not in the causes: " + e);
    }

    /** Java throws the stop of the assumption, and adds what {@code close()} throws as suppressed. */
    @ParameterizedTest
    @CsvSource({"random, true", "random, false", "pct, true", "pct, false", "trust, true", "trust, false"})
    void anErrorOfTheVirtualMachineInCloseFailsTheCheck(String strategy, boolean onMain) {
        Error error = new StackOverflowError("in close()");
        Runnable task =
                () -> {
                    try (Resource resource = () -> throwIt(error)) {
                        JmcAssume.assume(false);
                    }
                };
        failsWith(error, strategy, onMain ? task : inAThread(task));
    }

    /** As main. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anErrorOfTheVirtualMachineInTheCleanUpOfAThreadFailsTheCheck(String strategy) {
        Error error = new StackOverflowError("in the clean-up");
        failsWith(
                error,
                strategy,
                inAThread(
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                throwIt(error);
                            }
                        }));
    }

    /** As a thread. */
    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-random"})
    void anErrorOfTheVirtualMachineInCloseOfAProcessFailsTheCheck(String strategy) {
        Error error = new StackOverflowError("in close()");
        failsWith(
                error,
                strategy,
                () ->
                        MpProcess.spawn(
                                        "p",
                                        () -> {
                                            try (Resource resource = () -> throwIt(error)) {
                                                MpProcess.assume(false);
                                            }
                                        })
                                .await());
    }

    /** The first task keeps the only thread of the pool for ever, so the second one never runs. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anErrorOfATaskThatCannotRunIsNoFailure(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.submit(() -> JmcAssume.assume(false));
                    pool.submit(() -> throwIt(new StackOverflowError("of the second task")));
                    pool.shutdown();
                });
    }

    /** Main waits for ever for a lock, and JMC stops it. */
    @ParameterizedTest
    @CsvSource({"random, true", "random, false", "pct, true", "pct, false", "trust, true", "trust, false"})
    void anErrorOfTheVirtualMachineAfterADeadlockFailsTheCheck(String strategy, boolean inClose) {
        Error error = new StackOverflowError("after a deadlock");
        failsWith(
                error,
                strategy,
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    Thread holder = new Thread(lock::lock);
                    holder.start();
                    join(holder);
                    if (inClose) {
                        try (Resource resource = () -> throwIt(error)) {
                            lock.lock();
                        }
                    }
                    try {
                        lock.lock();
                    } finally {
                        throwIt(error);
                    }
                });
    }

    private static Runnable inAThread(Runnable task) {
        return () -> {
            Thread thread = new Thread(task);
            thread.start();
            join(thread);
        };
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void failsWith(Throwable error, String strategy, Runnable program) {
        Throwable e = assertThrows(Throwable.class, () -> run(strategy, program));
        assertTrue(
                isInTheCauses(error, e) || String.valueOf(e.getMessage()).contains("StackOverflowError"),
                "the error is not named: " + e);
    }

    private static boolean isInTheCauses(Throwable sought, Throwable thrown) {
        Throwable t = thrown;
        while (t != null && t != sought) {
            t = t.getCause();
        }
        return t != null;
    }

    private static void throwIt(Throwable t) {
        if (t instanceof Error error) {
            throw error;
        }
        throw (RuntimeException) t;
    }

    /** Uses an operation that the strategy does not support, and catches that or not. */
    private static void choose(boolean caught) {
        try {
            Nondet.chooseBoolean();
        } catch (RuntimeException e) {
            if (!caught) {
                throw e;
            }
        }
    }

    /** The clean-up runs when the other tasks have come to their end: nobody could see what the operation does. */
    @ParameterizedTest
    @CsvSource({"random, true", "random, false", "pct, true", "pct, false", "trust, true", "trust, false"})
    void aRefusedOperationAfterAnAssumptionIsNoFailure(String strategy, boolean caught) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                choose(caught);
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    /** Main waits for the result of a task that an assumption has halted, and never gets it. */
    private static void waitForAHaltedTask(Runnable cleanUp) {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<?> result = pool.submit(() -> JmcAssume.assume(false));
        pool.shutdown();
        try {
            result.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        } finally {
            cleanUp.run();
        }
    }

    /** Java does not run the clean-up of a wait that never ends. */
    @ParameterizedTest
    @CsvSource({"random, true", "random, false", "pct, true", "pct, false"})
    void aRefusedOperationAfterAWaitWithoutEndIsNoFailure(String strategy, boolean caught) throws Exception {
        JmcModelCheckerReport plain = run(strategy, () -> waitForAHaltedTask(() -> {}));
        JmcModelCheckerReport report = run(strategy, () -> waitForAHaltedTask(() -> choose(caught)));
        assertEquals(plain.getTotalIterations(), report.getTotalIterations(), "executions");
        assertEquals(plain.getBlockedIterations(), report.getBlockedIterations(), "blocked");
    }

    /** The clean-up of a failed assertion never ends, so the assertion does not leave main. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aFailureWhoseCleanUpIsStoppedIsNoFailure(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try (Resource resource = () -> JmcAssume.assume(false)) {
                                throwError();
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    private interface Resource extends AutoCloseable {
        @Override
        void close();
    }

    /** The same clean-up is reported if the assumption holds. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void theCleanUpOfARunningMainIsReported(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                run(
                                        strategy,
                                        () -> {
                                            try {
                                                JmcAssume.assume(true);
                                            } finally {
                                                throwException();
                                            }
                                        }));
        assertEquals("clean-up", e.getMessage());
    }

    /** Throws what it is given on a write or an acquire by a stopped task, up to a number of times. */
    @JmcIgnoreInstrumentation
    private static class Failing extends RandomSchedulingStrategy {
        private final RuntimeException error;
        private int left;

        private Failing(String reportPath, RuntimeException error, int times) {
            super(1L, reportPath);
            this.error = error;
            this.left = times;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            super.updateEvent(event);
            if ((event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT
                            || event.getType()
                                    == JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT)
                    && JmcRuntime.isTaskHalted()
                    && left > 0) {
                left--;
                throw error;
            }
        }
    }

    @JmcIgnoreInstrumentation
    private static final class FailingEstimator extends Failing implements EstimationStrategy {
        private FailingEstimator(String reportPath, RuntimeException error, int times) {
            super(reportPath, error, times);
        }

        @Override
        public void recordEstimation() {}
    }

    private static int runsWithCleanUp(RuntimeException ofStrategy, int times, Consumer<ReentrantLock> cleanUp)
            throws Exception {
        return runs(c -> new Failing(c.getReportPath(), ofStrategy, times), cleanUp);
    }

    private static int runsUnderAnEstimator(RuntimeException ofStrategy, int times, Consumer<ReentrantLock> cleanUp)
            throws Exception {
        return runs(c -> new FailingEstimator(c.getReportPath(), ofStrategy, times), cleanUp);
    }

    /**
     * Checks a program with a clean-up of a stopped main under a strategy that throws in it.
     *
     * @return how often the program has run
     */
    private static int runs(
            Function<SchedulingStrategyConfiguration, SchedulingStrategy> strategy, Consumer<ReentrantLock> cleanUp)
            throws Exception {
        int[] runs = {0};
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyConstructor(strategy::apply)
                                .numIterations(ITERATIONS)
                                .reportPath("build/test-results/main-clean-up")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "clean-up",
                                () -> {
                                    runs[0]++;
                                    ReentrantLock lock = new ReentrantLock();
                                    try {
                                        JmcAssume.assume(false);
                                    } finally {
                                        cleanUp.accept(lock);
                                    }
                                }));
        return runs[0];
    }

    private static void write() {
        new AtomicInteger().set(1);
    }

    private static void writeAndThrow() {
        try {
            write();
        } finally {
            throwException();
        }
    }

    private static void writeAndCatch() {
        try {
            write();
        } catch (RuntimeException e) {
            // the program goes on
        }
    }

    /** The strategy throws on the acquire, so the lock is not held at its release. */
    private static void lockAndUnlock(ReentrantLock lock) {
        try {
            lock.lock();
        } finally {
            lock.unlock();
        }
    }

    private static Consumer<ReentrantLock> cleanUp(String name) {
        return switch (name) {
            case "write" -> lock -> write();
            case "writeAndThrow" -> lock -> writeAndThrow();
            case "writeAndCatch" -> lock -> writeAndCatch();
            case "lockAndUnlock" -> MainCleanUpTest::lockAndUnlock;
            default -> throw new IllegalArgumentException(name);
        };
    }

    /**
     * An execution that the strategy gives up during the clean-up is run again and not counted. Only an estimator is
     * told of the clean-up.
     */
    @ParameterizedTest
    @ValueSource(strings = {"write", "writeAndThrow", "writeAndCatch", "lockAndUnlock"})
    void aReexecutionAskedForInTheCleanUpIsNotCounted(String cleanUp) throws Exception {
        assertEquals(
                ITERATIONS + 3,
                runsUnderAnEstimator(HaltExecutionException.reexecutionNeeded(), 3, cleanUp(cleanUp)));
    }

    /** A defect of the strategy is not hidden by the stop of main, also if the program catches it. */
    @ParameterizedTest
    @ValueSource(strings = {"write", "writeAndThrow", "writeAndCatch", "lockAndUnlock"})
    void anErrorOfTheStrategyInTheCleanUpFailsTheCheck(String cleanUp) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                runsUnderAnEstimator(
                                        new IllegalStateException("defect"), 1, cleanUp(cleanUp)));
        assertTrue(e.getMessage().contains("defect"), e.getMessage());
    }

    /** The strategy is not told of the clean-up, so it cannot give the execution up or fail there. */
    @ParameterizedTest
    @ValueSource(strings = {"write", "writeAndThrow", "writeAndCatch", "lockAndUnlock"})
    void theStrategyIsNotToldOfTheCleanUp(String cleanUp) throws Exception {
        for (RuntimeException e :
                List.of(HaltExecutionException.reexecutionNeeded(), new IllegalStateException("defect"))) {
            assertEquals(ITERATIONS, runsWithCleanUp(e, 3, cleanUp(cleanUp)));
        }
    }

    /** Trust refuses the wait, which is of no importance after the stop. */
    @Test
    void aRefusedWaitOfTheCleanUpIsNoFailure() throws Exception {
        JmcModelCheckerReport report =
                run(
                        "trust",
                        () -> {
                            Object monitor = new Object();
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                waitOn(monitor);
                            }
                        });
        assertSameAsWithoutCleanUp("trust", report);
    }

    private static void waitOn(Object monitor) {
        synchronized (monitor) {
            try {
                monitor.wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static void throwException() {
        throw new IllegalStateException("clean-up");
    }

    private static void throwError() {
        throw new AssertionError("clean-up");
    }
}
