package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE blocking
import org.mpi_sws.jmc.api.mp.Channel;

/** Planted fixture of the guard grep gate: a receive guard with a token of one class. Never run. */
final class GateFixtureBlocking {

    private GateFixtureBlocking() {}

    static Object receive() {
        return Channel.recv(null, m -> {
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                return false;
            }
            return true;
        });
    }
}
