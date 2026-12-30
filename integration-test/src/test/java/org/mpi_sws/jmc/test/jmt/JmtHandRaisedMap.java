package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.scheduling.ReadValue;

/**
 * A map from texts to texts that reports each of its three operations as one access to the
 * value it holds for the key, in the form a model of a concurrent map uses: the instance is
 * the map, the owner is {@code [key]} and the name is the key. A {@code get} is a read; a
 * {@code put} and a {@code putIfAbsent} are one operation that reads the value and writes it.
 *
 * <p>The map keeps no values itself: what an operation returns is the value the strategy
 * supplies for the access, and an access for which the strategy supplies none fails. The
 * class is not instrumented, so it raises no events but these.
 */
@JmcIgnoreInstrumentation
public final class JmtHandRaisedMap {
    private static final String OWNER = "[key]";
    private static final String DESCRIPTOR = "Ljava/lang/Object;";

    /** Creates the map and reports one access in the creating task, as a model does. */
    public JmtHandRaisedMap() {
        JmcRuntimeUtils.writeEventWithoutYield(this, null, OWNER, "", DESCRIPTOR);
        JmcRuntime.yield();
    }

    /** Yields after the event of an access and returns the value the strategy supplies. */
    private static String supplied(String key) {
        Object value = JmcRuntime.yield();
        if (!(value instanceof ReadValue)) {
            throw new AssertionError("no value supplied for the key " + key);
        }
        return (String) ((ReadValue) value).asObject();
    }

    /** Returns the value for the key, or {@code null}. */
    public String get(String key) {
        JmcRuntimeUtils.readEventWithoutYield(this, OWNER, key, DESCRIPTOR);
        return supplied(key);
    }

    /** Sets the value for the key and returns the value it had. */
    public String put(String key, String value) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this, OWNER, key, DESCRIPTOR, old -> true, old -> value);
        return supplied(key);
    }

    /** Sets the value for the key if it has none, and returns the value it had. */
    public String putIfAbsent(String key, String value) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this, OWNER, key, DESCRIPTOR, old -> old == null, old -> value);
        return supplied(key);
    }
}
