package org.mpi_sws.jmc.mp.obligation;

import java.util.Objects;

/**
 * A message that was sent and not received.
 *
 * @param to the name of the destination
 * @param value the message
 */
public record InFlight(String to, Value value) {

    /** Checks the parts. */
    public InFlight {
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(value, "value");
        if (value.isBottom()) {
            throw new IllegalArgumentException("⊥ is not a message");
        }
    }

    /** Whether two messages have the same destination, kind and number of data. */
    boolean sameShape(InFlight other) {
        return to.equals(other.to) && value.kind().equals(other.value.kind())
                && value.data().size() == other.value.data().size();
    }

    @Override
    public String toString() {
        return value + " to " + to;
    }
}
