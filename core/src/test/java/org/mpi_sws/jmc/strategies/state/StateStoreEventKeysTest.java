package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStoreTest.P;

/**
 * Store soundness on exact keys when every step is a decision: the comparison of {@link
 * StateStoreTest#exactAll} over the two program lists of {@link StateStoreTest}.
 *
 * <p>These methods are slow, and the time is waiting: most programs do not end without a store within
 * {@link StateStoreTest#NO_STORE_MILLIS}, and the comparison waits that long for each before it skips the
 * program. They are kept apart from {@link StateStoreTest} so that the fast methods of that class can run
 * where a whole class has a time limit; each list is run in parts so that no method takes more than a few
 * minutes. The class as a whole takes about twenty minutes.
 */
class StateStoreEventKeysTest {

    /** Seconds allowed for one method. */
    private static final long LONG = 840;

    /**
     * The programs of {@link StateStoreTest#litmusAndChain()} from one position to another, under every step a
     * decision. The list is run in four parts: most of its programs do not end without a store within
     * {@link StateStoreTest#NO_STORE_MILLIS}, and waiting that long for each of them in one method took more
     * than ten minutes.
     *
     * @param from the first position
     * @param to the position after the last one
     */
    private static void litmusAndChainEvent(int from, int to) throws Exception {
        List<P> all = StateStoreTest.litmusAndChain();
        // The four parts must cover the list.
        assertEquals(28, all.size(), "the four parts of valueKeys_litmusAndChain_event assume 28 programs");
        StateStoreTest.exactAll(all.subList(from, to), Granularity.EVENT);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_litmusAndChain_event_part1() throws Exception {
        litmusAndChainEvent(0, 7);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_litmusAndChain_event_part2() throws Exception {
        litmusAndChainEvent(7, 14);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_litmusAndChain_event_part3() throws Exception {
        litmusAndChainEvent(14, 21);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_litmusAndChain_event_part4() throws Exception {
        litmusAndChainEvent(21, 28);
    }

    /**
     * The programs of {@link StateStoreTest#existingPrograms()} from one position to another, under every step
     * a decision; in three parts, for the reason given at {@link #litmusAndChainEvent}.
     *
     * @param from the first position
     * @param to the position after the last one
     */
    private static void existingProgramsEvent(int from, int to) throws Exception {
        List<P> all = StateStoreTest.existingPrograms();
        // The three parts must cover the list.
        assertEquals(31, all.size(), "the three parts of valueKeys_existingPrograms_event assume 31 programs");
        StateStoreTest.exactAll(all.subList(from, to), Granularity.EVENT);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_existingPrograms_event_part1() throws Exception {
        existingProgramsEvent(0, 10);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_existingPrograms_event_part2() throws Exception {
        existingProgramsEvent(10, 20);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_existingPrograms_event_part3() throws Exception {
        existingProgramsEvent(20, 31);
    }
}
