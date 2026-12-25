package org.mpi_sws.jmc.mp.state;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * The set of visited states. Exact: it holds the keys themselves, so two different states are never
 * taken for one.
 */
public final class StateStore {

    /** The keys added so far. It only grows: a visited state is never forgotten. */
    private final Set<StateKey> visited = new HashSet<>();

    /**
     * Records a state as visited.
     *
     * @param key the state's key
     * @return {@code true} if the state was not visited before
     * @throws NullPointerException if {@code key} is {@code null}
     */
    public boolean add(StateKey key) {
        return visited.add(Objects.requireNonNull(key, "key"));
    }

    /**
     * Whether a state was visited.
     *
     * @param key the state's key
     * @return {@code true} iff {@link #add} was called with an equal key
     */
    public boolean contains(StateKey key) {
        return visited.contains(key);
    }

    /**
     * The number of visited states.
     *
     * @return the size of the set
     */
    public int size() {
        return visited.size();
    }
}
