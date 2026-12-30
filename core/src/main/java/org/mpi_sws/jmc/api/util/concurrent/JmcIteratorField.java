package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * A field of an iterator, an enumeration or a spliterator of a replaced collection. Threads can share
 * such an object, so every access is an event. If only one thread uses it, each read has the thread's
 * own last write, and a strategy has nothing more to explore.
 *
 * <p>The field is not volatile, as those of the JDK are not. For a number see {@link
 * JmcIteratorIndex}.
 *
 * @param <T> the type of the value
 */
final class JmcIteratorField<T> {

    private static final String OWNER = "org/mpi_sws/jmc/api/util/concurrent/JmcIteratorField";
    private static final String FIELD = "value";
    private static final String DESCRIPTOR = "Ljava/lang/Object;";

    private final boolean shared;

    private T value;

    /**
     * Creates the field and writes its first value.
     *
     * @param first the first value
     * @param shared whether the program can get the object that has the field; if not, the accesses are
     *     no events
     */
    JmcIteratorField(T first, boolean shared) {
        this.shared = shared;
        if (shared) {
            JmcRuntimeUtils.created(this);
        }
        set(first);
    }

    /** Reads the field: one read event. */
    @SuppressWarnings("unchecked")
    T get() {
        if (!shared) {
            return value;
        }
        JmcRuntimeUtils.readEventWithoutYield(this, OWNER, FIELD, DESCRIPTOR);
        Object actual = value;
        return (T) JmcRuntimeUtils.yieldRead(actual);
    }

    /** Writes the field: one write event. */
    void set(T next) {
        if (!shared) {
            value = next;
            return;
        }
        JmcRuntimeUtils.writeEventWithoutYield(this, next, OWNER, FIELD, DESCRIPTOR);
        value = next;
        JmcRuntime.yield();
    }
}
