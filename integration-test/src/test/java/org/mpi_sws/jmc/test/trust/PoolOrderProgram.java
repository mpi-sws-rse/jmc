package org.mpi_sws.jmc.test.trust;

import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/**
 * The programs of {@link PoolOrderTest} (instrumented: their pools, threads and field accesses are
 * rewritten by the agent). Each returns what its tasks read, after they have ended.
 */
public class PoolOrderProgram {

    /** The shared location, initially 0. */
    static final class Cell {
        /** The field that the tasks access. */
        int x;
    }

    /** Main submits a task that writes and one that reads. */
    public String writeThenRead() throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<?> writer = pool.submit(() -> {
            c.x = 1;
        });
        Future<Integer> reader = pool.submit(() -> c.x);
        writer.get();
        return "" + reader.get();
    }

    /** Main submits two tasks that read and then writes. */
    public String writeOfTheSubmitter() throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<Integer> first = pool.submit(() -> c.x);
        Future<Integer> second = pool.submit(() -> c.x);
        c.x = 1;
        return first.get() + "," + second.get();
    }

    /** Two threads submit one task each, one writes and one reads. */
    public String twoSubmitters() throws Exception {
        Cell c = new Cell();
        int[] seen = new int[1];
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Thread a = new Thread(() -> {
            pool.submit(() -> {
                c.x = 1;
            });
        });
        Thread b = new Thread(() -> {
            try {
                seen[0] = pool.submit(() -> c.x).get();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + seen[0];
    }

    /** Three tasks on two workers; the third waits for a worker if none of the others has ended. */
    public String threeOnTwoWorkers() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Integer> a = pool.submit(() -> 1);
        Future<Integer> b = pool.submit(() -> 2);
        Future<Integer> c = pool.submit(() -> 3);
        return a.get() + "," + b.get() + "," + c.get();
    }

    /** Three tasks on two workers; the third is submitted when the others have ended. */
    public String thirdTaskFindsAFreeWorker() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Integer> a = pool.submit(() -> 1);
        Future<Integer> b = pool.submit(() -> 2);
        String seen = a.get() + "," + b.get();
        return seen + "," + pool.submit(() -> 3).get();
    }

    /** A thread submits three tasks to two workers. */
    public String threeOnTwoWorkersOfAThread() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Thread t = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                pool.submit(() -> 1);
            }
        });
        t.start();
        t.join();
        return "";
    }

    /** Two tasks on the one worker of a scheduled pool. */
    public String twoOnOneScheduledWorker() throws Exception {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        Future<Integer> a = pool.schedule(() -> 1, 2, TimeUnit.MILLISECONDS);
        Future<Integer> b = pool.schedule(() -> 2, 1, TimeUnit.MILLISECONDS);
        return a.get() + "," + b.get();
    }

    /** The first task writes and fails, the second one reads. */
    public String afterATaskThatFails() throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> {
            c.x = 1;
            throw new IllegalStateException("the task fails");
        });
        return "" + pool.submit(() -> c.x).get();
    }

    /** Main removes the tasks that wait: a first one, one that writes 1 and one that adds 2. */
    public String removedTasks() throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> 0);
        pool.submit(() -> {
            c.x = 1;
        });
        pool.submit(() -> {
            c.x += 2;
        });
        int removed = pool.shutdownNow().size();
        pool.awaitTermination(1, TimeUnit.SECONDS);
        return removed + "," + c.x;
    }

    /** One thread shuts the pool down, another one submits a task to it. */
    private static String shutdownAndSubmission(ExecutorService pool, boolean now)
            throws Exception {
        String[] seen = new String[1];
        Thread a = new Thread(() -> {
            if (now) {
                pool.shutdownNow();
            } else {
                pool.shutdown();
            }
        });
        Thread b = new Thread(() -> {
            try {
                seen[0] = "ran " + pool.submit(() -> 1).get();
            } catch (RejectedExecutionException e) {
                seen[0] = "rejected";
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0];
    }

    /** See {@link #shutdownAndSubmission(ExecutorService, boolean)}. */
    public String shutdownOfOneWorker() throws Exception {
        return shutdownAndSubmission(Executors.newFixedThreadPool(1), false);
    }

    /** See {@link #shutdownAndSubmission(ExecutorService, boolean)}. */
    public String shutdownNowOfOneWorker() throws Exception {
        return shutdownAndSubmission(Executors.newFixedThreadPool(1), true);
    }

    /** See {@link #shutdownAndSubmission(ExecutorService, boolean)}. */
    public String shutdownOfTwoWorkers() throws Exception {
        return shutdownAndSubmission(Executors.newFixedThreadPool(2), false);
    }

    /** See {@link #shutdownAndSubmission(ExecutorService, boolean)}. */
    public String shutdownOfAScheduledPool() throws Exception {
        return shutdownAndSubmission(Executors.newScheduledThreadPool(1), false);
    }

    /** Both workers may be busy when main submits a third task, but the pool is shut down. */
    public String submissionAfterShutdown() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        pool.submit(() -> 1);
        pool.submit(() -> 2);
        pool.shutdown();
        try {
            pool.submit(() -> 3);
            return "taken";
        } catch (RejectedExecutionException e) {
            return "rejected";
        }
    }

    /** Main asks whether the tasks have ended without waiting for them. */
    public String asksForTheEnd() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> 1);
        pool.shutdown();
        return "" + pool.isTerminated();
    }

    /** One thread waits for the end of the pool, main asks whether it has ended. */
    public String anotherThreadWaited() throws Exception {
        return waitAndAsk(Executors.newFixedThreadPool(1));
    }

    /** As {@link #anotherThreadWaited}, for a scheduled pool. */
    public String anotherThreadWaitedScheduled() throws Exception {
        return waitAndAsk(Executors.newScheduledThreadPool(1));
    }

    private static String waitAndAsk(ExecutorService pool) throws Exception {
        pool.submit(() -> 1);
        pool.shutdown();
        Thread waits = new Thread(() -> {
            try {
                pool.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        waits.start();
        boolean ended = pool.isTerminated();
        waits.join();
        return "" + ended;
    }

    /** The program asks for the end after it has waited for it. */
    public String asksAfterItWaited() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> 1);
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.SECONDS);
        return "" + pool.isTerminated();
    }

    /** Main cancels a scheduled task that may run first. */
    public String cancels() throws Exception {
        Cell c = new Cell();
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        Future<?> future = pool.schedule(() -> {
            c.x = 1;
        }, 1, TimeUnit.MILLISECONDS);
        future.cancel(false);
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.SECONDS);
        return "" + c.x;
    }

    /** Main cancels a scheduled task that it has waited for. */
    public String cancelsAfterItWaited() throws Exception {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        Future<Integer> future = pool.schedule(() -> 7, 1, TimeUnit.MILLISECONDS);
        int result = future.get();
        boolean cancelled = future.cancel(false);
        pool.shutdown();
        return result + "," + cancelled;
    }

    /** Main shuts the pool down twice, a thread asks whether it is shut down. */
    public String secondShutdown() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        boolean[] seen = new boolean[1];
        Thread asks = new Thread(() -> {
            seen[0] = pool.isShutdown();
        });
        asks.start();
        pool.shutdown();
        pool.shutdown();
        asks.join();
        return "" + seen[0];
    }

    /** As {@link #threeOnTwoWorkers}, and the program throws another error on its way out. */
    public String refusedAndThrows() throws Exception {
        try {
            return threeOnTwoWorkers();
        } finally {
            throwError();
        }
    }

    private static void throwError() {
        throw new AssertionError("thrown while unwinding");
    }

    /** An error whose text reads a field of the program. */
    static final class ErrorWithField extends AssertionError {
        private final Cell cell = new Cell();

        @Override
        public String toString() {
            return "x is " + cell.x;
        }
    }

    /** As {@link #refusedAndThrows}, with an error whose text cannot be made any more. */
    public String refusedAndThrowsField() throws Exception {
        ErrorWithField error = new ErrorWithField();
        try {
            return threeOnTwoWorkers();
        } finally {
            throwIt(error);
        }
    }

    private static void throwIt(ErrorWithField error) {
        throw error;
    }

    /** The same thread object is submitted twice, as a runnable. */
    public String sameThreadTwice() throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Thread t = new Thread(() -> {
            c.x++;
        });
        pool.submit(t, 0).get();
        pool.submit(t).get();
        return "" + c.x;
    }

    /** Holds the pool of {@link #keptPool}; not instrumented, so that a test can clear it. */
    @JmcIgnoreInstrumentation
    static final class Kept {
        /** The pool, or {@code null}. */
        private static ExecutorService pool;

        /** Returns the pool, after creating it if there is none. */
        static ExecutorService get(Supplier<ExecutorService> create) {
            if (pool == null) {
                pool = create.get();
            }
            return pool;
        }

        /** Forgets the pool of an earlier check. */
        static void clear() {
            pool = null;
        }
    }

    /** As {@link #writeOfTheSubmitter}, with one pool for all executions. */
    public String keptPool() throws Exception {
        ExecutorService kept = Kept.get(() -> Executors.newFixedThreadPool(1));
        Cell c = new Cell();
        Future<Integer> first = kept.submit(() -> c.x);
        Future<Integer> second = kept.submit(() -> c.x);
        c.x = 1;
        return first.get() + "," + second.get();
    }

    /** The first task submits the second one, which reads what the first writes after that. */
    public String taskSubmitsToItsPool() throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<Future<Integer>> outer = pool.submit(() -> {
            Future<Integer> inner = pool.submit(() -> c.x);
            c.x = 1;
            return inner;
        });
        return "" + outer.get().get();
    }

    /** A task that fails and one that follows it on the only worker; nobody asks for a result. */
    public String executeAndFail() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.execute(() -> {
            throw new AssertionError("in the task");
        });
        pool.execute(() -> {});
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.SECONDS);
        return "";
    }

    /** An error whose text is never ready. */
    static final class EndlessError extends Error {
        @Override
        public String toString() {
            while (true) {
                Thread.onSpinWait();
            }
        }
    }

    /** As {@link #asksForTheEnd}, with an {@link EndlessError} thrown while the execution unwinds. */
    public String refusedAndThrowsEndless() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> 1);
        pool.shutdown();
        try {
            pool.isTerminated();
        } finally {
            throw new EndlessError();
        }
    }

    /** As {@link #refusedAndThrowsEndless}, with a cause that is never ready. */
    public String refusedAndThrowsEndlessCause() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> 1);
        pool.shutdown();
        try {
            pool.isTerminated();
        } finally {
            throw new RuntimeException(
                    new InvocationTargetException(null) {
                        @Override
                        public Throwable getCause() {
                            while (true) {
                                Thread.onSpinWait();
                            }
                        }
                    });
        }
    }

    /**
     * An assumption halts the first task. The last one asks for the end of another pool; in Java the
     * second worker runs it.
     */
    public String asksAfterAHaltedTask() throws Exception {
        ExecutorService other = Executors.newFixedThreadPool(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        other.execute(() -> {});
        other.shutdown();
        pool.execute(() -> JmcAssume.assume(false));
        pool.submit(() -> 0).get();
        return "" + pool.submit(() -> other.isTerminated()).get();
    }

    /**
     * Two tasks take two locks in opposite orders, which can end in a deadlock. Main then leaves its
     * wait and asks for the end of the pool. Another execution fails: it is after a deadlock in the
     * exploration, so a check that stops at the deadlock misses it.
     *
     * @param tasksAsk whether the tasks ask for the end too, when they are stopped
     * @param fail whether an execution without a deadlock fails if the first task wrote last
     */
    public String deadlockThenAsks(boolean tasksAsk, boolean fail) throws Exception {
        Cell c = new Cell();
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> first = pool.submit(() -> both(a, b, c, 1, tasksAsk ? pool : null));
        Future<?> second = pool.submit(() -> both(b, a, c, 2, tasksAsk ? pool : null));
        pool.shutdown();
        try {
            // A deadlock ends the execution here: awaitTermination() in a deadlock is refused.
            first.get();
            second.get();
            pool.awaitTermination(1, TimeUnit.SECONDS);
        } finally {
            if (!pool.isTerminated()) {
                pool.shutdownNow();
            }
        }
        if (fail && c.x == 1) {
            throw new AssertionError("the first task wrote last");
        }
        return "" + c.x;
    }

    /**
     * As {@link #deadlockThenAsks}, but main waits for the end of the pool only.
     */
    public String deadlockInTermination() throws Exception {
        Cell c = new Cell();
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        pool.execute(() -> both(a, b, c, 1, null));
        pool.execute(() -> both(b, a, c, 2, null));
        pool.shutdown();
        try {
            pool.awaitTermination(1, TimeUnit.SECONDS);
        } finally {
            if (!pool.isTerminated()) {
                pool.shutdownNow();
            }
        }
        return "" + c.x;
    }

    /** Writes with both locks held. */
    private static void both(
            ReentrantLock first, ReentrantLock second, Cell c, int value, ExecutorService pool) {
        first.lock();
        try {
            second.lock();
            c.x = value;
            second.unlock();
            first.unlock();
        } catch (RuntimeException | Error e) {
            if (pool != null) {
                pool.isTerminated();
            }
            throw e;
        }
    }

    /** The submitter reads what the second of two tasks writes. */
    public String readOfTheSubmitter() throws Exception {
        Cell c = new Cell();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> 0);
        Future<Integer> second = pool.submit(() -> c.x = 1);
        int seen = c.x;
        second.get();
        return "" + seen;
    }
}
