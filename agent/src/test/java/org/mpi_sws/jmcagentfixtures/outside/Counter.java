package org.mpi_sws.jmcagentfixtures.outside;

/** Static state that others reach only through a static method and a constructor. */
public class Counter {
    private static int count = 10;

    private final int number;

    /** Takes the next number. */
    public Counter() {
        number = next();
    }

    /**
     * Counts.
     *
     * @return 11 at the first call of an execution, then one more each time
     */
    public static int next() {
        count++;
        return count;
    }

    /**
     * The number of this object.
     *
     * @return the number that the constructor took
     */
    public int number() {
        return number;
    }
}
