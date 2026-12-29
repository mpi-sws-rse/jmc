package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.Limits;

/** Reads a static field of a class inside the agent's packages. */
public class LimitReader {

    private LimitReader() {}

    /**
     * Reads the field.
     *
     * @return its value
     */
    public static int read() {
        return Limits.limit;
    }
}
