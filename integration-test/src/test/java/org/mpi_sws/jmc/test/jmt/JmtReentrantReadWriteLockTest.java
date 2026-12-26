package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Tests of the strategy {@code jmt} on a {@link ReentrantReadWriteLock}. The data are plain fields,
 * so a missing synchronization edge would show as a stale value.
 *
 * <p>The expected numbers of executions are counted by hand. For this strategy executions also
 * differ in the total order of the lock acquisitions, those of different locks included. A reader
 * locks its entry and its stay. A writer locks the gate, the entries of the tasks 1, 2, 3 and so
 * on, and then all stays; the main thread is task 1.
 */
public class JmtReentrantReadWriteLockTest {

    private static class Data {
        int a;
        int b;
    }

    /**
     * The reader sees both changes of the writer or none. It is task 2. Before the writer has its
     * entry, its two locks fall anywhere among those of the gate and of entry 1: 4 over 2, 6
     * orders. Or it comes after the writer's section.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(7)
    public void readerAndWriter() {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Data data = new Data();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    lock.readLock().lock();
                    out[0] = data.a;
                    out[1] = data.b;
                    lock.readLock().unlock();
                },
                () -> {
                    lock.writeLock().lock();
                    data.a = 1;
                    data.b = 1;
                    lock.writeLock().unlock();
                });
        assertEquals(out[0], out[1]);
    }

    /**
     * The readers are the tasks 2 and 3. Both after the section: 4 over 2, 6 orders of their locks.
     * Only task 2 before it: 6 places as above. Only task 3 before it: its two locks among those of
     * the gate and the entries 1 and 2, 5 over 2, 10. Both before it: the locks of task 2 at 6
     * places among the gate and entry 1, followed by entry 2, and those of task 3 among these 5,
     * 7 over 2, 21: 126. The sum is 148.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(148)
    public void twoReadersAndWriter() {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Runnable read =
                () -> {
                    lock.readLock().lock();
                    lock.readLock().unlock();
                };
        JmtLitmus.run(
                read,
                read,
                () -> {
                    lock.writeLock().lock();
                    lock.writeLock().unlock();
                });
    }

    /** No update is lost. The writers are ordered by the gate. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(2)
    public void twoWriters() {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Data data = new Data();
        Runnable increment =
                () -> {
                    lock.writeLock().lock();
                    data.a++;
                    lock.writeLock().unlock();
                };
        JmtLitmus.run(increment, increment);
        assertEquals(2, data.a);
    }

    /**
     * A reader waits for a second reader, which cannot come in once a writer is waiting for the
     * first: a deadlock that needs the waiting writer. The strategy {@code jmt-blocked} counts the
     * executions that end so like all others. There are 6 of them, one for each place of the first
     * reader's locks before entry 2. The other 142 are those of two readers and a writer without
     * these 6.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 100000)
    @JmcExpectExecutions(148)
    public void readerBehindWaitingWriter() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Thread[] second = new Thread[1];
        Thread first =
                new Thread(
                        () -> {
                            lock.readLock().lock();
                            try {
                                second[0].join();
                            } catch (InterruptedException e) {
                                throw new AssertionError(e);
                            }
                            lock.readLock().unlock();
                        });
        second[0] =
                new Thread(
                        () -> {
                            lock.readLock().lock();
                            lock.readLock().unlock();
                        });
        Thread writer =
                new Thread(
                        () -> {
                            lock.writeLock().lock();
                            lock.writeLock().unlock();
                        });
        first.start();
        second[0].start();
        writer.start();
        first.join();
        second[0].join();
        writer.join();
    }

    /** A ninth task makes its slot under the gate, which this strategy would take as an order. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(1)
    public void lateReaderIsRefused() {
        for (int i = 0; i < 7; i++) {
            JmtLitmus.run(() -> {});
        }
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        String[] found = new String[1];
        JmtLitmus.run(
                () -> {
                    try {
                        lock.readLock().lock();
                    } catch (RuntimeException e) {
                        found[0] = e.getMessage();
                    }
                });
        assertEquals(
                "JMC does not support ReentrantReadWriteLock with more than 8 tasks under jmt",
                found[0]);
    }
}
