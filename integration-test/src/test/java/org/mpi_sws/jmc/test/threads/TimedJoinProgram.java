package org.mpi_sws.jmc.test.threads;

import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;

/** Programs that join a thread with a time limit, and one that calls other methods named join. */
final class TimedJoinProgram {

    private int x = 0;

    private Thread started() {
        Thread thread = new Thread(() -> x = 1);
        thread.start();
        return thread;
    }

    int millis() throws InterruptedException {
        started().join(10L);
        return x;
    }

    int nanos() throws InterruptedException {
        started().join(0L, 1);
        return x;
    }

    /** In a worker, which catches what the join throws. */
    int millisInAWorker() throws InterruptedException {
        Thread thread = started();
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                thread.join(10L);
                            } catch (Exception e) {
                                x = 2;
                            }
                        });
        worker.start();
        worker.join();
        return x;
    }

    /**
     * Calls the join of JMC's thread class itself. The thread waits for a lock that the caller holds,
     * so in Java only the time ends the join.
     */
    int millisOnJmcThread() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        JmcThread thread =
                new JmcThread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        });
        thread.start();
        thread.join1(10L);
        throw new AssertionError("the time ran out");
    }

    /** A time of 0 is no limit. */
    int zero() throws InterruptedException {
        started().join(0L);
        int first = x;
        x = 0;
        started().join(0L, 0);
        return 10 * first + x;
    }

    /** A time out of range ends the join before it looks at the thread. */
    int outOfRange() throws InterruptedException {
        Thread thread = started();
        int caught = 0;
        try {
            thread.join(-1L);
        } catch (IllegalArgumentException e) {
            caught++;
        }
        try {
            thread.join(-1L, 0);
        } catch (IllegalArgumentException e) {
            caught++;
        }
        try {
            thread.join(0L, 1000000);
        } catch (IllegalArgumentException e) {
            caught++;
        }
        thread.join();
        return caught;
    }

    /** A class with methods that only look like those of a thread. */
    static class Names {
        long sum = 0;

        void join() {
            sum += 1;
        }

        void join(long a) {
            sum += a;
        }

        void join(long a, int b) {
            sum += 10 * a + b;
        }
    }

    int noThread() {
        Names names = new Names();
        names.join();
        names.join(20L);
        names.join(30L, 4);
        return (int) names.sum;
    }
}
