package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE monitor-lock
import org.mpi_sws.jmc.api.mp.Channel;

/** Planted fixture of the guard grep gate: a receive guard with a token of one class. Never run. */
final class GateFixtureMonitor {

    private GateFixtureMonitor() {}

    static Object receive() {
        return Channel.recv(null, m -> {
            synchronized (GateFixtureMonitor.class) {
                return true;
            }
        });
    }
}
