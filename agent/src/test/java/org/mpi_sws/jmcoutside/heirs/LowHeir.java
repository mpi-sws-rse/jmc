package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Written;

/** A subclass with static state, two steps below the class inside the packages. */
public class LowHeir extends Middle {
    private static int own = Written.get();

    /**
     * Reads the static field.
     *
     * @return one, because the class at the top is initialized first
     */
    public static int own() {
        return own;
    }
}
