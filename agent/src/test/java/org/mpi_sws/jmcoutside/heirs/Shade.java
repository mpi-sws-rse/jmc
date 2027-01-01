package org.mpi_sws.jmcoutside.heirs;

/** An enum with a static field beside its constant. */
public enum Shade {
    /** The only constant. */
    DARK;

    private static int number = 6;

    /**
     * Reads the static field.
     *
     * @return six
     */
    public int number() {
        return number;
    }
}
