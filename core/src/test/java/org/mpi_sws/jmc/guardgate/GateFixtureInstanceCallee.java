package org.mpi_sws.jmc.guardgate;

/** Helper of a planted fixture of the guard grep gate: its token is one instance call away from the guard. */
final class GateFixtureInstanceCallee {

    boolean gateFixtureProbe() {
        return Thread.currentThread().isInterrupted();
    }
}
