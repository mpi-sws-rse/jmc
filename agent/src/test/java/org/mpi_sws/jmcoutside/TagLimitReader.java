package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.Tags;

/** Reads a constant of an interface inside the agent's packages. */
public class TagLimitReader {

    private TagLimitReader() {}

    /**
     * Reads the constant.
     *
     * @return its value
     */
    public static int read() {
        return Tags.LIMIT;
    }
}
