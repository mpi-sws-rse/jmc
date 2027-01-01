package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.obligation.S5AddedTest.Row;

/**
 * Hashed collections are refused entirely, ordered ones beside an own equals, hashCode or compareTo, and lists of own objects
 * stay: S5-TESTS.md 20 (OR, LI) and change 23. value() is 0 if the construct does what it should.
 */
@SuppressWarnings({"unused", "rawtypes", "unchecked"})
class S5KeptTest {

    /** Refused or failed, but proved in none of 40 runs. */
    private static void never(List<Row> rows) {
        List<String> wrong = new ArrayList<>();
        for (Row row : rows) {
            Map<String, Integer> n = new TreeMap<>();
            for (int i = 0; i < 40; i++) {
                n.merge(S5ScanTest.run(row.machine().apply(0), 1).answer().name(), 1, Integer::sum);
            }
            System.out.println("S5 RATE never, " + row.what() + " runs=40: " + n);
            if (n.containsKey("PROVED_UNDER_THE_ASSUMPTIONS")) {
                wrong.add(row.what() + " " + n);
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void or_created() {
        S5AddedTest.refused(List.of(
                new Row("HashMap", K000::new),
                new Row("HashSet", K001::new),
                new Row("Hashtable", K002::new),
                new Row("IdentityHashMap", K003::new),
                new Row("WeakHashMap", K004::new),
                new Row("ConcurrentHashMap", K005::new),
                new Row("Map.of", K006::new),
                new Row("Map.of()", K007::new),
                new Row("Map.ofEntries", K008::new),
                new Row("Map.copyOf", K009::new),
                new Row("Set.of", K010::new),
                new Row("Set.copyOf", K011::new),
                new Row("Collections.newSetFromMap", K012::new),
                new Row("HashMap::new", K013::new),
                new Row("HashSet::new", K014::new)));
    }

    @Test
    void or_keysPlain() {
        S5AddedTest.accepted(List.of(
                new Row("LinkedHashSet of texts", K015::new),
                new Row("LinkedHashMap, Integer keys", K016::new),
                new Row("LinkedHashMap, get and containsKey", K017::new)));
    }

    @Test
    void or_keysRefused() {
        S5AddedTest.refused(List.of(
                new Row("own class with hashCode", K018::new),
                new Row("LinkedHashSet of own objects", K019::new),
                new Row("LinkedHashSet of a list of own objects", K020::new),
                new Row("LinkedHashSet, addAll", K021::new),
                new Row("TreeSet of own Comparables", K022::new),
                new Row("TreeMap, own Comparable", K023::new),
                new Row("get with an own object", K024::new),
                new Row("computeIfAbsent", K025::new),
                new Row("m::put", K026::new),
                new Row("Map::put", K027::new),
                new Row("key out of a list", K028::new),
                new Row("list of own objects as a key", K029::new),
                new Row("equals of maps, own values", K030::new),
                new Row("AbstractList as a key", K031::new),
                new Row("bridge of a generic class", K032::new),
                new Row("compareTo through two interfaces", K033::new),
                new Row("naturalOrder", K034::new),
                new Row("comparing by a part with compareTo", K035::new)));
    }

    @Test
    void li_states() {
        S5AddedTest.accepted(List.of(
                new Row("list of own objects", K036::new),
                new Row("array of own objects", K037::new)));
    }

    @Test
    void li_either() {
        S5AddedTest.recorded(List.of(
                new Row("contains", K038::new),
                new Row("indexOf", K039::new),
                new Row("remove an object", K040::new),
                new Row("List.equals", K041::new),
                new Row("ArrayDeque.contains", K042::new),
                new Row("LinkedList.contains", K043::new),
                new Row("contains that throws", K044::new),
                new Row("sort, own comparator", K045::new),
                new Row("sort, own Comparables", K046::new),
                new Row("Collections.sort, own Comparables", K047::new),
                new Row("Arrays.sort, own Comparables", K048::new),
                new Row("Arrays.equals", K049::new),
                new Row("Arrays.asList", K050::new),
                new Row("Objects.equals", K051::new),
                new Row("record equals", K052::new),
                new Row("String.valueOf of characters", K053::new),
                new Row("Collections.unmodifiableList", K054::new),
                new Row("Collections.reverse", K055::new),
                new Row("Collections.swap", K056::new),
                new Row("Collections.nCopies", K057::new),
                new Row("EnumMap", K058::new)));
    }

    @Test
    void li_never() {
        never(List.of(
                new Row("contains by identity", K059::new),
                new Row("sort by Object::hashCode", K060::new),
                new Row("sort by a lambda with hashCode", K061::new),
                new Row("sort(null), compareTo by identity", K062::new),
                new Row("Arrays.sort, compareTo by identity", K063::new),
                new Row("Arrays.hashCode", K064::new),
                new Row("Objects.hash", K065::new),
                new Row("Objects.hashCode", K066::new),
                new Row("List.of, hashCode", K067::new),
                new Row("Arrays.asList, hashCode", K068::new),
                new Row("ArrayList, hashCode", K069::new),
                new Row("record, hashCode", K070::new),
                new Row("enum, hashCode", K071::new),
                new Row("Collections.shuffle", K072::new),
                new Row("list as an Object, hashCode", K073::new),
                new Row("list of lists, hashCode", K074::new)));
    }

    @Test
    void or_keysWithoutOwnMethods() {
        S5AddedTest.accepted(List.of(
                new Row("own class", K075::new),
                new Row("record", K076::new),
                new Row("enum", K077::new),
                new Row("interface type", K078::new),
                new Row("Object", K079::new),
                new Row("type variable", K080::new),
                new Row("raw type", K081::new),
                new Row("variable of type Map", K082::new)));
    }

    @Test
    void or_compared() {
        S5AddedTest.recorded(List.of(
                new Row("comparing by a number", K083::new),
                new Row("comparing by a function that counts", K084::new),
                new Row("lambda as a key of a TreeMap", K085::new),
                new Row("lambda as a key of a LinkedHashMap", K086::new)));
    }

    // ---------------------------------------------------------------- a map that a machine holds

    private static final class Holds2 extends S5Loop {
        private final Object held;

        Holds2(Object held) {
            this.held = held;
        }
    }

    @Test
    void or_held() {
        Map<Object, Integer> own = new LinkedHashMap<>();
        own.put(new Asked(0, new int[1]), 0);
        Object[] all = {new HashMap<String, Integer>(), new HashSet<String>(), Map.of("a", 0), Set.of("a"), own,
            new TreeSet<>(List.of(new Placed(0, new int[1])))};
        for (Object held : all) {
            Report r = S5ScanTest.run(new Holds2(held), 1);
            System.out.println("S5 GUIDE held " + held.getClass().getName() + ": " + r.answer().name());
            assertEquals(Answer.UNSUPPORTED, r.answer(), held.getClass() + ": " + r);
            assertEquals(0, r.programs(), r.toString());
        }
        Map<Object, Integer> bare = new LinkedHashMap<>();
        bare.put(new Bare(), 0);
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, S5ScanTest.run(new Holds2(bare), 1).answer());
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, S5ScanTest.run(new Holds2(new LinkedHashSet<>(List.of(new Key(0)))), 1).answer());
    }

    // ---------------------------------------------------------------- what the programs use

    private static final class Bare { }

    private enum Side { LEFT, RIGHT }

    private interface Thing { }

    private record Key(int n) implements Thing { }

    private record Part(Placed p) { }

    private static final class Short extends java.util.AbstractList<Integer> {
        @Override
        public Integer get(int index) {
            return 0;
        }

        @Override
        public int size() {
            return 1;
        }
    }

    private abstract static class Generic<T extends Generic<T>> implements Comparable<T> {
        private final int[] n;

        Generic(int[] n) {
            this.n = n;
        }

        @Override
        public int compareTo(T other) {
            n[0]++;
            return 0;
        }
    }

    private static final class Bridged extends Generic<Bridged> {
        Bridged(int[] n) {
            super(n);
        }
    }

    private interface First<T> extends Comparable<T> {
        int[] asked();

        @Override
        default int compareTo(T other) {
            asked()[0]++;
            return 0;
        }
    }

    private interface Between<T> extends First<T> { }

    private record Second(int[] asked) implements Between<Second> { }

    private record Holds(Bare b) { }

    private record Two(Asked a, Asked b) { }

    private interface Puts<K> {
        Integer put(Map<K, Integer> m, K key, Integer value);
    }

    private static <K, V> void putIn(Map<K, V> m, K key, V value) {
        m.put(key, value);
    }

    /** Counts the questions. */
    private static final class Asked {
        private final int id;
        private final int[] n;

        Asked(int id, int[] n) {
            this.id = id;
            this.n = n;
        }

        @Override
        public boolean equals(Object o) {
            n[0]++;
            return o instanceof Asked a && a.id == id;
        }

        @Override
        public int hashCode() {
            return 5;
        }
    }

    private static final class Placed implements Comparable<Placed> {
        private final int id;
        private final int[] n;

        Placed(int id, int[] n) {
            this.id = id;
            this.n = n;
        }

        @Override
        public int compareTo(Placed other) {
            n[0]++;
            return id - other.id;
        }
    }

    private static final class Answers {
        private final boolean fails;

        Answers(boolean fails) {
            this.fails = fails;
        }

        @Override
        public boolean equals(Object o) {
            if (fails) {
                throw new IllegalStateException("s5");
            }
            return false;
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    private static final class ByIdentity implements Comparable<ByIdentity> {
        @Override
        public boolean equals(Object o) {
            return (super.hashCode() & 1) == 1;
        }

        @Override
        public int hashCode() {
            return 0;
        }

        @Override
        public int compareTo(ByIdentity other) {
            return super.hashCode() - other.number();
        }

        private int number() {
            return super.hashCode();
        }
    }

    private static final class K000 extends S5AddedTest.Biased {
        K000(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new HashMap<String, Integer>().size();
        }
    }

    private static final class K001 extends S5AddedTest.Biased {
        K001(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new HashSet<String>().size();
        }
    }

    private static final class K002 extends S5AddedTest.Biased {
        K002(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new java.util.Hashtable<String, Integer>().size();
        }
    }

    private static final class K003 extends S5AddedTest.Biased {
        K003(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new java.util.IdentityHashMap<String, Integer>().size();
        }
    }

    private static final class K004 extends S5AddedTest.Biased {
        K004(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new java.util.WeakHashMap<String, Integer>().size();
        }
    }

    private static final class K005 extends S5AddedTest.Biased {
        K005(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new java.util.concurrent.ConcurrentHashMap<String, Integer>().size();
        }
    }

    private static final class K006 extends S5AddedTest.Biased {
        K006(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Map.of("a", 0).size() - 1;
        }
    }

    private static final class K007 extends S5AddedTest.Biased {
        K007(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Map.of().size();
        }
    }

    private static final class K008 extends S5AddedTest.Biased {
        K008(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Map.ofEntries(Map.entry("a", 0)).size() - 1;
        }
    }

    private static final class K009 extends S5AddedTest.Biased {
        K009(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Map.copyOf(new TreeMap<String, Integer>()).size();
        }
    }

    private static final class K010 extends S5AddedTest.Biased {
        K010(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Set.of("a").size() - 1;
        }
    }

    private static final class K011 extends S5AddedTest.Biased {
        K011(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Set.copyOf(List.of("a")).size() - 1;
        }
    }

    private static final class K012 extends S5AddedTest.Biased {
        K012(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<String, Boolean>()).size();
        }
    }

    private static final class K013 extends S5AddedTest.Biased {
        K013(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return ((Supplier<Map<String, Integer>>) HashMap::new).get().size();
        }
    }

    private static final class K014 extends S5AddedTest.Biased {
        K014(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return ((Supplier<Set<String>>) HashSet::new).get().size();
        }
    }

    private static final class K015 extends S5AddedTest.Biased {
        K015(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashSet<String> s = new LinkedHashSet<>();
            s.add("b");
            s.add("a");
            for (String x : s) {
                return x.equals("b") ? 0 : 1;
            }
            return 7;
        }
    }

    private static final class K016 extends S5AddedTest.Biased {
        K016(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Integer, Integer> m = new LinkedHashMap<>();
            m.put(5, 0);
            m.put(4, 1);
            for (int x : m.values()) {
                return x;
            }
            return 7;
        }
    }

    private static final class K017 extends S5AddedTest.Biased {
        K017(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("a", 0);
            return m.containsKey("a") ? m.get("a") : 1;
        }
    }

    private static final class K018 extends S5AddedTest.Biased {
        K018(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<Asked, Integer> m = new LinkedHashMap<>();
            m.put(new Asked(0, n), 0);
            return m.size() - 1;
        }
    }

    private static final class K019 extends S5AddedTest.Biased {
        K019(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashSet<Asked> s = new LinkedHashSet<>();
            s.add(new Asked(0, n));
            return s.size() - 1;
        }
    }

    private static final class K020 extends S5AddedTest.Biased {
        K020(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            return new LinkedHashSet<>(l).size() - 3;
        }
    }

    private static final class K021 extends S5AddedTest.Biased {
        K021(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            LinkedHashSet<Asked> s = new LinkedHashSet<>();
            s.addAll(l);
            return s.size() - 3;
        }
    }

    private static final class K022 extends S5AddedTest.Biased {
        K022(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            TreeSet<Placed> s = new TreeSet<>();
            s.add(new Placed(0, n));
            return s.size() - 1;
        }
    }

    private static final class K023 extends S5AddedTest.Biased {
        K023(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            TreeMap<Placed, Integer> m = new TreeMap<>();
            m.put(new Placed(0, n), 0);
            return m.size() - 1;
        }
    }

    private static final class K024 extends S5AddedTest.Biased {
        K024(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("a", 0);
            return m.get(new Asked(0, n)) == null ? 0 : 1;
        }
    }

    private static final class K025 extends S5AddedTest.Biased {
        K025(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<Asked, Integer> m = new LinkedHashMap<>();
            return m.computeIfAbsent(new Asked(0, n), k -> 0);
        }
    }

    private static final class K026 extends S5AddedTest.Biased {
        K026(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<Asked, Integer> m = new LinkedHashMap<>();
            BiFunction<Asked, Integer, Integer> f = m::put;
            f.apply(new Asked(0, n), 0);
            return m.size() - 1;
        }
    }

    private static final class K027 extends S5AddedTest.Biased {
        K027(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<Asked, Integer> m = new LinkedHashMap<>();
            Puts<Asked> f = Map::put;
            f.put(m, new Asked(0, n), 0);
            return m.size() - 1;
        }
    }

    private static final class K028 extends S5AddedTest.Biased {
        K028(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            LinkedHashMap<Object, Integer> m = new LinkedHashMap<>();
            m.put(l.get(0), 0);
            return m.size() - 1;
        }
    }

    private static final class K029 extends S5AddedTest.Biased {
        K029(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            LinkedHashMap<List<Asked>, Integer> m = new LinkedHashMap<>();
            m.put(l, 0);
            return m.size() - 1;
        }
    }

    private static final class K030 extends S5AddedTest.Biased {
        K030(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<String, Asked> m = new LinkedHashMap<>();
            m.put("a", new Asked(0, n));
            LinkedHashMap<String, Asked> o = new LinkedHashMap<>();
            o.put("a", new Asked(0, n));
            return m.equals(o) ? 0 : 1;
        }
    }

    private static final class K031 extends S5AddedTest.Biased {
        K031(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Object, Integer> m = new LinkedHashMap<>();
            m.put(new Short(), 0);
            return m.size() - 1;
        }
    }

    private static final class K032 extends S5AddedTest.Biased {
        K032(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<Object, Integer> m = new LinkedHashMap<>();
            m.put(new Bridged(n), 0);
            return m.size() - 1;
        }
    }

    private static final class K033 extends S5AddedTest.Biased {
        K033(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            TreeMap<Second, Integer> m = new TreeMap<>();
            m.put(new Second(n), 0);
            return m.size() - 1;
        }
    }

    private static final class K034 extends S5AddedTest.Biased {
        K034(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            TreeMap<Placed, Integer> m = new TreeMap<>(java.util.Comparator.naturalOrder());
            m.put(new Placed(0, n), 0);
            return m.size() - 1;
        }
    }

    private static final class K035 extends S5AddedTest.Biased {
        K035(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            TreeMap<Part, Integer> m = new TreeMap<>(java.util.Comparator.comparing(Part::p));
            m.put(new Part(new Placed(0, n)), 0);
            return m.size() - 1;
        }
    }

    private static final class K036 extends S5AddedTest.Biased {
        K036(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            int sum = 0;
            for (Asked a : l) {
                sum += a.id;
            }
            return sum - l.size() + l.get(0).id;
        }
    }

    private static final class K037 extends S5AddedTest.Biased {
        K037(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            Asked[] a = {new Asked(0, n), new Asked(1, n)};
            return a[0].id;
        }
    }

    private static final class K038 extends S5AddedTest.Biased {
        K038(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            return l.contains(new Asked(1, n)) ? n[0] - 2 : 1;
        }
    }

    private static final class K039 extends S5AddedTest.Biased {
        K039(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            return l.indexOf(new Asked(1, n)) + n[0] - 3;
        }
    }

    private static final class K040 extends S5AddedTest.Biased {
        K040(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            return l.remove(new Asked(1, n)) ? n[0] - 2 : 1;
        }
    }

    private static final class K041 extends S5AddedTest.Biased {
        K041(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            List<Asked> m = new ArrayList<>(l);
            m.set(0, new Asked(0, n));
            return l.equals(m) ? n[0] - 3 : 1;
        }
    }

    private static final class K042 extends S5AddedTest.Biased {
        K042(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            return new java.util.ArrayDeque<>(l).contains(new Asked(1, n)) ? n[0] - 2 : 1;
        }
    }

    private static final class K043 extends S5AddedTest.Biased {
        K043(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            return new java.util.LinkedList<>(l).contains(new Asked(1, n)) ? n[0] - 2 : 1;
        }
    }

    private static final class K044 extends S5AddedTest.Biased {
        K044(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Answers> l = new ArrayList<>();
            l.add(new Answers(false));
            try {
                return l.contains(new Answers(true)) ? 1 : 3;
            } catch (IllegalStateException e) {
                return 0;
            }
        }
    }

    private static final class K045 extends S5AddedTest.Biased {
        K045(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = new ArrayList<>();
            l.add(2);
            l.add(0);
            l.add(1);
            l.sort((a, b) -> a - b);
            return l.get(0);
        }
    }

    private static final class K046 extends S5AddedTest.Biased {
        K046(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Placed> l = new ArrayList<>();
            l.add(new Placed(2, n));
            l.add(new Placed(0, n));
            l.add(new Placed(1, n));
            l.sort(null);
            return l.get(0).id;
        }
    }

    private static final class K047 extends S5AddedTest.Biased {
        K047(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Placed> l = new ArrayList<>();
            l.add(new Placed(2, n));
            l.add(new Placed(0, n));
            l.add(new Placed(1, n));
            java.util.Collections.sort(l);
            return l.get(0).id;
        }
    }

    private static final class K048 extends S5AddedTest.Biased {
        K048(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            Placed[] a = {new Placed(1, n), new Placed(0, n)};
            java.util.Arrays.sort(a);
            return a[0].id;
        }
    }

    private static final class K049 extends S5AddedTest.Biased {
        K049(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            Asked[] a = {new Asked(0, n), new Asked(1, n)};
            Asked[] b = {new Asked(0, n), new Asked(1, n)};
            return java.util.Arrays.equals(a, b) ? n[0] - 2 : 1;
        }
    }

    private static final class K050 extends S5AddedTest.Biased {
        K050(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            return java.util.Arrays.asList(new Asked(0, n), new Asked(1, n)).get(0).id;
        }
    }

    private static final class K051 extends S5AddedTest.Biased {
        K051(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            return java.util.Objects.equals(new Asked(0, n), new Asked(0, n)) ? n[0] - 1 : 1;
        }
    }

    private static final class K052 extends S5AddedTest.Biased {
        K052(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            return new Two(new Asked(0, n), new Asked(1, n)).equals(new Two(new Asked(0, n), new Asked(1, n)))
                    ? n[0] - 2 : 1;
        }
    }

    private static final class K053 extends S5AddedTest.Biased {
        K053(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return String.valueOf(new char[] {'a'}).equals("a") ? 0 : 1;
        }
    }

    private static final class K054 extends S5AddedTest.Biased {
        K054(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            List<Asked> l = new ArrayList<>();
            l.add(new Asked(0, n));
            l.add(new Asked(1, n));
            l.add(new Asked(2, n));
            return java.util.Collections.unmodifiableList(l).get(0).id;
        }
    }

    private static final class K055 extends S5AddedTest.Biased {
        K055(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = new ArrayList<>();
            l.add(2);
            l.add(0);
            l.add(1);
            java.util.Collections.reverse(l);
            return l.get(1);
        }
    }

    private static final class K056 extends S5AddedTest.Biased {
        K056(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = new ArrayList<>();
            l.add(2);
            l.add(0);
            l.add(1);
            java.util.Collections.swap(l, 0, 1);
            return l.get(0);
        }
    }

    private static final class K057 extends S5AddedTest.Biased {
        K057(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return java.util.Collections.nCopies(2, 0).get(1);
        }
    }

    private static final class K058 extends S5AddedTest.Biased {
        K058(int bias) {
            super(bias);
        }

        @Override
        int value() {
            java.util.EnumMap<Side, Integer> m = new java.util.EnumMap<>(Side.class);
            m.put(Side.LEFT, 0);
            return m.get(Side.LEFT);
        }
    }

    private static final class K059 extends S5AddedTest.Biased {
        K059(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<ByIdentity> l = new ArrayList<>();
            l.add(new ByIdentity());
            return l.contains(new ByIdentity()) ? 1 : 0;
        }
    }

    private static final class K060 extends S5AddedTest.Biased {
        K060(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            Bare first = new Bare();
            l.add(first);
            l.add(new Bare());
            l.sort(java.util.Comparator.comparingInt(Object::hashCode));
            return l.get(0) == first ? 0 : 1;
        }
    }

    private static final class K061 extends S5AddedTest.Biased {
        K061(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            Bare first = new Bare();
            l.add(first);
            l.add(new Bare());
            l.sort((a, b) -> a.hashCode() - b.hashCode());
            return l.get(0) == first ? 0 : 1;
        }
    }

    private static final class K062 extends S5AddedTest.Biased {
        K062(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<ByIdentity> l = new ArrayList<>();
            ByIdentity first = new ByIdentity();
            l.add(first);
            l.add(new ByIdentity());
            l.sort(null);
            return l.get(0) == first ? 0 : 1;
        }
    }

    private static final class K063 extends S5AddedTest.Biased {
        K063(int bias) {
            super(bias);
        }

        @Override
        int value() {
            ByIdentity first = new ByIdentity();
            ByIdentity[] a = {first, new ByIdentity()};
            java.util.Arrays.sort(a);
            return a[0] == first ? 0 : 1;
        }
    }

    private static final class K064 extends S5AddedTest.Biased {
        K064(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return java.util.Arrays.hashCode(new Bare[] {new Bare()}) & 1;
        }
    }

    private static final class K065 extends S5AddedTest.Biased {
        K065(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return java.util.Objects.hash(new Bare()) & 1;
        }
    }

    private static final class K066 extends S5AddedTest.Biased {
        K066(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return java.util.Objects.hashCode(new Bare()) & 1;
        }
    }

    private static final class K067 extends S5AddedTest.Biased {
        K067(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return List.of(new Bare()).hashCode() & 1;
        }
    }

    private static final class K068 extends S5AddedTest.Biased {
        K068(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return java.util.Arrays.asList(new Bare()).hashCode() & 1;
        }
    }

    private static final class K069 extends S5AddedTest.Biased {
        K069(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            Bare first = new Bare();
            l.add(first);
            l.add(new Bare());
            return l.hashCode() & 1;
        }
    }

    private static final class K070 extends S5AddedTest.Biased {
        K070(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Holds(new Bare()).hashCode() & 1;
        }
    }

    private static final class K071 extends S5AddedTest.Biased {
        K071(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Side.LEFT.hashCode() & 1;
        }
    }

    private static final class K072 extends S5AddedTest.Biased {
        K072(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = new ArrayList<>();
            l.add(2);
            l.add(0);
            l.add(1);
            java.util.Collections.shuffle(l);
            return l.get(0) & 1;
        }
    }

    private static final class K073 extends S5AddedTest.Biased {
        K073(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            Bare first = new Bare();
            l.add(first);
            l.add(new Bare());
            Object o = l;
            return o.hashCode() & 1;
        }
    }

    private static final class K074 extends S5AddedTest.Biased {
        K074(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            Bare first = new Bare();
            l.add(first);
            l.add(new Bare());
            List<List<Bare>> k = new ArrayList<>();
            k.add(l);
            return k.hashCode() & 1;
        }
    }

    private static final class K075 extends S5AddedTest.Biased {
        K075(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Bare, Integer> m = new LinkedHashMap<>();
            m.put(new Bare(), 0);
            return m.size() - 1;
        }
    }

    private static final class K076 extends S5AddedTest.Biased {
        K076(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Key, Integer> m = new LinkedHashMap<>();
            m.put(new Key(0), 0);
            return m.size() - 1;
        }
    }

    private static final class K077 extends S5AddedTest.Biased {
        K077(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Side, Integer> m = new LinkedHashMap<>();
            m.put(Side.LEFT, 0);
            return m.size() - 1;
        }
    }

    private static final class K078 extends S5AddedTest.Biased {
        K078(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Thing, Integer> m = new LinkedHashMap<>();
            m.put(new Key(0), 0);
            return m.size() - 1;
        }
    }

    private static final class K079 extends S5AddedTest.Biased {
        K079(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Object, Integer> m = new LinkedHashMap<>();
            m.put(new Bare(), 0);
            return m.size() - 1;
        }
    }

    private static final class K080 extends S5AddedTest.Biased {
        K080(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<Bare, Integer> m = new LinkedHashMap<>();
            putIn(m, new Bare(), 0);
            return m.size() - 1;
        }
    }

    private static final class K081 extends S5AddedTest.Biased {
        K081(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap m = new LinkedHashMap();
            m.put(new Bare(), 0);
            return m.size() - 1;
        }
    }

    private static final class K082 extends S5AddedTest.Biased {
        K082(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Map<Bare, Integer> m = new LinkedHashMap<>();
            m.put(new Bare(), 0);
            return m.size() - 1;
        }
    }

    private static final class K083 extends S5AddedTest.Biased {
        K083(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Key, Integer> m = new TreeMap<>(java.util.Comparator.comparing(Key::n));
            m.put(new Key(2), 1);
            m.put(new Key(1), 0);
            for (int x : m.values()) {
                return x;
            }
            return 7;
        }
    }

    private static final class K084 extends S5AddedTest.Biased {
        K084(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            TreeMap<Key, Integer> m = new TreeMap<>(java.util.Comparator.comparing((Key k) -> {
                n[0]++;
                return k.n();
            }));
            for (int i = 0; i < 32; i++) {
                m.put(new Key(i), i);
            }
            n[0] = 0;
            m.get(new Key(5));
            return n[0] & 1;
        }
    }

    private static final class K085 extends S5AddedTest.Biased {
        K085(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            TreeMap<Comparable<Object>, Integer> m = new TreeMap<>();
            for (int i = 0; i < 32; i++) {
                m.put(o -> {
                    n[0]++;
                    return 1;
                }, i);
            }
            return n[0] & 1;
        }
    }

    private static final class K086 extends S5AddedTest.Biased {
        K086(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            LinkedHashMap<Comparable<Object>, Integer> m = new LinkedHashMap<>();
            for (int i = 0; i < 64; i++) {
                m.put(o -> {
                    n[0]++;
                    return 0;
                }, i);
            }
            return n[0] & 1;
        }
    }
}
