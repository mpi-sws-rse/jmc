package org.mpi_sws.jmc.test.jmt;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** The keys of a {@code ConcurrentHashMap} that the strategy {@code jmt} tells apart. */
public final class JmtMapKeysProgram {
    private JmtMapKeysProgram() {}

    static final String FAILURE = "keys: ";

    /** A key that is equal to another object; two different numbers have the same hash code. */
    private record Key(int number) {
        @Override
        public int hashCode() {
            return 1;
        }
    }

    private enum Kind {
        BODY {
            @Override
            int number() {
                return 1;
            }
        };

        abstract int number();
    }

    /** A key that the program can change. */
    private static final class Changing {
        private int number;

        private Changing(int number) {
            this.number = number;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Changing c && c.number == number;
        }

        @Override
        public int hashCode() {
            return number;
        }
    }

    private static void check(boolean condition, String text) {
        if (!condition) {
            throw new AssertionError(FAILURE + text);
        }
    }

    /** One thread uses keys of every kind, also such whose texts are alike. */
    public static void kinds() {
        ConcurrentHashMap<Object, Integer> map = new ConcurrentHashMap<>();
        List<Object> keys =
                List.of(
                        "1", 1, 1L, (short) 1, (byte) 1, '1', 1f, 1d, true, "true", String.class,
                        "java.lang.String", TimeUnit.DAYS, "DAYS", "", 0d, -0d, Double.NaN, Kind.BODY, new Key(1), new Key(2));
        for (int i = 0; i < keys.size(); i++) {
            check(map.get(keys.get(i)) == null, "absent " + i);
            check(map.put(keys.get(i), i) == null, "new " + i);
        }
        for (int i = 0; i < keys.size(); i++) {
            check(map.get(keys.get(i)) == i, "value " + i);
            check(map.putIfAbsent(keys.get(i), -1) == i, "old value " + i);
            check(map.get(keys.get(i)) == i, "kept value " + i);
            check(map.put(keys.get(i), i + 1) == i, "replaced value " + i);
        }
        check(map.get(new Key(2)) == keys.size(), "equal key");
        check(map.putIfAbsent(new Key(3), 5) == null, "absent, then added");
        check(map.get(new Key(3)) == 5, "added");
    }

    /** Main adds the key first; then two threads replace its value, each with an equal key of its own. */
    public static void usedByMainBefore() throws InterruptedException {
        ConcurrentHashMap<Key, String> map = new ConcurrentHashMap<>();
        check(map.put(new Key(1), "main") == null, "absent");
        String[] old = new String[2];
        Thread a = new Thread(() -> old[0] = map.put(new Key(1), "a"));
        Thread b = new Thread(() -> old[1] = map.put(new Key(1), "b"));
        a.start();
        b.start();
        a.join();
        b.join();
        boolean ab = old[0].equals("main") && old[1].equals("a") && map.get(new Key(1)).equals("b");
        boolean ba = old[1].equals("main") && old[0].equals("b") && map.get(new Key(1)).equals("a");
        check(ab || ba, "one order or the other");
    }

    /** A key that was only looked up is not in the map, so the program can change it. */
    public static void changedAfterALookup() {
        ConcurrentHashMap<Changing, String> map = new ConcurrentHashMap<>();
        Changing probe = new Changing(1);
        check(map.get(probe) == null, "absent");
        probe.number = 2;
        check(map.put(new Changing(1), "a") == null, "added");
        check(map.get(probe) == null, "another key");
        probe.number = 1;
        check("a".equals(map.get(probe)), "equal to the added one");
    }

    /** A thread uses a key that main has not added. */
    public static void newKeyInAThread() throws InterruptedException {
        ConcurrentHashMap<Key, String> map = new ConcurrentHashMap<>();
        check(map.get(new Key(1)) == null, "absent");
        Thread a = new Thread(() -> map.get(new Key(1)));
        a.start();
        a.join();
    }

    /** The two calls that the JDK makes of {@code get}. */
    public static void callsOfGet() {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        map.put("a", "b");
        check(map.containsKey("a") && !map.containsKey("b"), "containsKey");
        check(map.getOrDefault("a", "c").equals("b"), "value");
        check(map.getOrDefault("b", "c").equals("c"), "default");
    }

    private static class Holder {
        static final ConcurrentHashMap<String, String> MAP = new ConcurrentHashMap<>();

        static {
            // Every later check of this JVM runs this block again. A put has events, which not every
            // strategy accepts.
            if (JmtMapKeysTest.initializerPuts) {
                MAP.put("a", "1");
            }
        }
    }

