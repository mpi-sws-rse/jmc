package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.List;
import java.util.Objects;

/**
 * A declared state of a process: a control point, which is its shape, and integer data. In a template and in a symbolic
 * run the data are terms. Immutable; equality compares terms by structure, not by value.
 */
public final class State {

    private static final String ERROR = "err";

    /** The state after a failed assertion. It has no data, and the process does nothing in it. */
    public static final State ERR = new State(ERROR, List.of());

    private final String control;
    private final List<SymInt> data;

    private State(String control, List<SymInt> data) {
        this.control = control;
        this.data = data;
    }

    /**
     * A state.
     *
     * @param control the control point; {@code "err"} only without data, for {@link #ERR}
     * @param data the data; a control point of a process always has the same number of them
     * @return the state
     */
    public static State of(String control, SymInt... data) {
        return of(control, List.of(data));
    }

    /**
     * A state.
     *
     * @param control the control point, as in {@link #of(String, SymInt...)}
     * @param data the data
     * @return the state
     */
    public static State of(String control, List<SymInt> data) {
        if (Objects.requireNonNull(control, "control").isEmpty()) {
            throw new IllegalArgumentException("a state needs a control point");
        }
        if (control.equals(ERROR)) {
            if (!data.isEmpty()) {
                throw new IllegalArgumentException("the state " + ERROR + " has no data");
            }
            return ERR;
        }
        return new State(control, List.copyOf(data));
    }

    /**
     * The control point.
     *
     * @return its name
     */
    public String control() {
        return control;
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
     * Whether this is the state after a failed assertion.
     *
     * @return whether it is {@link #ERR}
     */
    public boolean isError() {
        return this == ERR;
    }

    /** Whether two states have the same shape: control point and number of data. */
    boolean sameShape(State other) {
        return control.equals(other.control) && data.size() == other.data.size();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof State s && control.equals(s.control) && data.equals(s.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(control, data);
    }

    @Override
    public String toString() {
        return Terms.text(control, data);
    }
}
