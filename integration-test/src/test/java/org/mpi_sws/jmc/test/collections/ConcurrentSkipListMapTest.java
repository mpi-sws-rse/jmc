package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Threads that share only a {@link ConcurrentSkipListMap}. The expected numbers of executions are
 * counted by hand: the orders of the modifying calls, times the places of each read event.
 */
public class ConcurrentSkipListMapTest {

    /** Separate, because an assert statement gives its class a static initializer. */
    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    private static void run(Runnable... bodies) throws InterruptedException {
        List<Thread> threads = new ArrayList<>();
        for (Runnable body : bodies) {
            threads.add(new Thread(body));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
    }

    /** Reading calls are independent. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void threeReaders() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> map = new ConcurrentSkipListMap<>(Map.of(1, "a"));
        run(() -> map.get(1), () -> map.firstKey(), () -> map.higherEntry(0));
    }

    /** The reader runs before or after the writer. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void readerAndWriter() throws InterruptedException {
        Map<Integer, String> map = new ConcurrentSkipListMap<>();
        run(() -> map.get(1), () -> map.put(1, "a"));
    }

    /** The search must reach the execution in which the reader misses the entry. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readerMayMissTheEntry() throws InterruptedException {
        Map<Integer, String> map = new ConcurrentSkipListMap<>();
        boolean[] seen = new boolean[1];
        run(() -> seen[0] = map.containsKey(1), () -> map.put(1, "a"));
        Check.that(seen[0]);
    }

    /** The search must also reach the execution in which the reader sees the entry. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readerMaySeeTheEntry() throws InterruptedException {
        Map<Integer, String> map = new ConcurrentSkipListMap<>();
        boolean[] seen = new boolean[1];
        run(() -> seen[0] = map.containsKey(1), () -> map.put(1, "a"));
        Check.that(!seen[0]);
    }

    /** 3! orders, also of different keys. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void threeWriters() throws InterruptedException {
        Map<Integer, String> map = new ConcurrentSkipListMap<>();
        run(() -> map.put(1, "a"), () -> map.put(2, "b"), () -> map.remove(3));
        Check.that(map.size() == 2);
    }

    /** Each reader runs before or after the writer: 2 * 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void twoReadersAndWriter() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> map = new ConcurrentSkipListMap<>();
        run(() -> map.size(), () -> map.firstEntry(), () -> map.put(1, "a"));
    }

    /** 2 orders, and exactly one of the two calls adds the entry. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void putIfAbsentAddsOnce() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> map = new ConcurrentSkipListMap<>();
        String[] old = new String[2];
        run(() -> old[0] = map.putIfAbsent(1, "a"), () -> old[1] = map.putIfAbsent(1, "b"));
        Check.that((old[0] == null) != (old[1] == null));
    }

    /**
     * The iterator reads when it is created and when it hands out the entry 1. The addition of 2 is
     * before, between or after the two reads; only in the last case the iterator misses it.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(3)
    public void iteratorAndWriter() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> map = new ConcurrentSkipListMap<>(Map.of(1, "a"));
        List<Integer> seen = new ArrayList<>();
        run(
                () -> {
                    for (Integer key : map.keySet()) {
                        seen.add(key);
                    }
                },
                () -> map.put(2, "b"));
        Check.that(seen.equals(List.of(1)) || seen.equals(List.of(1, 2)));
    }

    /** An iterator is no snapshot: it can miss a first change and see a second one. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void iteratorIsNoSnapshot() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> map = new ConcurrentSkipListMap<>(Map.of(2, "a"));
        List<Integer> seen = new ArrayList<>();
        run(
                () -> seen.addAll(map.keySet()),
                () -> {
                    map.put(1, "b");
                    map.put(3, "c");
                });
        Check.that(!seen.equals(List.of(2, 3)));
    }

    /**
     * One thread adds the entry first: 2 cases. The other thread's read comes before that, and its
     * attempt to add fails, or after it, and it makes no attempt: 2 * 2.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void computeIfAbsentAddsOnce() throws InterruptedException {
        ConcurrentSkipListMap<Integer, Object> map = new ConcurrentSkipListMap<>();
        Object[] got = new Object[2];
        run(
                () -> got[0] = map.computeIfAbsent(1, k -> new Object()),
                () -> got[1] = map.computeIfAbsent(1, k -> new Object()));
        Check.that(got[0] == got[1]);
    }

    /**
     * One thread adds the 1 first: 2 cases. The other thread reads before that, fails to add and
     * then replaces, or reads after it and replaces: 2 * 2. No increment is lost.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void mergeLosesNothing() throws InterruptedException {
        ConcurrentSkipListMap<Integer, Integer> map = new ConcurrentSkipListMap<>();
        Runnable increment = () -> map.merge(1, 1, Integer::sum);
        run(increment, increment);
        Check.that(map.get(1) == 2);
    }

    /** A get followed by a put is not atomic. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 1000, seed = 1)
    @JmcExpectAssertionFailure
    public void getThenPutLosesAnUpdateRandom() throws InterruptedException {
        ConcurrentSkipListMap<Integer, Integer> map = new ConcurrentSkipListMap<>(Map.of(1, 0));
        Runnable increment = () -> map.put(1, map.get(1) + 1);
        run(increment, increment);
        Check.that(map.get(1) == 2);
    }

    private static class MyMap extends ConcurrentSkipListMap<Integer, String> {
        MyMap() {
            super(Collections.reverseOrder());
        }
    }

    /** A class of the program that extends the map, and a constructor reference: 2 * 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void subclassAndConstructorReference() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> first = new MyMap();
        Supplier<Map<Integer, String>> make = ConcurrentSkipListMap::new;
        Map<Integer, String> second = make.get();
        run(
                () -> {
                    first.put(1, "a");
                    second.put(1, "a");
                },
                () -> first.get(1),
                () -> second.get(1));
        first.put(2, "b");
        Check.that(first.firstKey() == 2);
    }

    private static Object result(Supplier<Object> call) {
        try {
            Object o = call.get();
            return o instanceof Object[] a ? Arrays.asList(a) : o;
        } catch (RuntimeException e) {
            return e.getClass();
        }
    }

    /** One call, chosen by {@code op}, as a function of the map. */
    private static Function<ConcurrentSkipListMap<Integer, Integer>, Object> call(
            int op, Integer k, Integer v, Integer w) {
        return switch (op) {
            case 0 -> m -> m.put(k, v);
            case 1 -> m -> m.putIfAbsent(k, v);
            case 2 -> m -> m.remove(k);
            case 3 -> m -> m.remove(k, v);
            case 4 -> m -> m.replace(k, v);
            case 5 -> m -> m.replace(k, v, w);
            case 6 -> m -> m.get(k);
            case 7 -> m -> m.containsKey(k);
            case 8 -> m -> m.containsValue(v);
            case 9 -> m -> m.getOrDefault(k, v);
            case 10 -> m -> m.firstKey();
            case 11 -> m -> m.lastKey();
            case 12 -> m -> m.firstEntry();
            case 13 -> m -> m.lastEntry();
            case 14 -> m -> m.lowerKey(k);
            case 15 -> m -> m.floorEntry(k);
            case 16 -> m -> m.ceilingEntry(k);
            case 17 -> m -> m.higherKey(k);
            case 18 -> m -> m.pollFirstEntry();
            case 19 -> m -> m.pollLastEntry();
            case 20 -> m -> m.computeIfAbsent(k, x -> v);
            case 21 -> m -> m.computeIfPresent(k, (x, y) -> v == 0 ? null : v + y);
            case 22 -> m -> m.compute(k, (x, y) -> v == 0 ? null : y == null ? v : y + v);
            case 23 -> m -> m.merge(k, v, (x, y) -> v == 0 ? null : x + y);
            case 24 -> m -> m.size();
            case 25 -> m -> m.isEmpty();
            case 26 -> m -> m.toString();
            case 27 -> m -> m.hashCode();
            case 28 -> m -> m.values().toArray();
            case 29 -> m -> m.keySet().toArray(new Integer[0]);
            case 30 -> m -> new ArrayList<>(m.entrySet());
            case 31 -> m -> m.values().removeIf(x -> Objects.equals(x, v));
            case 32 -> m -> m.keySet().remove(k);
            case 33 -> m -> m.entrySet().contains(Map.entry(k, v));
            case 34 -> m -> {
                m.replaceAll((x, y) -> y + 1);
                return null;
            };
            case 35 -> m -> {
                m.putAll(new TreeMap<>(Map.of(1, v, 2, v)));
                return null;
            };
            case 36 -> m -> {
                List<Integer> all = new ArrayList<>();
                m.forEach((x, y) -> all.add(x * 100 + y));
                return all;
            };
            case 37 -> m -> {
                Iterator<Integer> i = m.keySet().iterator();
                i.next();
                i.remove();
                i.remove();
                return null;
            };
            case 38 -> m -> m.equals(new TreeMap<>(m));
            case 39 -> m -> m.values().stream().mapToInt(x -> x).sum();
            case 40 -> m -> m.keySet().ceiling(k);
            case 41 -> m -> m.keySet().pollFirst();
            case 42 -> m -> {
                if (v == 0) {
                    m.clear();
                }
                return null;
            };
            default -> throw new AssertionError(op);
        };
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentSkipListMap<Integer, Integer> jdkMap() {
        try {
            // Not replaced by the agent.
            return (ConcurrentSkipListMap<Integer, Integer>)
                    Class.forName("java.util.concurrent.ConcurrentSkipListMap")
                            .getConstructor()
                            .newInstance();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** In one thread every call gives the same result, or exception, as on the JDK's map. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 20, seed = 1)
    public void sameResultsAsTheJdk() {
        ConcurrentSkipListMap<Integer, Integer> jdk = jdkMap();
        ConcurrentSkipListMap<Integer, Integer> jmc = new ConcurrentSkipListMap<>();
        if (jdk.getClass() == jmc.getClass()) {
            throw new AssertionError("both are " + jdk.getClass());
        }
        Random random = new Random(42);
        for (int i = 0; i < 1500; i++) {
            Integer k = random.nextInt(40) == 0 ? null : (Integer) random.nextInt(6);
            Integer v = random.nextInt(40) == 0 ? null : (Integer) random.nextInt(4);
            int op = random.nextInt(43);
            var call = call(op, k, v, random.nextInt(4));
            Object expected = result(() -> call.apply(jdk));
            Object found = result(() -> call.apply(jmc));
            if (!Objects.equals(expected, found)
                    || !new ArrayList<>(jdk.entrySet()).equals(new ArrayList<>(jmc.entrySet()))) {
                throw new AssertionError(
                        "call " + i + ", op " + op + "(" + k + ", " + v + "): " + found
                                + ", the JDK " + expected + "; " + jmc + ", the JDK " + jdk);
            }
        }
    }

    private static void same(Object found, Object expected) {
        if (!found.equals(expected)) {
            throw new AssertionError(found + ", expected " + expected);
        }
    }

    /**
     * The bulk calls look for the next entry when the function for the previous one has ended; an
     * iterator looks ahead by one entry. The expected values are those of the JDK.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void changesFromWithin() {
        ConcurrentSkipListMap<Integer, Integer> map =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 2, 20, 3, 30));
        List<Integer> seen = new ArrayList<>();
        map.forEach(
                (k, v) -> {
                    seen.add(k);
                    map.remove(k + 1);
                });
        same(seen, List.of(1, 3));

        ConcurrentSkipListMap<Integer, Integer> replaced =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 2, 20));
        seen.clear();
        replaced.replaceAll(
                (k, v) -> {
                    seen.add(v);
                    if (k == 1) {
                        replaced.put(2, 99);
                    }
                    return v;
                });
        same(seen, List.of(10, 99));

        ConcurrentSkipListMap<Integer, Integer> filtered =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 2, 20, 3, 30));
        seen.clear();
        filtered.values()
                .removeIf(
                        v -> {
                            seen.add(v);
                            filtered.remove(2);
                            return false;
                        });
        same(seen, List.of(10, 30));

        ConcurrentSkipListMap<Integer, Integer> iterated =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 2, 20, 3, 30));
        seen.clear();
        for (int k : iterated.keySet()) {
            seen.add(k);
            iterated.remove(k + 1);
        }
        same(seen, List.of(1, 2, 3));
    }

    /** Iterating runs no code of a subclass. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void subclassOverridesTheEntryCalls() {
        ConcurrentSkipListMap<Integer, Integer> map = new Overriding();
        map.put(1, 10);
        map.put(2, 20);
        same(new ArrayList<>(map.keySet()), List.of(1, 2));
    }

    private static class Overriding extends ConcurrentSkipListMap<Integer, Integer> {
        @Override
        public Map.Entry<Integer, Integer> firstEntry() {
            throw new AssertionError("called by an iterator");
        }

        @Override
        public Map.Entry<Integer, Integer> higherEntry(Integer key) {
            throw new AssertionError("called by an iterator");
        }
    }
}
