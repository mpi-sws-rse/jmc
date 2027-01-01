package org.mpi_sws.jmc.mp.cutoff;

/** A Java agent that does nothing: its presence alone must make a run inconclusive (DESIGN-A.md 4.5). */
public final class LifecycleAgent {

    private LifecycleAgent() {}

    /**
     * Called by the JVM before main.
     *
     * @param args not used
     */
    public static void premain(String args) {
        System.out.println("agent present");
    }
}
