package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.IgnoredTags;

/** Reads a field of an interface that the agent leaves as it is. */
public class IgnoredTagReader {

    private IgnoredTagReader() {}

    /**
     * Reads the field.
     *
     * @return its value
     */
    public static String read() {
        return IgnoredTags.NAME;
    }
}
