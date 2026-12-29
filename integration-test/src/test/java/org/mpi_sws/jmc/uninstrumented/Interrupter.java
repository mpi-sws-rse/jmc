package org.mpi_sws.jmc.uninstrumented;

/** A class of a library, which JMC does not instrument, that interrupts the thread that calls it. */
public final class Interrupter {
    private Interrupter() {}

    public static void interruptCaller() {
        Thread.currentThread().interrupt();
    }
}
