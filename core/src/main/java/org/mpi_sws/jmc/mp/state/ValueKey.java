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
        /**
         * The text of the key of {@code null}.
         *
         * @return {@code "null"}
         */
        @Override
        public String toString() {
            return "null";
        }
    };

    /**
     * A task id with its role. {@link Tid} itself cannot stand in a key, since its {@code equals} ignores the
     * role.
     *
     * @param raw the id
     * @param role the role; the empty string for none
     */
    private record TidPart(long raw, String role) {}

    /**
     * A structured value: its class and the keys of its parts, in order.
     *
     * @param type the runtime class of the value
     * @param parts the keys of its parts: components, elements, or alternating keys and values of a map
     */
    private record Node(Class<?> type, List<Object> parts) {}

    /**
     * A value compared by its own {@code equals}. The class is kept beside it, so that values of two classes
     * are never equal, whatever their {@code equals} says.
     *
     * @param type the runtime class of the value
     * @param value the value itself
     */
    private record Leaf(Class<?> type, Object value) {}

    /**
     * The comparable form of the value: {@link #NULL}, a {@link TidPart}, a {@link Node} or a {@link Leaf};
     * never {@code null}.
     */
    private final Object repr;

    /** The hash code of {@link #repr}, computed once at construction. */
    private final int hash;

    /**
     * Creates a key.
     *
     * @param repr the comparable form of the value
     */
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

    /**
     * Computes the comparable form of a value, by recursion over its structure. It does not end for a value
     * that contains itself.
     *
     * @param v the value; may be {@code null}
     * @return its comparable form; never {@code null}
     * @throws IllegalArgumentException if a record's component field cannot be read
     */
    private static Object repr(Object v) {
        if (v == null) {
            return NULL;
        }
        if (v instanceof Tid t) {
            return new TidPart(t.raw(), t.role());
        }
        Class<?> type = v.getClass();
        // Records are tested before the collections: a record that also implements Collection or Map is keyed
        // by the fields it holds, not by what its iterator returns.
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
            // Iteration order, for a set too: the program can observe it.
            for (Object e : c) {
                parts.add(repr(e));
            }
            return new Node(type, parts);
        }
        if (v instanceof Map<?, ?> m) {
            // Keys and values alternate in one list, so each key stands right before its value.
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
            // Read by reflection, which works for arrays of primitives too: their elements arrive boxed.
            int n = Array.getLength(v);
            List<Object> parts = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                parts.add(repr(Array.get(v, i)));
            }
            return new Node(type, parts);
        }
        // No known structure: the value's own equals decides.
        return new Leaf(type, v);
    }

    /**
     * Reads the field behind a record component. The accessor is not used, because a record may override it
     * to return something else than it holds.
     *
     * @param record the record
     * @param c the component
     * @return the value of the field; may be {@code null}
     * @throws IllegalArgumentException if the field cannot be read
     */
    private static Object component(Object record, RecordComponent c) {
        try {
            Field field = record.getClass().getDeclaredField(c.getName());
            field.setAccessible(true);
            return field.get(record);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Failing is the safe answer: a key without this component could make two different values equal.
            // The runtime exceptions include the refusal of a module that does not open the record's package.
            throw new IllegalArgumentException(
                    "cannot read component " + c.getName() + " of " + record.getClass().getName(), e);
        }
    }

    /**
     * Whether the argument is the key of a value with the same structure and the same parts.
     *
     * @param o the object to compare with
     * @return {@code true} iff {@code o} is an equal key
     */
    @Override
    public boolean equals(Object o) {
        return o instanceof ValueKey k && k.hash == hash && k.repr.equals(repr);
    }

    /**
     * The hash code computed at construction.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return hash;
    }

    /**
     * The comparable form of the value as text.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return repr.toString();
    }
}
