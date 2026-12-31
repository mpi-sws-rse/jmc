package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Base;

/** A subclass without static state, below a class inside the packages that has static state. */
public class PlainHeir extends Base {

    /**
     * A number that needs no field.
     *
     * @return six
     */
    public static int six() {
        return 6;
    }

    /**
     * A number that needs no field.
     *
     * @return six
     */
    public int sixOfObject() {
        return 6;
    }
}
