package org.mpi_sws.jmcagentfixtures.statics;

/**
 * Reads {@link Flags#$assertionsDisabled} in its initializer and in a method, and has a genuine
 * assertion of its own.
 */
public class FlagReader {
    /** Read in the initializer. */
    public static boolean seen = Flags.$assertionsDisabled;

    /**
     * Reads the other class's field.
     *
     * @return it
     */
    public static boolean read() {
        return Flags.$assertionsDisabled;
    }

    /**
     * Uses an assertion.
     *
     * @param a a value
     */
    public void check(int a) {
        assert a > 0;
    }
}
