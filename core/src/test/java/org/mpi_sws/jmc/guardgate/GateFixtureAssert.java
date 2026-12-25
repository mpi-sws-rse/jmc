package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE jmc-concurrency
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;

/** Planted fixture of the guard grep gate: a receive guard that calls back into JMC's assertions. Never run. */
final class GateFixtureAssert {

    private GateFixtureAssert() {}

    static Object receive() {
        return Channel.recv(null, m -> {
            JmcAssert.check(m != null, "guard");
            return true;
        });
    }
}
