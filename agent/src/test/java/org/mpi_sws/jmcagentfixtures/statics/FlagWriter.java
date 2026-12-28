package org.mpi_sws.jmcagentfixtures.statics;

/**
 * Writes {@link Flags#$assertionsDisabled} in its initializer and in a method, and has a genuine
 * assertion of its own.
 */
public class FlagWriter {
    static {
        Flags.$assertionsDisabled = true;
    }

    /**
     * Writes the other class's field.
     *
     * @param b the value
     */
    public static void write(boolean b) {
        Flags.$assertionsDisabled = b;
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
