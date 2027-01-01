package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.IgnoredBelowBase;

/**
 * A subclass without static state, below a class inside that the agent leaves out, which has
 * a managed class above it.
 */
public class LowIgnoredHeir extends IgnoredBelowBase {

    /**
     * Reads the static field of the superclass.
     *
     * @return six
     */
    public static int sixOfSuper() {
        return six;
    }
}
