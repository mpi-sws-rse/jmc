/**
 * Shared objects for Must-API programs, each one hidden daemon process: {@link org.mpi_sws.jmc.api.mp.sync.Mutex},
 * {@link org.mpi_sws.jmc.api.mp.sync.AtomicBoolean}, {@link org.mpi_sws.jmc.api.mp.sync.AtomicInteger},
 * {@link org.mpi_sws.jmc.api.mp.sync.AtomicReference} and {@link org.mpi_sws.jmc.api.mp.sync.Notify}.
 *
 * <p>Every operation is one request to the object's daemon and one reply, which the caller waits for, so a
 * process's operations take effect in its program order and the daemon's receive order orders all operations on
 * the object: sequential consistency. There are no memory events and no weak orderings; a program with data races
 * on plain fields is outside what these objects model.
 *
 * <p>A caller's receive of the reply has a guard that accepts only a reply of that object, so replies of different
 * objects, and other messages to the caller, are never confused. In its default mode, {@code Mutex}'s daemon receives
 * through a guard that depends on its state (a {@code Lock} is not read while the lock is held), which removes the
 * interleavings of a waiting {@code Lock} with the holder's {@code Unlock} from the exploration; in its {@code fifo}
 * mode, and in the other objects, the daemon takes every request when it comes.
 *
 * <p>An object is created inside the program, in the execution that uses it (its daemon's {@code Tid} is valid in
 * that execution only), and needs a strategy that supports daemons ({@code must}, {@code mp-state},
 * {@code mp-random}). Its messages carry {@code Sync…} tags; requests and replies of a visible process are in its
 * exported word like any of its messages.
 */
package org.mpi_sws.jmc.api.mp.sync;
