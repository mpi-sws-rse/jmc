package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.FinalizerBelowBase;

/**
 * A subclass without static state, below a class inside with a finalizer, which has
 * a managed class above it.
 */
public class LowFinalizerHeir extends FinalizerBelowBase {

    /**
     * Reads the static field of the superclass.
     *
     * @return six
     */
    public static int sixOfSuper() {
        return six;
    }
}
