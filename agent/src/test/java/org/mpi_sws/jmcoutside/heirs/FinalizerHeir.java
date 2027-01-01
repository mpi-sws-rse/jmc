package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.FinalizerBase;

/** A subclass without static state, below a class inside that has a finalizer. */
public class FinalizerHeir extends FinalizerBase {

    /**
     * Reads the static field of the superclass.
     *
     * @return six
     */
    public static int sixOfSuper() {
        return six;
    }
}
