package org.mpi_sws.jmcoutside.heirs;

/** A subclass without static state below an outside class that has some. */
public class LowPlain extends MiddleHeir {

    /**
     * Reads the static field of the superclass.
     *
     * @return its value
     */
    public static int ownOfMiddle() {
        return own;
    }
}
