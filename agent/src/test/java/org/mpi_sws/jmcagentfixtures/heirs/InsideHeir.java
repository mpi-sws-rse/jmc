package org.mpi_sws.jmcagentfixtures.heirs;

/** A subclass with static state that is inside the packages, as its superclass is. */
public class InsideHeir extends Base {
    private static int own = Written.get();

    /**
     * Reads the static field.
     *
     * @return one, because the superclass is initialized first
     */
    public static int own() {
        return own;
    }
}
