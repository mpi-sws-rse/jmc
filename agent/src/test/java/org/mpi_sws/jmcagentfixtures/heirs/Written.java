package org.mpi_sws.jmcagentfixtures.heirs;

/** A static field without an initial value: zero until an initializer writes it. */
public class Written {
    private static int value;

    private Written() {}

    /**
     * Reads the field.
     *
     * @return the value
     */
    public static int get() {
        return value;
    }

    /**
     * Writes the field.
     *
     * @param newValue the value
     */
    public static void set(int newValue) {
        value = newValue;
    }
}
