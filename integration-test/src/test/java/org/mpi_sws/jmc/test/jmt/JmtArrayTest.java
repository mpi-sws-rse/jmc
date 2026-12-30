package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Tests of the strategy {@code jmt} on arrays: an element of an array is a non-volatile
 * location (JLS §17.4.1), so the programs have the executions of the same programs on plain
 * fields.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtArrayTest {

    /** An object with one plain field. */
    static class Box {
        int v;
    }

    private static void runBoth(Runnable first, Runnable second) {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * {@code a[0] = 1; r = a[1]} and {@code a[1] = 1; s = a[0]}: each read may read the initial
     * value or the write of the other thread, in every combination.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void storeBufferingElements() {
        int[] a = new int[2];
        int[] out = new int[2];
        runBoth(
                () -> {
                    a[0] = 1;
                    out[0] = a[1];
                },
                () -> {
                    a[1] = 1;
                    out[1] = a[0];
                });
        assertTrue(out[0] == 0 || out[0] == 1);
        assertTrue(out[1] == 0 || out[1] == 1);
    }

    /**
     * {@code r = a[0]; a[1] = 1} and {@code s = a[1]; a[0] = 1}: four executions, the one with
     * {@code r = s = 1} among them.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void loadBufferingElements() {
        int[] a = new int[2];
        int[] out = new int[2];
        runBoth(
                () -> {
                    out[0] = a[0];
                    a[1] = 1;
                },
                () -> {
                    out[1] = a[1];
                    a[0] = 1;
                });
        assertTrue(out[0] == 0 || out[0] == 1);
        assertTrue(out[1] == 0 || out[1] == 1);
    }

    /** Writes to two elements of one array do not race: one execution. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void elementsAreDifferentLocations() {
        int[] a = new int[2];
        runBoth(() -> a[0] = 1, () -> a[1] = 2);
        assertEquals(1, a[0]);
        assertEquals(2, a[1]);
    }

    /** The same index of two arrays names two locations: one execution. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void arraysAreDifferentObjects() {
        int[] a = new int[1];
        int[] b = new int[1];
        runBoth(() -> a[0] = 1, () -> b[0] = 2);
        assertEquals(1, a[0]);
        assertEquals(2, b[0]);
    }

    /** A read of an element beside a write of it: it reads the initial value or the write. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void readBesideWriteOfElement() {
        long[] a = new long[1];
        long[] out = new long[1];
        runBoth(() -> a[0] = 5L, () -> out[0] = a[0]);
        assertTrue(out[0] == 0L || out[0] == 5L);
    }

    /**
     * One thread stores an object with its field 1 in an element; the other reads the element
     * and, if it is not null, the field. The reader sees no object, the object with field 0,
     * or the object with field 1: three executions. The check is reported as incomplete, as
     * the read of the element has to wait for the object in a run.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(3)
    public void unsafePublicationThroughElement() {
        Box[] a = new Box[1];
        int[] out = new int[1];
        runBoth(
                () -> {
                    Box b = a[0];
                    out[0] = b == null ? -1 : b.v;
                },
                () -> {
                    Box b = new Box();
                    b.v = 1;
                    a[0] = b;
                });
        assertTrue(out[0] == -1 || out[0] == 0 || out[0] == 1);
    }

    /** Stores and loads of every element type in one thread give the stored values. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void elementTypes() {
        boolean[] z = new boolean[2];
        byte[] b = new byte[1];
        char[] c = new char[1];
        short[] s = new short[1];
        long[] j = new long[1];
        float[] f = new float[1];
        double[] d = new double[1];
        Object[] o = new Object[2];
        int[][] m = new int[2][2];
        z[0] = true;
        b[0] = (byte) -3;
        c[0] = 'x';
        s[0] = (short) -300;
        j[0] = 1L << 40;
        f[0] = 1.5f;
        d[0] = 2.5;
        o[0] = z;
        m[1][0] = 7;
        assertTrue(z[0]);
        assertTrue(!z[1]);
        assertEquals(-3, b[0]);
        assertEquals('x', c[0]);
        assertEquals(-300, s[0]);
        assertEquals(1L << 40, j[0]);
        assertEquals(1.5f, f[0]);
        assertEquals(2.5, d[0]);
        assertSame(z, o[0]);
        assertNull(o[1]);
        assertEquals(7, m[1][0]);
        assertEquals(0, m[0][1]);
    }

    /** The exceptions of the array instructions are kept. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void arrayExceptions() {
        int[] a = new int[1];
        Object[] strings = new String[1];
        int[] none = null;
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> a[1] = 1);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> a[0] = a[-1]);
        assertThrows(ArrayStoreException.class, () -> strings[0] = Integer.valueOf(1));
        assertThrows(NullPointerException.class, () -> none[0] = 1);
        assertEquals(0, a[0]);
    }
}
