package org.mpi_sws.jmc.strategies.mp;

/**
 * The state declared by a call of {@link org.mpi_sws.jmc.api.mp.MpProcess#checkpoint(Object)}, as the parameter
 * {@code state} of its event. The runtime formats events for its log; this holder keeps it from running the program's
 * code there: {@link #toString()} is constant, and {@code equals} and {@code hashCode} are those of {@link Object}, not
 * of the state. A strategy that reads the parameter unwraps it with {@link #state()}.
 */
public final class DeclaredState {

    private final Object state;

    /**
     * Holds a declared state; calls none of its methods.
     *
     * @param state the declared state; may be {@code null}
     */
    public DeclaredState(Object state) {
        this.state = state;
    }

    /**
     * The declared state itself.
     *
     * @return the object given to {@code checkpoint}; may be {@code null}
     */
    public Object state() {
        return state;
    }

    /**
     * A constant text, independent of the state.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return "DeclaredState";
    }
}
