package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Tests of the strategy {@code jmt-well-behaved}: for small programs, the number of executions in which
 * every read reads a write that happens before it, and the values read in them.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtWellBehavedTest {

    /** Two locations and the values two threads read from them. */
    static class Plain {
        int x;
        int y;
        int a;
        int b;
    }

    /** As {@link Plain}, with volatile locations. */
    static class Volatile {
        volatile int x;
        volatile int y;
        int a;
        int b;
    }

    private static void runBoth(Thread first, Thread second) {
        first.start();
        second.start();
        try {
            first.join();
            second.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * {@code x = 1; a = y} and {@code y = 1; b = x} on plain fields. No write of the other
     * thread happens before a read, so both reads read the values written by the constructor:
     * one execution, with the outcome no interleaving produces.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-well-behaved", numIterations = 100)
    @JmcExpectExecutions(1)
    public void storeBufferingPlain() {
        Plain s = new Plain();
        runBoth(
                new Thread(() -> {
                    s.x = 1;
                    s.a = s.y;
                }),
                new Thread(() -> {
                    s.y = 1;
                    s.b = s.x;
                }));
        assertEquals(0, s.a);
        assertEquals(0, s.b);
    }

    /**
     * The same program on volatile fields. The four accesses have six orders that respect the
     * order within each thread; each is one execution, and in none both reads read 0.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-well-behaved", numIterations = 100)
    @JmcExpectExecutions(6)
    public void storeBufferingVolatile() {
        Volatile s = new Volatile();
        runBoth(
                new Thread(() -> {
                    s.x = 1;
                    s.a = s.y;
                }),
                new Thread(() -> {
                    s.y = 1;
                    s.b = s.x;
                }));
        assertFalse(s.a == 0 && s.b == 0);
    }

    /**
     * Two threads write a plain field; the main thread reads it after joining both. Both writes
     * happen before the read and neither happens before the other, so the read may read either:
     * two executions.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-well-behaved", numIterations = 100)
    @JmcExpectExecutions(2)
    public void unorderedWritesBeforeRead() {
        Plain s = new Plain();
        runBoth(new Thread(() -> s.x = 1), new Thread(() -> s.x = 2));
        int r = s.x;
        assertTrue(r == 1 || r == 2);
    }

    /**
     * A thread reads a plain field that the main thread writes before starting it and writes
     * again after. Only the first write happens before the read: one execution.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-well-behaved", numIterations = 100)
    @JmcExpectExecutions(1)
    public void writeBeforeStartIsRead() throws InterruptedException {
        Plain s = new Plain();
        s.x = 1;
        Thread reader = new Thread(() -> s.a = s.x);
        reader.start();
        s.x = 2;
        reader.join();
        assertEquals(1, s.a);
    }

    /**
     * A volatile write and a volatile read of one field in two threads, followed by a plain
     * read in the reading thread of a field the writing thread wrote before. Two orders: if the
     * volatile read comes second, it reads 1 and the plain write happens before the plain read.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-well-behaved", numIterations = 100)
    @JmcExpectExecutions(2)
    public void volatileWritePublishesPlainWrite() {
        Volatile s = new Volatile();
        runBoth(
                new Thread(() -> {
                    s.a = 7;
                    s.x = 1;
                }),
                new Thread(() -> {
                    int seen = s.x;
                    s.b = seen * 10 + s.a;
                }));
        assertTrue(s.b == 0 || s.b == 17, "b = " + s.b);
    }
}
