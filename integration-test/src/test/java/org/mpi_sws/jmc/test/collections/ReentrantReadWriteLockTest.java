package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * Threads that use a {@link ReentrantReadWriteLock}. The expected numbers of executions are counted
 * by hand: the orders of the writers, times the places of each reader among them. Readers have no
 * order.
 */
public class ReentrantReadWriteLockTest {

    /** Separate, because an assert statement gives its class a static initializer. */
    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    /** Shared data without any protection of its own. */
    private static class Data {
        int a;
        int b;
    }

    private static void run(Runnable... bodies) throws InterruptedException {
        List<Thread> threads = new ArrayList<>();
        for (Runnable body : bodies) {
            threads.add(new Thread(body));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
    }

    private static void with(Lock lock, Runnable body) {
        lock.lock();
        try {
            body.run();
        } finally {
            lock.unlock();
        }
    }

    private static void nothing() {}

    /** Readers are independent. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void threeReaders() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Runnable read = () -> with(lock.readLock(), ReentrantReadWriteLockTest::nothing);
        run(read, read, read);
    }

    /** The reader runs before or after the writer. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void readerAndWriter() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        run(
                () -> with(lock.readLock(), ReentrantReadWriteLockTest::nothing),
                () -> with(lock.writeLock(), ReentrantReadWriteLockTest::nothing));
    }

    /** 3! orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void threeWriters() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
        Runnable write = () -> with(lock.writeLock(), ReentrantReadWriteLockTest::nothing);
        run(write, write, write);
    }

    /** Each reader runs before or after the writer: 2 * 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void twoReadersAndWriter() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Runnable read = () -> with(lock.readLock(), ReentrantReadWriteLockTest::nothing);
        run(read, read, () -> with(lock.writeLock(), ReentrantReadWriteLockTest::nothing));
    }

    /** 2 orders of the writers, 3 places of the reader. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void readerAndTwoWriters() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Runnable write = () -> with(lock.writeLock(), ReentrantReadWriteLockTest::nothing);
        run(() -> with(lock.readLock(), ReentrantReadWriteLockTest::nothing), write, write);
    }

    /** Two sections of one reader, in this order, before or after the writer: 3 places. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(3)
    public void readerTwiceAndWriter() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        run(
                () -> {
                    with(lock.readLock(), ReentrantReadWriteLockTest::nothing);
                    with(lock.readLock(), ReentrantReadWriteLockTest::nothing);
                },
                () -> with(lock.writeLock(), ReentrantReadWriteLockTest::nothing));
    }

    /** The reader never sees one half of the writer's change. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void writerExcludesReader() throws InterruptedException {
        ReadWriteLock lock = new ReentrantReadWriteLock();
        Data data = new Data();
        run(
                () -> with(lock.readLock(), () -> Check.that(data.a == data.b)),
                () ->
                        with(
                                lock.writeLock(),
                                () -> {
                                    data.a++;
                                    data.b++;
                                }));
    }

    /** No update under the write lock is lost. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void writerExcludesWriter() throws InterruptedException {
        ReadWriteLock lock = new ReentrantReadWriteLock();
        Data data = new Data();
        Runnable increment = () -> with(lock.writeLock(), () -> data.a++);
        run(increment, increment);
        Check.that(data.a == 2);
    }

    /** Two threads can hold the read lock at the same time: an update under it can be lost. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readersOverlap() throws InterruptedException {
        ReadWriteLock lock = new ReentrantReadWriteLock();
        Data data = new Data();
        Runnable increment = () -> with(lock.readLock(), () -> data.a++);
        run(increment, increment);
        Check.that(data.a == 2);
    }

    /** The same with the strategy that draws at random. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 1000, seed = 1)
    @JmcExpectAssertionFailure
    public void readersOverlapRandom() throws InterruptedException {
        readersOverlap();
    }

    /** The same mutual exclusion under the strategy that draws at random. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 300, seed = 1)
    public void writerExcludesReaderRandom() throws InterruptedException {
        writerExcludesReader();
    }

    /**
     * A writer that keeps the read lock. The other writer runs before the first or after the end of
     * the section under the read lock, and never between.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void downgradeAndWriter() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Data data = new Data();
        run(
                () -> {
                    lock.writeLock().lock();
                    data.a++;
                    int seen = data.a;
                    lock.readLock().lock();
                    lock.writeLock().unlock();
                    Check.that(data.a == seen);
                    lock.readLock().unlock();
                },
                () -> with(lock.writeLock(), () -> data.a++));
    }

    /** After the downgrade another reader can enter: it is before or after the write section. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void downgradeAndReader() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        run(
                () -> {
                    lock.writeLock().lock();
                    lock.readLock().lock();
                    lock.writeLock().unlock();
                    lock.readLock().unlock();
                },
                () -> with(lock.readLock(), ReentrantReadWriteLockTest::nothing));
    }

    /** Nested locks of one thread are one section each. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void reentrance() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Data data = new Data();
        run(
                () ->
                        with(
                                lock.readLock(),
                                () -> {
                                    int seen = data.a;
                                    with(lock.readLock(), () -> Check.that(data.a == seen));
                                    Check.that(lock.getReadHoldCount() == 1);
                                    Check.that(data.a == seen);
                                }),
                () ->
                        with(
                                lock.writeLock(),
                                () -> {
                                    data.a++;
                                    with(lock.writeLock(), () -> data.a++);
                                    Check.that(lock.isWriteLockedByCurrentThread());
                                    data.a++;
                                }));
    }

    /** Starts enough threads that the next ones have no slot from the start. */
    private static void useUpFixedSlots() throws InterruptedException {
        for (int i = 0; i < 8; i++) {
            run(ReentrantReadWriteLockTest::nothing);
        }
    }

    /**
     * Late threads: the writer is before or after the reader. The reader makes its slot under the
     * gate, so this order is that of the gate, too.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void lateReaderAndWriter() throws InterruptedException {
        useUpFixedSlots();
        writerExcludesReader();
    }

    /** Late readers can hold the lock at the same time, too. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void lateReadersOverlap() throws InterruptedException {
        useUpFixedSlots();
        readersOverlap();
    }

    /** Late readers are ordered by the gate: 2 executions, although one would be enough. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void lateReaders() throws InterruptedException {
        useUpFixedSlots();
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Runnable read = () -> with(lock.readLock(), ReentrantReadWriteLockTest::nothing);
        run(read, read);
    }

    /** A late writer that downgrades still keeps other writers out. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void lateDowngradeAndWriter() throws InterruptedException {
        useUpFixedSlots();
        downgradeAndWriter();
    }

    private static class MyLock extends ReentrantReadWriteLock {
        MyLock() {
            super(true);
        }
    }

    /** A class of the program that extends the lock, and a constructor reference. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void subclassAndConstructorReference() throws InterruptedException {
        ReentrantReadWriteLock first = new MyLock();
        Supplier<ReadWriteLock> make = ReentrantReadWriteLock::new;
        ReadWriteLock second = make.get();
        run(
                () -> {
                    with(first.readLock(), ReentrantReadWriteLockTest::nothing);
                    with(second.writeLock(), ReentrantReadWriteLockTest::nothing);
                },
                () -> with(first.writeLock(), ReentrantReadWriteLockTest::nothing),
                () -> with(second.readLock(), ReentrantReadWriteLockTest::nothing));
    }

    private static void fails(Runnable call, String message) {
        String found = "no exception";
        try {
            call.run();
        } catch (RuntimeException e) {
            found = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        if (!found.contains(message)) {
            throw new AssertionError(found);
        }
    }

    /** Unlocking without having locked is the program's error; the others JMC does not support. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void errors() {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        fails(() -> lock.readLock().unlock(), "IllegalMonitorStateException");
        fails(() -> lock.writeLock().unlock(), "IllegalMonitorStateException");
        fails(() -> lock.readLock().tryLock(), "JMC does not support");
        fails(() -> lock.writeLock().tryLock(), "JMC does not support");
        fails(() -> lock.writeLock().newCondition(), "JMC does not support");
        fails(() -> lock.isWriteLocked(), "JMC does not support");
        lock.readLock().lock();
        fails(() -> lock.writeLock().lock(), "would wait for itself forever");
    }
}
