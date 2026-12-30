package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.util.concurrent.JmcAtomicInteger;
import org.mpi_sws.jmc.api.util.concurrent.JmcExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * A task that JMC stops starts a thread in its clean-up code. The check ends, and a failure of the program is reported.
 */
class ThreadOfAStoppedTaskTest {

    private static final List<String> STRATEGIES = List.of("trust", "random", "pct");

    @TempDir Path reports;

    /** How often the clean-up code has run. A left-over thread of the check before can still raise it. */
    private final AtomicInteger cleanUps = new AtomicInteger();

    /**
     * Main keeps the lock for which the worker waits, so JMC ends the worker.
     *
     * @param inTheThread what the thread does that the worker starts then
     * @param fails whether main fails if the worker has come to the lock before main ends
     * @return how often the clean-up code of the worker has run
     */
    private int check(String strategy, Runnable inTheThread, boolean fails) {
        cleanUps.set(0);
        check(strategy, () -> {
            JmcReentrantLock lock = new JmcReentrantLock();
            JmcAtomicInteger there = new JmcAtomicInteger();
            lock.lock();
            new JmcThread(() -> {
                try {
                    there.set(1);
                    lock.lock();
                } finally {
                    cleanUps.incrementAndGet();
                    new JmcThread(inTheThread).start();
                }
            }).start();
            if (fails && there.get() == 1) {
                throw new AssertionError("the failure of main");
            }
        });
        return cleanUps.get();
    }

    /** The check of a program that does not fail; a deadlock is no failure for these strategies. */
    private void check(String strategy, JmcFunctionalTestTarget.Target program) {
        JmcCheckerConfiguration.Builder config = new JmcCheckerConfiguration.Builder()
                .strategyType(strategy).numIterations(50).seed(1L).reportPath(reports.toString());
        JmcModelCheckerReport report = assertTimeoutPreemptively(Duration.ofSeconds(60),
                () -> new JmcModelChecker(config.build()).check(new JmcFunctionalTestTarget("stopped", program)),
                strategy);
        assertNull(report.getErrorMessage(), strategy);
    }

    private static void tryALock() {
        new JmcReentrantLock().tryLock();
    }

    private void passes(Runnable inTheThread) {
        for (String strategy : STRATEGIES) {
            assertTrue(check(strategy, inTheThread, false) > 0, strategy + ": the clean-up code never ran");
        }
    }

    @Test
    void theThreadTriesALock() {
        passes(ThreadOfAStoppedTaskTest::tryALock);
    }

    /** It catches what ends it, and goes on. */
    @Test
    void theThreadGoesOnAfterItsStop() {
        passes(() -> {
            for (int i = 0; i < 3; i++) {
                try {
                    tryALock();
                } catch (Throwable e) {
                    // As a program with a catch block that is too wide.
                }
            }
        });
    }

    /** The start of another thread ends it. That was so before, too. */
    @Test
    void theThreadCannotStartAnother() {
        AtomicInteger others = new AtomicInteger();
        passes(() -> new JmcThread(others::incrementAndGet).start());
        assertEquals(0, others.get());
    }

    /** The worker of a pool is stopped while another task waits for it. The check ended before the change, too. */
    @Test
    void aTaskWaitsInThePool() {
        for (String strategy : STRATEGIES) {
            cleanUps.set(0);
            check(strategy, () -> {
                JmcReentrantLock lock = new JmcReentrantLock();
                lock.lock();
                JmcExecutorService pool = new JmcExecutorService(1);
                pool.submit(() -> {
                    try {
                        lock.lock();
                    } finally {
                        cleanUps.incrementAndGet();
                    }
                });
                pool.submit(ThreadOfAStoppedTaskTest::tryALock);
            });
            assertTrue(cleanUps.get() > 0, strategy + ": the clean-up code never ran");
        }
    }

    @Test
    void aFailureOfTheProgramIsReported() {
        for (String strategy : STRATEGIES) {
            Throwable failure = assertThrows(Throwable.class,
                    () -> check(strategy, ThreadOfAStoppedTaskTest::tryALock, true));
            assertTrue(String.valueOf(failure.getMessage()).contains("the failure of main"), strategy + ": " + failure);
            if (strategy.equals("trust")) {
                // With the others the thread of the worker ends by itself after the execution, perhaps later than this.
                assertTrue(cleanUps.get() > 0, "the clean-up code never ran");
            }
        }
    }

    /** Main waits for a worker that waits for ever, so main is stopped too. */
    @Test
    void mainStartsAThreadWhenItIsStopped() {
        for (String strategy : STRATEGIES) {
            cleanUps.set(0);
            check(strategy, () -> {
                JmcReentrantLock lock = new JmcReentrantLock();
                lock.lock();
                JmcThread worker = new JmcThread(lock::lock);
                worker.start();
                try {
                    worker.join1();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                } finally {
                    cleanUps.incrementAndGet();
                    new JmcThread(ThreadOfAStoppedTaskTest::tryALock).start();
                }
            });
            assertTrue(cleanUps.get() > 0, strategy);
        }
    }
}
