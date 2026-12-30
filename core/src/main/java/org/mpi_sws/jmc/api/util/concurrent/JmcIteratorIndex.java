package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * As {@link JmcIteratorField}, for a number such as a position. The field is an {@code int}, so a
 * thread that gets the iterator in a data race, and does not see the write of the constructor, reads 0
 * as in Java.
 */
final class JmcIteratorIndex {

    private static final String OWNER = "org/mpi_sws/jmc/api/util/concurrent/JmcIteratorIndex";
    private static final String FIELD = "value";
    private static final String DESCRIPTOR = "I";

    private final boolean shared;

    private int value;

    /**
     * Creates the field and writes its first value.
     *
     * @param first the first value
     * @param shared whether the program can get the object that has the field; if not, the accesses are
     *     no events
     */
    JmcIteratorIndex(int first, boolean shared) {
        this.shared = shared;
        if (shared) {
            JmcRuntimeUtils.created(this);
        }
        set(first);
    }

    /** Reads the field: one read event. */
    int get() {
        if (!shared) {
            return value;
        }
        JmcRuntimeUtils.readEventWithoutYield(this, OWNER, FIELD, DESCRIPTOR);
        Object actual = value;
        return (Integer) JmcRuntimeUtils.yieldRead(actual);
    }

    /** Writes the field: one write event. */
    void set(int next) {
        if (!shared) {
            value = next;
            return;
        }
        JmcRuntimeUtils.writeEventWithoutYield(this, next, OWNER, FIELD, DESCRIPTOR);
        value = next;
        JmcRuntime.yield();
    }
}
