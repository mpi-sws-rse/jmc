package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.Names;

/** Reads a static final field of a class inside the agent's packages. */
public class NameReader {

    private NameReader() {}

    /**
     * Reads the field.
     *
     * @return its value
     */
    public static String read() {
        return Names.NAME;
    }
}
