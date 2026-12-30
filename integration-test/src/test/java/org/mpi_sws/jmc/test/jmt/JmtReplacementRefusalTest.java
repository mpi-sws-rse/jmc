package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.test.collections.ReplacementRefusalTest.inThread;
import static org.mpi_sws.jmc.test.collections.ReplacementRefusalTest.refused;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;

/** What the replacements support under other strategies, but not under {@code jmt}. */
public class JmtReplacementRefusalTest {

    @Test
    public void map() {
        refused(
                "jmt",
                "java.util.concurrent.ConcurrentSkipListMap: use under jmt",
                () -> new ConcurrentSkipListMap<Integer, Integer>());
    }

    private static void refusedCall(Consumer<ConcurrentHashMap<Integer, Integer>> call) {
        refused(
                "jmt",
                "java.util.concurrent.ConcurrentHashMap: under jmt a call other than get, put,"
                        + " putIfAbsent, containsKey and getOrDefault",
                () -> {
                    ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
                    map.put(1, 1);
                    call.accept(map);
                });
    }

    @Test
    public void hashMap() {
        refusedCall(m -> m.containsValue(1));
        refusedCall(m -> m.contains(1));
        refusedCall(m -> m.size());
        refusedCall(m -> m.mappingCount());
        refusedCall(m -> m.isEmpty());
        refusedCall(m -> m.putAll(Map.of(2, 2)));
        refusedCall(m -> m.remove(1));
        refusedCall(m -> m.remove(1, 1));
        refusedCall(m -> m.replace(1, 2));
        refusedCall(m -> m.replace(1, 1, 2));
        refusedCall(m -> m.clear());
        refusedCall(m -> m.compute(1, (k, v) -> 2));
        refusedCall(m -> m.computeIfAbsent(1, k -> 2));
        refusedCall(m -> m.computeIfPresent(1, (k, v) -> 2));
        refusedCall(m -> m.merge(1, 1, Integer::sum));
        refusedCall(m -> m.forEach((k, v) -> {}));
        refusedCall(m -> m.replaceAll((k, v) -> 2));
        refusedCall(m -> m.equals(Map.of(1, 1)));
        refusedCall(m -> m.hashCode());
        refusedCall(m -> m.toString());
        refusedCall(m -> m.keys().hasMoreElements());
        refusedCall(m -> m.elements().hasMoreElements());
        refusedCall(m -> m.keySet().iterator().hasNext());
        refusedCall(m -> m.values().iterator().hasNext());
        refusedCall(m -> m.entrySet().iterator().hasNext());
        refusedCall(m -> m.keySet().stream().count());
        refusedCall(m -> ConcurrentHashMap.<Integer>newKeySet().add(1));
    }

    @Test
    public void copyOfAMap() {
        refused(
                "jmt",
                "java.util.concurrent.ConcurrentHashMap: copy of a map under jmt",
                () -> new ConcurrentHashMap<>(Map.of(1, 1)));
    }

    /** A stream reads the elements without the monitor. */
    @Test
    public void streamOfAVector() {
        refused(
                "jmt",
                "java.util.Vector.spliterator under jmt",
                () -> new Vector<>(List.of(1)).stream().forEach(x -> {}));
    }

    /** The strategy of the check before does not refuse a map that is made after it; its use does. */
    @Test
    public void mapFromOutside() {
        for (int i = 0; i < 2; i++) {
            Map<Integer, Integer> hashed = new ConcurrentHashMap<>();
            Map<Integer, Integer> sorted = new ConcurrentSkipListMap<>();
            hashed.put(1, 2);
            sorted.put(1, 2);
            assertEquals(2, hashed.get(1));
            assertEquals(2, sorted.get(1));
            refused(
                    "jmt",
                    "java.util.concurrent.ConcurrentHashMap: under jmt a map that the current"
                            + " execution has not made",
                    () -> hashed.get(1));
            refused(
                    "jmt",
                    "java.util.concurrent.ConcurrentSkipListMap: use under jmt",
                    () -> sorted.get(1));
        }
    }

    /** A ninth task makes its slot under the gate, which this strategy would take as an order. */
    @Test
    public void lateReaderUnderJmt() {
        refused(
                "jmt",
                "java.util.concurrent.locks.ReentrantReadWriteLock.ReadLock.lock under jmt by a"
                        + " thread that is not among the first 7 that main makes",
                () -> {
                    for (int i = 0; i < 8; i++) {
                        inThread(() -> {});
                    }
                    ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
                    inThread(() -> lock.readLock().lock());
                });
    }
}
