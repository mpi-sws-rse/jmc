package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckAssumptions;
import org.mpi_sws.jmc.runtime.CheckLimits;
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
 * <p>So a key of the program whose {@code equals} accepts a string, against the contract of {@code
 * equals}, does not find the entry of that string.
 *
 * <p>Each of these accesses is one action in the order that Java gives the accesses to volatile
 * fields and the locks. So a check misses executions in which a lookup misses an update against such an
 * order: one thread puts a key and then reads 0 from a volatile field, another writes 1 to the field
 * and then finds the key absent. The formal rule of the documentation does not exclude this: it orders
 * only a lookup that reports a value after the update of that value. The JDK reads a bin in acquire
 * mode, which does not exclude it either. The result names this assumption, and the report the limit.
 *
 * @param <V> the type of the values
 */
final class JmcMapByKey<V> {

    /** The owner in the events of a location; the strategy takes such a location for volatile. */
    static final String OWNER = "[key]";

    private static final String DESCRIPTOR = "Ljava/lang/Object;";

    /** The instance in the events. */
    private final JmcConcurrentHashMap<?, V> map;

    /** What a check does not cover in which a thread looks up a key. */
    static final String ORDER_LIMIT =
            "ConcurrentHashMap under jmt: each call is one action in the order Java gives the volatile"
                    + " accesses and the locks; executions in which a lookup misses an update of"
                    + " another thread against this order are not covered.";

    /** The same as a part of the result. */
    static final String ORDER_ASSUMPTION =
            "each call of a ConcurrentHashMap is one action in the order Java gives the volatile"
                    + " accesses and the locks";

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
        JmcRuntimeUtils.created(map);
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
        noteOrder();
        JmcRuntimeUtils.readEventWithoutYield(map, OWNER, name, DESCRIPTOR);
        return yieldRead();
    }

    V put(Object key, V value, boolean onlyIfAbsent) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        String name = name(key, true);
        if (onlyIfAbsent) {
            noteOrder(); // in the JDK it can return a value that it finds without a lock
        }
        JmcRuntimeUtils.updateEventWithoutYield(
                map, OWNER, name, DESCRIPTOR, old -> !onlyIfAbsent || old == null, old -> value);
        return yieldRead();
    }

    private static void noteOrder() {
        if (!JmcTaskName.onlyMain()) {
            CheckLimits.note(ORDER_LIMIT);
            CheckAssumptions.note(ORDER_ASSUMPTION);
        }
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
