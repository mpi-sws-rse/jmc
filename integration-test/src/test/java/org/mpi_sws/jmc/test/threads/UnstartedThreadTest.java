package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/**
 * The program makes a thread and never starts it, or a task waits for a worker of a pool that never comes. An
 * execution in which the other threads wait for each other for ever still ends.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class UnstartedThreadTest {

    /** Runs again before each later execution. */
    private static class InAnInitializer {
        static final Thread MADE = new Thread(() -> {});
    }

    private int count;

    @ParameterizedTest
    @CsvSource({
        "random, none", "random, made", "random, given to a pool", "random, started",
        "random, initializer", "random, waits", "random, queued", "random, queued with a delay",
        "random, queued thread", "random, waits for itself", "pct, none", "pct, made",
        "pct, given to a pool", "pct, started", "pct, initializer", "pct, waits",
        "pct, queued", "pct, queued with a delay", "pct, queued thread", "pct, waits for itself",
        "random, size 0", "pct, size 0", "trust, none", "trust, made", "trust, initializer"
    })
    void theCheckEnds(String strategy, String how) throws Exception {
        // The second check runs the initializer again before its program begins.
        for (int i = 0; i < 2; i++) {
            int[] ends = new int[1];
            new JmcModelChecker(
                            new JmcCheckerConfiguration.Builder()
                                    .strategyType(strategy)
                                    .numIterations(60)
                                    .seed(1L)
                                    .reportPath("build/test-results/jmc-report")
                                    .build())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "unstarted",
                                    () -> {
                                        run(how);
                                        ends[0]++;
                                    }));
            assertTrue(ends[0] > 0 || how.startsWith("waits"), "no execution came to its end");
            if (!strategy.equals("trust")) {
                assertTrue(ends[0] < 60, "no execution had a deadlock");
            }
        }
    }

    private void run(String how) {
        switch (how) {
            case "made" -> new Thread(() -> {});
            case "initializer" -> InAnInitializer.MADE.isInterrupted();
            case "started" -> {
                Thread thread = new Thread(() -> {});
                thread.start();
                join(thread);
            }
            case "given to a pool" -> {
                ExecutorService pool = Executors.newFixedThreadPool(1);
                pool.execute(new Thread(() -> count++));
                pool.shutdown();
                try {
                    pool.awaitTermination(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            case "queued", "queued thread", "queued with a delay" -> {
                queued(how);
                return;
            }
            case "size 0" -> get(Executors.newScheduledThreadPool(0).submit(() -> count++));
            case "waits for itself" -> {
                ExecutorService pool = Executors.newFixedThreadPool(1);
                get(pool.submit(() -> get(pool.submit(() -> {}))));
            }
            case "waits" -> {
                new Thread(() -> {});
                Object nobody = new Object();
                synchronized (nobody) {
                    try {
                        nobody.wait();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            default -> {}
        }
        Object a = new Object();
        Object b = new Object();
        Thread t = new Thread(() -> lockBoth(a, b));
        t.start();
        lockBoth(b, a);
        join(t);
    }

    /** The one worker of the pool can wait for main for ever, with another task in its queue. */
    private void queued(String how) {
        Object a = new Object();
        Object b = new Object();
        ExecutorService pool =
                how.equals("queued with a delay")
                        ? Executors.newScheduledThreadPool(1)
                        : Executors.newFixedThreadPool(1);
        Future<?> first = pool.submit(() -> lockBoth(a, b));
        Future<?> second = pool.submit(how.equals("queued thread") ? new Thread(() -> count++) : () -> count++);
        lockBoth(b, a);
        get(first);
        get(second);
    }

    private static void get(Future<?> future) {
        try {
            future.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void lockBoth(Object first, Object second) {
        synchronized (first) {
            count++;
            synchronized (second) {
                count++;
            }
        }
    }
}
