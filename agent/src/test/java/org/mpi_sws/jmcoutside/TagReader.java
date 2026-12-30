package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.Tags;

/** Uses a field of an interface inside the agent's packages. */
public class TagReader {

    private TagReader() {}

    /**
     * Adds one element to the list.
     *
     * @return the size of the list
     */
    public static int add() {
        Tags.USED.add("a");
        return Tags.USED.size();
    }
}
