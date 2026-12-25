package org.mpi_sws.jmc.test.jmt;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The programs of {@link JmtRefusalTest} (instrumented). Each uses something the strategy
 * {@code jmt} does not support. No program has an assertion failure.
 */
public class JmtRefusalProgram {

    private volatile int v;

    private static void joined(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The main thread joins a thread that is never started. */
    public void joinInTheMainThread() {
        Thread never = new Thread(() -> v = 1);
        joined(never);
        v = 2;
    }

    /** A thread other than the main thread joins a thread that is never started. */
    public void joinInAnotherThread() {
        Thread never = new Thread(() -> v = 1);
        Thread t =
                new Thread(
                        () -> {
                            joined(never);
                            v = 2;
                        });
        t.start();
        joined(t);
    }

    /** As {@link #joinInAnotherThread()}; the thread catches what the join throws and goes on. */
    public void joinInAnotherThreadThatCatches() {
        Thread never = new Thread(() -> v = 1);
        Thread t =
                new Thread(
                        () -> {
                            try {
                                never.join();
                            } catch (Exception e) {
                                v = 3;
                            }
                            v = 2;
                        });
        t.start();
        joined(t);
    }

    /** A thread other than the main thread attempts a lock with a time. */
    public void timedLockAttemptInAnotherThread() {
        ReentrantLock lock = new ReentrantLock();
        Thread t =
                new Thread(
                        () -> {
                            boolean locked;
                            try {
                                locked = lock.tryLock(1, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                            if (locked) {
                                lock.unlock();
                            }
                            v = 1;
                        });
        t.start();
        joined(t);
    }
}
