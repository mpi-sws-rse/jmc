package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE thread-identity
import org.mpi_sws.jmc.api.mp.Channel;

/** Planted fixture of the guard grep gate: a receive guard with a token of one class. Never run. */
final class GateFixtureThreadIdentity {

    private GateFixtureThreadIdentity() {}

    static Object receive() {
        return Channel.recv(null, m -> Thread.currentThread() != null);
    }
}
