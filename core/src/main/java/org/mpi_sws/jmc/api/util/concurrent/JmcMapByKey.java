package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.Generation;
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
 *   <li>any other key has a number if main has added it before the program made another thread, in
 *       the order of the additions. Until then a key without a number is absent, and main reads
 *       that without an event, as no other task can take part. Later the order of the additions
 *       can differ between executions, so a key without a number ends the check as not supported.
 *       As in the JDK, only a key that is in the map is kept: the program can change any other.
 * </ul>
 *
 * <p>All these accesses are in the one synchronization order of the strategy. So two threads that each
 * put a key and then get the key of the other never both get null. The documentation of the JDK's class
 * excludes this too; the rule of the memory model for concurrent collections alone does not.
 *
 * @param <V> the type of the values
 */
final class JmcMapByKey<V> {

    /** The owner in the events of a location; the strategy takes such a location for volatile. */
    static final String OWNER = "[key]";

    private static final String DESCRIPTOR = "Ljava/lang/Object;";

    /** The instance in the events. */
    private final JmcConcurrentHashMap<?, V> map;

    /** Stands for a read to which the strategy supplies no value. */
    private static final Object NO_VALUE = new Object();

    /** The execution that has made the map: the strategy forgets the content at its end. */
    private final long generation = Generation.current();

    /** A key for each name that is made of a value. */
    private final Map<String, Object> named = new HashMap<>();

    /** The names of the other keys, which are all in the map. */
    private final Map<Object, String> numbered = new HashMap<>();

    /** Reports one access, so that the strategy knows which task has made the map. */
    JmcMapByKey(JmcConcurrentHashMap<?, V> map) {
        this.map = map;
        JmcRuntimeUtils.writeEventWithoutYield(map, null, OWNER, "", DESCRIPTOR);
        JmcRuntime.yield();
    }

    /** Whether the map belongs to an earlier execution, so that its content is lost. */
    boolean isOld() {
        return generation != Generation.current();
    }

    V get(Object key) {
        Objects.requireNonNull(key);
        String name = name(key, false);
        if (name == null) {
            JmcRuntime.countStep(); // ends a loop of lookups at the bound for events
            return null;
        }
        JmcRuntimeUtils.readEventWithoutYield(map, OWNER, name, DESCRIPTOR);
        return yieldRead();
    }

    V put(Object key, V value, boolean onlyIfAbsent) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        String name = name(key, true);
        JmcRuntimeUtils.updateEventWithoutYield(
                map, OWNER, name, DESCRIPTOR, old -> !onlyIfAbsent || old == null, old -> value);
        return yieldRead();
    }

    /** Returns the value that the strategy supplies; there is no other copy of the content. */
    @SuppressWarnings("unchecked")
    private V yieldRead() {
        Object value = JmcRuntimeUtils.yieldRead(NO_VALUE);
        if (value == NO_VALUE) {
            throw JmcConcurrentHashMap.unsupported("a strategy that supplies no value");
        }
        return (V) value;
    }

    /**
     * Returns the name of the location of a key.
     *
     * @param add whether the call adds the key if it is absent
     * @return the name, or null if the key is absent and only main has run
     */
    private String name(Object key, boolean add) {
        String name = nameOfValue(key);
        if (name == null) {
            return number(key, add);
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

    private String number(Object key, boolean add) {
        String name = numbered.get(key);
        if (name == null) {
            if (!JmcTaskName.onlyMain()) {
                throw JmcConcurrentHashMap.unsupported(
                        "under jmt a key that is no string, boxed value, enum constant or class and"
                                + " that main has not put into the map before it made a thread");
            }
            if (add) {
                name = "key " + (numbered.size() + 1);
                numbered.put(key, name);
            }
        }
        return name;
    }
}
