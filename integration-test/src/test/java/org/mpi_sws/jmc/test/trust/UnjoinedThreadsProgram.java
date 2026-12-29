package org.mpi_sws.jmc.test.trust;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/** Programs whose main thread starts threads and does not join them. */
public class UnjoinedThreadsProgram {

    private int first;

    private static void start(Runnable body) {
        new Thread(body).start();
    }

    /** The assertion of the thread fails only if the thread takes the lock before main. */
    public void threadFailsIfFirst() {
        ReentrantLock lock = new ReentrantLock();
        start(
                () -> {
                    lock.lock();
                    int seen = first;
                    lock.unlock();
                    if (seen == 0) {
                        throw new AssertionError("the thread was first");
                    }
                });
        lock.lock();
        first = 1;
        lock.unlock();
    }

    /** Two threads take two locks in opposite orders. */
    public void oppositeLocks() {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        start(() -> both(a, b));
        start(() -> both(b, a));
    }

    private static void both(ReentrantLock one, ReentrantLock other) {
        one.lock();
        other.lock();
        other.unlock();
        one.unlock();
    }

    /** An assumption halts main while it holds the lock that the thread takes. */
    public void mainHaltedWithTheLock() {
        ReentrantLock lock = new ReentrantLock();
        start(
                () -> {
                    lock.lock();
                    lock.unlock();
                });
        lock.lock();
        JmcAssume.assume(false);
        lock.unlock();
    }

    /** A task that its pool has given up: another one kept the only worker until the shutdown. */
    private static Future<?> removedTask() {
        ReentrantLock gate = new ReentrantLock();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        gate.lock();
        pool.submit(
                () -> {
                    gate.lock();
                    gate.unlock();
                });
        Future<?> removed = pool.submit(() -> {});
        pool.shutdownNow();
        gate.unlock();
        return removed;
    }

    private static void get(Future<?> future) {
        try {
            future.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The thread waits for a task that never runs. In Java too, nobody ends this wait. */
    public void waitsForARemovedTask() {
        Future<?> removed = removedTask();
        start(() -> get(removed));
    }

    /** The thread waits for the lock of main, which waits for it; when stopped, it waits once more. */
    public void stoppedThenWaitsForARemovedTask() {
        Future<?> removed = removedTask();
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                lock.lock();
                            } finally {
                                get(removed);
                            }
                        });
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The thread calls a method that trust refuses. */
    public void threadWaitsOnAThread() {
        waits(new Thread(() -> {}));
    }

    /** The thread waits, and nobody notifies it. */
    public void threadWaits() {
        waits(new Object());
    }

    private void waits(Object monitor) {
        start(
                () -> {
                    synchronized (monitor) {
                        try {
                            monitor.wait();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });
    }
}
