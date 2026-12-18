package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Tests of the strategy {@code jmt} on programs with monitors: the number of executions the
 * Java memory model allows (JLS §17.4.8) and the values read in them.
 *
 * <p>An execution orders the locks of monitors and the accesses to volatile fields; the unlock
 * of a monitor happens before every later lock of it. The expected numbers are those of an
 * exhaustive search for justifications on the same programs. The values read are stored in
 * array elements; their accesses are ordered by happens-before and add no execution.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtMonitorTest {

    /** Two plain locations. */
    static class Plain {
        int x;
        int y;
    }

    /** One volatile location. */
    static class Volatile {
        volatile int v;
    }

    /** A counter with synchronized methods. */
    static class Counter {
        private int value;

        synchronized int increment() {
            int old = value;
            value = old + 1;
            return old;
        }
    }

    /** Two increments under one monitor: the second reads the write of the first. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void lockedIncrements() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    synchronized (lock) {
                        out[0] = m.x;
                        m.x = out[0] + 1;
                    }
                },
                () -> {
                    synchronized (lock) {
                        out[1] = m.x;
                        m.x = out[1] + 1;
                    }
                });
        assertEquals(1, out[0] + out[1]);
    }

    /** The same with synchronized methods. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void synchronizedMethods() {
        Counter c = new Counter();
        int[] out = new int[2];
        JmtLitmus.run(() -> out[0] = c.increment(), () -> out[1] = c.increment());
        assertEquals(1, out[0] + out[1]);
    }

    /** The same with a lock object of the library. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void reentrantLock() {
        Plain m = new Plain();
        ReentrantLock lock = new ReentrantLock();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    lock.lock();
                    out[0] = m.x;
                    m.x = out[0] + 1;
                    lock.unlock();
                },
                () -> {
                    lock.lock();
                    out[1] = m.x;
                    m.x = out[1] + 1;
                    lock.unlock();
                });
        assertEquals(1, out[0] + out[1]);
    }

    /** A reader inside the monitor sees both writes of the other block or none. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void lockedReader() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    synchronized (lock) {
                        m.x = 1;
                        m.y = 1;
                    }
                },
                () -> {
                    synchronized (lock) {
                        out[0] = m.x;
                        out[1] = m.y;
                    }
                });
        assertEquals(out[0], out[1]);
    }

    /** A reader outside the monitor races with the writes: all four combinations. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void unlockedReader() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    synchronized (lock) {
                        m.x = 1;
                        m.y = 1;
                    }
                },
                () -> {
                    out[0] = m.x;
                    out[1] = m.y;
                });
        assertTrue(out[0] == 0 || out[0] == 1);
    }

    /** The reader sees a different value outside the monitor in some execution. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectAssertionFailure
    public void unlockedReaderSeesOneWrite() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    synchronized (lock) {
                        m.x = 1;
                        m.y = 1;
                    }
                },
                () -> {
                    out[0] = m.x;
                    out[1] = m.y;
                });
        assertEquals(out[0], out[1]);
    }

    /** A block the holder enters again gives a lock that is not ordered. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void reentrantBlock() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    synchronized (lock) {
                        synchronized (lock) {
                            m.x = 1;
                        }
                        m.y = 1;
                    }
                },
                () -> {
                    synchronized (lock) {
                        out[0] = m.x + m.y;
                    }
                });
        assertTrue(out[0] == 0 || out[0] == 2);
    }

    /**
     * A block the holder enters again only if it read 0: the runs with and without it have
     * different events of the first thread on the monitor.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(5)
    public void conditionalReentrantBlock() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    out[0] = m.x;
                    synchronized (lock) {
                        if (out[0] == 0) {
                            synchronized (lock) {
                            }
                        }
                        m.y = 1;
                    }
                },
                () -> {
                    synchronized (lock) {
                    }
                    out[1] = m.y;
                    m.x = out[1];
                });
    }

    /**
     * The second lock of the first thread is ordered in the runs that read 0 and is a lock of
     * the holder in the runs that read 1.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void secondLockOrderedOrOfTheHolder() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    out[0] = m.x;
                    if (out[0] == 0) {
                        synchronized (lock) {
                        }
                        synchronized (lock) {
                        }
                    } else {
                        synchronized (lock) {
                            synchronized (lock) {
                            }
                        }
                    }
                },
                () -> {
                    synchronized (lock) {
                        m.x = 1;
                    }
                });
    }

    /** Two monitors, nested in the same order in both threads. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void nestedMonitors() {
        Plain m = new Plain();
        Object first = new Object();
        Object second = new Object();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    synchronized (first) {
                        synchronized (second) {
                            m.x = 1;
                        }
                    }
                },
                () -> {
                    synchronized (first) {
                        synchronized (second) {
                            out[0] = m.x;
                        }
                    }
                });
        assertTrue(out[0] == 0 || out[0] == 1);
    }

    /** A volatile field accessed inside a monitor: the two orders of the blocks. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void volatileInsideMonitor() {
        Volatile m = new Volatile();
        Object lock = new Object();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    synchronized (lock) {
                        m.v = 1;
                    }
                },
                () -> {
                    synchronized (lock) {
                        out[0] = m.v;
                    }
                });
        assertTrue(out[0] == 0 || out[0] == 1);
    }

    /**
     * {@code sync {}; v = 1} and {@code r = v; sync {}}: the locks and the volatile accesses
     * are ordered together, in six ways.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(6)
    public void locksAndVolatileAccesses() {
        Volatile m = new Volatile();
        Object lock = new Object();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    synchronized (lock) {
                    }
                    m.v = 1;
                },
                () -> {
                    out[0] = m.v;
                    synchronized (lock) {
                    }
                });
        assertTrue(out[0] == 0 || out[0] == 1);
    }

    /**
     * {@code x = 1; sync {}} and {@code sync {}; r = x}: if the first block comes first, the
     * read happens after the write and reads it; otherwise it races with it.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(3)
    public void writeHandedOverByMonitor() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    synchronized (lock) {
                    }
                },
                () -> {
                    synchronized (lock) {
                    }
                    out[0] = m.x;
                });
        assertTrue(out[0] == 0 || out[0] == 1);
    }

    /**
     * {@code a = x; if (a == 0) sync {}; y = 1} and {@code sync {}; b = y; x = b}: the result
     * {@code a = b = 1} is not allowed. The write of {@code y} is committed in an execution
     * with {@code a = 0}, in which both blocks are executed; the edge between them has to
     * exist in the final execution, but with {@code a = 1} the first block is not executed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(5)
    public void monitorEdgeForbidsResult() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    out[0] = m.x;
                    if (out[0] == 0) {
                        synchronized (lock) {
                        }
                    }
                    m.y = 1;
                },
                () -> {
                    synchronized (lock) {
                    }
                    out[1] = m.y;
                    m.x = out[1];
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /** Without the block of the second thread the result {@code a = b = 1} is allowed. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectAssertionFailure
    public void resultAllowedWithoutSecondBlock() {
        Plain m = new Plain();
        Object lock = new Object();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    out[0] = m.x;
                    if (out[0] == 0) {
                        synchronized (lock) {
                        }
                    }
                    m.y = 1;
                },
                () -> {
                    out[1] = m.y;
                    m.x = out[1];
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }
}
