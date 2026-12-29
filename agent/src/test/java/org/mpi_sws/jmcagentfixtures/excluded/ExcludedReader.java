package org.mpi_sws.jmcagentfixtures.excluded;

import org.mpi_sws.jmcagentfixtures.outside.Names;

/** Reads a static final field of another package; the agent can be told to leave this one out. */
public class ExcludedReader {

    private ExcludedReader() {}

    /**
     * Reads the field.
     *
     * @return its value
     */
    public static String read() {
        return Names.NAME;
    }
}
