package org.mpi_sws.jmc.test.jmt;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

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
                        "java.lang.String", TimeUnit.DAYS, "DAYS", "", 0d, -0d, new Key(1), new Key(2));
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

    /** Main uses the key first; then two threads add to it, each with an equal key of its own. */
    public static void usedByMainBefore() throws InterruptedException {
        ConcurrentHashMap<Key, String> map = new ConcurrentHashMap<>();
        check(map.get(new Key(1)) == null, "absent");
        String[] old = new String[2];
        Thread a = new Thread(() -> old[0] = map.putIfAbsent(new Key(1), "a"));
        Thread b = new Thread(() -> old[1] = map.putIfAbsent(new Key(1), "b"));
        a.start();
        b.start();
        a.join();
        b.join();
        check((old[0] == null) != (old[1] == null), "one of the two adds the entry");
        check(map.get(new Key(1)).equals(old[0] == null ? "a" : "b"), "the value of the one that adds");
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
