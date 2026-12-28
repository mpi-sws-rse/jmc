package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The content of a {@link JmcConcurrentHashMap} under the strategy {@code jmt}: a volatile location
 * for each key, null if the key is absent. So calls on different keys are not ordered, as in Java.
 *
 * <p>{@code get} is one read of the location, {@code put} and {@code putIfAbsent} are one atomic
 * update. The locations are told apart by their name, a text that is the same in every execution:
 *
 * <ul>
 *   <li>a string, a boxed value, an enum constant or a class has a name made of its kind and value;
 *   <li>any other key has the number of its first use in this map, if main has used it, or a key
 *       equal to it, before the program made another thread. Later the order of the first uses can
 *       differ between executions, so such a key ends the check as not supported.
 * </ul>
 *
 * @param <V> the type of the values
 */
final class JmcMapByKey<V> {

    /** The owner in the events of a location; the strategy takes such a location for volatile. */
    static final String OWNER = "[key]";

    private static final String DESCRIPTOR = "Ljava/lang/Object;";

    /** The instance in the events. */
    private final JmcConcurrentHashMap<?, V> map;

    /** The values in memory, by the name of the key. */
    private final Map<String, V> values = new HashMap<>();

    /** A key for each name that is made of a value. */
    private final Map<String, Object> named = new HashMap<>();

    /** The names of the other keys. */
    private final Map<Object, String> numbered = new HashMap<>();

    /** Reports one access, so that the strategy knows which task has made the map. */
    JmcMapByKey(JmcConcurrentHashMap<?, V> map) {
        this.map = map;
        JmcRuntimeUtils.writeEventWithoutYield(map, null, OWNER, "", DESCRIPTOR);
        JmcRuntime.yield();
    }

    V get(Object key) {
        String name = name(key);
        JmcRuntimeUtils.readEventWithoutYield(map, OWNER, name, DESCRIPTOR);
        return yieldRead(name);
    }

    V put(Object key, V value, boolean onlyIfAbsent) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        String name = name(key);
        JmcRuntimeUtils.updateEventWithoutYield(
                map, OWNER, name, DESCRIPTOR, old -> !onlyIfAbsent || old == null, old -> value);
        V old = yieldRead(name);
        if (!onlyIfAbsent || old == null) {
            values.put(name, value);
        }
        return old;
    }

    /** Returns the value that the strategy supplies; that in memory if it supplies none. */
    @SuppressWarnings("unchecked")
    private V yieldRead(String name) {
        return (V) JmcRuntimeUtils.yieldRead(values.get(name));
    }

    private String name(Object key) {
        Objects.requireNonNull(key);
        String name = nameOfValue(key);
        if (name == null) {
            return number(key);
        }
        Object known = named.putIfAbsent(name, key);
        if (known != null && !known.equals(key)) {
            // Two classes, or enums, of one name from two class loaders.
            throw JmcConcurrentHashMap.unsupported("two keys with the name " + name + " under jmt");
        }
        return name;
    }

    private static String nameOfValue(Object key) {
        if (key instanceof Enum<?> constant) {
            return "enum " + constant.getDeclaringClass().getName() + "." + constant.name();
        }
        if (key instanceof Class<?> type) {
            return "class " + type.getName();
        }
        if (key instanceof String
                || key instanceof Integer
                || key instanceof Long
                || key instanceof Short
                || key instanceof Byte
                || key instanceof Character
                || key instanceof Boolean
                || key instanceof Float
                || key instanceof Double) {
            return key.getClass().getSimpleName() + " " + key;
        }
        return null;
    }

    private String number(Object key) {
        String name = numbered.get(key);
        if (name == null) {
            if (!JmcTaskName.onlyMain()) {
                throw JmcConcurrentHashMap.unsupported(
                        "under jmt a key that is no string, boxed value, enum constant or class and"
                                + " that main has not used before it made a thread");
            }
            name = "key " + (numbered.size() + 1);
            numbered.put(key, name);
        }
        return name;
    }
}
