package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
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
 * The watch of the heap, and the search that it ends. Every watch here is given a heap of 1000 bytes whose use
 * the test sets, or is turned off, so that no result depends on the JVM that runs the test.
 */
class HeapWatchTest {

    /** A heap of 1000 bytes: what is in use now, what stays in use after a collection, and the collections. */
    private static final class Heap {
        long used;
        long live;
        int collections;
        int asked;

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
        assertEquals("0 MB of 0 MB in use after a collection was asked for", w.found());
    }

    @Test
    void found_isInMegabytes() {
        long mb = 1L << 20;
        long[] used = {480 * mb};
        HeapWatch w = new HeapWatch(() -> used[0], 512 * mb, () -> used[0] = 470 * mb, 90);
        assertTrue(w.full());
        assertEquals("470 MB of 512 MB in use after a collection was asked for", w.found());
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
    void property_givesTheLimit() {
        assertEquals(HeapWatch.DEFAULT_PERCENT, HeapWatch.percent(null));
        assertEquals(0, HeapWatch.percent("0"));
        assertEquals(1, HeapWatch.percent("1"));
        assertEquals(55, HeapWatch.percent(" 55 "));
        assertEquals(100, HeapWatch.percent("100"));
        for (String bad : List.of("many", "", "101", "-1", "90.5")) {
            assertEquals(HeapWatch.PROPERTY + " must be from 0 to 100, not " + bad,
                    assertThrows(IllegalArgumentException.class, () -> HeapWatch.percent(bad)).getMessage());
        }
    }

    /** The watch of the JVM takes its limit from the system property: a value that is no limit is refused. */
    @Test
    void watchOfTheJvm_readsTheProperty() {
        String before = System.getProperty(HeapWatch.PROPERTY);
        try {
            System.setProperty(HeapWatch.PROPERTY, "many");
            assertThrows(IllegalArgumentException.class, HeapWatch::ofJvm);
            System.setProperty(HeapWatch.PROPERTY, "0");
            assertFalse(HeapWatch.ofJvm().full());
        } finally {
            if (before == null) {
                System.clearProperty(HeapWatch.PROPERTY);
            } else {
                System.setProperty(HeapWatch.PROPERTY, before);
            }
        }
    }

    @Test
    void watchThatIsOff_isNeverFull() {
        assertFalse(HeapWatch.off().full());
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

    /** A strategy that does not look at the heap of the JVM that runs the test. */
    private static StateStrategy unwatched(Options o) {
        StateStrategy s = new StateStrategy(o);
        s.watchHeap(HeapWatch.off());
        return s;
    }

    /** A strategy whose watch finds {@code used} of 1000 bytes in use at each question, and counts in {@code h}. */
    private static StateStrategy watched(Options o, Heap h, long used, long live) {
        StateStrategy s = new StateStrategy(o);
        boolean[] collected = {false};
        s.watchHeap(new HeapWatch(() -> {
            if (collected[0]) {
                collected[0] = false;
                return h.used;
            }
            h.asked++;
            h.used = used;
            return used;
        }, 1000, () -> {
            h.collections++;
            h.used = live;
            collected[0] = true;
        }, 90));
        return s;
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
                    StateRun whole = runWith("whole " + g + "/" + s, unwatched(o), () -> program(n), true);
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

    /**
     * Garbage only: at each question the heap is above the limit and the collection empties it. The search goes on
     * to its end, with one collection per question, and finds what it finds without a watch: every state of a
     * correct program, and the error of a program under causal delivery, whose search is started again with clocks.
     */
    @Test
    void collectionThatFreesEnough_doesNotEndTheSearch() throws Exception {
        Options o = options(Granularity.BIG_STEP, Store.VALUE);
        StateRun whole = runWith("whole", unwatched(o), () -> program(3), true);
        Heap h = heap(0, 0);
        StateStrategy s = watched(o, h, 950, 0);
        StateRun r = runWith("garbage", s, () -> program(3), true);
        assertEquals(Search.Status.COMPLETE, r.status());
        assertFalse(s.stoppedByHeap());
        assertEquals(whole.s().search().iterations(), s.search().iterations());
        assertEquals(whole.keys(), r.keys());
        assertEquals(s.search().iterations() - 1, h.asked);
        assertEquals(h.asked, h.collections);

        StateRun failing = runWith("cd whole", unwatched(o), StateReplayTest.cdAssertFirst(), false);
        assertEquals(Search.Status.ERROR, failing.status());
        Heap h2 = heap(0, 0);
        StateStrategy s2 = watched(o, h2, 950, 0);
        StateRun r2 = runWith("cd garbage", s2, StateReplayTest.cdAssertFirst(), false);
        assertEquals(Search.Status.ERROR, r2.status());
        assertEquals(failing.s().errorMessage(), s2.errorMessage());
        assertEquals(failing.s().counterexample(), s2.counterexample());
        assertFalse(s2.stoppedByHeap());
        assertTrue(h2.asked > 1, "the watch is asked before the search with clocks and again in it");
    }

    /**
     * An error found before the heap is full is the result: the watch is not asked after it. A heap that is full one
     * question earlier ends the search before the failing execution, as bounded and without an error.
     */
    @Test
    void errorBeforeTheHeapIsFull_isTheResult() throws Exception {
        Options o = options(Granularity.BIG_STEP, Store.VALUE);
        // How often the watch is asked before the error is found: once before each iteration but the first.
        Heap counted = heap(0, 0);
        StateStrategy counting = watched(o, counted, 0, 0);
        StateRun failing = runWith("cd whole", counting, StateReplayTest.cdAssertFirst(), false);
        assertEquals(Search.Status.ERROR, failing.status());
        int questions = counted.asked;
        assertTrue(questions >= 1, "the error is not found in the first iteration");

        for (int fullAt : new int[] {questions, questions + 1}) {
            int[] asked = {0};
            long[] used = {0};
            StateStrategy s = new StateStrategy(o);
            s.watchHeap(new HeapWatch(() -> {
                if (used[0] == 0 && ++asked[0] == fullAt) {
                    used[0] = 1000;
                }
                return used[0];
            }, 1000, () -> { }, 90));
            StateRun r = runWith("cd full at " + fullAt, s, StateReplayTest.cdAssertFirst(), false);
            if (fullAt == questions) {
                assertEquals(Search.Status.BOUNDED, r.status());
                assertTrue(s.stoppedByHeap());
                assertEquals(null, s.errorMessage());
            } else {
                assertEquals(Search.Status.ERROR, r.status());
                assertFalse(s.stoppedByHeap());
                assertEquals(failing.s().errorMessage(), s.errorMessage());
                assertEquals(questions, asked[0]);
            }
        }
    }

    /**
     * A replay is not ended by the heap. Under causal delivery it has a second iteration, the one with clocks, and
     * the watch would be asked before it: with a heap that is always full the path still leads to its error.
     */
    @Test
    void replay_isNotEndedByAFullHeap() throws Exception {
        Options o = options(Granularity.BIG_STEP, Store.VALUE);
        StateRun failing = runWith("cd whole", unwatched(o), StateReplayTest.cdAssertFirst(), false);
        assertEquals(Search.Status.ERROR, failing.status());
        int[] asked = {0};
        StateStrategy replay = new StateStrategy(o, failing.s().counterexample());
        replay.watchHeap(new HeapWatch(() -> {
            asked[0]++;
            return 1000;
        }, 1000, () -> { }, 90));
        StateRun r = runWith("cd replay", replay, StateReplayTest.cdAssertFirst(), false);
        assertEquals(Search.Status.ERROR, r.status());
        assertEquals(failing.s().errorMessage(), replay.errorMessage());
        assertEquals(failing.s().counterexample(), replay.counterexample());
        assertFalse(replay.stoppedByHeap());
        assertEquals(0, asked[0]);
    }
}
