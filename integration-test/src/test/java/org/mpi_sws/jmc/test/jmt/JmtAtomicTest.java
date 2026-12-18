package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tests of the strategy {@code jmt} on programs with atomic objects. The value of an atomic
 * object is a volatile location. An operation that reads and writes the value is one step:
 * no other access to the value lies between its read and its write. The expected numbers of
 * executions are those of a reference enumeration in which such an operation is one event.
 */
public class JmtAtomicTest {

    /** A shared object with a field that is not volatile. */
    static class Plain {
        int p;
    }

    /** Two compare-and-set operations with the same expected value: one of them succeeds. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void oneOfTwoCompareAndSetsSucceeds() {
        AtomicInteger x = new AtomicInteger(0);
        boolean[] out = new boolean[2];
        JmtLitmus.run(() -> out[0] = x.compareAndSet(0, 1), () -> out[1] = x.compareAndSet(0, 2));
        assertTrue(out[0] != out[1]);
        assertEquals(out[0] ? 1 : 2, x.get());
    }

    /**
     * A write of the value is before or after a compare-and-set, not between its read and its
     * write: the final value is the written one.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void setIsNotInsideCompareAndSet() {
        AtomicInteger x = new AtomicInteger(0);
        JmtLitmus.run(() -> x.compareAndSet(0, 1), () -> x.set(5));
        assertEquals(5, x.get());
    }

    /** A read of the value sees it before or after a compare-and-set. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void getBesideCompareAndSet() {
        AtomicInteger x = new AtomicInteger(0);
        int[] out = new int[1];
        JmtLitmus.run(() -> x.compareAndSet(0, 1), () -> out[0] = x.get());
        assertTrue(out[0] == 0 || out[0] == 1);
    }

    /** Three compare-and-set operations, the third expects the value the first writes. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(6)
    public void threeCompareAndSets() {
        AtomicInteger x = new AtomicInteger(0);
        JmtLitmus.run(
                () -> x.compareAndSet(0, 1),
                () -> x.compareAndSet(0, 2),
                () -> x.compareAndSet(1, 3));
    }

    /** Two increments are not lost: one execution for each order. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void incrementsAreNotLost() {
        AtomicInteger x = new AtomicInteger(0);
        JmtLitmus.run(x::getAndIncrement, x::incrementAndGet);
        assertEquals(2, x.get());
    }

    /**
     * A successful compare-and-set happens before a read of the value it wrote, so the reader
     * sees the write of the plain field before it.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void compareAndSetPublishes() {
        Plain m = new Plain();
        AtomicInteger x = new AtomicInteger(0);
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.p = 1;
                    x.compareAndSet(0, 1);
                },
                () -> {
                    out[0] = x.get();
                    if (out[0] == 1) {
                        out[1] = m.p;
                    }
                });
        assertTrue(out[0] == 0 || out[1] == 1);
    }

    /**
     * A read of a plain field before a compare-and-set that the other thread's compare-and-set
     * follows cannot see the write after that one.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(3)
    public void plainReadBeforeCompareAndSet() {
        Plain m = new Plain();
        AtomicInteger x = new AtomicInteger(0);
        int[] a = new int[1];
        boolean[] first = new boolean[1];
        JmtLitmus.run(
                () -> {
                    a[0] = m.p;
                    first[0] = x.compareAndSet(0, 1);
                },
                () -> {
                    x.compareAndSet(0, 2);
                    m.p = 1;
                });
        assertTrue(!first[0] || a[0] == 0);
    }

    /** The read of the plain field may see the racing write when its thread is second. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectAssertionFailure
    public void plainReadSeesRacingWrite() {
        Plain m = new Plain();
        AtomicInteger x = new AtomicInteger(0);
        int[] a = new int[1];
        JmtLitmus.run(
                () -> {
                    a[0] = m.p;
                    x.compareAndSet(0, 1);
                },
                () -> {
                    x.compareAndSet(0, 2);
                    m.p = 1;
                });
        assertEquals(0, a[0]);
    }

    /** A flag that two threads try to set: one succeeds. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void atomicBooleanFlag() {
        AtomicBoolean flag = new AtomicBoolean(false);
        boolean[] out = new boolean[2];
        JmtLitmus.run(
                () -> out[0] = flag.compareAndSet(false, true),
                () -> out[1] = flag.compareAndSet(false, true));
        assertTrue(out[0] != out[1]);
    }

    /** Two exchanges of a reference: each order once, no value is lost. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void atomicReferenceGetAndSet() {
        String init = "init";
        String one = "one";
        String two = "two";
        AtomicReference<String> x = new AtomicReference<>(init);
        String[] out = new String[2];
        JmtLitmus.run(() -> out[0] = x.getAndSet(one), () -> out[1] = x.getAndSet(two));
        assertTrue(out[0] == init && out[1] == one || out[1] == init && out[0] == two);
    }
}
