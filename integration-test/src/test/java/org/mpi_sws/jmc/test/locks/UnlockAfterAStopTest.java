package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * JMC can end a thread inside lock(). The unlock() in the finally block then finds a lock that the thread does not
 * hold. In Java the thread would hold it, so this is no error of the program, and must not take the place of the reason
 * for which JMC has ended the thread.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UnlockAfterAStopTest {

    private static final int ITERATIONS = 200;

    private static JmcCheckerConfiguration.Builder configuration() {
        return new JmcCheckerConfiguration.Builder()
                .numIterations(ITERATIONS)
                .seed(1L)
                .reportPath("build/test-results/unlock-after-a-stop");
    }

    private static JmcModelCheckerReport check(JmcCheckerConfiguration.Builder with, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(with.build()).check(new JmcFunctionalTestTarget("unlock", program::run));
    }

    private static void counter() {
        ReentrantLock lock = new ReentrantLock();
        int[] x = {0};
        Runnable add =
                () -> {
                    try {
                        lock.lock();
                        x[0] = x[0] + 1;
                    } finally {
                        lock.unlock();
                    }
                };
        Thread other = new Thread(add);
        other.start();
        add.run();
        join(other);
        if (x[0] != 2) {
            throw new AssertionError("lost an addition");
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** These strategies end executions in order to run them again in another way. */
    @ParameterizedTest
    @ValueSource(strings = {
        "random", "pct", "fair-pct", "trust", "trust-estimation", "wg-trust-estimation", "testor"
    })
    void aCorrectProgramPasses(String strategy) throws Exception {
        check(configuration().strategyType(strategy), UnlockAfterAStopTest::counter);
    }

    /** Random, but an event of a task gets an exception. */
    @JmcIgnoreInstrumentation
    private static final class StopAt extends RandomSchedulingStrategy {
        private final String type;
        private final long task;
        private final Supplier<? extends Throwable> stop;

        StopAt(String type, long task, Supplier<? extends Throwable> stop) {
            super(1L, "build/test-results/unlock-after-a-stop");
            this.type = type;
            this.task = task;
            this.stop = stop;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            if (event.getType().name().equals(type) && event.getTaskId() == task) {
                Throwable reason = stop.get();
                if (reason instanceof Error error) {
                    throw error;
                }
                throw (RuntimeException) reason;
            }
            super.updateEvent(event);
        }
    }

    private static JmcCheckerConfiguration.Builder stopAtLock(long task, Supplier<? extends Throwable> stop) {
        return stopAt("FAIR_BLOCKING_LOCK_ACQUIRE_EVENT", task, stop);
    }

    private static JmcCheckerConfiguration.Builder stopAt(
            String type, long task, Supplier<? extends Throwable> stop) {
        return configuration().numIterations(3).strategyConstructor(c -> new StopAt(type, task, stop));
    }

    /** Whoever fails, main or the other thread, the check gives the failure of the strategy. */
    @ParameterizedTest
    @ValueSource(longs = {1, 2})
    void aFailureOfTheStrategyIsReported(long task) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        stopAtLock(task, () -> new IllegalStateException("the strategy is broken")),
                                        UnlockAfterAStopTest::lockInBoth));
        assertTrue(e.getMessage().contains("the strategy is broken"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2})
    void aHaltOfTheTaskIsNoFailure(long task) throws Exception {
        assertEquals(
                3,
                check(stopAtLock(task, () -> HaltTaskException.blocked(task)), UnlockAfterAStopTest::lockInBoth)
                        .getTotalIterations());
    }

    @Test
    void aRequestToRunAgainIsNoFailure() throws Exception {
        int[] stops = {0};
        check(
                stopAtLock(
                        1,
                        () ->
                                stops[0]++ < 5
                                        ? HaltExecutionException.reexecutionNeeded()
                                        : HaltTaskException.blocked(1L)),
                UnlockAfterAStopTest::lockInBoth);
        assertTrue(stops[0] > 5, "runs: " + stops[0]);
    }

    private static void lockInBoth() {
        ReentrantLock lock = new ReentrantLock();
        Runnable use =
                () -> {
                    try {
                        lock.lock();
                    } finally {
                        lock.unlock();
                    }
                };
        Thread other = new Thread(use);
        other.start();
        use.run();
    }

    /** Its text cannot be read. */
    @JmcIgnoreInstrumentation
    private static final class WithoutText extends Error {
        @Override
        public String getMessage() {
            throw new IllegalStateException("cannot describe");
        }
    }

    /** Nothing asks an error of the strategy for its text: that is code which can throw or never return. */
    @ParameterizedTest
    @ValueSource(longs = {1, 2})
    void anErrorWithoutTextIsReported(long task) {
        Throwable e =
                assertThrows(
                        Throwable.class,
                        () -> check(stopAtLock(task, WithoutText::new), UnlockAfterAStopTest::lockInBoth));
        boolean found = false;
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            found |= cause instanceof WithoutText;
        }
        assertTrue(found, () -> "not the error of the strategy: " + e.getClass());
    }

    /** A halt that says that all is well stays one. */
    @Test
    void aHaltWithoutAnErrorIsNoFailure() throws Exception {
        check(stopAtLock(2, HaltExecutionException::ok), UnlockAfterAStopTest::lockInBoth);
        Object monitor = new Object();
        for (String type : new String[] {"NOTIFY_EVENT", "NOTIFY_ALL_EVENT"}) {
            check(
                    stopAt(type, 1, HaltExecutionException::ok),
                    () -> {
                        synchronized (monitor) {
                            monitor.notify();
                            monitor.notifyAll();
                        }
                    });
        }
    }

    /** The stop comes before the thread takes the lock at all. */
    @Test
    void aStopBeforeTheLockIsReported() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        stopAtLock(2, () -> new IllegalStateException("the strategy is broken")),
                                        () -> {
                                            ReentrantLock first = new ReentrantLock();
                                            ReentrantLock second = new ReentrantLock();
                                            new Thread(
                                                            () -> {
                                                                try {
                                                                    first.lock();
                                                                    second.lock();
                                                                } finally {
                                                                    second.unlock();
                                                                    first.unlock();
                                                                }
                                                            })
                                                    .start();
                                        }));
        assertTrue(e.getMessage().contains("the strategy is broken"), e.getMessage());
    }

    private static void failsWithTheStrategy(JmcCheckerConfiguration.Builder with, Runnable program) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(with, program));
        assertTrue(e.getMessage().contains("the strategy is broken"), e.getMessage());
    }

    /** Once per check, and the program goes on if nobody tells it. */
    @ParameterizedTest
    @ValueSource(strings = {"NOTIFY_EVENT", "NOTIFY_ALL_EVENT"})
    void aFailureInANotificationIsReported(String type) {
        boolean[] thrown = {false};
        Object monitor = new Object();
        failsWithTheStrategy(
                stopAt(
                        type,
                        1,
                        () -> {
                            thrown[0] = true;
                            return new IllegalStateException("the strategy is broken");
                        }),
                () -> {
                    synchronized (monitor) {
                        if (type.equals("NOTIFY_EVENT")) {
                            monitor.notify();
                        } else {
                            monitor.notifyAll();
                        }
                    }
                });
        assertTrue(thrown[0]);
    }

    /** A program that goes on after the failure gets it again, and not nothing, where it misses the lock. */
    @Test
    void aFailureThatTheProgramCatchesComesAgain() {
        failsWithTheStrategy(
                stopAtLock(1, () -> new IllegalStateException("the strategy is broken")),
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    try {
                        lock.lock();
                    } catch (RuntimeException e) {
                        // goes on
                    }
                    lock.unlock();
                });
    }

    /** The wait never ends, so the execution ends with a deadlock. The clean-up has a loop that Java leaves by an exception. */
    @ParameterizedTest
    @ValueSource(strings = {"wait", "notify", "unlock"})
    void aLoopInTheCleanUpEnds(String call) throws Exception {
        JmcModelCheckerReport report =
                check(
                        configuration().numIterations(3).strategyType("random"),
                        () -> {
                            Object monitor = new Object();
                            Object other = new Object();
                            ReentrantLock lock = new ReentrantLock();
                            synchronized (monitor) {
                                try {
                                    monitor.wait();
                                } catch (InterruptedException e) {
                                    throw new IllegalStateException(e);
                                } finally {
                                    while (true) {
                                        switch (call) {
                                            case "wait" -> waitOn(other);
                                            case "notify" -> other.notify();
                                            default -> lock.unlock();
                                        }
                                    }
                                }
                            }
                        });
        assertEquals(3, report.getBlockedIterations(), "blocked executions");
    }

    private static void waitOn(Object monitor) {
        try {
            monitor.wait();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** try with resources adds what close() throws to the first exception, which must be another one. */
    @Test
    void aLockThatIsClosedKeepsTheReason() {
        failsWithTheStrategy(
                stopAtLock(1, () -> new IllegalStateException("the strategy is broken")),
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    try (Closing unlock = lock::unlock) {
                        lock.lock();
                    }
                });
    }

    private interface Closing extends AutoCloseable {
        @Override
        void close();
    }
}
