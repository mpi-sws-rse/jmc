package org.mpi_sws.jmc.test.jmt;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Programs of two threads that use one {@code ConcurrentHashMap} and two fields that are not
 * volatile, written from the rules of Java and not from the code of a model of the map.
 *
 * <p>The rule (package {@code java.util.concurrent}, "Memory Consistency Properties"): the
 * actions of a thread before it places an object into a concurrent collection happen before
 * the actions of another thread after it accesses or removes that element. So a call that
 * gets the element another thread has put is ordered after that put; two calls on different
 * keys access no common element and are not ordered.
 *
 * <p>Each thread writes its own field, calls the map, then reads the field of the other
 * thread. If the two calls are ordered, the later thread reads the value the other has
 * written, so not both read 0. If they are not ordered, both can read 0, which no
 * interleaving of the two threads gives.
 */
public class JmtMapAcceptanceProgram {
    private final ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
    private int ofFirst;
    private int ofSecond;
    private int readByFirst = -1;
    private int readBySecond = -1;
    private String gotByFirst;
    private String gotBySecond;
    private int cached;

    /** A call of the map by one of the two threads; returns what the call returned. */
    public interface Call {
        /** Calls the map once and returns what the call returned. */
        String on(ConcurrentHashMap<String, String> map);
    }

    /** A call of {@code put}. */
    public static Call put(String key, String value) {
        return m -> m.put(key, value);
    }

    /** A call of {@code putIfAbsent}. */
    public static Call putIfAbsent(String key, String value) {
        return m -> m.putIfAbsent(key, value);
    }

    /** A call of {@code get}. */
    public static Call get(String key) {
        return m -> m.get(key);
    }

    private void run(Call first, Call second) {
        Thread a =
                new Thread(
                        () -> {
                            ofFirst = 1;
                            gotByFirst = first.on(map);
                            readByFirst = ofSecond;
                        });
        Thread b =
                new Thread(
                        () -> {
                            ofSecond = 1;
                            gotBySecond = second.on(map);
                            readBySecond = ofFirst;
                        });
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The calls of the two threads use different keys.
     *
     * @throws AssertionError with the text "different keys: both read 0" if both threads read
     *     0; Java allows this execution, so a check has to report it
     */
    public void differentKeys(Call first, Call second) {
        run(first, second);
        if (readByFirst == 0 && readBySecond == 0) {
            throw new AssertionError("different keys: both read 0");
        }
    }

    /**
     * The two threads put a value for the same key with a call that returns the value the key
     * had before ({@code put} or {@code putIfAbsent}).
     *
     * @throws AssertionError if not exactly one thread got the value of the other, or if the
     *     thread that got it read 0 from the field the other wrote before its call; Java has no
     *     such execution
     */
    public void sameKey(Call first, Call second) {
        run(first, second);
        if ((gotByFirst == null) == (gotBySecond == null)) {
            throw new AssertionError("same key: got " + gotByFirst + " and " + gotBySecond);
        }
        if (gotByFirst != null && readByFirst != 1) {
            throw new AssertionError("same key: the first got the value and read " + readByFirst);
        }
        if (gotBySecond != null && readBySecond != 1) {
            throw new AssertionError("same key: the second got the value and read " + readBySecond);
        }
    }

    /**
     * The first thread puts a value, the second gets the same key.
     *
     * @throws AssertionError if the second thread got the value and read 0 from the field the
     *     first wrote before its put; Java has no such execution
     */
    public void putThenGet() {
        run(m -> m.put("k", "a"), m -> m.get("k"));
        if (gotBySecond != null && readBySecond != 1) {
            throw new AssertionError("same key: get saw the value and read " + readBySecond);
        }
    }

    private int value() {
        if (cached == 0) {
            cached = 42;
        }
        return cached;
    }

    /**
     * Each thread puts a value for the same key and then calls a method that fills a field on
     * its first call and reads the field again to return it. The writes of the field follow the
     * puts, so the map orders nothing between them.
     *
     * @throws AssertionError with the text "cached value: 0 returned" if a thread returns 0;
     *     Java allows this execution, so a check has to report it
     */
    public void lazyValueAfterThePuts() {
        int[] out = new int[2];
        Thread a =
                new Thread(
                        () -> {
                            map.put("k", "a");
                            out[0] = value();
                        });
        Thread b =
                new Thread(
                        () -> {
                            map.put("k", "b");
                            out[1] = value();
                        });
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (out[0] == 0 || out[1] == 0) {
            throw new AssertionError("cached value: 0 returned");
        }
    }

    /** A key with one number: two keys with the same number are equal and are two objects. */
    public static final class Key {
        private final int number;

        /** A key with this number. */
        public Key(int number) {
            this.number = number;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key && ((Key) other).number == number;
        }

        @Override
        public int hashCode() {
            return number;
        }
    }

    /**
     * Each thread makes its own key, equal to the key of the other, and calls
     * {@code putIfAbsent} with it on a map of its own program.
     *
     * @throws AssertionError with a text that starts with "equal keys:" if not exactly one call
     *     found the key absent; Java has no such execution
     */
    public static void putIfAbsentWithEqualKeys() {
        ConcurrentHashMap<Key, String> byKey = new ConcurrentHashMap<>();
        String[] got = new String[2];
        boolean[] done = new boolean[2];
        Thread a =
                new Thread(
                        () -> {
                            got[0] = byKey.putIfAbsent(new Key(1), "a");
                            done[0] = true;
                        });
        Thread b =
                new Thread(
                        () -> {
                            got[1] = byKey.putIfAbsent(new Key(1), "b");
                            done[1] = true;
                        });
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (!done[0] || !done[1] || (got[0] == null) == (got[1] == null)) {
            throw new AssertionError("equal keys: got " + got[0] + " and " + got[1]);
        }
    }
}
