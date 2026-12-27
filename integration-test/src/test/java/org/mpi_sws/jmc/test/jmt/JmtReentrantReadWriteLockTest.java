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
 * differ in the total order of the lock acquisitions, those of different locks included. A writer
 * locks the gate and then the slots of the tasks 1, 2, 3 and so on; the main thread is task 1.
 */
public class JmtReentrantReadWriteLockTest {

    private static class Data {
        int a;
        int b;
    }

    /**
     * The reader sees both changes of the writer or none. It is task 2: it locks before the gate,
     * slot 1 or slot 2 is locked, or after the writer's section.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(4)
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
     * The readers are the tasks 2 and 3, with 3 and 4 places before the writer has their slots. Both
     * lock there: 3 * 4 pairs of places, 3 of them the same place with 2 orders, so 15. One of them
     * locks there: 3 + 4. Both lock after the section: 2 orders.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(24)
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
}
