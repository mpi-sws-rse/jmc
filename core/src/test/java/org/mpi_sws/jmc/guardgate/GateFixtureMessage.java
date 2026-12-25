package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE monitor-lock
import org.mpi_sws.jmc.mp.events.MpMessage;

/** Planted fixture of the guard grep gate: a message class with a token in its hashCode. */
final class GateFixtureMessage implements MpMessage {

    @Override
    public int hashCode() {
        synchronized (this) {
            return 1;
        }
    }

    @Override
    public boolean equals(Object o) {
        return o == this;
    }
}
