package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runStateRaw;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runWith;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;

/**
 * The watch of the heap, and the search that it ends. The watch is given a heap of 1000 bytes whose use the
 * test sets, so that no result depends on the JVM that runs the test.
 */
class HeapWatchTest {

    /** A heap of 1000 bytes: what is in use now, what stays in use after a collection, and the collections. */
    private static final class Heap {
        long used;
        long live;
        int collections;

        HeapWatch watch(int percent) {
            return new HeapWatch(() -> used, 1000, () -> {
                collections++;
                used = live;
            }, percent);
        }
    }

    private static Heap heap(long used, long live) {
        Heap h = new Heap();
        h.used = used;
        h.live = live;
        return h;
    }

    @Test
    void belowTheLimit_noCollectionIsAskedFor() {
        Heap h = heap(899, 899);
        assertFalse(h.watch(90).full());
        assertEquals(0, h.collections);
    }

    @Test
    void atTheLimit_garbageIsCollectedAndTheHeapIsNotFull() {
        Heap h = heap(900, 799);
        assertFalse(h.watch(90).full());
        assertEquals(1, h.collections);
    }

    /** After a collection that brought the use below the margin, the next question costs nothing. */
    @Test
    void afterACollectionThatFreedEnough_noCollectionUntilTheLimitIsReachedAgain() {
        Heap h = heap(950, 500);
        HeapWatch w = h.watch(90);
        assertFalse(w.full());
        h.used = 899;
        assertFalse(w.full());
        assertEquals(1, h.collections);
    }

    @Test
    void stillInUseAfterTheCollection_theHeapIsFull() {
        Heap h = heap(960, 800);
        HeapWatch w = h.watch(90);
        assertTrue(w.full());
        assertEquals(1, h.collections);
        assertEquals("0 MB of 0 MB in use after a collection", w.found());
    }

    @Test
    void found_isInMegabytes() {
        long mb = 1L << 20;
        long[] used = {480 * mb};
        HeapWatch w = new HeapWatch(() -> used[0], 512 * mb, () -> used[0] = 470 * mb, 90);
        assertTrue(w.full());
        assertEquals("470 MB of 512 MB in use after a collection", w.found());
    }

    @Test
    void limitOfZero_turnsTheWatchOff() {
        Heap h = heap(1000, 1000);
        assertFalse(h.watch(0).full());
        assertEquals(0, h.collections);
    }

    /** With a limit below the margin every collection leaves enough in use. */
    @Test
    void limitBelowTheMargin_isFullOnceTheLimitIsReached() {
        assertFalse(heap(9, 0).watch(1).full());
        assertTrue(heap(10, 0).watch(1).full());
    }

    @Test
    void heapWithoutAGreatestSize_isNeverFull() {
        long[] used = {Long.MAX_VALUE - 1};
        assertFalse(new HeapWatch(() -> used[0], Long.MAX_VALUE, () -> { }, 90).full());
    }

    @Test
    void limitOutOfRange_isRefused() {
        assertThrows(IllegalArgumentException.class, () -> heap(0, 0).watch(-1));
        assertThrows(IllegalArgumentException.class, () -> heap(0, 0).watch(101));
    }

    @Test
    void property_setsTheLimitOfTheJvmsWatch() {
        String before = System.getProperty(HeapWatch.PROPERTY);
        try {
            System.setProperty(HeapWatch.PROPERTY, "0");
            assertFalse(HeapWatch.ofJvm().full());
            System.setProperty(HeapWatch.PROPERTY, "many");
            assertEquals(HeapWatch.PROPERTY + " must be from 0 to 100, not many",
                    assertThrows(IllegalArgumentException.class, HeapWatch::ofJvm).getMessage());
            System.setProperty(HeapWatch.PROPERTY, "101");
            assertThrows(IllegalArgumentException.class, HeapWatch::ofJvm);
        } finally {
            if (before == null) {
                System.clearProperty(HeapWatch.PROPERTY);
            } else {
                System.setProperty(HeapWatch.PROPERTY, before);
            }
        }
    }

    /** A receiver of {@code n} messages and {@code n} senders of one message each. */
    private static void program(int n) {
        CommunicationModel m = CommunicationModel.ASYN;
        MpProcess.Handle r = MpProcess.spawn("r", () -> {
            for (int i = 0; i < n; i++) {
                Channel.recv(m);
            }
        });
        Tid dst = r.tid();
        List<MpProcess.Handle> hs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            hs.add(MpProcess.spawn("c" + i, () -> Channel.send(m, dst, new Msg(0))));
        }
        for (MpProcess.Handle h : hs) {
            h.await();
        }
        r.await();
    }

    /**
     * The heap fills while the search runs: the watch is asked before each iteration but the first, and the
     * iteration at which it answers that the heap is full is not begun. The search ends as one that a budget
     * stopped, with what it had found, in every mode.
     */
    @Test
    void fullHeap_endsTheSearchAsBounded() throws Exception {
        for (Granularity g : Granularity.values()) {
            for (Store s : Store.values()) {
                Options o = options(g, s);
                // Big steps need three senders for more than three executions; single events need only two.
                int n = g == Granularity.BIG_STEP ? 3 : 2;
                // Without a store the search by single events is too long to be run to its end here.
                if (g == Granularity.BIG_STEP || s != Store.OFF) {
                    StateRun whole = runStateRaw("whole " + g + "/" + s, () -> program(n), o);
                    assertEquals(Search.Status.COMPLETE, whole.status(), g + "/" + s);
                    assertFalse(whole.s().stoppedByHeap(), g + "/" + s);
                    assertTrue(whole.s().search().iterations() > 3,
                            g + "/" + s + " needs more than 3 iterations: " + whole.s().search().iterations());
                }

                Heap h = heap(0, 0);
                int[] asked = {0};
                StateStrategy stopped = new StateStrategy(o);
                stopped.watchHeap(new HeapWatch(() -> {
                    // The first question comes before iteration 1; at the third the heap has filled.
                    if (h.collections == 0 && ++asked[0] == 3) {
                        h.used = 990;
                        h.live = 990;
                    }
                    return h.used;
                }, 1000, () -> {
                    h.collections++;
                    h.used = h.live;
                }, 90));
                StateRun r = runWith("full heap " + g + "/" + s, stopped, () -> program(n), true);
                assertEquals(Search.Status.BOUNDED, r.status(), g + "/" + s);
                assertTrue(stopped.stoppedByHeap(), g + "/" + s);
                assertEquals(3, stopped.search().iterations(), g + "/" + s);
                assertEquals(1, h.collections, g + "/" + s);
                assertEquals(null, r.thrown(), g + "/" + s);
            }
        }
    }
}
