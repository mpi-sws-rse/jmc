package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE thread-state via GateFixtureInstanceCallee
import org.mpi_sws.jmc.api.mp.Channel;

/** Planted fixture of the guard grep gate: a receive guard that calls an instance method of another file. Never run. */
final class GateFixtureInstanceCall {

    private final GateFixtureInstanceCallee callee = new GateFixtureInstanceCallee();

    Object receive() {
        return Channel.recv(null, m -> callee.gateFixtureProbe());
    }
}
