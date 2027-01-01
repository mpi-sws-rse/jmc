package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A thread that an assumption has halted runs its {@code finally} blocks only when the execution is over. Whatever it
 * calls there, supported by JMC or not, no other thread sees it, and it is no reason to end the check.
 */
public class HaltedThreadRefusalTest {

    /** The assumption is in a removed task of a pool, which main runs itself: it is an assumption of main. */
    @ParameterizedTest
    @CsvSource({"random, false", "random, true", "trust, false"})
    void afterARemovedTask(String strategy, boolean scheduled) throws Exception {
        isBlocked(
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
    }

    private static void unlockWithoutTheLock() {
        try {
            new ReentrantLock().unlock();
        } catch (IllegalMonitorStateException notHeld) {
            // goes on
        }
    }

    /**
     * The write of main after an assumption, its own or one of a removed task that main runs, is not seen by a thread.
     * Few schedules of the random strategies would show it, so these get many executions.
     */
    @ParameterizedTest
    @CsvSource({
        "random, false",
        "random, true",
        "pct, false",
        "pct, true",
        "fair-pct, false",
        "fair-pct, true",
        "trust, false",
        "trust, true"
    })
    void theCleanUpOfMainIsNotSeen(String strategy, boolean inARemovedTask) throws Exception {
        isBlocked(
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
    }

    /** Main would fail if it saw the write of the halted thread. */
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
    void theWriteIsNotSeen(String strategy) throws Exception {
        isBlocked(strategy, () -> haltedThreadCalls(() -> {}));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aSemaphore(String strategy) throws Exception {
        isBlocked(strategy, () -> haltedThreadCalls(() -> new Semaphore(1)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void park(String strategy) throws Exception {
        isBlocked(strategy, () -> haltedThreadCalls(() -> LockSupport.parkNanos(1)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aParallelStream(String strategy) throws Exception {
        isBlocked(
                strategy,
                () -> {
                    AtomicInteger sum = new AtomicInteger();
                    haltedThreadCalls(
                            () -> IntStream.range(0, 100).parallel().forEach(i -> sum.incrementAndGet()));
                });
    }

    /** The halted thread does all the work of the stream itself. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aParallelStreamInOnePart(String strategy) throws Exception {
        CommonPoolThread.start();
        isBlocked(
                strategy,
                () -> {
                    AtomicInteger sum = new AtomicInteger();
                    haltedThreadCalls(
                            () -> IntStream.range(0, 1).parallel().forEach(i -> sum.incrementAndGet()));
                });
    }

    /** Main does not get the interrupt. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void anInterrupt(String strategy) throws Exception {
        isBlocked(
                strategy,
                () -> {
                    Thread main = Thread.currentThread();
                    haltedThreadCalls(main::interrupt);
                });
    }

    /** The thread catches the exception for a lock that it does not hold. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void anUnlockWithoutTheLock(String strategy) throws Exception {
        isBlocked(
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

    /** No execution of the program is complete, and the report names nothing that JMC could not do. */
    private static void isBlocked(String strategy, Runnable program) throws JmcCheckerException {
        isBlocked(strategy, 20, program);
    }

    private static void isBlocked(String strategy, int iterations, Runnable program) throws JmcCheckerException {
        JmcModelCheckerReport report = check(strategy, iterations, program);
        assertTrue(report.getBlockedIterations() > 0);
        assertEquals(report.getTotalIterations(), report.getBlockedIterations());
        assertNull(report.getIncomplete());
    }

    private static void check(String strategy, Runnable program) throws JmcCheckerException {
        check(strategy, 20, program);
    }

    private static JmcModelCheckerReport check(String strategy, int iterations, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(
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
