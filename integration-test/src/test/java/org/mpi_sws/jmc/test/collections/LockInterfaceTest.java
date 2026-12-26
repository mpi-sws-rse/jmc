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

    /** One execution takes the lock, the other finds it held. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void tryLockMayFail() throws InterruptedException {
        Lock lock = new ReentrantLock();
        boolean[] taken = new boolean[1];
        Thread holder =
                new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        });
        Thread trying =
                new Thread(
                        () -> {
                            taken[0] = lock.tryLock();
                            if (taken[0]) {
                                lock.unlock();
                            }
                        });
        holder.start();
        trying.start();
        holder.join();
        trying.join();
        Check.that(taken[0]);
    }
}
