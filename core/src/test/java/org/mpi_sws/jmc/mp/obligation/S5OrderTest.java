package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * The order of a collection without a fixed one, seen through the calls that the collection makes itself: sections 19 and
 * 20 of S5-TESTS.md, written after reading the scan. Refused before any run.
 */
class S5OrderTest {
    private static final int RUNS = 40;

    /** Refused before any run, in all runs. */
    private static void refused(String what, StateMachine m) {
        Map<String, Integer> answers = new TreeMap<>();
        for (int i = 0; i < RUNS; i++) {
            Report r = S5ScanTest.run(m, 1);
            answers.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
            if (i == 0) {
                System.out.println("S5 TEXT order, " + what + ": " + r.toString().replace('\n', ' '));
            }
        }
        System.out.println("S5 RATE order, " + what + " runs=" + RUNS + ": " + answers);
        assertEquals(Map.of("UNSUPPORTED", RUNS), answers, what);
    }

    /** Has the identity as its hash code. */
    private static final class Bare { }

    /** Says who was asked first. */
    private static final class Log {
        int first = -1;
    }

    private static final class Own {
        private final Log log;
        private final int id;

        Own(Log log, int id) {
            this.log = log;
            this.id = id;
        }

        @Override
        public boolean equals(Object o) {
            if (log.first < 0) {
                log.first = id;
            }
            return true;
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    private static final class ByValues extends S5Loop {
        ByValues() {
            super("wrong");
        }

        @Override
        protected int number() {
            Log log = new Log();
            Bare a = new Bare();
            Bare b = new Bare();
            HashMap<Bare, Own> m = new HashMap<>();
            HashMap<Bare, Own> n = new HashMap<>();
            m.put(a, new Own(log, 0));
            m.put(b, new Own(log, 1));
            n.put(a, new Own(log, 0));
            n.put(b, new Own(log, 1));
            return m.equals(n) ? log.first : 0;
        }
    }

    @Test
    void or1_valuesOfAHashMap() {
        refused("HashMap.equals, values that count", new ByValues());
    }

    private static final class Answers {
        private final boolean fails;

        Answers(boolean fails) {
            this.fails = fails;
        }

        @Override
        public boolean equals(Object o) {
            if (fails) {
                throw new IllegalStateException();
            }
            return false;
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    private static final class ByException extends S5Loop {
        ByException() {
            super("wrong");
        }

        @Override
        protected int number() {
            Bare a = new Bare();
            Bare b = new Bare();
            HashMap<Bare, Answers> m = new HashMap<>();
            HashMap<Bare, Answers> n = new HashMap<>();
            m.put(a, new Answers(false));
            m.put(b, new Answers(true));
            n.put(a, new Answers(false));
            n.put(b, new Answers(true));
            try {
                return m.equals(n) ? 0 : 0;
            } catch (IllegalStateException e) {
                return 1;
            }
        }
    }

    /** No side effect at all: one value answers false, the other throws. */
    @Test
    void or1_falseOrException() {
        refused("HashMap.equals, false or exception", new ByException());
    }

    private static final class Two extends S5Loop {
        Two() {
            super("wrong");
        }

        @Override
        protected int number() {
            Log log = new Log();
            Bare a = new Bare();
            Bare b = new Bare();
            Map<Bare, Own> m = Map.of(a, new Own(log, 0), b, new Own(log, 1));
            Map<Bare, Own> n = Map.of(a, new Own(log, 0), b, new Own(log, 1));
            return m.equals(n) ? log.first : 0;
        }
    }

    @Test
    void or2_mapOf() {
        refused("Map.of equals", new Two());
    }

    private static final class Told {
        private final Log log;
        private final int id;

        Told(Log log, int id) {
            this.log = log;
            this.id = id;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Told t && t.id == id;
        }

        @Override
        public int hashCode() {
            log.first = id;
            return id;
        }
    }

    private static final class BySetOf extends S5Loop {
        BySetOf() {
            super("wrong");
        }

        @Override
        protected int number() {
            Log log = new Log();
            Set<Told> s = Set.of(new Told(log, 0), new Told(log, 1), new Told(log, 2), new Told(log, 3));
            Set<Told> t = Set.of(new Told(log, 0), new Told(log, 1), new Told(log, 2), new Told(log, 3));
            log.first = 0;
            return s.equals(t) ? log.first : 0;
        }
    }

    /** The order is one of the JVM: one JVM gives 40 equal answers, and different JVMs different ones. */
    @Test
    void or2_setOf() {
        refused("Set.of equals", new BySetOf());
    }

    private static final class Same {
        private final Log log;
        private final int id;

        Same(Log log, int id) {
            this.log = log;
            this.id = id;
        }

        @Override
        public boolean equals(Object o) {
            log.first++;
            return o instanceof Same t && t.id == id;
        }

        @Override
        public int hashCode() {
            return 7;
        }
    }

    private static final class ByTree extends S5Loop {
        ByTree() {
            super("wrong");
        }

        @Override
        protected int number() {
            Log log = new Log();
            LinkedHashMap<Same, Integer> m = new LinkedHashMap<>();
            for (int i = 0; i < 64; i++) {
                m.put(new Same(log, i), i);
            }
            log.first = 0;
            return m.get(new Same(log, 5)) == 5 ? log.first : 0;
        }
    }

    @Test
    void or3_treeInALinkedHashMap() {
        refused("LinkedHashMap.get, equal hash codes", new ByTree());
    }

    // ---------------------------------------------------------------- where the own equals comes from

    /** Counts the questions about 64 keys with the same hash code. */
    private abstract static class Tree extends S5Loop {
        Tree() {
            super("wrong");
        }

        abstract Object key(Log log, int id);

        @Override
        protected int number() {
            Log log = new Log();
            LinkedHashMap<Object, Integer> m = new LinkedHashMap<>();
            for (int i = 0; i < 64; i++) {
                m.put(key(log, i), i);
            }
            log.first = 0;
            m.get(key(log, 5));
            return log.first;
        }
    }

    private static final class Sub extends Base {
        Sub(Log log, int id) {
            super(log, id);
        }
    }

    private static class Base {
        private final Log log;
        private final int id;

        Base(Log log, int id) {
            this.log = log;
            this.id = id;
        }

        @Override
        public boolean equals(Object o) {
            log.first++;
            return o instanceof Base t && t.id == id;
        }

        @Override
        public int hashCode() {
            return 7;
        }
    }

    private static final class BySuperclass extends Tree {
        @Override
        Object key(Log log, int id) {
            return new Sub(log, id);
        }
    }

    @Test
    void or4_equalsOfASuperclass() {
        refused("LinkedHashMap, equals of a superclass", new BySuperclass());
    }

    private record Wrapped(Sub inner) { }

    private static final class ByComponent extends Tree {
        @Override
        Object key(Log log, int id) {
            return new Wrapped(new Sub(log, id));
        }
    }

    @Test
    void or4_componentOfARecord() {
        refused("LinkedHashMap, component of a record", new ByComponent());
    }

    private interface Compared<T> extends Comparable<T> {
        Log log();

        @Override
        default int compareTo(T other) {
            log().first++;
            return 0;
        }
    }

    private record Default(Log log) implements Compared<Default> { }

    private static final class ByDefaultMethod extends Tree {
        @Override
        Object key(Log log, int id) {
            return new Default(log);
        }
    }

    @Test
    void or4_defaultMethod() {
        refused("LinkedHashMap, compareTo of an interface", new ByDefaultMethod());
    }

    private static final class HeldKeys extends S5Loop {
        private final Object[] keys = new Object[64];
        private final Log log;

        HeldKeys(Log log, Object[] keys) {
            super("wrong");
            this.log = log;
            System.arraycopy(keys, 0, this.keys, 0, 64);
        }

        @Override
        protected int number() {
            LinkedHashMap<Object, Integer> m = new LinkedHashMap<>();
            for (Object k : keys) {
                m.put(k, 0);
            }
            log.first = 0;
            m.get(keys[5]);
            return log.first;
        }
    }

    @Test
    void or4_heldInAnArray() {
        Log log = new Log();
        Object[] keys = new Object[64];
        for (int i = 0; i < 64; i++) {
            keys[i] = new Sub(log, i);
        }
        refused("LinkedHashMap, keys held in an array", new HeldKeys(log, keys));
    }

    private static final class Maker {
        static Object make(Log log, int id) {
            return new Sub(log, id);
        }
    }

    private static final class MadeElsewhere extends Tree {
        @Override
        Object key(Log log, int id) {
            return Maker.make(log, id);
        }
    }

    @Test
    void or4_madeByAnotherClass() {
        refused("LinkedHashMap, keys made by another class", new MadeElsewhere());
    }
}
