package org.mpi_sws.jmc.test.collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * A read-write lock that all executions of a check use. What it keeps for the threads of one
 * execution must not be there in the next.
 */
public class KeptLockTest {

    /** The constant of an interface is made once, not for each execution. */
    private interface Kept {
        ReentrantReadWriteLock LOCK = new ReentrantReadWriteLock();
    }

    private static class Shared {
        int x;
        int seen;
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Main writes while a thread that another thread has made reads. */
    private static int readerOfAThread(ReentrantReadWriteLock lock) {
        Shared s = new Shared();
        Thread maker =
                new Thread(
                        () -> {
                            Thread reader =
                                    new Thread(
                                            () -> {
                                                lock.readLock().lock();
                                                s.seen = s.x;
                                                lock.readLock().unlock();
                                            });
                            reader.start();
                            join(reader);
                        });
        maker.start();
        lock.writeLock().lock();
        s.x = 1;
        lock.writeLock().unlock();
        join(maker);
        return s.seen;
    }

    private static String check(
            String strategy, String policy, Supplier<ReentrantReadWriteLock> lock)
            throws JmcCheckerException {
        Set<Integer> seen = new TreeSet<>();
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.valueOf(policy))
                                        .numIterations(2000)
                                        .seed(1L)
                                        .reportPath("build/test-results/kept-lock")
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "kept lock", () -> seen.add(readerOfAThread(lock.get()))));
        return seen + " in " + report.getTotalIterations() + " executions, blocked " + report.getBlockedIterations();
    }

    @ParameterizedTest
    @ValueSource(strings = {"FIFO", "LIFO", "RANDOM"})
    void sameExecutionsAsANewLock(String policy) throws Exception {
        assumeFalse(
                "on".equals(System.getProperty("jmc.managedStatics")),
                "such a constant is then refused under trust");
        // The lock is made here: under trust its creation would be in the first execution only.
        assertEquals("[0, 1]", check("random", "RANDOM", () -> Kept.LOCK).substring(0, 6));
        String expected = check("trust", policy, ReentrantReadWriteLock::new);
        assertEquals("[0, 1]", expected.substring(0, 6));
        assertEquals(expected, check("trust", policy, () -> Kept.LOCK));
        assertEquals(expected, check("trust", policy, () -> Kept.LOCK));
    }
}
