package org.mpi_sws.jmc.mp.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@link ValueKey}: two values get equal keys only if a receiver cannot tell them apart through
 * the structure the key keeps (task ids with their roles, records, collections, maps, optionals,
 * arrays, in iteration order, with runtime classes), and equal values built separately get equal
 * keys.
 */
class ValueKeyTest {

    private record M(Object x) {}

    private record Pair(Object a, Object b) {}

    private record Outer(M inner, int n) {}

    private enum Colour {
        RED,
        GREEN {
            @Override
            public String toString() {
                return "green";
            }
        }
    }

    private static final Tid WITH_ROLE = Tid.of(2, "a");
    private static final Tid NO_ROLE = Tid.of(2);

    private static void same(Object x, Object y) {
        ValueKey kx = ValueKey.of(x);
        ValueKey ky = ValueKey.of(y);
        assertEquals(kx, ky, x + " vs " + y);
        assertEquals(kx.hashCode(), ky.hashCode(), "hash of " + x + " vs " + y);
    }

    private static void differ(Object x, Object y) {
        assertNotEquals(ValueKey.of(x), ValueKey.of(y), x + " vs " + y);
        assertNotEquals(ValueKey.of(y), ValueKey.of(x), y + " vs " + x);
    }

    private static Set<Integer> linkedView(int... xs) {
        Set<Integer> s = new LinkedHashSet<>();
        for (int x : xs) {
            s.add(x);
        }
        return Collections.unmodifiableSet(s);
    }

    /** The two task ids are equal by {@code equals}, yet a receiver reads the role. */
    @Test
    void tidRoleInRecord() {
        assertEquals(WITH_ROLE, NO_ROLE);
        differ(new M(WITH_ROLE), new M(NO_ROLE));
        differ(WITH_ROLE, NO_ROLE);
        same(new M(Tid.of(2, "a")), new M(WITH_ROLE));
        differ(new M(Tid.of(2)), new M(Tid.of(3)));
    }

    @Test
    void tidRoleInSet() {
        assertEquals(Set.of(WITH_ROLE), Set.of(NO_ROLE));
        differ(Set.of(WITH_ROLE), Set.of(NO_ROLE));
        differ(new M(Set.of(WITH_ROLE)), new M(Set.of(NO_ROLE)));
    }

    @Test
    void tidRoleAsMapKey() {
        assertEquals(Map.of(WITH_ROLE, 1), Map.of(NO_ROLE, 1));
        differ(Map.of(WITH_ROLE, 1), Map.of(NO_ROLE, 1));
        differ(new M(Map.of(WITH_ROLE, 1)), new M(Map.of(NO_ROLE, 1)));
    }

    @Test
    void tidRoleAsMapValue() {
        assertEquals(Map.of(1, WITH_ROLE), Map.of(1, NO_ROLE));
        differ(Map.of(1, WITH_ROLE), Map.of(1, NO_ROLE));
        differ(new M(Map.of(1, WITH_ROLE)), new M(Map.of(1, NO_ROLE)));
    }

    /** Equal sets with different iteration orders: the order is observable, so the keys differ. */
    @Test
    void setIterationOrder() {
        Set<Integer> a = linkedView(1, 2);
        Set<Integer> b = linkedView(2, 1);
        assertEquals(a, b);
        assertEquals(a.getClass(), b.getClass());
        differ(a, b);
        differ(new M(a), new M(b));
        same(linkedView(1, 2), linkedView(1, 2));
    }

    /** Equal maps with different iteration orders differ too. */
    @Test
    void mapIterationOrder() {
        Map<Integer, String> a = new LinkedHashMap<>();
        a.put(1, "x");
        a.put(2, "y");
        Map<Integer, String> b = new LinkedHashMap<>();
        b.put(2, "y");
        b.put(1, "x");
        assertEquals(a, b);
        differ(a, b);
        same(a, new LinkedHashMap<>(a));
    }

