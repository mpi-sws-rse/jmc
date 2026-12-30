package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Tests of the strategy {@code jmt}: for small programs, the number of executions the Java
 * memory model allows (JLS §17.4.8) and the values read in them.
 *
 * <p>The expected numbers are those of an exhaustive search for justifications on the same
 * programs. The values read are stored in array elements; their accesses are ordered by
 * happens-before and add no execution.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtValidTest {

    /** Two plain locations. */
    static class Plain {
        int x;
        int y;
    }

    /** Two volatile locations. */
    static class Volatile {
        volatile int x;
        volatile int y;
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
     * {@code x = 1; r = y} and {@code y = 1; s = x} on plain fields: each read may read the
     * initial value or the write of the other thread, in every combination.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void storeBufferingPlain() {
        Plain m = new Plain();
        int[] out = new int[2];
        runBoth(
                () -> {
                    m.x = 1;
                    out[0] = m.y;
                },
                () -> {
                    m.y = 1;
                    out[1] = m.x;
                });
        assertTrue(out[0] == 0 || out[0] == 1);
        assertTrue(out[1] == 0 || out[1] == 1);
    }

    /** The same program on volatile fields: the six interleavings, never two zeros. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(6)
    public void storeBufferingVolatile() {
        Volatile m = new Volatile();
        int[] out = new int[2];
        runBoth(
                () -> {
                    m.x = 1;
                    out[0] = m.y;
                },
                () -> {
                    m.y = 1;
                    out[1] = m.x;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }

    /**
     * {@code r = x; y = 1} and {@code s = y; x = s} on plain fields. The write of 1 to {@code
     * y} does not depend on a read, so {@code s} may read it, and then {@code r} may read the
     * write of 1 to {@code x}: four executions, among them {@code r = s = 1}, which no
     * interleaving produces. {@code r = 1, s = 0} is not possible.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void loadBufferingConstant() {
        Plain m = new Plain();
        int[] out = new int[2];
        runBoth(
                () -> {
                    out[0] = m.x;
                    m.y = 1;
                },
                () -> {
                    out[1] = m.y;
                    m.x = out[1];
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /** The outcome {@code r = s = 1} of {@link #loadBufferingConstant} is found. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectAssertionFailure
    public void loadBufferingConstantBothOne() {
        Plain m = new Plain();
        int[] out = new int[2];
        runBoth(
                () -> {
                    out[0] = m.x;
                    m.y = 1;
                },
                () -> {
                    out[1] = m.y;
                    m.x = out[1];
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * {@code r = x; y = r} and {@code s = y; x = s} on plain fields. A value other than 0 would
     * have to justify itself, which the causality requirements exclude: both reads read 0 in
     * all four executions (each read reads the initial value or the write of 0).
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void loadBufferingCopy() {
        Plain m = new Plain();
        int[] out = new int[2];
        runBoth(
                () -> {
                    out[0] = m.x;
                    m.y = out[0];
                },
                () -> {
                    out[1] = m.y;
                    m.x = out[1];
                });
        assertEquals(0, out[0]);
        assertEquals(0, out[1]);
    }

    /** {@link #loadBufferingConstant} on volatile fields: the six interleavings. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(6)
    public void loadBufferingConstantVolatile() {
        Volatile m = new Volatile();
        int[] out = new int[2];
        runBoth(
                () -> {
                    out[0] = m.x;
                    m.y = 1;
                },
                () -> {
                    out[1] = m.y;
                    m.x = out[1];
                });
        assertFalse(out[0] == 1);
    }

    /**
     * {@code a = x; if (a == 0) { start(T); join(T) }; y = 1} in the main thread and {@code b =
     * y; x = b} in another, on plain fields; {@code T} does nothing. Without the start and join
     * of {@code T}, {@code a = b = 1} would be allowed as in {@link #loadBufferingConstant}.
     * Here the write of {@code y} is first committed in an execution with {@code a = 0}, where
     * it follows the join; this freezes the synchronizes-with edge from the last action of
     * {@code T} to the join (JLS §17.4.8, rule 8), and that edge does not exist when {@code a =
     * 1}. Three executions remain.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(3)
    public void joinBeforeCommittedWrite() throws InterruptedException {
        Plain m = new Plain();
        int[] out = new int[2];
        Thread other =
                new Thread(
                        () -> {
                            out[1] = m.y;
                            m.x = out[1];
                        });
        Thread idle = new Thread(() -> {});
        other.start();
        out[0] = m.x;
        if (out[0] == 0) {
            idle.start();
            idle.join();
        }
        m.y = 1;
        other.join();
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * {@link #joinBeforeCommittedWrite} with the join of {@code T} after the write of {@code
     * y}: neither the first action of {@code T} nor the join happens before that write, no
     * edge is frozen, and {@code a = b = 1} is allowed: four executions.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void startBeforeCommittedWrite() throws InterruptedException {
        Plain m = new Plain();
        int[] out = new int[2];
        Thread other =
                new Thread(
                        () -> {
                            out[1] = m.y;
                            m.x = out[1];
                        });
        Thread idle = new Thread(() -> {});
        other.start();
        out[0] = m.x;
        if (out[0] == 0) {
            idle.start();
        }
        m.y = 1;
        other.join();
        if (out[0] == 0) {
            idle.join();
        }
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /** An object with a field. */
    static class Box {
        int v;
    }

    /** A field of reference type that is not volatile. */
    static class Holder {
        Box box;
    }

    private static void publish(Holder h) {
        Box b = new Box();
        b.v = 1;
        h.box = b;
    }

    private static int observe(Holder h) {
        Box b = h.box;
        return b == null ? -1 : b.v;
    }

    /**
     * An object is published through a field that is not volatile while another thread reads
     * the field: the reader sees no object, or the object with its field still 0, or the
     * object with its field 1. Three executions; the reader is started first, so that its
     * read of the object has to wait for the write of the reference. The check is therefore
     * reported as incomplete.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(3)
    public void unsafePublicationReaderFirst() {
        Holder h = new Holder();
        int[] out = new int[1];
        runBoth(() -> out[0] = observe(h), () -> publish(h));
        assertTrue(out[0] == -1 || out[0] == 0 || out[0] == 1);
    }

    /** {@link #unsafePublicationReaderFirst} with the publishing thread started first. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(3)
    public void unsafePublicationWriterFirst() {
        Holder h = new Holder();
        int[] out = new int[1];
        runBoth(() -> publish(h), () -> out[0] = observe(h));
        assertTrue(out[0] == -1 || out[0] == 0 || out[0] == 1);
    }

    /** The reader of {@link #unsafePublicationReaderFirst} can see the object with field 0. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectAssertionFailure
    public void unsafePublicationSeesDefaultValue() {
        Holder h = new Holder();
        int[] out = new int[1];
        runBoth(() -> out[0] = observe(h), () -> publish(h));
        assertFalse(out[0] == 0);
    }

    /** Two static locations. */
    static class Statics {
        static int x;
        static int y;
    }

    /**
     * {@link #storeBufferingPlain} on static fields. Static fields keep their values between
     * the runs of the program, so the method assigns them first; the reads may read these
     * writes or the write of the other thread: four executions.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void storeBufferingStatic() {
        Statics.x = 0;
        Statics.y = 0;
        int[] out = new int[2];
        runBoth(
                () -> {
                    Statics.x = 1;
                    out[0] = Statics.y;
                },
                () -> {
                    Statics.y = 1;
                    out[1] = Statics.x;
                });
        assertTrue(out[0] == 0 || out[0] == 1);
        assertTrue(out[1] == 0 || out[1] == 1);
    }
}
