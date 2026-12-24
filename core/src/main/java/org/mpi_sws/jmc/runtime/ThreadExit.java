package org.mpi_sws.jmc.runtime;

/**
 * Marks the errors by which JMC ends a thread whose work belongs to an iteration or check that is over: the
 * runtime's {@link LeftoverThreadExit} and the message-passing harness's own exit. Such an error is control flow, not
 * a failure of the program: a handler that sees one ends the thread silently, or rethrows it, and never reports it.
 */
public interface ThreadExit {}
