package org.mpi_sws.jmc.guardgate.msg;

import org.mpi_sws.jmc.mp.events.MpMessage;

/**
 * Part of a planted fixture of the guard grep gate: a message interface in another package, so that a class
 * implementing it is a message class only through its import.
 */
public interface GateFixtureMessageBase extends MpMessage {
}
