package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE blocking via MpThread
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;

/**
 * Planted fixture of the guard grep gate: a receive guard whose call into JMC's assertions reaches JMC's runtime code
 * (the process thread's assertion report reads a thread-local). Never run.
 */
final class GateFixtureAssertReach {

    private GateFixtureAssertReach() {}

    static Object receive() {
        return Channel.recv(null, m -> {
            JmcAssert.check(false);
            return true;
        });
    }
}
