package org.mpi_sws.jmc.strategies.must;

/** A Java agent that does nothing. {@link C8Jvm} starts a child JVM with it. */
public final class C8Agent {

    private C8Agent() {}

    /**
     * Called by the JVM.
     *
     * @param args not used
     */
    public static void premain(String args) {
        System.out.println("C8-AGENT");
    }
}
