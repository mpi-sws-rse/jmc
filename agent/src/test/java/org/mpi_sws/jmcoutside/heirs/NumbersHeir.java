package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Base;

/** A subclass without static state that implements an interface with a field. */
public class NumbersHeir extends Base implements Numbers {

    /**
     * Reads the field of the interface.
     *
     * @return six
     */
    public int six() {
        return SIX[0];
    }
}
