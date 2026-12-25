package org.mpi_sws.jmc.mp.state;

import java.util.List;
import java.util.Objects;

/**
 * The state of one task as a state key sees it: where its trace is counted from, the trace since
 * then, and the request it is waiting on.
 *
 * <p>The anchor is one of: {@link #MAIN} for the main task that has declared no state; for another task that
 * has declared none, its <em>starting context</em>, which is the {@code LocalKey} of the task that started
 * it, taken right after the start event was appended to the starter's trace (a task's body, with the values
 * it captured, is fixed there); {@link #CREATED} for a task that was created and is not started yet (it can
 * already be the destination of a pending message); or, once the task has declared a state ({@link
 * TraceEvent.Kind#CHECKPOINT}) under {@link Identity#VALUE}, the pair of that kind and the {@link ValueKey}
 * of the value it last declared. Under {@link Identity#FINE} a declared state leaves the anchor as it is.
 *
 * @param anchor where the suffix is counted from
 * @param suffix the keys of the task's events since the anchor
 * @param pending the key of the request the task is waiting on, or {@code null}
 */
public record LocalKey(Object anchor, List<Object> suffix, Object pending) {

    /** The anchor of the main task. */
    public static final Object MAIN = new Object() {
        /**
         * The name of the anchor in the text of a key.
         *
         * @return the name
         */
        @Override
        public String toString() {
            return "main";
        }
    };

    /** The anchor of a task that is created and not yet started. */
    public static final Object CREATED = new Object() {
        /**
         * The name of the anchor in the text of a key.
         *
         * @return the name
         */
        @Override
        public String toString() {
            return "created";
        }
    };

    /**
     * Checks the anchor and copies the suffix list, because the caller goes on appending to the list it
     * passes and a key must not change. The anchor, the pending request and the elements of the suffix are
     * kept as they are, so they must be immutable.
     *
     * @throws NullPointerException if {@code anchor}, {@code suffix} or an element of {@code suffix} is
     *     {@code null}
     */
    public LocalKey {
        Objects.requireNonNull(anchor, "anchor");
        suffix = List.copyOf(suffix);
    }
}
