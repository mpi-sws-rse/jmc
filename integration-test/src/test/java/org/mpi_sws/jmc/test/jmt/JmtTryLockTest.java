package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Tests of the strategy {@code jmt} on programs with {@code tryLock}: the number of executions
 * and the values read in them.
 *
 * <p>An attempt locks the monitor if no other thread holds it, and fails otherwise. A failed
 * attempt is an event of its thread that lies between a lock of the monitor by another thread
 * and the matching unlock; it adds no happens-before edge, and
 * executions that differ only in its position are the same. The expected numbers are derived
 * by hand from this definition. The values are stored in array elements; their accesses are
 * ordered by happens-before and add no execution.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtTryLockTest {

    /** One plain location. */
    static class Plain {
        int x;
    }

    /**
     * A block and an attempt in two threads: the attempt locks before or after the block (two
     * executions), or fails inside the block, although the block is empty.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(3)
    public void attemptBesideBlock() {
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    lock.lock();
                    lock.unlock();
                },
                () -> {
                    if (lock.tryLock()) {
                        out[0] = 1;
                        lock.unlock();
                    } else {
                        out[0] = 2;
                    }
                });
        assertTrue(out[0] == 1 || out[0] == 2);
    }

    /** The thread of the attempt starts after the unlock: the attempt cannot fail. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void attemptAfterBlock() {
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[1];
        lock.lock();
        lock.unlock();
        JmtLitmus.run(
                () -> {
                    if (lock.tryLock()) {
                        out[0] = 1;
                        lock.unlock();
                    } else {
                        out[0] = 2;
                    }
                });
        assertEquals(1, out[0]);
    }

    /** The thread of the attempt starts and ends inside the block: the attempt fails. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void attemptInsideBlock() {
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[1];
        lock.lock();
        JmtLitmus.run(
                () -> {
                    if (lock.tryLock()) {
                        out[0] = 1;
                        lock.unlock();
                    } else {
                        out[0] = 2;
                    }
                });
        lock.unlock();
        assertEquals(2, out[0]);
    }

    /** The thread that holds the lock attempts it again: the attempt locks it. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void attemptByHolder() {
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[2];
        Runnable body =
                () -> {
                    lock.lock();
                    if (lock.tryLock()) {
                        lock.unlock();
                    } else {
                        out[0] = 1;
                    }
                    lock.unlock();
                };
        JmtLitmus.run(body, body);
        assertEquals(0, out[0]);
    }

    /**
     * Two attempts: both lock, in two orders, or one fails inside the block of the other. Both
     * cannot fail, since a thread whose attempt fails has no block.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void twoAttempts() {
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    if (lock.tryLock()) {
                        out[0] = 1;
                        lock.unlock();
                    }
                },
                () -> {
                    if (lock.tryLock()) {
                        out[1] = 1;
                        lock.unlock();
                    }
                });
        assertTrue(out[0] + out[1] >= 1);
    }

    /**
     * A failed attempt gives no happens-before edge. The reader locks before the writer and
     * reads 0 (the read happens before the write); or it locks after the writer and reads 1;
     * or its attempt fails inside the block of the writer and it reads 0 or, in a data race, 1.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void failedAttemptDoesNotOrder() {
        Plain m = new Plain();
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    lock.lock();
                    m.x = 1;
                    lock.unlock();
                },
                () -> {
                    if (lock.tryLock()) {
                        out[0] = m.x;
                        lock.unlock();
                    } else {
                        out[1] = 1;
                        out[0] = m.x;
                    }
                });
        assertTrue(out[0] == 0 || out[0] == 1);
    }

    /**
     * Two blocks of one thread, a write between them, and an attempt of another thread. The
     * attempt locks before the blocks (the read happens before the write: 0), between them (a
     * data race: 0 or 1) or after them (1); or it fails, and the read is in a data race (0 or
     * 1). A failure inside the first block and one inside the second are the same execution.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(6)
    public void attemptBesideTwoBlocks() {
        Plain m = new Plain();
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    lock.lock();
                    lock.unlock();
                    m.x = 1;
                    lock.lock();
                    lock.unlock();
                },
                () -> {
                    if (lock.tryLock()) {
                        out[0] = m.x;
                        lock.unlock();
                    } else {
                        out[0] = m.x;
                    }
                });
        assertTrue(out[0] == 0 || out[0] == 1);
    }
}
