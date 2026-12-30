package org.mpi_sws.jmc.mp.events;

/**
 * Marker for a value that may be sent through the message-passing API — the {@code v ∈ Val} of
 * the Must paper (§3.1).
 *
 * <p><b>Value-type contract.</b> An
 * implementation must be immutable, must define {@code equals}/{@code hashCode} by value, must
 * have no identity-dependent behaviour, and must refer to processes only through {@link Tid},
 * never a raw {@code long}. Java {@code record}s over primitives, strings, other
 * {@code MpMessage}s and immutable collections satisfy this mechanically. The explicit-state
 * backend stores messages inside states and compares states for equality, and symmetry reduction
 * rewrites {@link Tid}s inside payloads; both break silently on a mutable or identity-compared
 * message.
 *
 * <p>All methods that JMC calls on a message and on everything inside it ({@code equals}, {@code hashCode}, traversal of
 * a container, record accessors) must terminate, must have no effect that the program can observe, must be
 * deterministic, and must not call the JMC API: JMC calls them at times, on threads and as often as it likes.
 */
public interface MpMessage {}
