package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Base;
import org.mpi_sws.jmcagentfixtures.heirs.Written;

/** A subclass with static state, below a class inside the packages that has static state. */
public class Heir extends Base {
    /** What the initializer of the superclass has written: one. */
    public static int own = Written.get();

    /**
     * Reads the static field.
     *
     * @return its value
     */
    public static int own() {
        return own;
    }

    /**
     * Reads the static field.
     *
     * @return its value
     */
    public int ownOfObject() {
        return own;
    }
}
