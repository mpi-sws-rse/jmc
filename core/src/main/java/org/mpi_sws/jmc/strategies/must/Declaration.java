package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.Objects;

/**
 * What is known of the state a process declared ({@code MpProcess.checkpoint}) in one local segment, the code between
 * two of its requests: nothing, because the segment is not complete ({@link #UNKNOWN}); that the complete segment has
 * no declaration ({@link #NONE}); or the last state declared in it. {@code UNKNOWN} must never be read as
 * {@code NONE}.
 */
final class Declaration {

    /** The segment is not complete, or its declaration has no key. */
    static final Declaration UNKNOWN = new Declaration(null);
    /** The segment is complete and declares nothing. */
    static final Declaration NONE = new Declaration(null);

    private final ValueKey state;

    private Declaration(ValueKey state) {
        this.state = state;
    }

    /** The declaration of a state, given its key. */
    static Declaration of(ValueKey state) {
        return new Declaration(Objects.requireNonNull(state, "state"));
    }

    /** Whether a state was declared. */
    boolean isDeclared() {
        return state != null;
    }

    /** The key of the declared state; {@code null} for {@link #UNKNOWN} and {@link #NONE}. */
    ValueKey state() {
        return state;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || state != null && o instanceof Declaration d && state.equals(d.state);
    }

    @Override
    public int hashCode() {
        return state != null ? state.hashCode() : this == NONE ? 1 : 0;
    }

    @Override
    public String toString() {
        return state != null ? "declared " + state : this == NONE ? "none" : "unknown";
    }
}
