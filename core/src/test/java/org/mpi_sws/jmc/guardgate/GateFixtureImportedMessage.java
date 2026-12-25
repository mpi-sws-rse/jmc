package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE io
import org.mpi_sws.jmc.guardgate.msg.GateFixtureMessageBase;

/**
 * Planted fixture of the guard grep gate: a message class through an imported message interface of another
 * package, with a token in its toString.
 */
final class GateFixtureImportedMessage implements GateFixtureMessageBase {

    @Override
    public String toString() {
        System.out.println("printed");
        return "m";
    }
}
