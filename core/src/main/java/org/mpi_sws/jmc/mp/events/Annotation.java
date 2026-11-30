package org.mpi_sws.jmc.mp.events;

/**
 * The visibility a send or receive label records, as its call gave it: {@link #DEFAULT} for the
 * unannotated {@code Channel} operations (the event is observed iff its process is a declared visible
 * role and it is not a receive that read {@code ⊥}), {@link #VISIBLE} or {@link #INVISIBLE} for the overloads taking a
 * {@code org.mpi_sws.jmc.api.mp.Visibility}. Recorded when the call is made, before a receive reads,
 * and checked on replay: a re-executed operation with another annotation is nondeterminism.
 * {@code DEFAULT} and {@code VISIBLE} observe the same, but are distinct annotations.
 */
public enum Annotation {
    /** No visibility given: the per-role rule. */
    DEFAULT,
    /** Observed; the process must be a declared visible role. */
    VISIBLE,
    /** Never observed, whatever the process. */
    INVISIBLE
}
