package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE io
import org.mpi_sws.jmc.mp.events.MpMessage;

/**
 * Planted fixture of the guard grep gate: a message record whose component has an interface type; the implementer
 * with a token in its toString implements a sub-interface of it, two levels below the component's type.
 */
final class GateFixtureTwoLevelComponent {

    private GateFixtureTwoLevelComponent() {}

    /** The component's type, not a message type itself. */
    interface Op {}

    /** A sub-interface, with no body of its own. */
    interface Write extends Op {}

    /** An implementer of the sub-interface, carried inside a message. */
    record Put(int v) implements Write {
        @Override
        public String toString() {
            System.out.println("printed");
            return "put";
        }
    }

    /** The message. */
    record Cmd(Op op) implements MpMessage {}
}
