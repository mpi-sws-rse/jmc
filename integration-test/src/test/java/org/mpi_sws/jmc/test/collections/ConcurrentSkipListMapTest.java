package org.mpi_sws.jmc.test.collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Random;
import java.util.SortedMap;
import java.util.Spliterator;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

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

    /**
     * Two threads that each take the next element of one iterator, if there is one.
     *
     * @return for each thread "taken", "end" or the name of the exception
     */
    private static List<String> takeTwice(Iterator<?> elements) throws InterruptedException {
        String[] results = new String[2];
        Runnable[] bodies = new Runnable[2];
        for (int t = 0; t < 2; t++) {
            int me = t;
            bodies[t] =
                    () -> {
                        try {
                            String result = "end";
                            if (elements.hasNext()) {
                                elements.next();
                                result = "taken";
                            }
                            results[me] = result;
                        } catch (NoSuchElementException e) {
                            results[me] = e.getClass().getSimpleName();
                        }
                    };
        }
        run(bodies);
        return List.of(results[0], results[1]);
    }

    /** Two threads that advance one spliterator; how many of them have got an element. */
    private static int advanceTwice(Spliterator<?> elements) throws InterruptedException {
        int[] taken = new int[2];
        run(
                () -> elements.tryAdvance(e -> taken[0] = 1),
                () -> elements.tryAdvance(e -> taken[1] = 1));
        return taken[0] + taken[1];
    }

    private static ConcurrentSkipListMap<Integer, String> one() {
        return new ConcurrentSkipListMap<>(Map.of(1, "a"));
    }

    /**
     * hasNext reads the next entry; next reads it again, writes the last entry and writes the next one.
     * If one thread sees in hasNext or next that the other has taken the entry, it writes nothing: 2 * 2.
     * Else both take the entry, and the writes of each of the two fields have 2 orders: 2 * 2.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void sharedIterator() throws InterruptedException {
        takeTwice(one().keySet().iterator());
    }

    /** The other thread takes the entry between hasNext and next. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedIteratorCanFail() throws InterruptedException {
        Check.that(!takeTwice(one().keySet().iterator()).contains("NoSuchElementException"));
    }

    /**
     * tryAdvance reads the position and writes it. If one thread reads what the other has written, it is
     * at the end: 2. Else both get the entry, and the writes have 2 orders. For 3 views: 4^3.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(64)
    public void sharedSpliterators() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> map = one();
        List<Spliterator<?>> views =
                List.of(
                        map.keySet().spliterator(),
                        map.values().spliterator(),
                        map.entrySet().spliterator());
        for (Spliterator<?> elements : views) {
            advanceTwice(elements);
        }
    }

    /** Both threads read the position before one writes it. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedSpliteratorCanGiveAnEntryTwice() throws InterruptedException {
        Check.that(advanceTwice(one().keySet().spliterator()) == 1);
    }

    /**
     * The stream finds a smaller key that is added after it was made and before it runs. The addition
     * has 5 places around 4 reads of the map: when the stream is made, by containsKey, for the first
     * entry and after the entry 1.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(5)
    public void streamAndWriterOfASmallerKey() throws InterruptedException {
        ConcurrentSkipListMap<Integer, String> map = one();
        List<Integer> seen = new ArrayList<>();
        boolean[] added = new boolean[1];
        run(
                () -> {
                    Stream<Integer> stream = map.keySet().stream();
                    added[0] = map.containsKey(0);
                    stream.forEach(seen::add);
                },
                () -> map.put(0, "b"));
        Check.that(seen.equals(List.of(0, 1)) || !added[0] && seen.equals(List.of(1)));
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

    /** The JDK's map, made with the constructor for a sorted map. */
    @SuppressWarnings("unchecked")
    private static ConcurrentSkipListMap<Integer, Integer> jdkMap(SortedMap<Integer, Integer> m) {
        try {
            return (ConcurrentSkipListMap<Integer, Integer>)
                    Class.forName("java.util.concurrent.ConcurrentSkipListMap")
                            .getConstructor(SortedMap.class)
                            .newInstance(m);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** Runs the same calls on a map and returns every result, with the content after the call. */
    private static List<Object> results(ConcurrentSkipListMap<Integer, Integer> map) {
        List<Object> results = new ArrayList<>();
        Random random = new Random(42);
        for (int i = 0; i < 1500; i++) {
            Integer k = random.nextInt(40) == 0 ? null : (Integer) random.nextInt(6);
            Integer v = random.nextInt(40) == 0 ? null : (Integer) random.nextInt(4);
            int op = random.nextInt(43);
            var call = call(op, k, v, random.nextInt(4));
            Object result = result(() -> call.apply(map));
            results.add(
                    Arrays.asList(
                            "call " + i + ", op " + op + "(" + k + ", " + v + ")",
                            result,
                            new ArrayList<>(map.entrySet())));
        }
        return results;
    }

    /**
     * In one thread every call gives the same result, or exception, as on the JDK's map. The
     * results of the JDK are taken outside the check, because a check refuses its map.
     */
    @Test
    public void sameResultsAsTheJdk() throws Exception {
        List<Object> expected = results(jdkMap());
        check(
                "random",
                () -> {
                    ConcurrentSkipListMap<Integer, Integer> map = new ConcurrentSkipListMap<>();
                    if (map.getClass() == ConcurrentSkipListMap.class) {
                        throw new AssertionError("not replaced");
                    }
                    List<Object> found = results(map);
                    for (int i = 0; i < expected.size(); i++) {
                        same(found.get(i), expected.get(i));
                    }
                });
    }

    private static void check(String strategy, Runnable program) throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(20)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/skip-list")
                                .build())
                .check(new JmcFunctionalTestTarget("map", program::run));
    }

    /** Entries that are added or removed between the creation of a spliterator and its use. */
    private static List<Function<ConcurrentSkipListMap<Integer, Integer>, Object>> laterUses() {
        return List.of(
                m -> {
                    m.put(5, 50);
                    Stream<Integer> s = m.keySet().stream();
                    m.put(1, 10);
                    return s.toList();
                },
                m -> {
                    m.put(5, 50);
                    Stream<Integer> s = m.values().stream();
                    m.put(1, 10);
                    return s.toList();
                },
                m -> {
                    m.put(5, 50);
                    Stream<Map.Entry<Integer, Integer>> s = m.entrySet().stream();
                    m.put(1, 10);
                    return s.map(Object::toString).toList();
                },
                m -> {
                    m.put(5, 50);
                    Spliterator<Integer> s = m.keySet().spliterator();
                    m.remove(5);
                    m.put(7, 70);
                    m.put(3, 30);
                    List<Object> seen = new ArrayList<>();
                    while (s.tryAdvance(seen::add)) {
                        m.put(1, 10);
                    }
                    return seen;
                },
                m -> {
                    m.put(5, 50);
                    m.put(7, 70);
                    Spliterator<Integer> s = m.keySet().spliterator();
                    List<Object> seen = new ArrayList<>();
                    s.tryAdvance(seen::add);
                    m.put(1, 10);
                    s.forEachRemaining(seen::add);
                    return seen;
                },
                m -> {
                    Stream<Integer> s = m.keySet().stream();
                    m.put(1, 10);
                    return s.toList();
                },
                m -> {
                    m.put(5, 50);
                    m.remove(5);
                    Stream<Integer> s = m.keySet().stream();
                    m.put(1, 10);
                    return s.toList();
                },
                m -> {
                    m.put(5, 50);
                    m.clear();
                    Stream<Integer> s = m.keySet().stream();
                    m.put(1, 10);
                    return s.toList();
                },
                m -> {
                    m.clear();
                    m.remove(1);
                    m.putAll(Map.of());
                    Stream<Integer> s = m.keySet().stream();
                    m.putAll(Map.of(1, 10));
                    return s.toList();
                });
    }

    /** A spliterator that has not moved stands before the first entry, not on it. */
    @Test
    public void spliteratorsStartBeforeTheFirstEntry() throws Exception {
        List<SortedMap<Integer, Integer>> contents =
                List.of(new TreeMap<>(), new TreeMap<>(Map.of(4, 40)));
        List<Object> expected = new ArrayList<>();
        for (var use : laterUses()) {
            expected.add(use.apply(jdkMap()));
            for (SortedMap<Integer, Integer> content : contents) {
                expected.add(use.apply(jdkMap(content)));
            }
        }
        same(expected.get(0), List.of(1, 5));
        check(
                "random",
                () -> {
                    List<Object> found = new ArrayList<>();
                    for (var use : laterUses()) {
                        found.add(use.apply(new ConcurrentSkipListMap<>()));
                        for (SortedMap<Integer, Integer> content : contents) {
                            found.add(use.apply(new ConcurrentSkipListMap<>(content)));
                        }
                    }
                    same(found, expected);
                });
    }

    /** A map that a library has made has no events, so its use ends the check. */
    @Test
    public void mapOfALibrary() {
        ConcurrentSkipListMap<Integer, Integer> map = jdkMap();
        List<Runnable> calls = List.of(() -> map.get(1), () -> List.of(1).forEach(map::remove));
        for (Runnable call : calls) {
            JmcCheckerException e =
                    assertThrows(JmcCheckerException.class, () -> check("trust", call));
            assertTrue(e.getMessage().contains("ConcurrentSkipListMap."), e.getMessage());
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

        ConcurrentSkipListMap<Integer, Integer> keys =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 2, 20, 3, 30));
        seen.clear();
        keys.keySet().stream()
                .forEach(
                        k -> {
                            seen.add(k);
                            keys.remove(k + 1);
                        });
        same(seen, List.of(1, 3));

        ConcurrentSkipListMap<Integer, Integer> values =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 2, 20, 3, 30));
        seen.clear();
        values.values().stream()
                .forEach(
                        v -> {
                            seen.add(v);
                            values.put(2, 99);
                        });
        same(seen, List.of(10, 99, 30));

        ConcurrentSkipListMap<Integer, Integer> sorted =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 2, 20, 3, 30));
        seen.clear();
        sorted.keySet().stream()
                .sorted()
                .forEach(
                        k -> {
                            seen.add(k);
                            sorted.remove(k + 1);
                        });
        same(seen, List.of(1, 3));

        // One step at a time: the next key is known before the action runs.
        ConcurrentSkipListMap<Integer, Integer> steps =
                new ConcurrentSkipListMap<>(Map.of(1, 10, 3, 30, 5, 50));
        seen.clear();
        Spliterator<Integer> each = steps.keySet().spliterator();
        boolean more = true;
        while (more) {
            more =
                    each.tryAdvance(
                            k -> {
                                seen.add(k);
                                steps.put(k + 1, 0);
                                if (k == 1) {
                                    steps.remove(3);
                                }
                            });
        }
        same(seen, List.of(1, 5));
    }

    /** As in the JDK, no call uses a public method that a subclass can override. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void subclassOverridesTheSimpleCalls() {
        Cache cache = new Cache();
        same(cache.get(1), 2);
        same(cache.containsKey(5), false);
        same(cache.getOrDefault(5, 7), 7);
        same(cache.compute(1, (k, v) -> v + 1), 3);
        same(cache.merge(1, 4, Integer::sum), 7);
        same(cache.computeIfPresent(1, (k, v) -> null) == null, true);
        same(cache.size(), 0);
        cache.put(1, 1);
        cache.clear();
        same(cache.size(), 0);
    }

    /** Computes a missing value in {@code get}; the other calls fail. */
    private static class Cache extends ConcurrentSkipListMap<Integer, Integer> {
        @Override
        public Integer get(Object key) {
            return computeIfAbsent((Integer) key, k -> k + 1);
        }

        @Override
        public Integer putIfAbsent(Integer key, Integer value) {
            throw new AssertionError("called by another method of the map");
        }

        @Override
        public boolean remove(Object key, Object value) {
            throw new AssertionError("called by another method of the map");
        }

        @Override
        public Map.Entry<Integer, Integer> pollFirstEntry() {
            throw new AssertionError("called by another method of the map");
        }
    }

    private record Version(int number) {}

    /** As in the JDK, a value that is replaced by an equal one is removed all the same. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void replacedByAnEqualValue() {
        ConcurrentSkipListMap<Integer, Version> map = new ConcurrentSkipListMap<>();
        List<BiFunction<Integer, Version, Version>> calls = new ArrayList<>();
        BiFunction<Integer, Version, Version> f =
                (k, v) -> {
                    calls.add(null);
                    if (calls.size() == 1) {
                        map.put(1, new Version(7));
                    }
                    return null;
                };
        List<Runnable> removing =
                List.of(
                        () -> map.compute(1, f),
                        () -> map.computeIfPresent(1, f),
                        () -> map.merge(1, new Version(0), (v, w) -> f.apply(1, v)));
        for (Runnable call : removing) {
            calls.clear();
            map.put(1, new Version(7));
            call.run();
            same(calls.size(), 1);
            same(map.isEmpty(), true);
        }
    }

    /** {@code equals} takes a monitor. */
    private record Guarded(Object monitor) {
        @Override
        public boolean equals(Object o) {
            synchronized (monitor) {
                return this == o;
            }
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /**
     * The map holds no lock while it compares values, so a thread that puts inside the monitor of
     * their {@code equals} cannot deadlock with one that removes. An execution that ends in a
     * deadlock would not count as completed.
     */
    @Test
    public void equalsTakesALock() throws Exception {
        for (String strategy : List.of("random", "pct", "trust")) {
            int[] ended = new int[1];
            JmcModelCheckerReport report =
                    new JmcModelChecker(
                                    new JmcCheckerConfiguration.Builder()
                                            .numIterations(200)
                                            .strategyType(strategy)
                                            .seed(1L)
                                            .reportPath("build/test-results/skip-list")
                                            .build())
                            .check(
                                    new JmcFunctionalTestTarget(
                                            "equals",
                                            () -> {
                                                removeWhilePutting();
                                                ended[0]++;
                                            }));
            assertEquals(0, report.getBlockedIterations(), strategy);
            assertEquals(report.getTotalIterations(), ended[0], strategy);
        }
    }

    private static void removeWhilePutting() {
        Object monitor = new Object();
        ConcurrentSkipListMap<Integer, Guarded> map = new ConcurrentSkipListMap<>();
        Guarded v = new Guarded(monitor);
        map.put(1, v);
        Thread t = new Thread(() -> map.remove(1, v));
        t.start();
        synchronized (monitor) {
            map.put(2, v);
        }
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** As in the JDK, an empty map does not look at the class of a key that it is asked for. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void emptyMapAndAKeyWithoutOrder() {
        ConcurrentSkipListMap<Object, Integer> map = new ConcurrentSkipListMap<>();
        Object key = new Object();
        same(map.get(key) == null, true);
        same(map.containsKey(key), false);
        same(map.remove(key) == null, true);
        same(map.remove(key, 1), false);
        same(map.replace(key, 1) == null, true);
        same(result(() -> map.put(key, 1)), ClassCastException.class);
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
