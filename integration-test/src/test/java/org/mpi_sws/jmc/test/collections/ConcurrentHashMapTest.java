package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.BitSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.Spliterator;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Threads that share only a {@link ConcurrentHashMap}. The expected numbers of executions are counted
 * by hand: the orders of the modifying calls, times the places of each read event.
 */
public class ConcurrentHashMapTest {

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
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        run(() -> map.get(1), () -> map.containsKey(2), () -> map.size());
    }

    private static class WithDefault extends ConcurrentHashMap<String, String> {
        @Override
        public String get(Object key) {
            String value = super.get(key);
            return value == null ? "default" : value;
        }
    }

    /** As in the JDK, the two calls use the {@code get} of a subclass. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void subclassWithItsOwnGet() {
        WithDefault map = new WithDefault();
        Check.that(map.containsKey("a") && map.getOrDefault("a", "x").equals("default"));
    }

    /** The reader runs before or after the writer. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void readerAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>();
        run(() -> map.get(1), () -> map.put(1, "a"));
    }

    /** The search must reach the execution in which the reader misses the entry. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readerMayMissTheEntry() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>();
        boolean[] seen = new boolean[1];
        run(() -> seen[0] = map.containsKey(1), () -> map.put(1, "a"));
        Check.that(seen[0]);
    }

    /** The search must reach the execution in which the reader sees the entry. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readerMaySeeTheEntry() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>();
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
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>();
        run(() -> map.put(1, "a"), () -> map.put(2, "b"), () -> map.remove(3));
        Check.that(map.size() == 2);
    }

    /** 2 orders, and exactly one of the two calls adds the entry. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void putIfAbsentAddsOnce() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>();
        String[] old = new String[2];
        run(() -> old[0] = map.putIfAbsent(1, "a"), () -> old[1] = map.putIfAbsent(1, "b"));
        Check.that((old[0] == null) != (old[1] == null));
    }

    /** 2 orders. The function runs once: the second call finds the entry. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void computeIfAbsentRunsTheFunctionOnce() throws InterruptedException {
        ConcurrentHashMap<Integer, Object> map = new ConcurrentHashMap<>();
        int[] calls = new int[1];
        Object[] got = new Object[2];
        Function<Integer, Object> make =
                k -> {
                    calls[0]++;
                    return new Object();
                };
        run(
                () -> got[0] = map.computeIfAbsent(1, make),
                () -> got[1] = map.computeIfAbsent(1, make));
        Check.that(got[0] == got[1] && calls[0] == 1);
    }

    /** 2 orders, and no increment is lost. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void mergeLosesNothing() throws InterruptedException {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        Runnable increment = () -> map.merge(1, 1, Integer::sum);
        run(increment, increment);
        Check.that(map.get(1) == 2);
    }

    /** While a function runs, a get does not wait and does not see its result. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void getWhileAFunctionRuns() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>();
        AtomicInteger running = new AtomicInteger();
        boolean[] during = new boolean[1];
        run(
                () ->
                        map.computeIfAbsent(
                                1,
                                k -> {
                                    running.set(1);
                                    running.set(2);
                                    return "a";
                                }),
                () -> {
                    int before = running.get();
                    during[0] = map.get(1) == null && before == 1;
                });
        Check.that(!during[0]);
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
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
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

    private static ConcurrentHashMap<Integer, String> one() {
        return new ConcurrentHashMap<>(Map.of(1, "a"));
    }

    /**
     * hasNext reads the next entry. next reads it again, writes the last entry, reads the index, writes
     * it if the end was not found yet, and writes the next entry.
     *
     * <p>If one thread sees in hasNext or next that the other has taken the entry, it writes nothing:
     * 2 * 2. Else both take the entry. Their writes of the last entry have 2 orders, and so have those of
     * the next entry; the index is read by both before it is written, with 2 orders of the writes, or
     * one thread reads what the other has written: 2 * 2 * (2 + 2). So 4 + 16.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(20)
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

    /** As before, with the calls of an enumeration. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedEnumerationCanFail() throws InterruptedException {
        Enumeration<String> elements = one().elements();
        boolean[] failed = new boolean[2];
        Runnable[] bodies = new Runnable[2];
        for (int t = 0; t < 2; t++) {
            int me = t;
            bodies[t] =
                    () -> {
                        try {
                            if (elements.hasMoreElements()) {
                                elements.nextElement();
                            }
                        } catch (NoSuchElementException e) {
                            failed[me] = true;
                        }
                    };
        }
        run(bodies);
        Check.that(!failed[0] && !failed[1]);
    }

    /**
     * Both threads get the entry 1. One then finds 2, and the other one finds 3 from the index that the
     * first has written. If the 3 is written last, nobody gets the 2.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedIteratorCanMissAnEntry() throws InterruptedException {
        Iterator<Integer> keys = three().keySet().iterator();
        Integer[] first = new Integer[2];
        run(() -> first[0] = keys.next(), () -> first[1] = keys.next());
        List<Integer> seen = new ArrayList<>(List.of(first[0], first[1]));
        while (keys.hasNext()) {
            seen.add(keys.next());
        }
        Check.that(seen.contains(2));
    }

    /**
     * tryAdvance reads the position and writes it. If one thread reads what the other has written, it
     * finds the end: 2. Else both get the entry, and the writes have 2 orders. For 3 views: 4^3.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(64)
    public void sharedSpliterators() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = one();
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
     * A bulk call reads before each entry and once more to find the end. The addition of 2 is before,
     * between or after the two reads that go by the entry 1.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(3)
    public void forEachAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        List<Integer> seen = new ArrayList<>();
        run(() -> map.forEach((k, v) -> seen.add(k)), () -> map.put(2, "b"));
        Check.that(seen.equals(List.of(1)) || seen.equals(List.of(1, 2)));
    }

    /** A set of keys: 2 orders, and exactly one of the two threads adds the element. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void newKeySetAddsOnce() throws InterruptedException {
        Set<Integer> set = ConcurrentHashMap.newKeySet();
        boolean[] added = new boolean[2];
        run(() -> added[0] = set.add(1), () -> added[1] = set.add(1));
        Check.that(added[0] != added[1] && set.size() == 1);
    }

    /** A get followed by a put is not atomic. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 1000, seed = 1)
    @JmcExpectAssertionFailure
    public void getThenPutLosesAnUpdateRandom() throws InterruptedException {
        ConcurrentMap<Integer, Integer> map = new ConcurrentHashMap<>(Map.of(1, 0));
        Runnable increment = () -> map.put(1, map.get(1) + 1);
        run(increment, increment);
        Check.that(map.get(1) == 2);
    }

    /** Every place in which a class can name the map or its view of the keys. */
    private static class Names extends ConcurrentHashMap<Integer, String> {
        private final ConcurrentHashMap<Integer, String>[] maps = array(new ConcurrentHashMap<>());
        private ConcurrentHashMap.KeySetView<Integer, String> view = maps[0].keySet("v");

        Names() {
            super(16);
        }

        @SafeVarargs
        private static <T> T[] array(T... elements) {
            return elements;
        }

        /** Not called by the views and iterators. */
        @Override
        public void forEach(java.util.function.BiConsumer<? super Integer, ? super String> action) {
            throw new AssertionError("called by a view");
        }
    }

    private record Pair(ConcurrentHashMap<Integer, String> map, int number) {}

    /** Superclass, array, field, record, cast, constructor reference: 2 * 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void names() throws InterruptedException {
        ConcurrentHashMap<Integer, String> first = new Names();
        Supplier<Map<Integer, String>> make = ConcurrentHashMap::new;
        Pair pair = new Pair((ConcurrentHashMap<Integer, String>) make.get(), 1);
        run(
                () -> {
                    first.put(1, "a");
                    pair.map().put(1, "a");
                },
                () -> first.get(1),
                () -> pair.map().get(1));
        Object o = first;
        Check.that(o instanceof ConcurrentHashMap<?, ?> && ConcurrentHashMap.class.isInstance(o));
        List<Integer> keys = new ArrayList<>();
        first.keySet().forEach(keys::add);
        Check.that(keys.equals(List.of(1)));
        Names names = (Names) first;
        names.view.add(7);
        Check.that(names.maps[0].get(7).equals("v") && names.view.getMap() == names.maps[0]);
    }

    private static Object result(Supplier<Object> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            return e.getClass();
        }
    }

    private static List<Object> sorted(Collection<?> c) {
        List<Object> list = new ArrayList<>(c);
        list.sort((a, b) -> a.toString().compareTo(b.toString()));
        return list;
    }

    /** One call, chosen by {@code op}, as a function of the map. The order of the entries is hidden. */
    private static Function<Map<Integer, Integer>, Object> call(
            int op, Integer k, Integer v, Integer w) {
        return switch (op) {
            case 0, 1 -> m -> m.put(k, v);
            case 2 -> m -> m.putIfAbsent(k, v);
            case 3 -> m -> m.remove(k);
            case 4 -> m -> m.remove(k, v);
            case 5 -> m -> m.replace(k, v);
            case 6 -> m -> m.replace(k, v, w);
            case 7 -> m -> m.get(k);
            case 8 -> m -> m.containsKey(k);
            case 9 -> m -> m.containsValue(v);
            case 10 -> m -> m.getOrDefault(k, v);
            case 11 -> m -> m.computeIfAbsent(k, x -> v);
            case 12 -> m -> m.computeIfPresent(k, (x, y) -> v == 0 ? null : v + y);
            case 13 -> m -> m.compute(k, (x, y) -> v == 0 ? null : y == null ? v : y + v);
            case 14 -> m -> m.merge(k, v, (x, y) -> v == 0 ? null : x + y);
            case 15 -> m -> m.size();
            case 16 -> m -> m.isEmpty();
            case 17 -> m -> m.hashCode();
            case 18 -> m -> sorted(m.values());
            case 19 -> m -> List.of(new TreeSet<>(m.keySet()), m.keySet().toArray(new Integer[0]).length);
            case 20 -> m -> sorted(m.entrySet());
            case 21 -> m -> m.values().removeIf(x -> Objects.equals(x, v));
            case 22 -> m -> m.keySet().remove(k);
            case 23 -> m -> m.entrySet().contains(new java.util.AbstractMap.SimpleEntry<>(k, v));
            case 24 -> m -> m.entrySet().remove(new java.util.AbstractMap.SimpleEntry<>(k, v));
            case 25 -> m -> {
                m.replaceAll((x, y) -> y + 1);
                return null;
            };
            case 26 -> m -> {
                m.putAll(new TreeMap<>(Map.of(1, v, 2, v)));
                return null;
            };
            case 27 -> m -> {
                Set<Integer> all = new TreeSet<>();
                m.forEach((x, y) -> all.add(x * 100 + y));
                return all;
            };
            case 28 -> m -> {
                Iterator<Integer> i = m.keySet().iterator();
                while (!i.next().equals(k)) {
                    // go on
                }
                i.remove();
                i.remove();
                return null;
            };
            case 29 -> m -> m.equals(new TreeMap<>(m)) && new TreeMap<>(m).equals(m);
            case 30 -> m -> m.values().stream().mapToInt(x -> x).sum();
            case 31 -> m -> m.keySet().add(k);
            case 32 -> m -> m.keySet().retainAll(Set.of(1, 2, w));
            case 33 -> m -> m.keySet().removeAll(List.of(w));
            // of two equal values it depends on the order of the entries which one goes
            case 34 -> m -> java.util.Collections.frequency(m.values(), v) > 1 || m.values().remove(v);
            case 35 -> m -> m.entrySet().add(new java.util.AbstractMap.SimpleEntry<>(k, v));
            case 36 -> m -> {
                for (Map.Entry<Integer, Integer> e : m.entrySet()) {
                    if (e.getKey().equals(k)) {
                        return e.setValue(v);
                    }
                }
                return null;
            };
            case 37 -> m -> List.of(m.keySet().equals(Set.of(1, 2)), m.keySet().hashCode());
            case 38 -> m -> m.size() > 1 ? null : m.toString() + m.keySet() + m.values();
            case 39 -> m -> {
                if (v == 0) {
                    m.clear();
                }
                return null;
            };
            default -> throw new AssertionError(op);
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<Integer, Integer> jdkMap() {
        try {
            // Not replaced by the agent.
            return (Map<Integer, Integer>)
                    Class.forName("java.util.concurrent.ConcurrentHashMap")
                            .getConstructor()
                            .newInstance();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** In one thread every call gives the same result, or exception, as on the JDK's map. */
    @JmcCheck
    @JmcCheckConfiguration(
            strategy = "random",
            numIterations = 20,
            seed = 1,
            maxEvents = 1000000)
    public void sameResultsAsTheJdk() {
        Map<Integer, Integer> jdk = jdkMap();
        Map<Integer, Integer> jmc = new ConcurrentHashMap<>();
        if (jdk.getClass() == jmc.getClass()) {
            throw new AssertionError("both are " + jdk.getClass());
        }
        Random random = new Random(42);
        for (int i = 0; i < 2000; i++) {
            Integer k = random.nextInt(40) == 0 ? null : (Integer) random.nextInt(6);
            Integer v = random.nextInt(40) == 0 ? null : (Integer) random.nextInt(4);
            int op = random.nextInt(40);
            var call = call(op, k, v, random.nextInt(4));
            Object expected = result(() -> call.apply(jdk));
            Object found = result(() -> call.apply(jmc));
            if (!Objects.equals(expected, found) || !new TreeMap<>(jdk).equals(new TreeMap<>(jmc))) {
                throw new AssertionError(
                        "call " + i + ", op " + op + "(" + k + ", " + v + "): " + found
                                + ", the JDK " + expected + "; " + jmc + ", the JDK " + jdk);
            }
        }
    }

    /**
     * Iterators that stay open while the map changes return what those of the JDK's map return. All
     * keys are added first, in the order that the JDK's map gives them.
     */
    @JmcCheck
    @JmcCheckConfiguration(
            strategy = "random",
            numIterations = 20,
            seed = 1,
            maxEvents = 1000000)
    public void openIteratorsAsInTheJdk() {
        Map<Integer, Integer> jdk = jdkMap();
        Map<Integer, Integer> jmc = new ConcurrentHashMap<>();
        for (int k = 0; k < 6; k++) {
            jdk.put(k, k);
            jmc.put(k, k);
        }
        Random random = new Random(7);
        List<Iterator<Map.Entry<Integer, Integer>>> ofJdk = new ArrayList<>();
        List<Iterator<Map.Entry<Integer, Integer>>> ofJmc = new ArrayList<>();
        for (int i = 0; i < 6000; i++) {
            int n = random.nextInt(3);
            Object expected;
            Object found;
            int op = random.nextInt(8);
            if (ofJdk.size() < 3) {
                ofJdk.add(jdk.entrySet().iterator());
                ofJmc.add(jmc.entrySet().iterator());
                continue;
            } else if (op < 3) {
                expected = result(() -> ofJdk.get(n).next().toString());
                found = result(() -> ofJmc.get(n).next().toString());
            } else if (op == 3) {
                expected = result(() -> removed(ofJdk.get(n)));
                found = result(() -> removed(ofJmc.get(n)));
            } else {
                var call = call(random.nextInt(40), random.nextInt(6), random.nextInt(9), 5);
                expected = result(() -> call.apply(jdk));
                found = result(() -> call.apply(jmc));
            }
            if (!Objects.equals(expected, found)
                    || ofJdk.get(n).hasNext() != ofJmc.get(n).hasNext()
                    || !jdk.toString().equals(jmc.toString())) {
                throw new AssertionError(
                        "step " + i + ", op " + op + ": " + found + ", the JDK " + expected
                                + "; " + jmc + ", the JDK " + jdk);
            }
            if (!ofJdk.get(n).hasNext() && random.nextInt(3) == 0) {
                ofJdk.set(n, jdk.entrySet().iterator());
                ofJmc.set(n, jmc.entrySet().iterator());
            }
        }
    }

    private static Object removed(Iterator<?> i) {
        i.remove();
        return "removed";
    }

    /** The entry that an iterator holds is removed, and added again, before it is handed out. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void heldEntryIsRemoved() {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        map.put(1, 1);
        Iterator<Integer> first = map.values().iterator();
        map.put(1, 2);
        Iterator<Integer> second = map.values().iterator();
        map.remove(1);
        map.put(1, 3);
        Iterator<Integer> third = map.values().iterator();
        map.remove(1);
        same(List.of(first.next(), second.next(), third.next()), List.of(2, 2, 3));
        same(first.hasNext(), false);
    }

    private static void same(Object found, Object expected) {
        if (!found.equals(expected)) {
            throw new AssertionError(found + ", expected " + expected);
        }
    }

    private static ConcurrentHashMap<Integer, Integer> three() {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        map.put(1, 10);
        map.put(2, 20);
        map.put(3, 30);
        return map;
    }

    /**
     * An iterator looks ahead by one entry and takes the value when it hands the entry out; the bulk
     * calls look for the next entry when the function for the previous one has ended. The expected
     * values are those of the JDK, whose map has these small keys in the same order.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void changesFromWithin() {
        List<Integer> seen = new ArrayList<>();
        ConcurrentHashMap<Integer, Integer> bulk = three();
        bulk.forEach(
                (k, v) -> {
                    seen.add(k);
                    bulk.remove(k + 1);
                });
        same(seen, List.of(1, 3));

        seen.clear();
        ConcurrentHashMap<Integer, Integer> iterated = three();
        for (int k : iterated.keySet()) {
            seen.add(k);
            iterated.remove(k + 1);
        }
        same(seen, List.of(1, 2, 3));

        seen.clear();
        ConcurrentHashMap<Integer, Integer> changed = three();
        for (int v : changed.values()) {
            seen.add(v);
            changed.replaceAll((k, x) -> x + 1);
        }
        same(seen, List.of(10, 21, 32));

        seen.clear();
        for (Enumeration<Integer> e = changed.keys(); e.hasMoreElements(); ) {
            seen.add(e.nextElement());
        }
        same(seen, List.of(1, 2, 3));
        same(changed.mappingCount(), 3L);
    }

    /** Two critical sections: 2 orders. The value is never the expected one. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void failingReplaceAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        boolean[] replaced = new boolean[1];
        run(() -> replaced[0] = map.replace(1, "x", "y"), () -> map.put(1, "b"));
        Check.that(!replaced[0] && map.get(1).equals("b"));
    }

    /** Two critical sections: 2 orders. The entry is removed only if the writer comes second. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void removeOfAValueAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        run(() -> map.remove(1, "a"), () -> map.put(1, "b"));
        Check.that(map.get(1).equals("b"));
    }

    /**
     * clear reads the entry 1, removes it, and reads again. The addition of 2 is before, between (two
     * places) or after these three; only in the last case the entry 2 stays.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void clearAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        run(map::clear, () -> map.put(2, "b"));
        Check.that(!map.containsKey(1));
    }

    /**
     * The iterator reads when it is created and when it hands out the entry; setValue writes. The
     * other write is before, between (two places) or after these three.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void setValueAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        String[] old = new String[1];
        run(
                () -> {
                    for (Map.Entry<Integer, String> e : map.entrySet()) {
                        old[0] = e.setValue("c");
                    }
                },
                () -> map.put(1, "b"));
        Check.that(map.get(1).equals("c") || map.get(1).equals("b") && old[0].equals("a"));
    }

    /** One read event, before or after the writer. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void sizeAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>();
        int[] size = new int[1];
        run(() -> size[0] = map.size(), () -> map.put(1, "a"));
        Check.that(size[0] <= 1);
    }

    /**
     * A call for the same key waits for the function: 2 orders, and it never returns the old value
     * while the function runs, as it can in the JDK. The flags are in a class of the JDK, whose accesses
     * are no events: else the function could also start between the return of the call and the read.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void sameKeyWhileAFunctionRuns() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        BitSet runs = new BitSet();
        BitSet during = new BitSet();
        run(
                () ->
                        map.compute(
                                1,
                                (k, v) -> {
                                    runs.set(0);
                                    Thread.yield();
                                    runs.clear(0);
                                    return "b";
                                }),
                () -> {
                    map.putIfAbsent(1, "c");
                    during.set(0, runs.get(0));
                });
        Check.that(map.get(1).equals("b") && !during.get(0));
    }

    /** 2 orders. The exception reaches the caller, the entry stays, and the lock is free again. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void functionThatThrows() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        boolean[] thrown = new boolean[1];
        run(
                () -> {
                    try {
                        map.compute(
                                1,
                                (k, v) -> {
                                    throw new IllegalStateException();
                                });
                    } catch (IllegalStateException e) {
                        thrown[0] = true;
                    }
                },
                () -> map.put(2, "b"));
        Check.that(thrown[0] && map.equals(Map.of(1, "a", 2, "b")));
    }

    private static class Shared {
        static final ConcurrentHashMap<Integer, String> MAP = new ConcurrentHashMap<>();
    }

    /** The reader runs before or after the writer; each execution starts with an empty map. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void mapInAStaticField() throws InterruptedException {
        Check.that(Shared.MAP.isEmpty());
        run(() -> Shared.MAP.get(1), () -> Shared.MAP.put(1, "a"));
        Check.that(Shared.MAP.size() == 1);
    }

    /**
     * A stream reads for each entry and once more to find the end, but not when it is created. The
     * addition of 2 is before, between or after the two reads that go by the entry 1.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(3)
    public void streamAndWriter() throws InterruptedException {
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a"));
        List<Integer> seen = new ArrayList<>();
        run(() -> map.keySet().stream().forEach(seen::add), () -> map.put(2, "b"));
        Check.that(seen.equals(List.of(1)) || seen.equals(List.of(1, 2)));
    }

    /** Streams of a map with the entries 1=10, 2=20, 3=30 that change it on the way. */
    private static List<Function<Map<Integer, Integer>, Object>> streams() {
        return List.of(
                m -> {
                    List<Integer> seen = new ArrayList<>();
                    m.keySet().stream().forEach(k -> {
                        seen.add(k);
                        m.remove(k + 1);
                    });
                    return seen;
                },
                m -> {
                    Stream<Integer> s = m.keySet().stream();
                    m.remove(1);
                    m.put(4, 40);
                    return s.toList();
                },
                m -> m.values().stream().peek(v -> m.replaceAll((k, x) -> x + 1)).toList(),
                m -> {
                    m.entrySet().stream().filter(e -> e.getKey() > 1).forEach(e -> e.setValue(0));
                    return m.toString();
                },
                m -> m.entrySet().stream().peek(e -> m.remove(3)).map(Object::toString).toList(),
                m -> {
                    Iterator<Integer> i = m.keySet().stream().iterator();
                    List<Integer> seen = new ArrayList<>(List.of(i.next()));
                    m.remove(2);
                    i.forEachRemaining(seen::add);
                    return seen;
                },
                m -> m.keySet().stream().peek(k -> m.remove(k + 1)).limit(2).toList(),
                m -> {
                    Spliterator<Integer> s = m.values().spliterator();
                    List<Object> seen = new ArrayList<>();
                    while (s.tryAdvance(seen::add)) {
                        m.remove(2);
                    }
                    m.put(5, 50);
                    seen.add(s.tryAdvance(seen::add));
                    seen.add(s.characteristics());
                    return seen;
                });
    }

    /** The JDK's map has these small keys in the same order. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void streamsAsInTheJdk() {
        List<Object> found = new ArrayList<>();
        for (var stream : streams()) {
            Map<Integer, Integer> jdk = jdkMap();
            jdk.putAll(new TreeMap<>(Map.of(1, 10, 2, 20, 3, 30)));
            found.add(stream.apply(three()));
            same(found.get(found.size() - 1), stream.apply(jdk));
        }
        same(found.subList(0, 2), List.of(List.of(1, 3), List.of(2, 3, 4)));
    }
}
