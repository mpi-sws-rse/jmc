package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE blocking via GateFixtureHelperCallee
import org.mpi_sws.jmc.api.mp.Channel;

/** Planted fixture of the guard grep gate: a receive guard with a token of one class. Never run. */
final class GateFixtureHelper {

    private GateFixtureHelper() {}

    static Object receive() {
        return Channel.recv(null, GateFixtureHelperCallee::check);
    }
}
