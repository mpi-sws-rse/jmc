package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A thread that an assumption has halted runs its {@code finally} blocks while the others go on. A call that JMC
 * does not support there ends the check: the thread does not do what it does in Java after it, and the others can see that.
 */
public class HaltedThreadRefusalTest {

    /** The assumption is in a removed task of a pool, which main runs itself: it is an assumption of main. */
    @ParameterizedTest
    @CsvSource({"random, false", "random, true", "trust, false", "trust, true"})
    void afterARemovedTask(String strategy, boolean scheduled) {
        JmcCheckerException e =
                failure(
                        strategy,
                        () -> {
                            ExecutorService pool =
                                    scheduled
                                            ? Executors.newScheduledThreadPool(1)
                                            : Executors.newFixedThreadPool(1);
                            ReentrantLock lock = new ReentrantLock();
                            lock.lock();
                            pool.execute(
                                    () -> {
                                        lock.lock();
                                        lock.unlock();
                                    });
                            pool.execute(() -> JmcAssume.assume(false));
                            List<Runnable> removed = pool.shutdownNow();
                            lock.unlock();
                            try {
                                removed.get(removed.size() - 1).run();
                            } finally {
                                new Semaphore(1);
                            }
                        });
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    private static void unlockWithoutTheLock() {
        try {
            new ReentrantLock().unlock();
        } catch (IllegalMonitorStateException notHeld) {
            // goes on
        }
    }

    /**
     * As {@link #goesOnAfterAnUnlockWithoutTheLock}, for main: its own assumption, or one of a removed task. Few
     * schedules of random and pct let the thread read between the write of main and the end of main.
     */
    @ParameterizedTest
    @CsvSource({"random, false", "random, true", "pct, false", "pct, true", "trust, false", "trust, true"})
    void mainGoesOnAfterAnUnlockWithoutTheLock(String strategy, boolean inARemovedTask) {
        JmcCheckerException e =
                failure(
                        strategy,
                        1000,
                        () -> {
                            AtomicInteger x = new AtomicInteger();
                            new Thread(
                                            () -> {
                                                if (x.get() == 1) {
                                                    throw new AssertionError("one");
                                                }
                                            })
                                    .start();
                            Runnable task = () -> JmcAssume.assume(false);
                            if (inARemovedTask) {
                                ExecutorService pool = Executors.newFixedThreadPool(1);
                                ReentrantLock lock = new ReentrantLock();
                                lock.lock();
                                pool.execute(
                                        () -> {
                                            lock.lock();
                                            lock.unlock();
                                        });
                                pool.execute(task);
                                List<Runnable> removed = pool.shutdownNow();
                                lock.unlock();
                                task = removed.get(removed.size() - 1);
                            }
                            try {
                                task.run();
                            } finally {
                                unlockWithoutTheLock();
                                x.set(1);
                            }
                        });
        String text = e.getMessage() + " " + e.getCause();
        assertTrue(text.contains("one"), text);
    }

    /** The write after the call is missing in JMC, so main does not see the wrong value. */
    private static void haltedThreadCalls(Runnable call) {
        AtomicInteger x = new AtomicInteger();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                call.run();
                                x.set(1);
                            }
                        });
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (x.get() == 1) {
            throw new AssertionError("one");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void theFailureIsFoundWithoutTheCall(String strategy) {
        JmcCheckerException e = failure(strategy, () -> haltedThreadCalls(() -> {}));
        assertTrue(String.valueOf(e.getCause()).contains("one"), String.valueOf(e.getCause()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aSemaphoreIsRefused(String strategy) {
        JmcCheckerException e = failure(strategy, () -> haltedThreadCalls(() -> new Semaphore(1)));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void parkIsRefused(String strategy) {
        JmcCheckerException e = failure(strategy, () -> haltedThreadCalls(() -> LockSupport.parkNanos(1)));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aParallelStreamIsRefused(String strategy) {
        JmcCheckerException e =
                failure(
                        strategy,
                        () -> {
                            AtomicInteger sum = new AtomicInteger();
                            haltedThreadCalls(
                                    () -> IntStream.range(0, 100).parallel().forEach(i -> sum.incrementAndGet()));
                        });
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    /** The halted thread does all the work of the stream itself: no thread of the pool can see the refusal. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aParallelStreamInOnePartIsRefused(String strategy) {
        CommonPoolThread.start();
        JmcCheckerException e =
                failure(
                        strategy,
                        () -> {
                            AtomicInteger sum = new AtomicInteger();
                            haltedThreadCalls(
                                    () -> IntStream.range(0, 1).parallel().forEach(i -> sum.incrementAndGet()));
                        });
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    /** Main would get the interrupt in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void anInterruptIsRefused(String strategy) {
        JmcCheckerException e =
                failure(
                        strategy,
                        () -> {
                            Thread main = Thread.currentThread();
                            haltedThreadCalls(main::interrupt);
                        });
        assertTrue(e.getMessage().contains("interrupt"), e.getMessage());
    }

    /** Java goes on after the exception for a lock that the thread does not hold. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void goesOnAfterAnUnlockWithoutTheLock(String strategy) {
        JmcCheckerException e =
                failure(
                        strategy,
                        () -> {
                            ReentrantLock lock = new ReentrantLock();
                            haltedThreadCalls(
                                    () -> {
                                        try {
                                            lock.unlock();
                                        } catch (IllegalMonitorStateException notHeld) {
                                            // goes on
                                        }
                                    });
                        });
        assertTrue(String.valueOf(e.getCause()).contains("one"), String.valueOf(e.getCause()));
    }

    /** A claim of the thread after the assumption says nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void anErrorOfTheHaltedThreadIsNoFailure(String strategy) throws Exception {
        check(
                strategy,
                () ->
                        haltedThreadCalls(
                                () -> {
                                    throw new AssertionError("after the assumption");
                                }));
    }

    private static void addOne(ReentrantLock lock, int[] sum) {
        lock.lock();
        try {
            sum[0]++;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Main waits for two threads. Some strategies stop an execution there and run it again; Java never comes to
     * the call then.
     */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random", "pct", "trust-estimation", "wg-trust-estimation"})
    void mainThatIsStoppedForAnotherExecutionIsNotRefused(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    int[] sum = new int[1];
                    Thread a = new Thread(() -> addOne(lock, sum));
                    Thread b = new Thread(() -> addOne(lock, sum));
                    a.start();
                    b.start();
                    boolean done = false;
                    try {
                        a.join();
                        b.join();
                        done = true;
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    } finally {
                        if (!done) {
                            LockSupport.parkNanos(1);
                        }
                    }
                });
    }

    private static JmcCheckerException failure(String strategy, Runnable program) {
        return failure(strategy, 20, program);
    }

    private static JmcCheckerException failure(String strategy, int iterations, Runnable program) {
        return assertThrows(JmcCheckerException.class, () -> check(strategy, iterations, program));
    }

    private static void check(String strategy, Runnable program) throws JmcCheckerException {
        check(strategy, 20, program);
    }

    private static void check(String strategy, int iterations, Runnable program) throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(iterations)
                                .seed(1L)
                                .reportPath("build/test-results/halted-refusal")
                                .build())
                .check(new JmcFunctionalTestTarget("halted", program::run));
    }

    /** Not instrumented: gives the common pool a thread. */
    @JmcIgnoreInstrumentation
    static class CommonPoolThread {
        static void start() {
            ForkJoinPool.commonPool().submit(() -> {}).join();
        }
    }
}
