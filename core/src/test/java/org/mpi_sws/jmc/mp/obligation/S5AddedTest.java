package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5AllowListTest.Tools.clock;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.IntFunction;

/**
 * assert, try-with-resources, copies of lists and ordered maps in a transition: S5-TESTS.md 17 (AD1 to AD4).
 * value() is 0 if the construct does what it should; the wrong candidate adds 1 to it.
 */
@SuppressWarnings({"unused", "try", "serial"})
class S5AddedTest {

    record Row(String what, IntFunction<StateMachine> machine) {}

    abstract static class Biased extends S5Loop {
        private final int bias;

        Biased(int bias) {
            super("wrong");
            this.bias = bias;
        }

        abstract int value();

        @Override
        protected int number() {
            return value() + bias;
        }

        static int one() {
            return 1;
        }
    }

    static void accepted(List<Row> rows) {
        List<String> wrong = new ArrayList<>();
        for (Row row : rows) {
            Report right = S5ScanTest.run(row.machine().apply(0), 1);
            Report bad = S5ScanTest.run(row.machine().apply(1), 1);
            if (right.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS || right.executions() != 2 || bad.answer() != Answer.FAILED) {
                wrong.add(row.what() + ": " + right.answer().name() + " and " + bad.answer().name());
                System.out.println("S5 AD not accepted, " + row.what() + ": " + right.toString().replace('\n', ' '));
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** Refused before any run, in all of 40. */
    static void refused(List<Row> rows) {
        List<String> wrong = new ArrayList<>();
        for (Row row : rows) {
            Map<String, Integer> n = new TreeMap<>();
            for (int i = 0; i < 40; i++) {
                Report r = S5ScanTest.run(row.machine().apply(0), 1);
                n.merge(r.answer().name() + (r.executions() == 0 ? "" : " after runs"), 1, Integer::sum);
            }
            if (!n.equals(Map.of("UNSUPPORTED", 40))) {
                wrong.add(row.what() + " " + n);
                System.out.println("S5 HOLE " + row.what() + " runs=40: " + n);
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** Accepted or refused, but the wrong candidate is never proved. */
    static void recorded(List<Row> rows) {
        for (Row row : rows) {
            Report right = S5ScanTest.run(row.machine().apply(0), 1);
            Report bad = S5ScanTest.run(row.machine().apply(1), 1);
            System.out.println("S5 GUIDE " + row.what() + ": " + right.answer().name() + " and " + bad.answer().name()
                    + (right.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS ? "" : " | " + right.toString().replaceAll("\\R", " ")));
            assertTrue(right.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS && bad.answer() == Answer.FAILED
                    || right.answer() == Answer.UNSUPPORTED && bad.answer() == Answer.UNSUPPORTED, row.what());
        }
    }

    @Test
    void ad1_assertHolds() {
        accepted(List.of(
                new Row("assert holds", A000::new),
                new Row("assert with a message", A001::new)));
    }

    @Test
    void ad1_refused() {
        refused(List.of(
                new Row("assert, message reads a clock", A002::new),
                new Row("assert, condition reads a clock", A003::new),
                new Row("desiredAssertionStatus of the own class", A004::new),
                new Row("desiredAssertionStatus of another class", A005::new)));
    }

    @Test
    void ad2_plain() {
        accepted(List.of(
                new Row("one resource", A006::new),
                new Row("two resources", A007::new),
                new Row("nested", A008::new),
                new Row("null", A009::new),
                new Row("close throws, handled", A010::new),
                new Row("body throws, handled", A011::new),
                new Row("both throw, handled", A012::new)));
    }

    @Test
    void ad2_refused() {
        refused(List.of(
                new Row("close reads a clock", A013::new),
                new Row("getSuppressed", A014::new),
                new Row("handler returns", A015::new),
                new Row("handler ignores", A016::new),
                new Row("handler changes a value and throws on", A017::new),
                new Row("handler calls addSuppressed and returns", A018::new),
                new Row("handler closes, calls addSuppressed and returns", A019::new),
                new Row("handler closes and ignores the second one", A020::new)));
    }

    @Test
    void ad3_plain() {
        accepted(List.of(
                new Row("ArrayList of List.of", A021::new),
                new Row("ArrayList of a List", A022::new),
                new Row("ArrayList of an ArrayList", A023::new),
                new Row("List.copyOf", A024::new),
                new Row("addAll", A025::new)));
    }

    @Test
    void ad3_recorded() {
        recorded(List.of(
                new Row("ArrayDeque of a list", A026::new),
                new Row("LinkedHashSet of a list", A027::new),
                new Row("own list without a hidden input", A028::new)));
    }

    @Test
    void ad3_refused() {
        refused(List.of(
                new Row("ArrayList of a HashSet", A029::new),
                new Row("ArrayList of Set.of", A030::new),
                new Row("List.copyOf of a set", A031::new),
                new Row("addAll of a set", A032::new),
                new Row("addAll at an index", A033::new),
                new Row("values of a HashMap", A034::new),
                new Row("keySet of a HashMap", A035::new),
                new Row("variable of type Collection", A036::new),
                new Row("choice", A037::new),
                new Row("variable that was a list", A038::new),
                new Row("loop", A039::new),
                new Row("parameter", A040::new),
                new Row("return value", A041::new),
                new Row("field", A042::new),
                new Row("element of an array", A043::new),
                new Row("type variable", A044::new),
                new Row("ArrayList::new", A045::new),
                new Row("List::copyOf", A046::new),
                new Row("l::addAll", A047::new),
                new Row("lambda", A048::new),
                new Row("own collection that reads a clock", A049::new),
                new Row("own list that reads a clock", A050::new),
                new Row("List.copyOf of an own list that reads a clock", A051::new),
                new Row("own list over a HashSet", A052::new)));
    }

    @Test
    void ad4_plain() {
        accepted(List.of(
                new Row("LinkedHashMap, entrySet", A053::new),
                new Row("LinkedHashMap, keySet", A054::new),
                new Row("LinkedHashMap, values", A055::new),
                new Row("LinkedHashMap, forEach", A056::new),
                new Row("TreeMap, entrySet", A057::new),
                new Row("TreeMap, keySet", A058::new),
                new Row("TreeMap, values", A059::new),
                new Row("TreeMap, Integer keys", A060::new)));
    }

    @Test
    void ad4_recorded() {
        recorded(List.of(
                new Row("TreeMap, enum keys", A061::new),
                new Row("TreeMap, own Comparable", A062::new),
                new Row("TreeMap, own comparator", A063::new),
                new Row("variable of type Map with a LinkedHashMap", A064::new),
                new Row("order of access, made in the call", A065::new),
                new Row("HashMap with get only, beside a LinkedHashMap", A066::new),
                new Row("TreeMap, firstKey", A067::new),
                new Row("LinkedHashMap of a LinkedHashMap", A068::new)));
    }

    @Test
    void ad4_refusedOrders() {
        refused(List.of(
                new Row("HashMap, values", A069::new),
                new Row("HashMap, entrySet", A070::new),
                new Row("HashMap, keySet", A071::new),
                new Row("HashMap, forEach", A072::new),
                new Row("Map, values", A073::new),
                new Row("Map.of, values", A074::new),
                new Row("Map.of, forEach", A075::new),
                new Row("choice", A076::new),
                new Row("view of the one, then of the other", A077::new),
                new Row("loop over views", A078::new),
                new Row("parameter", A079::new),
                new Row("view as a parameter", A080::new),
                new Row("view as a return value", A081::new),
                new Row("Map::values", A082::new),
                new Row("Map::forEach", A083::new),
                new Row("LinkedHashMap of a HashMap", A084::new),
                new Row("LinkedHashMap::new", A085::new),
                new Row("putAll of a HashMap", A086::new),
                new Row("TreeMap, equal keys, putAll", A087::new)));
    }

    @Test
    void ad4_refusedCode() {
        refused(List.of(
                new Row("comparator reads a clock", A088::new),
                new Row("comparator object reads a clock", A089::new),
                new Row("comparator by hashCode of an Object", A090::new),
                new Row("comparator by identityHashCode", A091::new),
                new Row("Comparator.comparing by hashCode", A092::new),
                new Row("compareTo reads a clock", A093::new),
                new Row("removeEldestEntry", A094::new)));
    }

    // ---------------------------------------------------------------- assertions that fail or are off

    private abstract static class Asserting extends S5Loop {
        @Override
        protected int number() {
            look();
            return 0;
        }

        abstract void look();
    }

    private static final class FailsOn extends Asserting {
        @Override
        void look() {
            assert use == null : "s5";
        }
    }

    private static final class FailsOff extends Asserting {
        @Override
        void look() {
            assert use == null : "s5";
        }
    }

    private static final class InAHelper extends Asserting {
        @Override
        void look() {
            HelperOff.look(use);
        }
    }

    private static final class HelperOff {
        static void look(String s) {
            assert s == null : "s5";
        }
    }

    /** With -ea, which Gradle gives; the other tests, and a run of this one with -da, see assertions off. */
    @Test
    void ad1_failingAssert() {
        neverSilent(new FailsOn(), FailsOn.class.desiredAssertionStatus());
    }

    @Test
    void ad1_assertionsOffForTheClass() {
        withAssertionsOff(FailsOff.class, () -> neverSilent(new FailsOff(), false));
    }

    @Test
    void ad1_assertionsOffForAHelper() {
        withAssertionsOff(HelperOff.class, () -> neverSilent(new InAHelper(), false));
    }

    private static final class FailsToBegin {
        static int x = Integer.parseInt("s5");
    }

    private static final class CatchesNoClass extends S5Loop {
        @Override
        protected int number() {
            try {
                return FailsToBegin.x;
            } catch (NoClassDefFoundError e) {
                return 0;
            }
        }
    }

    @Test
    void ad1_handlerForAnUnusableClass() {
        for (int i = 0; i < 3; i++) {
            Report r = S5ScanTest.run(new CatchesNoClass(), 1);
            System.out.println("S5 TEXT unusable class: " + r.toString().replace('\n', ' '));
            assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
            assertEquals(0, r.programs(), r.toString());
        }
    }

    /** The status belongs to the class loader, so it is put back: other tests of this JVM need theirs. */
    private static void withAssertionsOff(Class<?> c, Runnable test) {
        ClassLoader loader = S5AddedTest.class.getClassLoader();
        boolean before = S5AddedTest.class.desiredAssertionStatus();
        // The code of nested classes asks for their outermost class.
        loader.setClassAssertionStatus(S5AddedTest.class.getName(), false);
        loader.setClassAssertionStatus(c.getName(), false);
        try {
            assertTrue(!c.desiredAssertionStatus());
            test.run();
        } finally {
            loader.setClassAssertionStatus(S5AddedTest.class.getName(), before);
            loader.setClassAssertionStatus(c.getName(), before);
        }
    }

    private static void neverSilent(StateMachine m, boolean on) {
        Report r = S5ScanTest.run(m, 1);
        System.out.println("S5 TEXT AD1 assertions " + (on ? "on" : "off") + ": " + r.toString().replace('\n', ' '));
        if (on) {
            assertEquals(Answer.FAILED, r.answer(), r.toString());
            assertEquals(Counterexample.Kind.ERROR_STATE, r.result("a", 1).counterexample().kind());
        } else {
            // The candidate fails with assertions on: no text makes a proof of it right.
            assertTrue(r.answer() == Answer.UNSUPPORTED || r.answer() == Answer.FAILED, r.toString());
        }
    }

    // ---------------------------------------------------------------- resources

    private static final class ClosesWith extends S5Loop {
        private final boolean assertion;

        ClosesWith(boolean assertion) {
            super("wrong");
            this.assertion = assertion;
        }

        @Override
        protected int number() {
            try (Throws t = new Throws(assertion)) {
                return 0;
            }
        }
    }

    private record Throws(boolean assertion) implements AutoCloseable {
        @Override
        public void close() {
            if (assertion) {
                throw new AssertionError("s5");
            }
            throw new IllegalStateException("s5");
        }
    }

    @Test
    void ad2_closeThrows() {
        assertEquals(Answer.UNSUPPORTED, S5ScanTest.run(new ClosesWith(false), 1).answer());
        Report r = S5ScanTest.run(new ClosesWith(true), 1);
        assertEquals(Answer.FAILED, r.answer(), r.toString());
    }

    private static final class DepthByAResource extends S5Loop {
        private int deepest;

        DepthByAResource() {
            super("wrong");
        }

        private final class Mark implements AutoCloseable {
            private final int n;

            Mark(int n) {
                this.n = n;
            }

            @Override
            public void close() {
                deepest = Math.max(deepest, n);
            }
        }

        private void depth(int n) {
            try (Mark m = new Mark(n)) {
                depth(n + 1);
            }
        }

        private void start() {
            try {
                depth(0);
            } finally {
                return;
            }
        }

        @Override
        protected int number() {
            deepest = 0;
            start();
            return deepest;
        }
    }

    @Test
    @SuppressWarnings("finally")
    void ad2_depthOfARecursion() {
        Report r = S5ScanTest.run(new DepthByAResource(), 1);
        System.out.println("S5 RATE AD2 depth by a resource: " + r.answer().name());
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertEquals(0, r.programs(), r.toString());
    }

    // ---------------------------------------------------------------- maps that a machine holds

    private static final class HoldsAMap extends S5Loop {
        private final TreeMap<Integer, Integer> held;

        HoldsAMap(TreeMap<Integer, Integer> held) {
            super("wrong");
            this.held = held;
        }

        @Override
        protected int number() {
            held.clear();
            held.put(1, 0);
            held.put(2, 1);
            for (int i : held.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class Outside {
        static TreeMap<Integer, Integer> late() {
            return new TreeMap<>((a, b) -> clock() == 0 ? -1 : 1);
        }
    }

    @Test
    void ad4_heldTreeMapWithAComparator() {
        for (int i = 0; i < 40; i++) {
            Report r = S5ScanTest.run(new HoldsAMap(Outside.late()), 1);
            assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
            assertEquals(0, r.executions(), r.toString());
        }
    }

    /** A read changes the order for the next call. */
    private static final class HoldsAccessOrder extends S5Loop {
        private final LinkedHashMap<Integer, Integer> held = new LinkedHashMap<>(16, .75f, true);

        HoldsAccessOrder() {
            super("wrong");
            held.put(0, 0);
            held.put(1, 1);
        }

        @Override
        protected int number() {
            int first = 7;
            for (int i : held.values()) {
                first = i;
                break;
            }
            held.get(first);
            return first;
        }
    }

    @Test
    void ad4_heldMapInOrderOfAccess() {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 40; i++) {
            n.merge(S5ScanTest.run(new HoldsAccessOrder(), 1).answer().name(), 1, Integer::sum);
        }
        System.out.println("S5 RATE AD4 held map in order of access runs=40: " + n);
        assertTrue(n.equals(Map.of("UNSUPPORTED", 40)) || Answer.ASSUMPTION
                .contains("state in a field or a mutable object"));
    }

    // ---------------------------------------------------------------- what the programs use

    private static final class Bare {
        private final int n;

        Bare(int n) {
            this.n = n;
        }
    }

    private enum Side { LEFT, RIGHT }

    /** Sets a number when it is closed. */
    private record Closes(int[] n, int value) implements AutoCloseable {
        @Override
        public void close() {
            n[0] = value;
        }
    }

    private static final class Fails implements AutoCloseable {
        @Override
        public void close() {
            throw new IllegalStateException("s5");
        }
    }

    private record Late(int[] n) implements AutoCloseable {
        @Override
        public void close() {
            n[0] = clock();
        }
    }

    private record Box(Collection<Bare> c) {}

    private static final class Tools {
        static <T> T same(T x) {
            return x;
        }
    }

    // Methods of this class count only if a program calls them.
    static HashSet<Bare> bares() {
        HashSet<Bare> s = new HashSet<>();
        s.add(new Bare(0));
        s.add(new Bare(1));
        return s;
    }

    private static List<Bare> copy(Collection<Bare> c) {
        return new ArrayList<>(c);
    }

    private static Collection<Bare> asCollection() {
        return bares();
    }

    private static int firstOf(Map<Bare, Integer> m) {
        for (int i : m.values()) {
            return i;
        }
        return 7;
    }

    private static int firstIn(Iterable<Integer> c) {
        for (int i : c) {
            return i;
        }
        return 7;
    }

    private static Collection<Integer> hashedValues() {
        Map<Bare, Integer> h = new HashMap<>();
        h.put(new Bare(0), 0);
        h.put(new Bare(1), 1);
        return h.values();
    }

    private record Fine(int n) implements Comparable<Fine> {
        @Override
        public int compareTo(Fine other) {
            return n - other.n;
        }
    }

    private static final class LateKey implements Comparable<LateKey> {
        @Override
        public int compareTo(LateKey other) {
            return clock() == 0 ? -1 : 1;
        }
    }

    private static final class LateOrder implements java.util.Comparator<Integer> {
        @Override
        public int compare(Integer a, Integer b) {
            return clock() == 0 ? -1 : 1;
        }
    }

    private static final class Eldest extends LinkedHashMap<Integer, Integer> {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Integer> eldest) {
            return size() > 1 && clock() == 0;
        }
    }

    private static final class LateCollection implements Collection<Integer> {

        @Override
        public int size() {
            return 1;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean contains(Object o) {
            return false;
        }

        @Override
        public Iterator<Integer> iterator() {
            return List.of(clock()).iterator();
        }

        @Override
        public Object[] toArray() {
            return new Object[] {clock()};
        }

        @Override
        public <T> T[] toArray(T[] a) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean add(Integer e) {
            return false;
        }

        @Override
        public boolean remove(Object o) {
            return false;
        }

        @Override
        public boolean containsAll(Collection<?> c) {
            return false;
        }

        @Override
        public boolean addAll(Collection<? extends Integer> c) {
            return false;
        }

        @Override
        public boolean removeAll(Collection<?> c) {
            return false;
        }

        @Override
        public boolean retainAll(Collection<?> c) {
            return false;
        }

        @Override
        public void clear() {}
    }

    private static final class LateList implements List<Integer> {

        @Override
        public int size() {
            return 1;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean contains(Object o) {
            return false;
        }

        @Override
        public Iterator<Integer> iterator() {
            return List.of(clock()).iterator();
        }

        @Override
        public Object[] toArray() {
            return new Object[] {clock()};
        }

        @Override
        public <T> T[] toArray(T[] a) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean add(Integer e) {
            return false;
        }

        @Override
        public boolean remove(Object o) {
            return false;
        }

        @Override
        public boolean containsAll(Collection<?> c) {
            return false;
        }

        @Override
        public boolean addAll(Collection<? extends Integer> c) {
            return false;
        }

        @Override
        public boolean removeAll(Collection<?> c) {
            return false;
        }

        @Override
        public boolean retainAll(Collection<?> c) {
            return false;
        }

        @Override
        public void clear() {}

        @Override
        public boolean addAll(int index, Collection<? extends Integer> c) {
            return false;
        }

        @Override
        public Integer get(int index) {
            return clock();
        }

        @Override
        public Integer set(int index, Integer element) {
            return element;
        }

        @Override
        public void add(int index, Integer element) {}

        @Override
        public Integer remove(int index) {
            return 0;
        }

        @Override
        public int indexOf(Object o) {
            return -1;
        }

        @Override
        public int lastIndexOf(Object o) {
            return -1;
        }

        @Override
        public java.util.ListIterator<Integer> listIterator() {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.ListIterator<Integer> listIterator(int index) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Integer> subList(int fromIndex, int toIndex) {
            return this;
        }
    }

    private static final class Own implements List<Integer> {
        private final Collection<Integer> held;

        Own(Collection<Integer> held) {
            this.held = held;
        }

        @Override
        public int size() {
            return held.size();
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean contains(Object o) {
            return false;
        }

        @Override
        public Iterator<Integer> iterator() {
            return held.iterator();
        }

        @Override
        public Object[] toArray() {
            return held.toArray();
        }

        @Override
        public <T> T[] toArray(T[] a) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean add(Integer e) {
            return false;
        }

        @Override
        public boolean remove(Object o) {
            return false;
        }

        @Override
        public boolean containsAll(Collection<?> c) {
            return false;
        }

        @Override
        public boolean addAll(Collection<? extends Integer> c) {
            return false;
        }

        @Override
        public boolean removeAll(Collection<?> c) {
            return false;
        }

        @Override
        public boolean retainAll(Collection<?> c) {
            return false;
        }

        @Override
        public void clear() {}

        @Override
        public boolean addAll(int index, Collection<? extends Integer> c) {
            return false;
        }

        @Override
        public Integer get(int index) {
            return 0;
        }

        @Override
        public Integer set(int index, Integer element) {
            return element;
        }

        @Override
        public void add(int index, Integer element) {}

        @Override
        public Integer remove(int index) {
            return 0;
        }

        @Override
        public int indexOf(Object o) {
            return -1;
        }

        @Override
        public int lastIndexOf(Object o) {
            return -1;
        }

        @Override
        public java.util.ListIterator<Integer> listIterator() {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.ListIterator<Integer> listIterator(int index) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Integer> subList(int fromIndex, int toIndex) {
            return this;
        }
    }

    private static final class A000 extends Biased {
        A000(int bias) {
            super(bias);
        }

        @Override
        int value() {
            assert one() == 1;
            return 0;
        }
    }

    private static final class A001 extends Biased {
        A001(int bias) {
            super(bias);
        }

        @Override
        int value() {
            assert one() == 1 : "s5 " + one();
            return 0;
        }
    }

    private static final class A002 extends Biased {
        A002(int bias) {
            super(bias);
        }

        @Override
        int value() {
            assert one() == 1 : clock();
            return 0;
        }
    }

    private static final class A003 extends Biased {
        A003(int bias) {
            super(bias);
        }

        @Override
        int value() {
            assert clock() < 5;
            return 0;
        }
    }

    private static final class A004 extends Biased {
        A004(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return getClass().desiredAssertionStatus() ? 0 : 1;
        }
    }

    private static final class A005 extends Biased {
        A005(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Tools.class.desiredAssertionStatus() ? 0 : 1;
        }
    }

    private static final class A006 extends Biased {
        A006(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {1};
            try (Closes c = new Closes(n, 0)) {
                n[0] = 2;
            }
            return n[0];
        }
    }

    private static final class A007 extends Biased {
        A007(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {1};
            try (Closes c = new Closes(n, 0); Closes d = new Closes(n, 5)) {
                n[0] = 2;
            }
            return n[0];
        }
    }

    private static final class A008 extends Biased {
        A008(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {1};
            try (Closes c = new Closes(n, 0)) {
                try (Closes d = new Closes(n, 5)) {
                    n[0] = 2;
                }
            }
            return n[0];
        }
    }

    private static final class A009 extends Biased {
        A009(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {0};
            try (Closes c = null) {
                n[0] += 0;
            }
            return n[0];
        }
    }

    private static final class A010 extends Biased {
        A010(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try (Fails c = new Fails()) {
                one();
            } catch (IllegalStateException e) {
                return 0;
            }
            return 1;
        }
    }

    private static final class A011 extends Biased {
        A011(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {1};
            try (Closes c = new Closes(n, 0)) {
                throw new IllegalStateException();
            } catch (IllegalStateException e) {
                return n[0];
            }
        }
    }

    private static final class A012 extends Biased {
        A012(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try (Fails c = new Fails()) {
                throw new IllegalArgumentException();
            } catch (IllegalArgumentException e) {
                return 0;
            } catch (IllegalStateException e) {
                return 1;
            }
        }
    }

    private static final class A013 extends Biased {
        A013(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {0};
            try (Late c = new Late(n)) {
                n[0] = 2;
            }
            return n[0];
        }
    }

    private static final class A014 extends Biased {
        A014(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try (Fails c = new Fails()) {
                throw new IllegalArgumentException();
            } catch (IllegalArgumentException e) {
                return e.getSuppressed().length - 1;
            }
        }
    }

    private static final class A015 extends Biased {
        A015(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                one();
            } catch (Throwable t) {
                return 1;
            }
            return 0;
        }
    }

    private static final class A016 extends Biased {
        A016(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                one();
            } catch (Throwable t) {
                // Nothing.
            }
            return 0;
        }
    }

    private static final class A017 extends Biased {
        A017(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {0};
            try {
                one();
            } catch (Throwable t) {
                n[0] = 1;
                throw t;
            }
            return n[0];
        }
    }

    private static final class A018 extends Biased {
        A018(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Throwable first = new IllegalStateException();
            try {
                one();
            } catch (Throwable t) {
                first.addSuppressed(t);
                return 1;
            }
            return 0;
        }
    }

    private static final class A019 extends Biased {
        A019(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Fails c = new Fails();
            try {
                one();
            } catch (Throwable t) {
                try {
                    c.close();
                } catch (Throwable x) {
                    t.addSuppressed(x);
                }
                return 1;
            }
            return 0;
        }
    }

    private static final class A020 extends Biased {
        A020(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Fails c = new Fails();
            try {
                one();
            } catch (Throwable t) {
                try {
                    c.close();
                } catch (Throwable x) {
                    // Nothing.
                }
                throw t;
            }
            return 0;
        }
    }

    private static final class A021 extends Biased {
        A021(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(List.of(0, 1)).get(0);
        }
    }

    private static final class A022 extends Biased {
        A022(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = List.of(0, 1);
            return new ArrayList<>(l).get(0);
        }
    }

    private static final class A023 extends Biased {
        A023(int bias) {
            super(bias);
        }

        @Override
        int value() {
            ArrayList<Integer> l = new ArrayList<>();
            l.add(0);
            return new ArrayList<>(l).get(0);
        }
    }

    private static final class A024 extends Biased {
        A024(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = new ArrayList<>();
            l.add(0);
            return List.copyOf(l).get(0);
        }
    }

    private static final class A025 extends Biased {
        A025(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = new ArrayList<>();
            l.addAll(List.of(0, 1));
            return l.get(0);
        }
    }

    private static final class A026 extends Biased {
        A026(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new java.util.ArrayDeque<>(List.of(0, 1)).peekFirst();
        }
    }

    private static final class A027 extends Biased {
        A027(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new java.util.LinkedHashSet<>(List.of(0, 1)).contains(0) ? 0 : 1;
        }
    }

    private static final class A028 extends Biased {
        A028(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(new Own(List.of(0, 1))).get(0);
        }
    }

    private static final class A029 extends Biased {
        A029(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashSet<Bare> s = bares();
            return new ArrayList<>(s).get(0).n;
        }
    }

    private static final class A030 extends Biased {
        A030(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(Set.of(0, 1)).get(0);
        }
    }

    private static final class A031 extends Biased {
        A031(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Set<Bare> s = bares();
            return List.copyOf(s).get(0).n;
        }
    }

    private static final class A032 extends Biased {
        A032(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            l.addAll(bares());
            return l.get(0).n;
        }
    }

    private static final class A033 extends Biased {
        A033(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            l.addAll(0, bares());
            return l.get(0).n;
        }
    }

    private static final class A034 extends Biased {
        A034(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Map<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            return new ArrayList<>(h.values()).get(0);
        }
    }

    private static final class A035 extends Biased {
        A035(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Map<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            return new ArrayList<>(h.keySet()).get(0).n;
        }
    }

    private static final class A036 extends Biased {
        A036(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Collection<Bare> c = bares();
            return new ArrayList<>(c).get(0).n;
        }
    }

    private static final class A037 extends Biased {
        A037(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Collection<Bare> c = one() == 1 ? bares() : List.of();
            return new ArrayList<>(c).get(0).n;
        }
    }

    private static final class A038 extends Biased {
        A038(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Collection<Bare> c = List.of(new Bare(0));
            if (one() == 1) {
                c = bares();
            }
            return new ArrayList<>(c).get(0).n;
        }
    }

    private static final class A039 extends Biased {
        A039(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Collection<Bare> c = List.of(new Bare(0));
            int n = 0;
            for (int i = 0; i < 2; i++) {
                n = new ArrayList<>(c).get(0).n;
                c = bares();
            }
            return n;
        }
    }

    private static final class A040 extends Biased {
        A040(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return copy(bares()).get(0).n;
        }
    }

    private static final class A041 extends Biased {
        A041(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(asCollection()).get(0).n;
        }
    }

    private static final class A042 extends Biased {
        A042(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(new Box(bares()).c()).get(0).n;
        }
    }

    private static final class A043 extends Biased {
        A043(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object[] a = {List.of(), bares()};
            return ((Bare) new ArrayList<>((Collection<?>) a[1]).get(0)).n;
        }
    }

    private static final class A044 extends Biased {
        A044(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(Tools.<Collection<Bare>>same(bares())).get(0).n;
        }
    }

    private static final class A045 extends Biased {
        A045(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Function<Collection<Bare>, List<Bare>> f = ArrayList::new;
            return f.apply(bares()).get(0).n;
        }
    }

    private static final class A046 extends Biased {
        A046(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Function<Collection<Bare>, List<Bare>> f = List::copyOf;
            return f.apply(bares()).get(0).n;
        }
    }

    private static final class A047 extends Biased {
        A047(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Bare> l = new ArrayList<>();
            Function<Collection<Bare>, Boolean> f = l::addAll;
            f.apply(bares());
            return l.get(0).n;
        }
    }

    private static final class A048 extends Biased {
        A048(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Function<Collection<Bare>, List<Bare>> f = c -> new ArrayList<>(c);
            return f.apply(bares()).get(0).n;
        }
    }

    private static final class A049 extends Biased {
        A049(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(new LateCollection()).get(0);
        }
    }

    private static final class A050 extends Biased {
        A050(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(new LateList()).get(0);
        }
    }

    private static final class A051 extends Biased {
        A051(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return List.copyOf(new LateList()).get(0);
        }
    }

    private static final class A052 extends Biased {
        A052(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ArrayList<>(new Own(new HashSet<>(List.of(1, 2)))).get(0);
        }
    }

    private static final class A053 extends Biased {
        A053(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("b", 0);
            m.put("a", 1);
            for (Map.Entry<String, Integer> e : m.entrySet()) {
                return e.getValue();
            }
            return 7;
        }
    }

    private static final class A054 extends Biased {
        A054(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("b", 0);
            m.put("a", 1);
            for (String k : m.keySet()) {
                return k.equals("b") ? 0 : 1;
            }
            return 7;
        }
    }

    private static final class A055 extends Biased {
        A055(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("b", 0);
            m.put("a", 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A056 extends Biased {
        A056(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("b", 0);
            m.put("a", 1);
            int[] last = new int[1];
            m.forEach((k, v) -> last[0] = v);
            return last[0] - 1;
        }
    }

    private static final class A057 extends Biased {
        A057(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<String, Integer> m = new TreeMap<>();
            m.put("b", 1);
            m.put("a", 0);
            for (Map.Entry<String, Integer> e : m.entrySet()) {
                return e.getValue();
            }
            return 7;
        }
    }

    private static final class A058 extends Biased {
        A058(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<String, Integer> m = new TreeMap<>();
            m.put("b", 1);
            m.put("a", 0);
            for (String k : m.keySet()) {
                return k.equals("a") ? 0 : 1;
            }
            return 7;
        }
    }

    private static final class A059 extends Biased {
        A059(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<String, Integer> m = new TreeMap<>();
            m.put("b", 1);
            m.put("a", 0);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A060 extends Biased {
        A060(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Integer, Integer> m = new TreeMap<>();
            m.put(2, 1);
            m.put(1, 0);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A061 extends Biased {
        A061(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Side, Integer> m = new TreeMap<>();
            m.put(Side.RIGHT, 1);
            m.put(Side.LEFT, 0);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A062 extends Biased {
        A062(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Fine, Integer> m = new TreeMap<>();
            m.put(new Fine(2), 1);
            m.put(new Fine(1), 0);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A063 extends Biased {
        A063(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Integer, Integer> m = new TreeMap<>((a, b) -> b - a);
            m.put(2, 0);
            m.put(1, 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A064 extends Biased {
        A064(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Map<String, Integer> m = new LinkedHashMap<>();
            m.put("b", 0);
            m.put("a", 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A065 extends Biased {
        A065(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>(16, .75f, true);
            m.put("a", 1);
            m.put("b", 0);
            m.get("a");
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A066 extends Biased {
        A066(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("b", 0);
            m.put("a", 1);
            HashMap<String, Integer> h = new HashMap<>();
            h.put("a", 0);
            int n = h.get("a");
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A067 extends Biased {
        A067(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<String, Integer> m = new TreeMap<>();
            m.put("b", 1);
            m.put("a", 0);
            return m.firstKey().equals("a") ? 0 : 1;
        }
    }

    private static final class A068 extends Biased {
        A068(int bias) {
            super(bias);
        }

        @Override
        int value() {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("b", 0);
            m.put("a", 1);
            for (int i : new LinkedHashMap<>(m).values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A069 extends Biased {
        A069(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            for (int i : h.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A070 extends Biased {
        A070(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            for (Map.Entry<Bare, Integer> e : h.entrySet()) {
                return e.getValue();
            }
            return 7;
        }
    }

    private static final class A071 extends Biased {
        A071(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            for (Bare b : h.keySet()) {
                return b.n;
            }
            return 7;
        }
    }

    private static final class A072 extends Biased {
        A072(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            int[] n = new int[1];
            h.forEach((k, v) -> n[0] = v);
            return n[0];
        }
    }

    private static final class A073 extends Biased {
        A073(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Map<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            for (int i : h.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A074 extends Biased {
        A074(int bias) {
            super(bias);
        }

        @Override
        int value() {
            for (int i : Map.of(1, 0, 2, 1).values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A075 extends Biased {
        A075(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            Map.of(1, 0, 2, 1).forEach((k, v) -> n[0] = v);
            return n[0];
        }
    }

    private static final class A076 extends Biased {
        A076(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            Map<Bare, Integer> m = one() == 1 ? h : new LinkedHashMap<>();
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A077 extends Biased {
        A077(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            LinkedHashMap<Bare, Integer> l = new LinkedHashMap<>();
            l.put(new Bare(0), 0);
            Collection<Integer> v = l.values();
            if (one() == 1) {
                v = h.values();
            }
            for (int i : v) {
                return i;
            }
            return 7;
        }
    }

    private static final class A078 extends Biased {
        A078(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            LinkedHashMap<Bare, Integer> l = new LinkedHashMap<>();
            l.put(new Bare(0), 0);
            Collection<Integer> v = l.values();
            int n = 0;
            for (int i = 0; i < 2; i++) {
                for (int x : v) {
                    n = x;
                }
                v = h.values();
            }
            return n;
        }
    }

    private static final class A079 extends Biased {
        A079(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            return firstOf(h);
        }
    }

    private static final class A080 extends Biased {
        A080(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            return firstIn(h.values());
        }
    }

    private static final class A081 extends Biased {
        A081(int bias) {
            super(bias);
        }

        @Override
        int value() {
            for (int i : hashedValues()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A082 extends Biased {
        A082(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            Function<Map<Bare, Integer>, Collection<Integer>> f = Map::values;
            return new ArrayList<>(f.apply(h)).get(0);
        }
    }

    private static final class A083 extends Biased {
        A083(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            int[] n = new int[1];
            BiConsumer<Map<Bare, Integer>, BiConsumer<Bare, Integer>> f = Map::forEach;
            f.accept(h, (k, v) -> n[0] = v);
            return n[0];
        }
    }

    private static final class A084 extends Biased {
        A084(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            for (int i : new LinkedHashMap<>(h).values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A085 extends Biased {
        A085(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            Function<Map<Bare, Integer>, LinkedHashMap<Bare, Integer>> f = LinkedHashMap::new;
            for (int i : f.apply(h).values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A086 extends Biased {
        A086(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            LinkedHashMap<Bare, Integer> l = new LinkedHashMap<>();
            l.putAll(h);
            for (int i : l.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A087 extends Biased {
        A087(int bias) {
            super(bias);
        }

        @Override
        int value() {
            HashMap<Bare, Integer> h = new HashMap<>();
            h.put(new Bare(0), 0);
            h.put(new Bare(1), 1);
            TreeMap<Bare, Integer> m = new TreeMap<>((a, b) -> 0);
            m.putAll(h);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A088 extends Biased {
        A088(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Integer, Integer> m = new TreeMap<>((a, b) -> clock() == 0 ? -1 : 1);
            m.put(1, 0);
            m.put(2, 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A089 extends Biased {
        A089(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Integer, Integer> m = new TreeMap<>(new LateOrder());
            m.put(1, 0);
            m.put(2, 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A090 extends Biased {
        A090(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Object, Integer> m = new TreeMap<>((a, b) -> a.hashCode() - b.hashCode());
            m.put(new Object(), 0);
            m.put(new Object(), 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A091 extends Biased {
        A091(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Object, Integer> m = new TreeMap<>(
                    (a, b) -> System.identityHashCode(a) - System.identityHashCode(b));
            m.put(new Object(), 0);
            m.put(new Object(), 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A092 extends Biased {
        A092(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<Bare, Integer> m = new TreeMap<>(java.util.Comparator.comparing(Object::hashCode));
            m.put(new Bare(0), 0);
            m.put(new Bare(1), 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A093 extends Biased {
        A093(int bias) {
            super(bias);
        }

        @Override
        int value() {
            TreeMap<LateKey, Integer> m = new TreeMap<>();
            m.put(new LateKey(), 0);
            m.put(new LateKey(), 1);
            for (int i : m.values()) {
                return i;
            }
            return 7;
        }
    }

    private static final class A094 extends Biased {
        A094(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Eldest m = new Eldest();
            m.put(1, 0);
            m.put(2, 1);
            return m.containsKey(1) ? 0 : 1;
        }
    }
}
