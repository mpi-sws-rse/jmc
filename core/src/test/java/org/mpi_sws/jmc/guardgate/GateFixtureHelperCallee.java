package org.mpi_sws.jmc.guardgate;

import org.mpi_sws.jmc.mp.events.MpMessage;

/** Helper of a planted fixture of the guard grep gate: its token is one call away from the guard. */
final class GateFixtureHelperCallee {

    private GateFixtureHelperCallee() {}

    static boolean check(MpMessage m) {
        try {
            new java.util.concurrent.CountDownLatch(1).await();
        } catch (InterruptedException e) {
            return false;
        }
        return true;
    }
}
