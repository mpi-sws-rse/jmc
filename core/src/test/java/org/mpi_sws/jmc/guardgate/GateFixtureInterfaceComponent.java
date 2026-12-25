package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE io
import org.mpi_sws.jmc.mp.events.MpMessage;

/**
 * Planted fixture of the guard grep gate: a message record whose component has an interface type; an implementer of
 * that interface has a token in its toString.
 */
final class GateFixtureInterfaceComponent {

    private GateFixtureInterfaceComponent() {}

    /** The component's type, not a message type itself. */
    interface Op {}

    /** An implementer, carried inside a message. */
    record Put(int v) implements Op {
        @Override
        public String toString() {
            System.out.println("printed");
            return "put";
        }
    }

    /** The message. */
    record Cmd(Op op) implements MpMessage {}
}
