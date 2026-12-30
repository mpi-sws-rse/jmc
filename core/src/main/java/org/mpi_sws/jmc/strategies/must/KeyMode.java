package org.mpi_sws.jmc.strategies.must;

/**
 * Which declarations a {@link PrefixKey} may count a process's trace from. Let {@code m} be the number of the
 * process's events in the cut, and let position {@code j} be the segment after its {@code j}-th event (0: before its
 * first event).
 */
enum KeyMode {
    /** The raw key {@code κ}: the last declaration at a position {@code j < m}, so before the last event. */
    RAW,
    /** The key {@code κ⁺}: the last declaration at a position {@code j ≤ m}, the segment after the last event too. */
    DECLARED
}
