package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE jmc-concurrency
import org.mpi_sws.jmc.api.mp.Channel;

/** Planted fixture of the guard grep gate: a receive guard with a token of one class. Never run. */
final class GateFixtureJmc {

    private GateFixtureJmc() {}

    static Object receive() {
        return Channel.recv(null, m -> org.mpi_sws.jmc.api.mp.Nondet.chooseBoolean());
    }
}
