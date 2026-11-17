package org.mpi_sws.jmc.mp.state;

import org.mpi_sws.jmc.mp.events.Tid;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The identity of a value inside a state key: equal keys mean that the program cannot tell the two
 * values apart, as far as the structure below goes.
 *
 * <p>{@code equals} of a value is not enough. {@link Tid#equals} ignores the role, yet
 * {@link Tid#role()} is observable; two equal sets can iterate in different orders. A key therefore
 * keeps, by recursion:
 * <ul>
 *   <li>a {@link Tid}: its id and its role;</li>
 *   <li>a record: its class and the keys of its component <em>fields</em>, in declaration order
 *       (the fields, not what the accessors return: an accessor can be overridden to return something
 *       else, and what the record holds is what its other methods can show);</li>
 *   <li>a {@link Collection}, an {@link Optional} or an array: its runtime class and the keys of its
 *       elements <em>in iteration order</em> (also for a set: its iteration order is observable);</li>
 *   <li>a {@link Map}: its runtime class and, in iteration order, the pair of keys of each entry's
 *       key and value; a {@link java.util.Map.Entry} on its own: its class and the keys of its key
 *       and value;</li>
 *   <li>any other object: its class and the object itself, compared by its own {@code equals}.</li>
 * </ul>
 * Runtime classes are part of the key, so an immutable list and an unmodifiable view with the same
 * elements have different keys. This gives fewer equal keys, never a wrong one.
 *
 * <p>What the key does not keep remains the program's obligation; no code may observe it:
 * <ul>
 *   <li>whatever an object compared by its {@code equals} (its own or an inherited one) hides;</li>
 *   <li>fields of a collection, map or entry class other than its elements (a subclass of a list with
 *       an extra field), and the comparator of a sorted container;</li>
 *   <li>object identity, which includes {@code equals} of a record or a list over an array component
 *       (it compares arrays by identity, while the key compares their elements).</li>
 * </ul>
 *
 * <p>A key is built once from a value that must not change afterwards (message values are
 * immutable). The value must be finite: a container that contains itself has no key.
 */
public final class ValueKey {

    /** The key of {@code null}. */
    private static final Object NULL = new Object() {
        @Override
        public String toString() {
            return "null";
        }
    };

    /** A task id with its role. */
    private record TidPart(long raw, String role) {}

    /** A structured value: its class and the keys of its parts, in order. */
    private record Node(Class<?> type, List<Object> parts) {}

    /** A value compared by its own {@code equals}. */
    private record Leaf(Class<?> type, Object value) {}

    private final Object repr;
    private final int hash;

    private ValueKey(Object repr) {
        this.repr = repr;
        this.hash = repr.hashCode();
    }

    /**
     * The key of a value.
     *
     * @param value the value; may be {@code null}
     * @return its key
     * @throws IllegalArgumentException if a record's component field cannot be read (a record of a
     *     module that does not open its package, for instance)
     */
    public static ValueKey of(Object value) {
        return new ValueKey(repr(value));
    }

    private static Object repr(Object v) {
        if (v == null) {
            return NULL;
        }
        if (v instanceof Tid t) {
            return new TidPart(t.raw(), t.role());
        }
        Class<?> type = v.getClass();
        if (type.isRecord()) {
            RecordComponent[] components = type.getRecordComponents();
            List<Object> parts = new ArrayList<>(components.length);
            for (RecordComponent c : components) {
                parts.add(repr(component(v, c)));
            }
            return new Node(type, parts);
        }
        if (v instanceof Collection<?> c) {
            List<Object> parts = new ArrayList<>(c.size());
            for (Object e : c) {
                parts.add(repr(e));
            }
            return new Node(type, parts);
        }
        if (v instanceof Map<?, ?> m) {
            List<Object> parts = new ArrayList<>(2 * m.size());
            for (Map.Entry<?, ?> e : m.entrySet()) {
                parts.add(repr(e.getKey()));
                parts.add(repr(e.getValue()));
            }
            return new Node(type, parts);
        }
        if (v instanceof Map.Entry<?, ?> e) {
            return new Node(type, List.of(repr(e.getKey()), repr(e.getValue())));
        }
        if (v instanceof Optional<?> o) {
            return new Node(type, o.isPresent() ? List.of(repr(o.get())) : List.of());
        }
        if (type.isArray()) {
            int n = Array.getLength(v);
            List<Object> parts = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                parts.add(repr(Array.get(v, i)));
            }
            return new Node(type, parts);
        }
        return new Leaf(type, v);
    }

    private static Object component(Object record, RecordComponent c) {
        try {
            Field field = record.getClass().getDeclaredField(c.getName());
            field.setAccessible(true);
            return field.get(record);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalArgumentException(
                    "cannot read component " + c.getName() + " of " + record.getClass().getName(), e);
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ValueKey k && k.hash == hash && k.repr.equals(repr);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return repr.toString();
    }
}
