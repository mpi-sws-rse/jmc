package org.mpi_sws.jmc.test.stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;

/**
 * The shutdown of thread pools: tasks submitted before it run to their end, tasks submitted after it
 * are refused, and a pool that the program keeps in a static field works in every iteration.
 */
public class PoolShutdownTest {

    /** The pool of the tests that keep one for all iterations. */
    private static final class Kept {
        static ExecutorService fixed;
        static ScheduledExecutorService scheduled;
    }

    private static void tasksEnd(ExecutorService pool) throws Exception {
        AtomicInteger done = new AtomicInteger(0);
        for (int i = 0; i < 3; i++) {
            pool.submit(() -> {
                done.incrementAndGet();
            });
        }
        pool.shutdown();
        assertTrue(pool.isShutdown());
        assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
        assertEquals(3, done.get(), "a submitted task did not run to its end");
        assertTrue(pool.isTerminated());
    }

    private static void taskAfterShutdown(ExecutorService pool) throws Exception {
        AtomicInteger flag = new AtomicInteger(0);
        Future<Integer> seen = pool.submit(() -> flag.get());
        pool.shutdown();
        flag.set(1);
        assertEquals(0, seen.get(), "the task ran after the flag was set");
    }

    private static void refused(ExecutorService pool) throws Exception {
        Future<Integer> before = pool.submit(() -> 1);
        pool.shutdown();
        assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> 2));
        assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}));
        assertEquals(1, before.get());
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void tasksEndAfterShutdown() throws Exception {
        tasksEnd(Executors.newFixedThreadPool(2));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void tasksEndAfterShutdownScheduled() throws Exception {
        tasksEnd(Executors.newScheduledThreadPool(2));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000, strategy = "trust")
    public void tasksEndAfterShutdownTrust() throws Exception {
        tasksEnd(Executors.newFixedThreadPool(3));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void cancelledTaskDoesNotBlockTermination() throws Exception {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        AtomicInteger done = new AtomicInteger(0);
        pool.schedule(() -> { done.incrementAndGet(); }, 1, TimeUnit.MILLISECONDS);
        Future<?> second = pool.schedule(() -> {}, 1, TimeUnit.MILLISECONDS);
        second.cancel(false);
        pool.shutdown();
        assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
        assertEquals(1, done.get());
    }

    /** The shutdown does not wait for the task, so the task can still see the flag set after it. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void taskStillRunsAfterShutdown() throws Exception {
        taskAfterShutdown(Executors.newFixedThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000, strategy = "trust")
    @JmcExpectAssertionFailure
    public void taskStillRunsAfterShutdownTrust() throws Exception {
        taskAfterShutdown(Executors.newFixedThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    @JmcExpectAssertionFailure
    public void taskStillRunsAfterShutdownScheduled() throws Exception {
        taskAfterShutdown(Executors.newScheduledThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void submitAfterShutdownIsRefused() throws Exception {
        refused(Executors.newFixedThreadPool(1));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void submitAfterShutdownIsRefusedScheduled() throws Exception {
        refused(Executors.newScheduledThreadPool(1));
    }

    /** Whatever waits when shutdownNow is called is returned and does not run; the rest ends. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void shutdownNowReturnsWaitingTasks() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        AtomicInteger done = new AtomicInteger(0);
        for (int i = 0; i < 3; i++) {
            pool.submit(() -> {
                done.incrementAndGet();
            });
        }
        List<Runnable> removed = pool.shutdownNow();
        assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
        assertEquals(3, done.get() + removed.size());
        assertTrue(pool.shutdownNow().isEmpty());
        assertTrue(pool.isTerminated());
    }

    /** A removed task does not block a task that already waits for the termination. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void shutdownNowWhileAnotherTaskWaits() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        AtomicInteger done = new AtomicInteger(0);
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                done.incrementAndGet();
            });
        }
        pool.shutdown();
        Thread waiter = new Thread(() -> {
            try {
                assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        waiter.start();
        int removed = pool.shutdownNow().size();
        waiter.join();
        assertEquals(2, done.get() + removed);
    }

    /** A task passed to execute comes back as it was passed; a removed task can be run by the program. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void removedTasksRunByTheProgram() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        AtomicInteger done = new AtomicInteger(0);
        Runnable task = () -> {
            done.incrementAndGet();
        };
        pool.submit(task);
        pool.execute(task);
        RunnableFuture<?> last = (RunnableFuture<?>) pool.submit(task);
        List<Runnable> removed = pool.shutdownNow();
        assertTrue(removed.size() < 2 || removed.get(removed.size() - 2) == task);
        assertTrue(removed.isEmpty() || removed.get(removed.size() - 1) == last);
        for (Runnable r : removed) {
            r.run();
        }
        if (removed.contains(last)) {
            last.run();
        }
        last.get();
        assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
        assertEquals(3, done.get());
    }

    /** The only worker runs a task that shuts the pool down, runs the removed task and reads its result. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void taskShutsItsOwnPoolDown() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<Integer> outer = pool.submit(() -> {
            Future<Integer> inner = pool.submit(() -> 7);
            for (Runnable r : pool.shutdownNow()) {
                r.run();
            }
            return inner.get();
        });
        assertEquals(7, outer.get());
        assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
    }

    /** A task that waits for the result of a removed task goes on when the program has run it. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random", seed = 1)
    public void removedTaskRunWhileAnotherTaskWaits() throws Exception {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        pool.submit(() -> 1);
        Future<Integer> second = pool.schedule(() -> 2, 1, TimeUnit.MILLISECONDS);
        Thread other = new Thread(() -> {
            for (Runnable r : pool.shutdownNow()) {
                r.run();
            }
        });
        other.start();
        assertEquals(2, second.get());
        other.join();
    }

    /** Only the timeout can end this wait. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 5, strategy = "random", seed = 1)
    public void awaitTerminationWithoutShutdown() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        assertFalse(pool.awaitTermination(1, TimeUnit.MILLISECONDS));
        assertFalse(pool.isTerminated());
        assertEquals(1, pool.submit(() -> 1).get());
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20, strategy = "random", seed = 1)
    public void poolKeptForAllIterations() throws Exception {
        if (Kept.fixed == null) {
            Kept.fixed = Executors.newFixedThreadPool(2);
        }
        Future<Integer> a = Kept.fixed.submit(() -> 1);
        Future<Integer> b = Kept.fixed.submit(() -> 2);
        assertEquals(3, a.get() + b.get());
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20, strategy = "random", seed = 1)
    public void poolKeptForAllIterationsScheduled() throws Exception {
        if (Kept.scheduled == null) {
            Kept.scheduled = Executors.newScheduledThreadPool(2);
        }
        Future<Integer> a = Kept.scheduled.schedule(() -> 1, 1, TimeUnit.MILLISECONDS);
        Future<Integer> b = Kept.scheduled.submit(() -> 2);
        assertEquals(3, a.get() + b.get());
    }
}