    /** The initializer puts an entry into the map. */
    public static void mapOfAnInitializer() {
        check("1".equals(Holder.MAP.get("a")), "the entry of the initializer");
    }

    /** Two executions that use no map. */
    public static void twoExecutions() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Thread a = new Thread(() -> n.set(1));
        a.start();
        n.set(2);
        a.join();
    }

    /** Never ends, in Java neither. */
    public static void loopOfLookups() {
        ConcurrentHashMap<Key, String> map = new ConcurrentHashMap<>();
        while (map.get(new Key(1)) == null) {}
    }

    /**
     * Uses a map that no later execution makes again.
     *
     * @param kept a list outside the instrumented code; the first execution puts the map into it
     */
    static void keptMap(List<Map<String, String>> kept) {
        if (kept.isEmpty()) {
            kept.add(new ConcurrentHashMap<>());
        }
        ((ConcurrentHashMap<String, String>) kept.get(0)).put("a", "b");
    }

    /** The size of a new map with one entry. */
    static int sizeOfANewMap() {
        return new ConcurrentHashMap<>(Map.of("a", "b")).size();
    }

    private static final class Flag {
        volatile int value;
    }

    /**
     * A lookup races with a put, and a volatile field is accessed before the put and after the lookup.
     *
     * @param value makes the value that is put
     * @param write whether the thread with the lookup writes the field, or reads it
     * @param outcomes gets whether the lookup found the value, and the field that was read or its end
     */
    static void lookupAndFlag(Supplier<Object> value, boolean write, Set<String> outcomes)
            throws InterruptedException {
        ConcurrentHashMap<String, Object> map = new ConcurrentHashMap<>();
        Flag flag = new Flag();
        boolean[] found = new boolean[1];
        int[] read = new int[1];
        Thread a =
                new Thread(
                        () -> {
                            found[0] = map.get("a") != null;
                            if (write) {
                                flag.value = 1;
                            } else {
                                read[0] = flag.value;
                            }
                        });
        Thread b =
                new Thread(
                        () -> {
                            flag.value = 2;
                            map.put("a", value.get());
                        });
        a.start();
        b.start();
        a.join();
        b.join();
        outcomes.add(found[0] + " " + (write ? flag.value : read[0]));
    }

    private static final class Plain {
        int value;
    }

    /**
     * A plain field is read in a race before a put, and written after the lookup of that key.
     *
     * @param value makes the value that is put
     * @param outcome fails if it is the value of the field that was read, and whether the lookup found
     *     the value
     */
    static void racyReadAndPut(Supplier<Object> value, String outcome)
            throws InterruptedException {
        ConcurrentHashMap<String, Object> map = new ConcurrentHashMap<>();
        Plain plain = new Plain();
        int[] read = new int[1];
        boolean[] found = new boolean[1];
        Thread a =
                new Thread(
                        () -> {
                            read[0] = plain.value;
                            map.put("a", value.get());
                        });
        Thread b =
                new Thread(
                        () -> {
                            found[0] = map.get("a") != null;
                            plain.value = 1;
                        });
        a.start();
        b.start();
        a.join();
        b.join();
        check(!outcome.equals(read[0] + " " + found[0]), outcome);
    }

    /** Two threads put the same key. */
    public static void twoPuts() throws InterruptedException {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        Thread a = new Thread(() -> map.put("a", "1"));
        Thread b = new Thread(() -> map.put("a", "2"));
        a.start();
        b.start();
        a.join();
        b.join();
    }

    /** Each of two threads puts a key and gets that of the other. */
    public static void eachGetsTheOther() throws InterruptedException {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        String[] got = new String[2];
        Thread a =
                new Thread(
                        () -> {
                            map.put("a", "1");
                            got[0] = map.get("b");
                        });
        Thread b =
                new Thread(
                        () -> {
                            map.put("b", "1");
                            got[1] = map.get("a");
                        });
        a.start();
        b.start();
        a.join();
        b.join();
        check(got[0] != null || got[1] != null, "both get null");
    }

    /** Null is no key and no value. */
    public static void nulls() {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        List<Runnable> calls =
                List.of(
                        () -> map.get(null),
                        () -> map.put(null, "a"),
                        () -> map.put("a", null),
                        () -> map.putIfAbsent(null, "a"),
                        () -> map.putIfAbsent("a", null));
        for (Runnable call : calls) {
            boolean thrown = false;
            try {
                call.run();
            } catch (NullPointerException e) {
                thrown = true;
            }
            check(thrown, "null");
        }
        check(map.get("a") == null, "nothing added");
    }
}
