package org.mpi_sws.jmc.test.trust;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/** Programs with a thread pool whose tasks can wait for locks for ever. */
final class AwaitTerminationProgram {

    private static int x;

    private AwaitTerminationProgram() {}

    private static ExecutorService pool(boolean scheduled, int workers) {
        return scheduled
                ? Executors.newScheduledThreadPool(workers)
                : Executors.newFixedThreadPool(workers);
    }

    /** Main holds the lock that the task needs; in Java the time runs out. */
    static void mainHoldsTheLock(boolean scheduled) throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        ExecutorService pool = pool(scheduled, 1);
        pool.execute(
                () -> {
                    lock.lock();
                    lock.unlock();
                });
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.MILLISECONDS);
        throw new AssertionError("the time ran out");
    }

    private static void takeBoth(ReentrantLock first, ReentrantLock second) {
        first.lock();
        second.lock();
        second.unlock();
        first.unlock();
    }

    /** The tasks take two locks in opposite orders; only some executions are deadlocks. */
    static void oppositeOrders(boolean await) throws InterruptedException {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        ExecutorService pool = pool(false, 2);
        pool.execute(() -> takeBoth(a, b));
        pool.execute(() -> takeBoth(b, a));
        pool.shutdown();
        if (await) {
            pool.awaitTermination(1, TimeUnit.SECONDS);
        }
    }

    /** Another thread waits in awaitTermination; main joins it. */
    static void inAThread() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        ExecutorService pool = pool(false, 1);
        pool.execute(
                () -> {
                    lock.lock();
                    lock.unlock();
                });
        pool.shutdown();
        Thread waiting =
                new Thread(
                        () -> {
                            try {
                                pool.awaitTermination(1, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        });
        waiting.start();
        waiting.join();
    }

    /** The wait has ended before the deadlock. */
    static void deadlockAfterTheWait() throws InterruptedException {
        ExecutorService pool = pool(false, 1);
        pool.execute(() -> {});
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.SECONDS);
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        Thread thread =
                new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        });
        thread.start();
        thread.join();
    }

    /**
     * The assumption of a thread holds only if main goes on after the wait. In Java there is an
     * execution in which it holds and main fails.
     */
    static void assumptionAfterTheWait() throws InterruptedException {
        x = 0;
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        ExecutorService pool = pool(false, 1);
        pool.execute(
                () -> {
                    lock.lock();
                    lock.unlock();
                });
        Thread assuming = new Thread(() -> JmcAssume.assume(x == 1));
        assuming.start();
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.MILLISECONDS);
        x = 1;
        throw new AssertionError("the time ran out");
    }

    /** A task keeps the lock because its assumption is false. */
    static void falseAssumption() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        ExecutorService pool = pool(false, 2);
        pool.execute(
                () -> {
                    lock.lock();
                    JmcAssume.assume(false);
                    lock.unlock();
                });
        pool.execute(
                () -> {
                    lock.lock();
                    lock.unlock();
                });
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.SECONDS);
    }
}
