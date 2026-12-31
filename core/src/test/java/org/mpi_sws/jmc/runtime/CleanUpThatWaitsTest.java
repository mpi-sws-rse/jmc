package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.util.concurrent.JmcExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcFuture;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/**
 * A thread waits for ever, and its clean-up code waits for another thread or task that waits for ever. The threads
 * are stopped one after the other, so the other one may still wait at that moment: the check has to end all the same.
 */
class CleanUpThatWaitsTest {
    private static final List<String> STRATEGIES = List.of(
            "trust", "trust-estimation", "wg-trust-estimation", "testor", "random", "pct", "fair-pct");

    @TempDir Path reports;
    private final AtomicInteger begun = new AtomicInteger();
    private final AtomicInteger ended = new AtomicInteger();

    @TestFactory
    Stream<DynamicTest> joinOfAThreadCreatedEarlier() {
        return rows(false, () -> twoThreads(1));
    }

    /** The other thread may have been stopped first: then it has ended, and the join returns. */
    @TestFactory
    Stream<DynamicTest> joinOfAThreadCreatedLater() {
        return rows(true, () -> twoThreads(0));
    }

    @TestFactory
    Stream<DynamicTest> getOfATaskCreatedEarlier() {
        return rows(false, this::taskThenThread);
    }

    private Stream<DynamicTest> rows(boolean mayReturn, JmcFunctionalTestTarget.Target program) {
        return STRATEGIES.stream().map(s -> DynamicTest.dynamicTest(s, () -> ends(s, mayReturn, program)));
    }

    private void ends(String strategy, boolean mayReturn, JmcFunctionalTestTarget.Target program) {
        begun.set(0);
        ended.set(0);
        JmcCheckerConfiguration.Builder config = new JmcCheckerConfiguration.Builder()
                .strategyType(strategy).numIterations(20).seed(1L).reportPath(reports.toString());
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> assertNull(new JmcModelChecker(config.build())
                .check(new JmcFunctionalTestTarget("cleanUpThatWaits", program)).getErrorMessage()));
        assertTrue(begun.get() > 0, "no clean-up has run");
        if (!mayReturn) {
            assertEquals(0, ended.get(), "a wait returned although its thread or task had not ended");
        }
    }

    private void twoThreads(int waits) {
        JmcReentrantLock lock = new JmcReentrantLock();
        lock.lock();
        JmcThread[] threads = new JmcThread[2];
        for (int i = 0; i < 2; i++) {
            int me = i;
            threads[i] = new JmcThread(() -> {
                try {
                    lock.lock();
                } finally {
                    if (me == waits) {
                        begun.incrementAndGet();
                        join(threads[1 - me]);
                        ended.incrementAndGet();
                    }
                }
            });
        }
        threads[0].start();
        threads[1].start();
    }

    private void taskThenThread() {
        JmcReentrantLock lock = new JmcReentrantLock();
        lock.lock();
        JmcFuture<?> task = new JmcExecutorService(1).submit(lock::lock);
        new JmcThread(() -> {
            try {
                lock.lock();
            } finally {
                begun.incrementAndGet();
                get(task);
                ended.incrementAndGet();
            }
        }).start();
    }

    private static void join(JmcThread thread) {
        try {
            thread.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void get(JmcFuture<?> task) {
        try {
            task.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }
}
