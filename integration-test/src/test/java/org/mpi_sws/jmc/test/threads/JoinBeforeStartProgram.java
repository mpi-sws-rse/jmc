package org.mpi_sws.jmc.test.threads;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Programs that join a thread before it is started, or that is never started. */
final class JoinBeforeStartProgram {

    private int x = 0;
    private int flag = 0;

    /** Interrupts the calling thread; not instrumented, so that JMC does not see the call. */
    @JmcIgnoreInstrumentation
    static final class CallingThread {

        private CallingThread() {}

        /** Sets the interrupt flag of the calling thread. */
        static void interruptItself() {
            Thread.currentThread().interrupt();
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Main joins a thread that nobody starts. */
    int neverStarted() {
        join(new Thread(() -> x = 1));
        return x;
    }

    /** Main catches what ends the join, writes a field and tries again. */
    int neverStartedTriedAgain() {
        Thread thread = new Thread(() -> x = 1);
        while (true) {
            try {
                thread.join();
                return x;
            } catch (Exception e) {
                x = 0;
            }
        }
    }

    /** A worker does. */
    int neverStartedInAWorker() {
        Thread thread = new Thread(() -> x = 1);
        Thread worker = new Thread(() -> join(thread));
        worker.start();
        join(worker);
        return x;
    }

    /** A worker is interrupted: its join returns all the same and leaves the interrupt. */
    int neverStartedByAnInterrupted() {
        Thread thread = new Thread(() -> x = 2);
        Thread worker =
                new Thread(
                        () -> {
                            CallingThread.interruptItself();
                            join(thread);
                            x = Thread.interrupted() ? 1 : 0;
                        });
        worker.start();
        join(worker);
        return x;
    }

    /** The tasks of a pool are waited for, whatever thread runs them. */
    int inAPool() {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Integer> a = pool.submit(() -> 1);
        pool.submit(() -> x = 1);
        try {
            int result = 10 * a.get();
            pool.shutdown();
            boolean ended = pool.awaitTermination(1, TimeUnit.SECONDS);
            return ended ? result + x : -1;
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The first join returns before the start, the second one waits for the end. */
    int startedAfterTheJoin() {
        Thread thread = new Thread(() -> x++);
        join(thread);
        int before = x;
        thread.start();
        join(thread);
        return 10 * before + x;
    }

    /** Another thread starts it: the join comes before the start, or waits for the end. */
    int startedByAnother() {
        Thread thread = new Thread(() -> x = 1);
        Thread starter = new Thread(thread::start);
        starter.start();
        join(thread);
        int seen = x;
        join(starter);
        join(thread);
        return 10 * seen + x;
    }

    /** The same, but the main thread joins only if it reads what a third thread writes. */
    int startedByAnotherAfterARead() {
        Thread thread = new Thread(() -> x = 1);
        Thread starter = new Thread(thread::start);
        Thread writer = new Thread(() -> flag = 1);
        starter.start();
        writer.start();
        if (flag == 1) {
            join(thread);
        }
        join(starter);
        join(writer);
        join(thread);
        return x;
    }

    /** A pool runs the task of a thread object: the thread is never started. */
    int threadRunByAPool() {
        Thread thread = new Thread(() -> x = 1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.execute(thread);
        join(thread);
        int seen = x;
        pool.shutdown();
        return seen;
    }

    /** The start is ordered before the join by a lock and the flag read under it. */
    int startedByAnotherUnderALock() {
        Thread thread = new Thread(() -> x = 1);
        Object lock = new Object();
        Thread starter =
                new Thread(
                        () -> {
                            synchronized (lock) {
                                thread.start();
                                flag = 1;
                            }
                        });
        starter.start();
        boolean started;
        synchronized (lock) {
            started = flag == 1;
        }
        if (started) {
            join(thread);
        }
        join(starter);
        join(thread);
        return started ? 2 : 1;
    }

    /** The start comes before the join, because the join follows a read of the starter's write. */
    int startedByAnotherAndTold() {
        Thread thread = new Thread(() -> x = 1);
        Thread starter =
                new Thread(
                        () -> {
                            thread.start();
                            flag = 1;
                        });
        starter.start();
        int result = 2;
        if (flag == 1) {
            join(thread);
            result = x;
        }
        join(starter);
        join(thread);
        return result;
    }

    /** One thread makes two starts; the second started thread joins the first one. */
    int joinedByTheNextStarted() {
        Thread first = new Thread(() -> x = 1);
        Thread second = new Thread(() -> join(first));
        first.start();
        second.start();
        join(second);
        return x;
    }

    /** The same, but the start comes before the join in every execution. */
    int startedByAnotherBefore() {
        Thread thread = new Thread(() -> x = 1);
        Thread starter = new Thread(thread::start);
        starter.start();
        join(starter);
        join(thread);
        return x;
    }
}
