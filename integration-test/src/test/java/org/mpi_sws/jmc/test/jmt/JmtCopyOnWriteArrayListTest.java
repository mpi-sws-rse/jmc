package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests of the strategy {@code jmt} on a shared {@link CopyOnWriteArrayList}. The content of the
 * list is a volatile location whose reads take their value from the strategy.
 *
 * <p>The expected numbers of executions are counted by hand. Executions also differ in the total
 * order of the volatile accesses and the lock acquisitions; an unlock is not part of that order.
 */
public class JmtCopyOnWriteArrayListTest {

    /** The reader's access has 4 places in the writer's sequence of lock, read and write. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void readerAndWriter() {
        List<Integer> list = new CopyOnWriteArrayList<>();
        int[] out = new int[1];
        JmtLitmus.run(() -> out[0] = list.size(), () -> list.add(1));
        assertTrue(out[0] == 0 || out[0] == 1);
        assertEquals(List.of(1), list);
    }

    /**
     * Exactly one of two threads adds the element: 2 cases. That thread searches, locks, reads and
     * writes. The other thread's first search has 4 places before that write, after which it
     * locks and finds the element, and 1 place after the write, where it returns: 2 * 5.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(10)
    public void addIfAbsentAddsOnce() {
        CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>();
        boolean[] out = new boolean[2];
        JmtLitmus.run(() -> out[0] = list.addIfAbsent(1), () -> out[1] = list.addIfAbsent(1));
        assertTrue(out[0] != out[1]);
        assertEquals(1, list.size());
    }

    /**
     * A removal by a predicate and an addition: 2 orders of the critical sections, and no false
     * modification error.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void removeIfAndAdd() {
        List<Integer> list = new CopyOnWriteArrayList<>(List.of(1, 2));
        JmtLitmus.run(() -> list.removeIf(i -> i == 1), () -> list.add(3));
        assertEquals(List.of(2, 3), list);
    }
}
