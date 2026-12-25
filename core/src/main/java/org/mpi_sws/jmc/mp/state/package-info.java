/**
 * The state layer of the explicit-state backend for message-passing programs: what a state is, when
 * two states are equal, and the depth-first search over states.
 *
 * <p>A program's processes are opaque threads, so the state of a process is not read from the program. It is
 * the process's <em>trace</em>: the events it has raised and the answers it was given ({@link
 * org.mpi_sws.jmc.mp.state.TaskTrace}). A process is deterministic, so two processes with the same starting
 * context and the same trace are in the same state. A global state is the trace-based key of every process
 * together with the pending messages and, if the program uses causal delivery, the clocks of the processes
 * ({@link org.mpi_sws.jmc.mp.state.StateKey}). Message values inside a key are compared by {@link
 * org.mpi_sws.jmc.mp.state.ValueKey}, which keeps the structure of a value that its Javadoc lists; that no
 * code can tell apart two values with equal keys in any other way is an obligation of the program.
 *
 * <p>{@link org.mpi_sws.jmc.mp.state.Search} is a depth-first search that reaches a state by
 * re-executing the program from its start along a recorded path of
 * {@link org.mpi_sws.jmc.mp.state.Decision}s, because that is how the JMC runtime executes a program.
 * It keeps the set of visited states ({@link org.mpi_sws.jmc.mp.state.StateStore}) and cuts an
 * execution that reaches a visited state.
 *
 * <p><b>Purity contract.</b> No {@code runtime}, {@code api} or {@code strategies} imports; no static
 * mutable state; no I/O. The search is driven by a strategy inside the JMC runtime, and equally by a
 * scripted transition system in a plain unit test.
 */
package org.mpi_sws.jmc.mp.state;
