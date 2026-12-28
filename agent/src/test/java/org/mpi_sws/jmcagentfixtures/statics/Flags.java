package org.mpi_sws.jmcagentfixtures.statics;

/** An ordinary mutable static that happens to be named like javac's assertion-status field. */
public class Flags {
    /** Mutable state; not the compiler's field. */
    public static boolean $assertionsDisabled;

    /**
     * Writes the state.
     *
     * @param b the value
     */
    public static void set(boolean b) {
        $assertionsDisabled = b;
    }
}
