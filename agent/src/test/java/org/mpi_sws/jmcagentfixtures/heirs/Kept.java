package org.mpi_sws.jmcagentfixtures.heirs;

/** A class with a static field that no outside class extends; its initializer sets four. */
public class Kept {
    /** Zero until the initializer has run. */
    public static int value;

    static {
        value = 4;
        Written.set(1);
    }

    /**
     * Reads the field.
     *
     * @return the value
     */
    public static int read() {
        return value;
    }
}
