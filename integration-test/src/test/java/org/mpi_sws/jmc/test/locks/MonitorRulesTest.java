package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The rules of Java for monitors and reentrant locks: which monitor a static synchronized method takes, that a holder
 * can take a lock again and holds it until its last release, and that only the holder may call wait and notify.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MonitorRulesTest {

    private static final int ITERATIONS = 100;

    static JmcModelCheckerReport run(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .reportPath("build/test-results/monitor-rules")
                                .build())
                .check(new JmcFunctionalTestTarget("monitors", program::run));
    }

    /** Fails if two threads are inside at once. */
    static final class Room {
        private boolean taken;
        private int visits;

        void visit() {
            if (taken) {
                throw new AssertionError("two threads inside");
            }
            taken = true;
            visits = visits + 1;
            taken = false;
        }
    }

    static class Shared {
        static synchronized void inStaticMethod(Room room) {
            room.visit();
        }

        static synchronized void inOtherStaticMethod(Room room) {
            room.visit();
        }

        static void inBlockOfTheClass(Room room) {
            synchronized (Shared.class) {
                room.visit();
            }
        }

        synchronized void inInstanceMethod(Room room) {
            room.visit();
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static void both(Runnable one, Runnable two) {
        Thread other = new Thread(one);
        other.start();
        two.run();
        join(other);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void staticMethodsExcludeEachOther(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Room room = new Room();
                    both(() -> Shared.inStaticMethod(room), () -> Shared.inOtherStaticMethod(room));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void staticMethodAndBlockOfTheClassExcludeEachOther(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Room room = new Room();
                    both(() -> Shared.inStaticMethod(room), () -> Shared.inBlockOfTheClass(room));
                });
    }

    private static void bothCanBeInside(String strategy, Runnable program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> run(strategy, program));
        assertTrue(e.getMessage().contains("two threads inside"), e.getMessage());
    }

    /** They take different monitors. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void staticAndInstanceMethodDoNotExcludeEachOther(String strategy) {
        bothCanBeInside(
                strategy,
                () -> {
                    Room room = new Room();
                    Shared object = new Shared();
                    both(() -> Shared.inStaticMethod(room), () -> object.inInstanceMethod(room));
                });
    }

    private static void countInsideAChangingMap() {
        Map<Integer, Integer> map = new TreeMap<>();
        int[] count = new int[1];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int k = i;
            threads[i] =
                    new Thread(
                            () -> {
                                synchronized (map) {
                                    map.put(k, k + 7);
                                    int c = count[0];
                                    count[0] = c + 1;
                                }
                            });
            threads[i].start();
        }
        join(threads[0]);
        join(threads[1]);
        assertEquals(2, count[0]);
    }

    /** The hash code of a map changes with its content. The monitor stays the same one. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void monitorOfAMapThatChangesInside(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(strategy, MonitorRulesTest::countInsideAChangingMap);
        // Under trust one execution for each order of the two threads: a check that stops after
        // the first one reports no failure either.
        assertEquals(strategy.equals("trust") ? 2 : ITERATIONS, report.getTotalIterations());
    }

    /** Two objects that are equal have two monitors. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void equalObjectsDoNotExcludeEachOther(String strategy) {
        bothCanBeInside(
                strategy,
                () -> {
                    Room room = new Room();
                    both(() -> visitIn(new ArrayList<>(), room), () -> visitIn(new ArrayList<>(), room));
                });
    }

    private static void visitIn(Object monitor, Room room) {
        synchronized (monitor) {
            room.visit();
        }
    }

    /** Its hash code changes in the synchronized method. */
    static final class Buffer extends ArrayList<Integer> {
        private int token;

        synchronized void put(int value) {
            add(value);
            int before = token;
            token = before + 1;
        }

        synchronized int count() {
            return token;
        }
    }

    /** Neither the change of the hash code nor a field with the name of JMC's own field frees the monitor. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aMethodThatChangesTheHashCodeKeepsTheMonitor(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Buffer buffer = new Buffer();
                    both(() -> buffer.put(1), () -> buffer.put(2));
                    if (buffer.count() != 2) {
                        throw new AssertionError(buffer.count());
                    }
                });
    }

    /** Its lock() is made of tryLock(). */
    static final class Spinning extends ReentrantLock {
        @Override
        public void lock() {
            while (!tryLock()) {
                Thread.yield();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aSubclassCanMakeLockOfTryLock(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    ReentrantLock lock = new Spinning();
                    lock.lock();
                    lock.lock();
                    lock.unlock();
                    lock.unlock();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void tryLockTakesALockAgainThatIsHeldBelowAnother(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Room room = new Room();
                    ReentrantLock first = new ReentrantLock();
                    ReentrantLock second = new ReentrantLock();
                    both(
                            () -> {
                                first.lock();
                                room.visit();
                                first.unlock();
                            },
                            () -> {
                                first.lock();
                                second.lock();
                                if (!first.tryLock()) {
                                    throw new AssertionError("not taken");
                                }
                                first.unlock();
                                second.unlock();
                                room.visit();
                                first.unlock();
                            });
                });
    }

    /** Another thread gets false as long as the holder has not released the lock as often as it has taken it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void tryLockFailsUntilTheLastRelease(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    lock.lock();
                    lock.lock();
                    lock.unlock();
                    Thread other =
                            new Thread(
                                    () -> {
                                        if (lock.tryLock()) {
                                            throw new AssertionError("taken");
                                        }
                                    });
                    other.start();
                    join(other);
                    lock.unlock();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aMonitorTakenTwiceStaysHeldAfterOneRelease(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Room room = new Room();
                    Object monitor = new Object();
                    both(
                            () -> {
                                synchronized (monitor) {
                                    room.visit();
                                }
                            },
                            () -> {
                                synchronized (monitor) {
                                    synchronized (monitor) {
                                        room.visit();
                                    }
                                    room.visit();
                                }
                            });
                });
    }

    private static void mustThrow(Runnable call) {
        try {
            call.run();
        } catch (IllegalMonitorStateException expected) {
            return;
        }
        throw new AssertionError("no exception");
    }

    private static void waitOn(Object monitor) {
        try {
            monitor.wait();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void onlyTheHolderMayWaitAndNotify(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Object monitor = new Object();
                    mustThrow(() -> monitor.notify());
                    mustThrow(() -> monitor.notifyAll());
                    mustThrow(() -> waitOn(monitor));
                    synchronized (monitor) {
                        monitor.notify();
                        Thread other = new Thread(() -> mustThrow(() -> monitor.notifyAll()));
                        other.start();
                        join(other);
                    }
                    mustThrow(() -> monitor.notify());
                    mustThrow(() -> waitOn(monitor));
                });
    }

    /** wait gives a monitor up completely, and gives it back as often as the task had taken it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void waitInAMonitorTakenTwice(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            Room room = new Room();
                            Object monitor = new Object();
                            boolean[] done = {false};
                            both(
                                    () -> {
                                        synchronized (monitor) {
                                            room.visit();
                                            done[0] = true;
                                            monitor.notify();
                                        }
                                        synchronized (monitor) {
                                            room.visit();
                                        }
                                    },
                                    () -> {
                                        synchronized (monitor) {
                                            synchronized (monitor) {
                                                while (!done[0]) {
                                                    waitOn(monitor);
                                                }
                                            }
                                            room.visit();
                                            monitor.notifyAll();
                                        }
                                    });
                        });
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    /** The task holds the monitor again when the wait ends by its stop: notifyAll throws nothing there. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void notifyInACleanUpAfterADeadlock(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            Object monitor = new Object();
                            synchronized (monitor) {
                                try {
                                    waitOn(monitor);
                                } finally {
                                    monitor.notifyAll();
                                }
                            }
                        });
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    static final class Visitor {
        Visitor(Room room) {
            synchronized (room) {
                room.visit();
            }
            own();
        }

        synchronized void own() {
            notify();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void constructorsTakeMonitors(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Room room = new Room();
                    both(() -> new Visitor(room), () -> new Visitor(room));
                });
    }

    /** Each execution ends while the other thread holds the lock, which all executions share. The next one finds it free. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aLockHeldAtTheEndOfAnExecutionIsFreeInTheNext(String strategy) throws Exception {
        ReentrantLock[] kept = {null};
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            if (kept[0] == null) {
                                kept[0] = new ReentrantLock();
                            }
                            ReentrantLock lock = kept[0];
                            Room room = new Room();
                            Object monitor = new Object();
                            both(
                                    () -> {
                                        lock.lock();
                                        room.visit();
                                        lock.unlock();
                                        lock.lock();
                                        synchronized (monitor) {
                                            waitOn(monitor);
                                        }
                                    },
                                    () -> {
                                        if (lock.tryLock()) {
                                            room.visit();
                                            lock.unlock();
                                        }
                                    });
                        });
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    private static void await(Future<?> future) {
        try {
            future.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One worker runs both tasks, so the second one still holds what the first one has taken. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWorkerOfAPoolKeepsALockBetweenItsTasks(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            ReentrantLock lock = new ReentrantLock();
                            ExecutorService pool = Executors.newSingleThreadExecutor();
                            await(
                                    pool.submit(
                                            () -> {
                                                lock.lock();
                                                lock.lock();
                                                lock.unlock();
                                            }));
                            boolean[] reached = {false};
                            await(
                                    pool.submit(
                                            () -> {
                                                boolean before = lock.isHeldByCurrentThread();
                                                lock.lock();
                                                lock.unlock();
                                                lock.unlock();
                                                reached[0] =
                                                        before && !lock.isHeldByCurrentThread();
                                            }));
                            lock.lock();
                            if (!reached[0]) {
                                throw new AssertionError("not reached");
                            }
                            pool.shutdown();
                        });
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    /** These steps are no events, but they count for the bound. */
    private static void endsWithTheBound(String strategy, Runnable program) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                new JmcCheckerConfiguration.Builder()
                                                        .strategyType(strategy)
                                                        .numIterations(3)
                                                        .maxEvents(1000)
                                                        .seed(1L)
                                                        .reportPath("build/test-results/monitor-rules")
                                                        .build())
                                        .check(new JmcFunctionalTestTarget("loop", program::run)));
        assertTrue(e.getMessage().contains("more than 1000 events"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLoopThatTakesALockAgainEndsWithTheBound(String strategy) {
        endsWithTheBound(
                strategy,
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    lock.lock();
                    while (true) {
                        lock.lock();
                        lock.unlock();
                    }
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLoopOfRefusedReleasesEndsWithTheBound(String strategy) {
        endsWithTheBound(
                strategy,
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    while (true) {
                        mustThrow(() -> lock.unlock());
                    }
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLoopOfRefusedNotificationsEndsWithTheBound(String strategy) {
        endsWithTheBound(
                strategy,
                () -> {
                    Object monitor = new Object();
                    while (true) {
                        mustThrow(() -> monitor.notify());
                    }
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLoopOnTheMonitorOfNullEndsWithTheBound(String strategy) {
        Object none = null;
        endsWithTheBound(
                strategy,
                () -> {
                    while (true) {
                        mustBeNull(
                                () -> {
                                    synchronized (none) {
                                        throw new AssertionError("inside");
                                    }
                                });
                    }
                });
        endsWithTheBound(
                strategy,
                () -> {
                    while (true) {
                        mustBeNull(() -> none.notify());
                    }
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aLoopThatAsksForTheHolderEndsWithTheBound(String strategy) {
        endsWithTheBound(
                strategy,
                () -> {
                    ReentrantLock lock = new ReentrantLock();
                    while (!lock.isHeldByCurrentThread()) {
                        // goes on
                    }
                });
    }

    private static void mustBeNull(Runnable call) {
        try {
            call.run();
        } catch (NullPointerException expected) {
            return;
        }
        throw new AssertionError("no exception");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void nullHasNoMonitor(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Object none = null;
                    mustBeNull(() -> none.notify());
                    mustBeNull(() -> none.notifyAll());
                    mustBeNull(() -> waitOn(none));
                    mustBeNull(
                            () -> {
                                synchronized (none) {
                                    throw new AssertionError("inside");
                                }
                            });
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void onlyTheHolderMayUnlock(String strategy) throws Exception {
        run(
                strategy,
                () -> {
                    Room room = new Room();
                    ReentrantLock lock = new ReentrantLock();
                    mustThrow(() -> lock.unlock());
                    both(
                            () -> {
                                lock.lock();
                                room.visit();
                                lock.unlock();
                            },
                            () -> {
                                mustThrow(() -> lock.unlock());
                                lock.lock();
                                room.visit();
                                lock.unlock();
                                mustThrow(() -> lock.unlock());
                            });
                });
    }

    /** The end of the execution leaves the call that takes the lock, and the thread does not hold it then. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void unlockInACleanUpAfterADeadlock(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            ReentrantLock lock = new ReentrantLock();
                            Thread other = new Thread(() -> lock.lock());
                            other.start();
                            join(other);
                            try {
                                lock.lock();
                            } finally {
                                lock.unlock();
                            }
                        });
        assertEquals(ITERATIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** Main holds the lock at the end of a check. In the next one it is free, on the same Java thread. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLockHeldAtTheEndOfACheckIsFreeInTheNext(String strategy) throws Exception {
        ReentrantLock[] kept = {null};
        run(
                strategy,
                () -> {
                    kept[0] = new ReentrantLock();
                    kept[0].lock();
                });
        run(
                strategy,
                () -> {
                    ReentrantLock lock = kept[0];
                    Room room = new Room();
                    mustThrow(() -> lock.unlock());
                    both(
                            () -> {
                                lock.lock();
                                room.visit();
                                lock.unlock();
                            },
                            () -> {
                                lock.lock();
                                room.visit();
                                lock.unlock();
                            });
                });
    }
}
