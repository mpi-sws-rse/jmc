package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * Programs whose main thread ends, or is ended by an assumption, before the other threads. The JVM
 * runs the other threads to their end; trust must explore their executions as if main had joined
 * them. The expected numbers are those of the same program with a join, derived by hand. The policy
 * FIFO runs main to its end before the other threads; the policies LIFO and RANDOM need not.
 */
public class TrustTasksAfterMainTest {

    /** The thread reads 0 or 1. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(2)
    public void readOfAnUnjoinedThread() {
        AtomicInteger x = new AtomicInteger(0);
        new Thread(() -> x.get()).start();
        x.set(1);
    }

    /** Main ends without another event after the start; two threads read, one writes: 2 x 2. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(4)
    public void threeUnjoinedThreads() {
        AtomicInteger x = new AtomicInteger(0);
        new Thread(() -> x.get()).start();
        new Thread(() -> x.get()).start();
        new Thread(() -> x.set(1)).start();
    }

    /** A thread that an unjoined thread starts. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(2)
    public void threadStartedByAnUnjoinedThread() {
        AtomicInteger x = new AtomicInteger(0);
        new Thread(() -> {
            new Thread(() -> x.get()).start();
            x.set(1);
        }).start();
    }

    /** The task of a pool that is never shut down; its idle worker does not keep the execution. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(2)
    public void poolTaskNobodyWaitsFor() {
        AtomicInteger x = new AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> x.get());
        x.set(1);
    }

    /** Main and the thread take one lock, in either order. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(2)
    public void lockOfAnUnjoinedThread() {
        ReentrantLock lock = new ReentrantLock();
        new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        })
                .start();
        lock.lock();
        lock.unlock();
    }

    /** The assertion of main fails only if the thread takes the lock first. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void failureIfAnUnjoinedThreadIsFirst() {
        ReentrantLock lock = new ReentrantLock();
        int[] first = new int[1];
        new Thread(
                        () -> {
                            lock.lock();
                            first[0] = 1;
                            lock.unlock();
                        })
                .start();
        lock.lock();
        int seen = first[0];
        lock.unlock();
        assertTrue(seen == 0, "the thread was first");
    }

    /** The same with the policy LIFO. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.LIFO)
    @JmcExpectExecutions(2)
    public void lockOfAnUnjoinedThreadLifo() {
        ReentrantLock lock = new ReentrantLock();
        new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        })
                .start();
        lock.lock();
        lock.unlock();
    }

    /** The same with the policy RANDOM. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.RANDOM)
    @JmcExpectExecutions(2)
    public void lockOfAnUnjoinedThreadRandom() {
        ReentrantLock lock = new ReentrantLock();
        new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        })
                .start();
        lock.lock();
        lock.unlock();
    }

    /** The same with the policy LIFO. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.LIFO)
    @JmcExpectAssertionFailure
    public void failureIfAnUnjoinedThreadIsFirstLifo() {
        ReentrantLock lock = new ReentrantLock();
        int[] first = new int[1];
        new Thread(
                        () -> {
                            lock.lock();
                            first[0] = 1;
                            lock.unlock();
                        })
                .start();
        lock.lock();
        int seen = first[0];
        lock.unlock();
        assertTrue(seen == 0, "the thread was first");
    }

    /** The same with the policy RANDOM. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.RANDOM)
    @JmcExpectAssertionFailure
    public void failureIfAnUnjoinedThreadIsFirstRandom() {
        ReentrantLock lock = new ReentrantLock();
        int[] first = new int[1];
        new Thread(
                        () -> {
                            lock.lock();
                            first[0] = 1;
                            lock.unlock();
                        })
                .start();
        lock.lock();
        int seen = first[0];
        lock.unlock();
        assertTrue(seen == 0, "the thread was first");
    }

    /** Main reads 0 and is ended by the assumption; the write of the thread gives the read of 1. */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void mainEndedByAnAssumption() {
        AtomicInteger x = new AtomicInteger(0);
        new Thread(() -> x.set(1)).start();
        JmcAssume.assume(x.get() == 1);
        assertTrue(false, "reached when main reads 1");
    }

    /**
     * Two threads write 1; main reads one of three writes, for each of the two orders of the writes.
     * The two executions in which main reads the 0 are blocked.
     */
    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(4)
    public void assumptionOfMainWithTwoWriters() {
        AtomicInteger x = new AtomicInteger(0);
        new Thread(() -> x.set(1)).start();
        new Thread(() -> x.set(1)).start();
        JmcAssume.assume(x.get() == 1);
    }
}
