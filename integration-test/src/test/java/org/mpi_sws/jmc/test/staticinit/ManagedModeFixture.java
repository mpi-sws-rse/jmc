package org.mpi_sws.jmc.test.staticinit;

/** A class with static state, loaded but never initialized by {@link ManagedModeTest}. */
public class ManagedModeFixture {
    /** State with an initializer. */
    public static int counter = 1;

    /** A non-constant static final. */
    public static final Object LOCK = new Object();
}
