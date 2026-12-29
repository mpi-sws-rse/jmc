package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.Color;

/** Reads a constant of an enum inside the agent's packages. */
public class ColorReader {

    private ColorReader() {}

    /**
     * Reads the constant.
     *
     * @return the constant
     */
    public static Color read() {
        return Color.RED;
    }
}