    /** The runtime class is part of the key. */
    @Test
    void runtimeClassOfList() {
        List<Integer> immutable = List.of(1);
        List<Integer> view = Collections.unmodifiableList(new ArrayList<>(List.of(1)));
        assertEquals(immutable, view);
        differ(immutable, view);
        differ(new M(immutable), new M(view));
        differ(List.of(1), new ArrayList<>(List.of(1)));
        differ(Integer.valueOf(1), Long.valueOf(1));
        differ(new M(1), List.of(1));
        differ(List.of(1, 2), List.of(2, 1));
    }

    /** Equal records over equal lists built separately are equal, and hash equal. */
    @Test
    void equalRecordsOverEqualLists() {
        same(new M(List.of(1, 2)), new M(List.of(1, 2)));
        same(new M(new ArrayList<>(List.of(1, 2))), new M(new ArrayList<>(List.of(1, 2))));
        same(new Pair(List.of("a"), Map.of("k", List.of(3))), new Pair(List.of("a"), Map.of("k", List.of(3))));
        same(new M(Set.of(NO_ROLE)), new M(Set.of(Tid.of(2))));
    }

    @Test
    void nestedRecords() {
        same(new Outer(new M(List.of(1)), 5), new Outer(new M(List.of(1)), 5));
        differ(new Outer(new M(WITH_ROLE), 5), new Outer(new M(NO_ROLE), 5));
        differ(new Outer(new M(1), 5), new Outer(new M(1), 6));
        differ(new Pair(1, 2), new Pair(2, 1));
        differ(new M(new M(1)), new M(new Outer(new M(1), 0)));
    }

    @Test
    void optionals() {
        same(Optional.empty(), Optional.empty());
        same(Optional.of(List.of(1)), Optional.of(List.of(1)));
        differ(Optional.of(WITH_ROLE), Optional.of(NO_ROLE));
        differ(Optional.of(1), Optional.empty());
        differ(Optional.empty(), List.of());
        differ(Optional.of(1), List.of(1));
    }

    /** Arrays are compared by runtime class and content, not by identity. */
    @Test
    void arrays() {
        same(new int[] {1, 2}, new int[] {1, 2});
        same(new M(new int[] {1, 2}), new M(new int[] {1, 2}));
        differ(new int[] {1, 2}, new int[] {2, 1});
        differ(new int[] {1}, new long[] {1});
        differ(new int[] {1}, new Integer[] {1});
        differ(new Object[] {WITH_ROLE}, new Object[] {NO_ROLE});
        differ(new int[] {1}, List.of(1));
        differ(new double[] {0.0}, new double[] {-0.0});
    }

    @Test
    void nulls() {
        same(null, null);
        same(new M(null), new M(null));
        differ(null, "null");
        differ(new M(null), new M("null"));
        differ(new M(null), new M(Optional.empty()));
        same(Collections.singletonList(null), Collections.singletonList(null));
    }

    @Test
    void enums() {
        same(Colour.RED, Colour.RED);
        same(new M(Colour.GREEN), new M(Colour.GREEN));
        differ(Colour.RED, Colour.GREEN);
        differ(Colour.RED, "RED");
    }

    /** Leaves keep what their own {@code equals} keeps: signed zero, decimal scale, strings. */
    @Test
    void leaves() {
        differ(0.0, -0.0);
        differ(new M(0.0), new M(-0.0));
        differ(new java.math.BigDecimal("1.0"), new java.math.BigDecimal("1.00"));
        same("abc", new String("abc"));
        differ("abc", "abd");
    }

