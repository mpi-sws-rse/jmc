package org.mpi_sws.jmc.api.mp;

/**
 * The visibility of one send or receive in the exported summaries, given to the {@link Channel}
 * overloads that take it (TraceForge's {@code Visibility} on its {@code *_as} operations).
 *
 * <p>An event is observed iff its process is a declared visible role
 * ({@code MpProgram.visibleRoles()}), it is not {@link #INVISIBLE}, and it is a send or a receive that
 * read a message (a non-blocking receive that read {@code ⊥} is never observed). The plain {@link Channel}
 * operations follow the per-role rule. Visibility has no
 * operational effect: which messages a receive may read, whether it blocks, and the explored graphs
 * are those of the same program without it; an invisible event still orders the events after it,
 * so the causal counts are computed through it. A receive's visibility is fixed by its call, before it
 * reads.
 */
public enum Visibility {
    /**
     * Observed. Allowed only on a declared visible role: a run that produces summaries (an export or
     * the online check, under {@code must} or {@code mp-random}) fails otherwise, as TraceForge checks
     * it under conformance; a counting run, which has no roles, does not check it. On a visible role it
     * observes the same as the plain operation.
     */
    VISIBLE,
    /** Not observed, on any process. */
    INVISIBLE
}
