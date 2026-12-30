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

/** What the replacements support under other strategies, but not under {@code jmt}. */
public class JmtReplacementRefusalTest {

    @Test
    public void map() {
        refused(
                "jmt",
                "java.util.concurrent.ConcurrentSkipListMap: use under jmt",
                () -> new ConcurrentSkipListMap<Integer, Integer>());
    }

    @Test
    public void hashMap() {
        String name = "java.util.concurrent.ConcurrentHashMap: use under jmt";
        refused("jmt", name, () -> new ConcurrentHashMap<Integer, Integer>());
        refused("jmt", name, () -> ConcurrentHashMap.newKeySet());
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
                    "java.util.concurrent.ConcurrentHashMap: use under jmt",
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
