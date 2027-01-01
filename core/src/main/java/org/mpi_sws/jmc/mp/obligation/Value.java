package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.List;
import java.util.Objects;

/**
 * A message or an element of a choice set: a kind, which is its shape, and integer data. Immutable; equality compares
 * terms by structure, not by value.
 */
public final class Value implements MpMessage {

    private static final String NOTHING = "⊥";

    /** The answer of a send, and of a non-blocking receive that reads nothing. No value of the program. */
    public static final Value BOTTOM = new Value(NOTHING, List.of());

    private final String kind;
    private final List<SymInt> data;

    private Value(String kind, List<SymInt> data) {
        this.kind = kind;
        this.data = data;
    }

    /**
     * A value.
     *
     * @param kind the kind
     * @param data the data; a kind always has the same number of them
     * @return the value
     */
    public static Value of(String kind, SymInt... data) {
        return of(kind, List.of(data));
    }

    /**
     * A value.
     *
     * @param kind the kind
     * @param data the data
     * @return the value
     */
    public static Value of(String kind, List<SymInt> data) {
        if (Objects.requireNonNull(kind, "kind").isEmpty() || kind.equals(NOTHING)) {
            throw new IllegalArgumentException("a value needs a kind other than " + NOTHING);
        }
        return new Value(kind, List.copyOf(data));
    }

    /**
     * The kind.
     *
     * @return its name
     */
    public String kind() {
        return kind;
    }

    /**
     * The data.
     *
     * @return the terms, not modifiable
     */
    public List<SymInt> data() {
        return data;
    }

    /**
     * One component of the data.
     *
     * @param i its index, from 0
     * @return the term
     */
    public SymInt get(int i) {
        return data.get(i);
    }

    /**
     * Whether this is {@link #BOTTOM}.
     *
     * @return whether it is
     */
    public boolean isBottom() {
        return this == BOTTOM;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Value v && kind.equals(v.kind) && data.equals(v.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, data);
    }

    @Override
    public String toString() {
        return Terms.text(kind, data);
    }
}
