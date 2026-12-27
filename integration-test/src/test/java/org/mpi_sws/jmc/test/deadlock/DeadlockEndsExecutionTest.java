package org.mpi_sws.jmc.test.deadlock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * An execution in which every task that has not finished waits ends as a blocked one, and the check
 * goes on with the next execution.
 */
@Timeout(300)
public class DeadlockEndsExecutionTest {

    private static final int ITERATIONS = 40;

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void get(Future<?> future) {
        try {
            future.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void waitOnce(Object monitor) {
        synchronized (monitor) {
            try {
                monitor.wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static void notifyOnce(Object monitor) {
        synchronized (monitor) {
            monitor.notify();
        }
    }

    /** The notification can come before the wait, and is then lost. */
    private static void mainWaits() {
        Object monitor = new Object();
        Thread other = new Thread(() -> notifyOnce(monitor));
        other.start();
        waitOnce(monitor);
        join(other);
    }

    /** As {@link #mainWaits()}, with main at the join. */
    private static void threadWaits() {
        Object monitor = new Object();
        Thread other = new Thread(() -> waitOnce(monitor));
        other.start();
        notifyOnce(monitor);
        join(other);
    }

    private static void both(ReentrantLock first, ReentrantLock second) {
        first.lock();
        second.lock();
        second.unlock();
        first.unlock();
    }

    /** Two locks in opposite orders. */
    private static void oppositeLocks() {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        Thread other = new Thread(() -> both(b, a));
        other.start();
        both(a, b);
        join(other);
    }

    private static JmcModelCheckerReport run(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .reportPath("build/test-results/deadlock-ends-execution")
                                .build())
                .check(new JmcFunctionalTestTarget("deadlock", program::run));
    }

    private static void check(String strategy, Runnable program) throws Exception {
        int[] ended = {0};
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            program.run();
                            ended[0]++;
                        });
        int blocked = report.getBlockedIterations();
        assertEquals(ITERATIONS, report.getTotalIterations(), "executions");
        assertTrue(blocked > 0 && blocked < ITERATIONS, "blocked executions: " + blocked);
        assertEquals(ITERATIONS - blocked, ended[0], "executions in which main has ended");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void lostNotificationOfMain(String strategy) throws Exception {
        check(strategy, DeadlockEndsExecutionTest::mainWaits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void lostNotificationOfAThread(String strategy) throws Exception {
        check(strategy, DeadlockEndsExecutionTest::threadWaits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void locksInOppositeOrders(String strategy) throws Exception {
        check(strategy, DeadlockEndsExecutionTest::oppositeLocks);
    }

    /** Leaving the blocks frees the monitors while the execution ends: no task may go on for that. */
    private static void oppositeMonitors(int[] wrong) {
        Object a = new Object();
        Object b = new Object();
        boolean[] inBoth = {false, false};
        Thread other =
                new Thread(
                        () -> {
                            synchronized (b) {
                                synchronized (a) {
                                    inBoth[0] = true;
                                }
                            }
                        });
        other.start();
        try {
            synchronized (a) {
                synchronized (b) {
                    inBoth[1] = true;
                }
            }
        } finally {
            if (!inBoth[1] && inBoth[0]) {
                wrong[0]++;
            }
        }
        join(other);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void monitorsInOppositeOrders(String strategy) throws Exception {
        int[] wrong = {0};
        check(strategy, () -> oppositeMonitors(wrong));
        assertEquals(0, wrong[0], "executions in which the other task went on after the deadlock");
    }

    /** The one worker begins the second task only after the first: no deadlock, and none is reported. */
    private static void pool() {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<Integer> first = pool.submit(() -> 1);
        Future<Integer> second = pool.submit(() -> 2);
        try {
            second.get();
            first.get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        pool.shutdown();
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void poolIsNoDeadlock(String strategy) throws Exception {
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .numIterations(500)
                                        .seed(1L)
                                        .reportPath("build/test-results/deadlock-ends-execution")
                                        .build())
                        .check(new JmcFunctionalTestTarget("pool", DeadlockEndsExecutionTest::pool));
        assertEquals(500, report.getTotalIterations(), "executions");
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    /** Main waits again after every exception: the end of the execution is not one it may handle. */
    private static void mainWaitsInALoop() {
        Object monitor = new Object();
        Thread other = new Thread(() -> notifyOnce(monitor));
        other.start();
        synchronized (monitor) {
            boolean notified = false;
            while (!notified) {
                try {
                    monitor.wait();
                    notified = true;
                } catch (InterruptedException e) {
                    // wait again
                }
            }
        }
        join(other);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void waitInALoop(String strategy) throws Exception {
        check(strategy, DeadlockEndsExecutionTest::mainWaitsInALoop);
    }

    /** Fails after the first execution that ended in a deadlock, once main goes on after its wait. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void failureAfterADeadlockIsFound(String strategy) {
        int[] begun = {0};
        int[] ended = {0};
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                run(
                                        strategy,
                                        () -> {
                                            begun[0]++;
                                            mainWaits();
                                            ended[0]++;
                                            if (ended[0] < begun[0]) {
                                                throw new AssertionError("after a deadlock");
                                            }
                                        }));
        assertTrue(e.getMessage().contains("after a deadlock"), e.getMessage());
    }

    /** As {@link #oppositeLocks()}, in two threads. */
    private static void oppositeLocksOfTwoThreads() {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        Thread first = new Thread(() -> both(a, b));
        Thread second = new Thread(() -> both(b, a));
        first.start();
        second.start();
        join(first);
        join(second);
    }

    /** The estimators are built on random; fj-pestor runs main only if no other task can run. */
    @ParameterizedTest
    @ValueSource(strings = {"pestor", "fj-pestor", "abs-dag-estimation"})
    void estimatorsEnd(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(strategy, DeadlockEndsExecutionTest::oppositeLocksOfTwoThreads);
        int blocked = report.getBlockedIterations();
        assertTrue(blocked > 0 && blocked < ITERATIONS, "blocked executions: " + blocked);
    }

    private static void joinAfter(Object started, Thread thread) {
        synchronized (started) {
            // both threads are started now
        }
        join(thread);
    }

    /** Two tasks that wait for each other's end, in every execution. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void joinsInACircle(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            Object started = new Object();
                            Thread[] threads = new Thread[2];
                            threads[0] = new Thread(() -> joinAfter(started, threads[1]));
                            threads[1] = new Thread(() -> joinAfter(started, threads[0]));
                            synchronized (started) {
                                threads[0].start();
                                threads[1].start();
                            }
                            join(threads[0]);
                        });
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    static void refused(String strategy, String what, Runnable program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> run(strategy, program));
        assertEquals("not supported: " + what, e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aLockTakenAgainIsNoDeadlock(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            Object a = new Object();
                            Object b = new Object();
                            synchronized (a) {
                                synchronized (b) {
                                    synchronized (a) {
                                        a.notify();
                                    }
                                }
                            }
                            ReentrantLock lock = new ReentrantLock();
                            ReentrantLock other = new ReentrantLock();
                            lock.lock();
                            other.lock();
                            other.unlock();
                            lock.lock();
                        });
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aDeadlockAfterAMonitorIsTakenAgainIsBlocked(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            Object monitor = new Object();
                            synchronized (monitor) {
                                synchronized (monitor) {
                                    monitor.notify();
                                }
                                waitOnce(monitor);
                            }
                        });
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** The hash code of the list changes while its monitor is held. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void theMonitorOfAListThatChangesIsFreed(String strategy) throws Exception {
        JmcModelCheckerReport report = run(
                strategy,
                () -> {
                    List<Integer> list = new ArrayList<>();
                    Runnable add =
                            () -> {
                                synchronized (list) {
                                    list.add(1);
                                }
                                synchronized (list) {
                                    list.clear();
                                }
                            };
                    Thread other = new Thread(add);
                    other.start();
                    add.run();
                    join(other);
                });
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    /** As before, but the list has the hash code of a plain object whenever its monitor is taken, only not when it is freed. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void theMonitorOfAListThatChangesBeforeTheReleaseIsFreed(String strategy) throws Exception {
        JmcModelCheckerReport report = run(
                strategy,
                () -> {
                    List<Integer> list = new ArrayList<>();
                    int hash = System.identityHashCode(list);
                    list.add(hash - 31);
                    synchronized (list) {
                        list.set(0, hash - 30);
                    }
                    list.set(0, hash - 31);
                    Thread other = new Thread(() -> notifyOnce(list));
                    other.start();
                    join(other);
                });
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    /** The monitors of two objects that are equal. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void theMonitorsOfEqualListsAreTwo(String strategy) throws Exception {
        JmcModelCheckerReport report = run(
                strategy,
                () -> {
                    List<Integer> first = new ArrayList<>();
                    List<Integer> second = new ArrayList<>();
                    Thread other = new Thread(() -> notifyOnce(second));
                    synchronized (first) {
                        other.start();
                        join(other);
                    }
                });
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    /** Two objects with one identity hash code: found among some ten thousand objects. */
    private static Object[] twoWithOneNumber() {
        Map<Integer, Object> seen = new HashMap<>();
        while (true) {
            Object next = new Object();
            Object other = seen.putIfAbsent(System.identityHashCode(next), next);
            if (other != null) {
                return new Object[] {other, next};
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void theMonitorsOfTwoObjectsWithOneIdentityHashCodeAreTwo(String strategy) throws Exception {
        Object[] two = twoWithOneNumber();
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            Thread other = new Thread(() -> notifyOnce(two[1]));
                            synchronized (two[0]) {
                                other.start();
                                join(other);
                            }
                        });
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    static class Base {
        synchronized void first() {}
    }

    static final class Derived extends Base {
        synchronized void second() {}
    }

    static final class UsedInItsConstructor extends Base {
        UsedInItsConstructor() {
            first();
        }

        synchronized void second() {}
    }

    /** The object keeps the monitor that its constructor has used: the deadlock counts. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aDeadlockAfterAConstructorHasUsedItsMonitorIsBlocked(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            UsedInItsConstructor object = new UsedInItsConstructor();
                            object.second();
                            waitOnce(object);
                        });
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** Both constructors make the monitor of the object, but nobody has used it before: the deadlock counts. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aDeadlockAfterAnObjectOfADerivedClassIsBlocked(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            Derived object = new Derived();
                            object.first();
                            object.second();
                            waitOnce(object);
                        });
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    private static synchronized void waitInAStaticMethod() {
        waitOnce(new Object());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aDeadlockInAStaticSynchronizedMethodIsBlocked(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(strategy, DeadlockEndsExecutionTest::waitInAStaticMethod);
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** What is called between two checks does not count for the next one. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aCallBetweenTwoChecksIsForgotten(String strategy) throws Exception {
        check(strategy, DeadlockEndsExecutionTest::mainWaits);
        JmcRuntime.noteMissingWakeUp("a call between the checks");
        JmcModelCheckerReport report = run(strategy, () -> waitOnce(new Object()));
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** Java goes on after the limit, which JMC does not model. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitWithATimeLimitIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.util.concurrent.Future.get with a time limit",
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    Object monitor = new Object();
                    Future<?> task = pool.submit(() -> waitOnce(monitor));
                    try {
                        task.get(10, TimeUnit.MILLISECONDS);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
        refused(
                strategy,
                "java.util.concurrent.ExecutorService.awaitTermination that only its time limit ends",
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    Object monitor = new Object();
                    pool.submit(() -> waitOnce(monitor));
                    pool.shutdown();
                    try {
                        pool.awaitTermination(10, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    /**
     * The join of a thread that is not started returns at once. So the first thread can end, then the
     * second, then main. If the second one starts before that join, the two wait for each other.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void onlyAJoinAfterTheStartIsADeadlock(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    Object monitor = new Object();
                    boolean[] joins = {false};
                    Thread[] threads = new Thread[2];
                    threads[0] =
                            new Thread(
                                    () -> {
                                        synchronized (monitor) {
                                            joins[0] = true;
                                            monitor.notify();
                                        }
                                        join(threads[1]);
                                    });
                    threads[1] = new Thread(() -> join(threads[0]));
                    synchronized (monitor) {
                        threads[0].start();
                        while (!joins[0]) {
                            try {
                                monitor.wait();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        }
                    }
                    threads[1].start();
                    join(threads[0]);
                });
    }

    /** The join gives up the monitor in Java. So the thread ends, main goes on, and fails. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aJoinOfAThreadWhoseMonitorIsHeldIsRefused(String strategy) {
        refused(
                strategy,
                "java.lang.Thread.join() of a thread whose monitor the caller holds",
                () -> {
                    Thread thread =
                            new Thread(
                                    () -> {
                                        synchronized (Thread.currentThread()) {
                                            // main is in the join now
                                        }
                                    });
                    synchronized (thread) {
                        thread.start();
                        join(thread);
                    }
                    throw new AssertionError("the thread has ended");
                });
    }

    /** The two threads wait for each other in every execution of Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aJoinOfMainIsRefused(String strategy) {
        refused(
                strategy,
                "java.lang.Thread.join() of main or of a pool's thread",
                () -> {
                    Thread main = Thread.currentThread();
                    Thread thread = new Thread(() -> join(main));
                    thread.start();
                    join(thread);
                });
    }

    /** Java waits for the end of the worker, which comes after both tasks. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aJoinOfAWorkerIsRefused(String strategy) {
        refused(
                strategy,
                "java.lang.Thread.join() of main or of a pool's thread",
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    Thread[] worker = {null};
                    get(pool.submit(() -> worker[0] = Thread.currentThread()));
                    pool.shutdown();
                    join(worker[0]);
                });
    }

    /** The end of the thread notifies main. So main goes on in Java, and fails. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitOnAThreadIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.lang.Object.wait() on a thread, which the end of that thread notifies",
                () -> {
                    Thread thread =
                            new Thread(
                                    () -> {
                                        synchronized (Thread.currentThread()) {
                                            // main waits now
                                        }
                                    });
                    synchronized (thread) {
                        thread.start();
                        try {
                            thread.wait();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    throw new AssertionError("the thread has ended");
                });
    }

    /** In Java get() throws a CancellationException, also while the task waits for the monitor. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitAfterCancelIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.util.concurrent.Future.cancel",
                () -> {
                    Object gate = new Object();
                    ExecutorService pool = Executors.newSingleThreadExecutor();
                    synchronized (gate) {
                        Future<?> future = pool.submit(() -> notifyOnce(gate));
                        future.cancel(false);
                        pool.shutdown();
                        get(future);
                    }
                });
    }

    /** As {@link #aWaitAfterCancelIsNoDeadlock}, with a lock: main goes on in Java, and fails. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust", "trust-estimation", "wg-trust-estimation"})
    void aWaitForALockAfterCancelIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.util.concurrent.Future.cancel",
                () -> {
                    ReentrantLock gate = new ReentrantLock();
                    ExecutorService pool = Executors.newSingleThreadExecutor();
                    gate.lock();
                    Future<?> future =
                            pool.submit(
                                    () -> {
                                        gate.lock();
                                        gate.unlock();
                                    });
                    future.cancel(true);
                    pool.shutdown();
                    try {
                        future.get();
                    } catch (CancellationException e) {
                        throw new AssertionError("get() has ended");
                    } catch (InterruptedException | ExecutionException e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    /** In Java the task that waits is interrupted and ends. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitAfterShutdownNowIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.util.concurrent.ExecutorService.shutdownNow, which interrupts the tasks that run",
                () -> {
                    Object gate = new Object();
                    boolean[] runs = {false};
                    ExecutorService pool = Executors.newSingleThreadExecutor();
                    Future<?> future =
                            pool.submit(
                                    () -> {
                                        synchronized (gate) {
                                            runs[0] = true;
                                            gate.notify();
                                        }
                                        waitOnce(new Object());
                                    });
                    synchronized (gate) {
                        while (!runs[0]) {
                            try {
                                gate.wait();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        }
                    }
                    pool.shutdownNow();
                    get(future);
                });
    }

    /** In Java the time limit cancels the task, and get() throws a CancellationException. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitAfterInvokeAllWithATimeLimitIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.util.concurrent.ExecutorService.invokeAll with a time limit, which cancels tasks",
                () -> {
                    Object gate = new Object();
                    ExecutorService pool = Executors.newSingleThreadExecutor();
                    Callable<Object> task =
                            () -> {
                                notifyOnce(gate);
                                return null;
                            };
                    synchronized (gate) {
                        try {
                            Future<Object> future =
                                    pool.invokeAll(List.of(task), 1, TimeUnit.MILLISECONDS).get(0);
                            pool.shutdown();
                            get(future);
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });
    }

    /** In Java invokeAll returns after the task has ended, so main does not wait. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitAfterInvokeAllIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.util.concurrent.ExecutorService.invokeAll, which returns only after its tasks",
                () -> {
                    Object gate = new Object();
                    boolean[] done = {false};
                    ExecutorService pool = Executors.newSingleThreadExecutor();
                    Callable<Object> task =
                            () -> {
                                synchronized (gate) {
                                    done[0] = true;
                                }
                                return null;
                            };
                    try {
                        pool.invokeAll(List.of(task));
                        pool.shutdown();
                        synchronized (gate) {
                            while (!done[0]) {
                                gate.wait();
                            }
                        }
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    /** In Java main is interrupted, and its wait ends by an exception. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitOfMainAfterAnInterruptIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "java.lang.Thread.interrupt() of main or of a pool's thread",
                () -> {
                    Thread main = Thread.currentThread();
                    Thread other = new Thread(() -> main.interrupt());
                    other.start();
                    waitOnce(new Object());
                });
    }

    /** In Java the task runs again and again, and main goes on after its second run. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWaitForAPeriodicTaskIsNoDeadlock(String strategy) {
        refused(
                strategy,
                "a periodic task of java.util.concurrent.ScheduledExecutorService",
                () -> {
                    Object monitor = new Object();
                    int[] runs = {0};
                    ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
                    pool.scheduleAtFixedRate(
                            () -> {
                                synchronized (monitor) {
                                    runs[0]++;
                                    monitor.notify();
                                }
                            },
                            0,
                            1,
                            TimeUnit.MILLISECONDS);
                    synchronized (monitor) {
                        while (runs[0] < 2) {
                            try {
                                monitor.wait();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        }
                    }
                    pool.shutdown();
                });
    }

    /** The deadlock comes after the failure of the other thread and does not hide it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aFailureBeforeTheDeadlockIsReported(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                run(
                                        strategy,
                                        () -> {
                                            new Thread(
                                                            () -> {
                                                                throw new AssertionError("fails");
                                                            })
                                                    .start();
                                            waitOnce(new Object());
                                        }));
        assertTrue(e.getMessage().contains("fails"), e.getMessage());
    }

    private static void waitWithATimedWaitInTheEnd() {
        Object monitor = new Object();
        synchronized (monitor) {
            try {
                while (true) {
                    monitor.wait();
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                try {
                    monitor.wait(1);
                } catch (InterruptedException e) {
                    // the execution has ended before
                }
            }
        }
    }

    /** Only the end of the execution leads to the call that JMC refuses. The deadlock counts. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aRefusedCallAfterTheDeadlockDoesNotCount(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(strategy, DeadlockEndsExecutionTest::waitWithATimedWaitInTheEnd);
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** As before, after a failure of another thread. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aRefusedCallAfterTheDeadlockDoesNotHideAFailure(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                run(
                                        strategy,
                                        () -> {
                                            Thread other =
                                                    new Thread(
                                                            () -> {
                                                                throw new AssertionError("fails");
                                                            });
                                            other.start();
                                            join(other);
                                            waitWithATimedWaitInTheEnd();
                                        }));
        assertTrue(e.getMessage().contains("fails"), e.getMessage());
    }

    /** As before, and main waits for a pool with a time limit, which alone ends as not supported. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aFailureBeforeARefusedWaitIsReported(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                run(
                                        strategy,
                                        () -> {
                                            ExecutorService pool = Executors.newSingleThreadExecutor();
                                            pool.submit(() -> waitOnce(new Object()));
                                            pool.shutdown();
                                            new Thread(
                                                            () -> {
                                                                throw new AssertionError("fails");
                                                            })
                                                    .start();
                                            try {
                                                pool.awaitTermination(1, TimeUnit.SECONDS);
                                            } catch (Exception ended) {
                                                throw new IllegalStateException(ended);
                                            }
                                        }));
        assertTrue(e.getMessage().contains("fails"), e.getMessage());
    }

    /** As before, in a deadlock on a lock, after calls that alone end as not supported. */
    @ParameterizedTest
    @CsvSource({
        "trust, cancel", "trust, awaitTermination",
        "trust-estimation, cancel", "wg-trust-estimation, cancel"
    })
    void aFailureBeforeARefusalUnderTrustIsReported(String strategy, String call) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> run(strategy, () -> failsThenWaits(call)));
        assertTrue(e.getMessage().contains("fails"), e.getMessage());
    }

    private static void failsThenWaits(String call) {
        Thread other =
                new Thread(
                        () -> {
                            throw new AssertionError("fails");
                        });
        other.start();
        join(other);
        ReentrantLock gate = new ReentrantLock();
        gate.lock();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> future =
                pool.submit(
                        () -> {
                            gate.lock();
                            gate.unlock();
                        });
        if (call.equals("cancel")) {
            future.cancel(true);
        }
        pool.shutdown();
        if (call.equals("cancel")) {
            get(future);
        } else {
            try {
                pool.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
