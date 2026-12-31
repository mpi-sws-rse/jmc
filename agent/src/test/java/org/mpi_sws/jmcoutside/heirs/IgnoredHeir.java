package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.IgnoredBase;

/** A subclass without static state, below a class inside that the agent leaves out. */
public class IgnoredHeir extends IgnoredBase {

    /**
     * Reads the static field of the superclass.
     *
     * @return six
     */
    public static int sixOfSuper() {
        return six;
    }
}
