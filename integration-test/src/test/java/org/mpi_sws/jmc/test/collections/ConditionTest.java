package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.uninstrumented.Interrupter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/** Conditions of a ReentrantLock. */
public class ConditionTest {

    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    private interface Body {
        void run() throws InterruptedException;
    }

    private static Thread start(Body body) {
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                body.run();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        });
        thread.start();
        return thread;
    }

    /** The buffer of the documentation of Condition, for one item. */
    private static class Buffer {
        private final Lock lock = new ReentrantLock();
        private final Condition notFull = lock.newCondition();
        private final Condition notEmpty = lock.newCondition();
        private int item;

        void put(int x) throws InterruptedException {
            lock.lock();
            try {
                while (item != 0) {
                    notFull.await();
                }
                item = x;
                notEmpty.signal();
            } finally {
                lock.unlock();
            }
        }

        int take() throws InterruptedException {
            lock.lock();
            try {
                while (item == 0) {
                    notEmpty.await();
                }
                int x = item;
                item = 0;
                notFull.signal();
                return x;
            } finally {
                lock.unlock();
            }
        }
    }

    /** Two threads put, two take: every item arrives once, and all threads end. */
    private static void buffer() throws InterruptedException {
        Buffer buffer = new Buffer();
        int[] taken = new int[2];
        Thread[] threads = {
            start(() -> buffer.put(1)),
            start(() -> buffer.put(2)),
            start(() -> taken[0] = buffer.take()),
            start(() -> taken[1] = buffer.take())
        };
        for (Thread thread : threads) {
            thread.join();
        }
        Check.that(taken[0] + taken[1] == 3 && taken[0] * taken[1] == 2);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 500, seed = 1)
    public void bufferRandom() throws InterruptedException {
        buffer();
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "pct", numIterations = 500, seed = 1)
    public void bufferPct() throws InterruptedException {
        buffer();
    }

    /**
     * Two items are added one by one. One thread takes an item if there is one, the other waits for
     * one. The first can take the item between the signal and the return of the wait, so the second
     * has to look again.
     */
    private static void takeAfterWait(boolean lookAgain) throws InterruptedException {
        Lock lock = new ReentrantLock();
        Condition added = lock.newCondition();
        int[] items = new int[1];
        boolean[] found = new boolean[1];
        Thread adding =
                start(
                        () -> {
                            for (int i = 0; i < 2; i++) {
                                lock.lock();
                                items[0]++;
                                added.signal();
                                lock.unlock();
                            }
                        });
        Thread trying =
                start(
                        () -> {
                            lock.lock();
                            if (items[0] > 0) {
                                items[0]--;
                            }
                            lock.unlock();
                        });
        Thread waiting =
                start(
                        () -> {
                            lock.lock();
                            if (lookAgain) {
                                while (items[0] == 0) {
                                    added.await();
                                }
                            } else if (items[0] == 0) {
                                added.await();
                            }
                            found[0] = items[0] > 0;
                            lock.unlock();
                        });
        adding.join();
        trying.join();
        waiting.join();
        Check.that(found[0]);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 2000, seed = 1)
    @JmcExpectAssertionFailure
    public void waitWithoutLookingAgainRandom() throws InterruptedException {
        takeAfterWait(false);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "pct", numIterations = 2000, seed = 1)
    @JmcExpectAssertionFailure
    public void waitWithoutLookingAgainPct() throws InterruptedException {
        takeAfterWait(false);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 2000, seed = 1)
    public void waitAndLookAgainRandom() throws InterruptedException {
        takeAfterWait(true);
    }

    /** A signal wakes the thread that has waited longest, and no other. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 500, seed = 1)
    public void firstComeFirstWoken() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        Condition go = lock.newCondition();
        Condition changed = lock.newCondition();
        List<Integer> arrived = new ArrayList<>();
        List<Integer> woken = new ArrayList<>();
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int id = i;
            threads[i] =
                    start(
                            () -> {
                                lock.lock();
                                arrived.add(id);
                                changed.signal();
                                go.await();
                                woken.add(id);
                                changed.signal();
                                lock.unlock();
                            });
        }
        lock.lock();
        while (arrived.size() < 2) {
            changed.await();
        }
        Check.that(lock.hasWaiters(go) && lock.getWaitQueueLength(go) == 2);
        go.signal();
        Check.that(lock.getWaitQueueLength(go) == 1 && !lock.hasWaiters(changed));
        while (woken.isEmpty()) {
            changed.await();
        }
        Check.that(woken.equals(arrived.subList(0, 1)));
        go.signal();
        lock.unlock();
        threads[0].join();
        threads[1].join();
        Check.that(woken.equals(arrived));
    }

    /** A lock that shows its waiting threads, as libraries write it. */
    private static class OpenLock extends ReentrantLock {
        List<Thread> waiting(Condition condition) {
            return new ArrayList<>(getWaitingThreads(condition));
        }
    }

    /** The waiting threads are known by name, the longest wait first, and a woken one is not among them. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 500, seed = 1)
    public void waitingThreads() throws InterruptedException {
        OpenLock lock = new OpenLock();
        Condition go = lock.newCondition();
        Condition changed = lock.newCondition();
        List<Thread> arrived = new ArrayList<>();
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            threads[i] =
                    start(
                            () -> {
                                lock.lock();
                                arrived.add(Thread.currentThread());
                                changed.signal();
                                go.await();
                                lock.unlock();
                            });
        }
        lock.lock();
        Check.that(lock.waiting(go).equals(arrived));
        while (arrived.size() < 2) {
            changed.await();
        }
        Check.that(lock.waiting(go).equals(arrived) && lock.waiting(changed).isEmpty());
        Check.that(arrived.contains(threads[0]) && arrived.contains(threads[1]));
        go.signal();
        Check.that(lock.waiting(go).equals(arrived.subList(1, 2)));
        go.signal();
        lock.unlock();
        threads[0].join();
        threads[1].join();
    }

    /** Main and a thread of a pool are among the waiting threads too. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 200, seed = 1)
    public void mainAndAPoolThreadWait() throws Exception {
        OpenLock lock = new OpenLock();
        Condition go = lock.newCondition();
        int[] seen = new int[1];
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<?> inPool =
                pool.submit(
                        () -> {
                            lock.lock();
                            go.awaitUninterruptibly();
                            lock.unlock();
                        });
        Thread asks =
                start(
                        () -> {
                            while (seen[0] < 2) {
                                lock.lock();
                                seen[0] = 0;
                                for (Thread waits : lock.waiting(go)) {
                                    seen[0] += waits.isInterrupted() ? 0 : 1;
                                }
                                if (seen[0] == 2) {
                                    go.signalAll();
                                }
                                lock.unlock();
                            }
                        });
        lock.lock();
        go.await();
        lock.unlock();
        inPool.get();
        asks.join();
        pool.shutdown();
        Check.that(seen[0] == 2);
    }

    /** As in the JDK, only the holder of the lock can ask, and only about a condition of this lock. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void waitingThreadsOfAnotherLock() {
        OpenLock lock = new OpenLock();
        Condition own = lock.newCondition();
        Condition other = new ReentrantLock().newCondition();
        boolean notHeld = false;
        try {
            lock.waiting(own);
        } catch (IllegalMonitorStateException e) {
            notHeld = true;
        }
        lock.lock();
        boolean notOwner = false;
        try {
            lock.waiting(other);
        } catch (IllegalArgumentException e) {
            notOwner = true;
        }
        Check.that(notHeld && notOwner && lock.waiting(own).isEmpty());
        lock.unlock();
    }

    /** One call wakes all, also a wait that cannot be interrupted. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 500, seed = 1)
    public void signalAllWakesAll() throws InterruptedException {
        Lock lock = new ReentrantLock();
        Condition opened = lock.newCondition();
        boolean[] open = new boolean[1];
        Thread a =
                start(
                        () -> {
                            lock.lock();
                            while (!open[0]) {
                                opened.await();
                            }
                            lock.unlock();
                        });
        Thread b =
                start(
                        () -> {
                            lock.lock();
                            while (!open[0]) {
                                opened.awaitUninterruptibly();
                            }
                            lock.unlock();
                        });
        lock.lock();
        open[0] = true;
        opened.signalAll();
        lock.unlock();
        a.join();
        b.join();
    }

    /**
     * A thread is stopped by a false assumption and signals in its finally block: that wakes nobody,
     * and the waiting thread is woken by the signal that comes after it.
     */
    private static void signalOfAStoppedThread(boolean all) throws InterruptedException {
        Lock lock = new ReentrantLock();
        Condition changed = lock.newCondition();
        boolean[] ready = new boolean[1];
        boolean[] waits = new boolean[1];
        boolean[] stoppedWhileItWaits = new boolean[1];
        start(
                () -> {
                    lock.lock();
                    while (!ready[0]) {
                        waits[0] = true;
                        changed.await();
                    }
                    lock.unlock();
                    Check.that(!stoppedWhileItWaits[0]);
                });
        start(
                () -> {
                    lock.lock();
                    try {
                        // Before main has signalled: the thread is still in the queue.
                        stoppedWhileItWaits[0] = waits[0] && !ready[0];
                        JmcAssume.assume(false);
                    } finally {
                        if (all) {
                            changed.signalAll();
                        } else {
                            changed.signal();
                        }
                        lock.unlock();
                    }
                });
        lock.lock();
        ready[0] = true;
        changed.signal();
        lock.unlock();
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 500, seed = 1)
    @JmcExpectAssertionFailure
    public void signalOfAStoppedThreadRandom() throws InterruptedException {
        signalOfAStoppedThread(false);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 500, seed = 1)
    @JmcExpectAssertionFailure
    public void signalAllOfAStoppedThreadRandom() throws InterruptedException {
        signalOfAStoppedThread(true);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "pct", numIterations = 500, seed = 1)
    @JmcExpectAssertionFailure
    public void signalOfAStoppedThreadPct() throws InterruptedException {
        signalOfAStoppedThread(false);
    }

    /** A gate that a thread opens and others wait for; every thread holds the lock at its own steps only. */
    private static class Gate {
        private final Lock lock = new ReentrantLock();
        private final Condition opened = lock.newCondition();
        private boolean open;

        void pass() throws InterruptedException {
            lock.lock();
            while (!open) {
                opened.await();
            }
            lock.unlock();
        }

        void open() {
            lock.lock();
            open = true;
            opened.signalAll();
            lock.unlock();
        }
    }

    /** The gate is opened before the thread asks, or while it waits. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void oneWaitsUnderTrust() throws InterruptedException {
        Gate gate = new Gate();
        Thread waits = start(gate::pass);
        gate.open();
        waits.join();
    }

    /**
     * The gate is opened first: 2 orders of the threads. Second: 2 choices of the thread that waits, and
     * 2 orders after it. Last: 2 orders before and 2 after. Together 10.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(10)
    public void twoWaitUnderTrust() throws InterruptedException {
        Gate gate = new Gate();
        Thread a = start(gate::pass);
        Thread b = start(gate::pass);
        gate.open();
        a.join();
        b.join();
    }

    private static boolean needsTheLock(Body body) throws InterruptedException {
        try {
            body.run();
            return false;
        } catch (IllegalMonitorStateException e) {
            return true;
        }
    }

    /** As in the JDK, only the holder of the lock can use its conditions. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 10, seed = 1)
    public void onlyTheHolder() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        Check.that(needsTheLock(condition::await));
        Check.that(needsTheLock(condition::signal));
        Check.that(needsTheLock(condition::signalAll));
        Check.that(needsTheLock(() -> lock.hasWaiters(condition)));
        lock.lock();
        Thread other = start(() -> Check.that(needsTheLock(condition::signal)));
        other.join();
        lock.lock();
        lock.unlock();
        condition.signal();
        boolean foreign = false;
        try {
            lock.hasWaiters(new ReentrantLock().newCondition());
        } catch (IllegalArgumentException e) {
            foreign = true;
        }
        Check.that(foreign);
        lock.unlock();
        Check.that(needsTheLock(condition::signal));
    }

    /** A lock whose program counts its calls; the wait of a condition must not count, as in the JDK. */
    private static class CountingLock extends ReentrantLock {
        private int calls;

        @Override
        public void lock() {
            calls++;
            super.lock();
        }

        @Override
        public void unlock() {
            calls++;
            super.unlock();
        }
    }

    /** A wait gives up a lock that is held twice, and the thread holds it twice afterwards. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 500, seed = 1)
    public void heldTwice() throws InterruptedException {
        CountingLock lock = new CountingLock();
        Condition opened = lock.newCondition();
        boolean[] open = new boolean[1];
        lock.lock();
        lock.lock();
        Thread other =
                start(
                        () -> {
                            lock.lock();
                            open[0] = true;
                            opened.signal();
                            lock.unlock();
                        });
        while (!open[0]) {
            opened.await();
        }
        lock.unlock();
        opened.signal();
        lock.unlock();
        Check.that(needsTheLock(opened::signal));
        other.join();
        Check.that(lock.calls == 6);
    }

    /** As the lock of a pool that is written with its own subclass. */
    private static class OwnLock extends ReentrantLock {
        OwnLock(boolean fair) {
            super(fair);
        }
    }

    /**
     * Under trust a condition at which no thread waits: the two orders of the critical sections. The
     * signals add no executions.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void signalsWithoutWaiting() throws InterruptedException {
        OwnLock lock = new OwnLock(true);
        Condition condition = lock.newCondition();
        int[] value = new int[1];
        Body body =
                () -> {
                    lock.lockInterruptibly();
                    try {
                        value[0]++;
                        condition.signal();
                    } finally {
                        lock.unlock();
                    }
                };
        Thread a = start(body);
        Thread b = start(body);
        a.join();
        b.join();
        Check.that(value[0] == 2 && lock.isFair());
    }

    private static boolean interrupted(Body body) {
        Interrupter.interruptCaller();
        try {
            body.run();
            return false;
        } catch (InterruptedException e) {
            return !Thread.currentThread().isInterrupted();
        }
    }

    /** An interrupt by a library before the call ends the call; the lock is not taken, or still held. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 10, seed = 1)
    public void interruptedBefore() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        boolean[] passed = new boolean[1];
        Thread thread =
                start(
                        () -> {
                            boolean lockEnds = interrupted(lock::lockInterruptibly);
                            boolean notTaken = needsTheLock(condition::signal);
                            lock.lock();
                            boolean waitEnds = interrupted(condition::await);
                            condition.signal();
                            lock.unlock();
                            passed[0] = lockEnds && notTaken && waitEnds;
                        });
        thread.join();
        Check.that(passed[0]);
    }
}
