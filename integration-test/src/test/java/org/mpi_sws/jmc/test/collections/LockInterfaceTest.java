package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Locks that a program holds as {@link Lock}. */
public class LockInterfaceTest {

    private static class Counter {
        private final Lock lock;
        private int value;

        Counter(Lock lock) {
            this.lock = lock;
        }

        void increment() {
            lock.lock();
            try {
                value++;
            } finally {
                lock.unlock();
            }
        }
    }

    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    private static void twoIncrements(Lock lock) throws InterruptedException {
        Counter counter = new Counter(lock);
        Thread a = new Thread(counter::increment);
        Thread b = new Thread(counter::increment);
        a.start();
        b.start();
        a.join();
        b.join();
        Check.that(counter.value == 2);
    }

    /** The two orders of the critical sections. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void reentrantLock() throws InterruptedException {
        twoIncrements(new ReentrantLock());
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 200, seed = 1)
    public void reentrantLockRandom() throws InterruptedException {
        twoIncrements(new ReentrantLock());
    }

    /** Readers do not exclude each other, so an increment is lost. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readLock() throws InterruptedException {
        twoIncrements(new ReentrantReadWriteLock().readLock());
    }

    /** Whether an attempt to lock succeeds while another thread locks and unlocks. */
    private static boolean attempt() throws InterruptedException {
        Lock lock = new ReentrantLock();
        String[] answer = new String[1];
        Thread holder =
                new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        });
        Thread trying =
                new Thread(
                        () -> {
                            boolean taken = lock.tryLock();
                            answer[0] = taken ? "taken" : "held";
                            if (taken) {
                                lock.unlock();
                            }
                        });
        holder.start();
        trying.start();
        holder.join();
        trying.join();
        if (answer[0] == null) {
            throw new IllegalStateException("no answer");
        }
        return answer[0].equals("taken");
    }

    /** Some execution finds the lock held; an attempt without an answer is another error. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 200, seed = 1)
    @JmcExpectAssertionFailure
    public void tryLockFindsTheLockHeld() throws InterruptedException {
        Check.that(attempt());
    }

    /** Some execution takes the lock. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 200, seed = 1)
    @JmcExpectAssertionFailure
    public void tryLockTakesTheLock() throws InterruptedException {
        Check.that(!attempt());
    }
}
