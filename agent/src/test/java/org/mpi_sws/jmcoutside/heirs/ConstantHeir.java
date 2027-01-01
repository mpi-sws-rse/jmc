package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Base;

/** A subclass whose static fields are constants of the compiler; it has no initializer. */
public class ConstantHeir extends Base {
    /** A constant. */
    public static final int FOUR = 4;

    /** A constant. */
    public static final String NAME = "ab";

    /**
     * Uses both constants.
     *
     * @return six
     */
    public int six() {
        return FOUR + NAME.length();
    }
}
