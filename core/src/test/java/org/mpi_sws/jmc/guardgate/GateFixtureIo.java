package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE io
import org.mpi_sws.jmc.api.mp.Channel;

/** Planted fixture of the guard grep gate: a receive guard with a token of one class. Never run. */
final class GateFixtureIo {

    private GateFixtureIo() {}

    static Object receive() {
        return Channel.recv(null, m -> new java.io.File("x").exists());
    }
}
