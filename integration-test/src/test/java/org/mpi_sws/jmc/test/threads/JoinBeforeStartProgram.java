package org.mpi_sws.jmc.test.threads;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Programs that join a thread before it is started, or that is never started. */
final class JoinBeforeStartProgram {

    private int x = 0;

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
                            Thread.currentThread().interrupt();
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
