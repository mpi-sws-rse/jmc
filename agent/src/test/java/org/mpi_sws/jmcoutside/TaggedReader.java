package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.Tagged;

/** Uses a field of an interface through a class that inherits it. */
public class TaggedReader {

    private TaggedReader() {}

    /**
     * Adds one element to the list.
     *
     * @return the size of the list
     */
    public static int add() {
        Tagged.USED.add("a");
        return Tagged.USED.size();
    }
}
