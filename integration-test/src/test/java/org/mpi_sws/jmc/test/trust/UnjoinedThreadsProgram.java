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

    /**
     * The thread waits for a task that its pool gives up before it starts: the first task keeps the
     * only worker until main has shut the pool down. In Java too, nobody ends this wait.
     */
    public void waitsForARemovedTask() {
        ReentrantLock gate = new ReentrantLock();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        gate.lock();
        pool.submit(
                () -> {
                    gate.lock();
                    gate.unlock();
                });
        Future<?> removed = pool.submit(() -> {});
        start(
                () -> {
                    try {
                        removed.get();
                    } catch (InterruptedException | ExecutionException e) {
                        throw new IllegalStateException(e);
                    }
                });
        pool.shutdownNow();
        gate.unlock();
    }

    /** The thread calls a method that trust refuses. */
    public void threadWaits() {
        Object monitor = new Object();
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