    /**
     * A map entry on its own is structured: its class, the key of its key and the key of its value.
     * The JDK entries compare by the {@code equals} of their parts, which ignores the task-id role.
     */
    @Test
    void mapEntryOnItsOwn() {
        assertEquals(Map.entry(WITH_ROLE, 1), Map.entry(NO_ROLE, 1));
        differ(Map.entry(WITH_ROLE, 1), Map.entry(NO_ROLE, 1));
        differ(Map.entry(1, WITH_ROLE), Map.entry(1, NO_ROLE));
        differ(List.of(Map.entry(WITH_ROLE, 1)), List.of(Map.entry(NO_ROLE, 1)));
        differ(new M(Map.entry(1, WITH_ROLE)), new M(Map.entry(1, NO_ROLE)));
        differ(
                new java.util.AbstractMap.SimpleImmutableEntry<>(WITH_ROLE, 1),
                new java.util.AbstractMap.SimpleImmutableEntry<>(NO_ROLE, 1));
        // The class is kept: entries equal by equals, of different classes.
        assertEquals(Map.entry(1, 2), new java.util.AbstractMap.SimpleImmutableEntry<>(1, 2));
        differ(Map.entry(1, 2), new java.util.AbstractMap.SimpleImmutableEntry<>(1, 2));
        differ(
                new java.util.AbstractMap.SimpleEntry<>(1, 2),
                new java.util.AbstractMap.SimpleImmutableEntry<>(1, 2));
        // Key and value are kept apart and in place.
        differ(Map.entry(1, 2), Map.entry(2, 1));
        differ(Map.entry(1, 2), Map.entry(1, 3));
        differ(Map.entry(1, 2), List.of(1, 2));
        // Equal entries built separately.
        same(Map.entry(Tid.of(2, "a"), List.of(1)), Map.entry(WITH_ROLE, List.of(1)));
        same(
                new java.util.AbstractMap.SimpleImmutableEntry<>(1, new M(NO_ROLE)),
                new java.util.AbstractMap.SimpleImmutableEntry<>(1, new M(Tid.of(2))));
    }

    /** A record whose accessor hides its field. */
    private record Hidden(int x) {
        @Override
        public int x() {
            return 0;
        }

        int raw() {
            return x;
        }
    }

    /** A record whose accessor returns an immutable copy of its field. */
    private record Copied(List<Integer> xs) {
        @Override
        public List<Integer> xs() {
            return List.copyOf(xs);
        }
    }

    /**
     * A record's key is built from its component fields, not from what its accessors return: two
     * records whose accessor answers the same but whose fields differ (also by equals, and by
     * another method) get different keys; an accessor that copies does not hide the field's
     * runtime class. Equal fields still give equal keys.
     */
    @Test
    void recordFieldsNotAccessors() {
        Hidden one = new Hidden(1);
        Hidden two = new Hidden(2);
        assertEquals(one.x(), two.x());
        assertNotEquals(one.raw(), two.raw());
        assertNotEquals(one, two);
        differ(one, two);
        same(new Hidden(1), new Hidden(1));

        Copied mutable = new Copied(new ArrayList<>(List.of(1)));
        Copied immutable = new Copied(List.of(1));
        assertEquals(mutable.xs().getClass(), immutable.xs().getClass());
        differ(mutable, immutable);
        same(new Copied(new ArrayList<>(List.of(1))), new Copied(new ArrayList<>(List.of(1))));
        differ(new M(new Hidden(1)), new M(new Hidden(2)));
    }

    /**
     * Keys are compared by structure, not by hash alone: {@code "Aa"} and {@code "BB"} have equal
     * hash codes, and so do lists and records of them, yet their keys differ.
     */
    @Test
    void equalHashesDifferentKeys() {
        assertEquals("Aa".hashCode(), "BB".hashCode());
        for (Object[] pair : new Object[][] {
            {"Aa", "BB"}, {List.of("Aa"), List.of("BB")}, {new M("Aa"), new M("BB")}}) {
            assertEquals(ValueKey.of(pair[0]).hashCode(), ValueKey.of(pair[1]).hashCode(), "hash collision");
            differ(pair[0], pair[1]);
        }
    }
}
