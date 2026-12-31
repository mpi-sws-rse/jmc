package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Stateless;

/** A subclass with a counter, below a class inside the packages without static state. */
public class StatelessHeir extends Stateless {
    private static int count = 3;

    /**
     * Reads the counter.
     *
     * @return its value
     */
    public static int count() {
        return count;
    }

    /**
     * Counts.
     *
     * @return four at the first call of an execution
     */
    public static int countOn() {
        count++;
        return count;
    }
}
