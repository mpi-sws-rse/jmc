package org.mpi_sws.jmcagentfixtures.statics;

/** One static field of every source-level category, an assertion, and readers of each field. */
public class AllCategories {
    /** A constant variable. */
    public static final int CONST = 7;

    /** A constant variable of type String. */
    public static final String SCONST = "s";

    /** A non-constant static final. */
    public static final Object LOCK = new Object();

    /** A static final initialized by a call: not a constant variable. */
    public static final int COMPUTED = compute();

    /** A boxed static final: not a constant variable. */
    public static final Integer BOXED = 3;

    /** A non-final static without initializer. */
    public static int counter;

    /** A non-final static with initializer. */
    public static long big = 5L;

    /** An instance field. */
    public int inst = 1;

    /** A final instance field. */
    public final int instFinal = 2;

    /**
     * Computes a value.
     *
     * @return 48
     */
    static int compute() {
        return 41 + CONST;
    }

    /**
     * Reads the lock.
     *
     * @return the lock
     */
    public static Object readLock() {
        return LOCK;
    }

    /**
     * Reads the computed value.
     *
     * @return it
     */
    public static int readComputed() {
        return COMPUTED;
    }

    /**
     * Reads the counter.
     *
     * @return it
     */
    public static int readCounter() {
        return counter;
    }

    /** Increments the counter. */
    public static void bump() {
        counter++;
    }

    /**
     * Uses an assertion.
     *
     * @param a a value
     */
    public void check(int a) {
        assert a > 0;
    }
}
