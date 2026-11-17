package org.mpi_sws.jmc.mp.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * {@link Search} driven by scripted transition systems. Every expected number is derived by hand
 * from the depth-first search by re-execution: an iteration replays the stack, then expands; a
 * state already in the store is cut; a new state without decisions is terminal; after an iteration
 * the frames with no decision left are popped and the top frame advances.
 */
class SearchTest {

    private static final int CAP = 1000;

    private static Decision ch(long task, int index) {
        return Decision.choose(task, index);
    }

    /** {@code s0 -x-> s1 -y-> s3}, {@code s0 -y-> s2 -x-> s3}; {@code s3} terminal. */
    private static ScriptedSystem diamond() {
        Decision x = ch(1, 0);
        Decision y = ch(1, 1);
        return new ScriptedSystem("s0")
                .edge("s0", x, "s1")
                .edge("s0", y, "s2")
                .edge("s1", y, "s3")
                .edge("s2", x, "s3");
    }

    /** Branching 3, depth 2: {@code r -i-> ri -j-> rij}. */
    private static ScriptedSystem tree3x2() {
        ScriptedSystem s = new ScriptedSystem("r");
        for (int i = 0; i < 3; i++) {
            s.edge("r", ch(1, i), "r" + i);
            for (int j = 0; j < 3; j++) {
                s.edge("r" + i, ch(1, j), "r" + i + j);
            }
        }
        return s;
    }

    /**
     * {@code r} has 3 children; {@code r0} is a leaf; {@code r1} has {@code r10} (one child
     * {@code r100}, a leaf) and {@code r11} (a blocked leaf); {@code r2} has 4 leaves.
     */
    private static ScriptedSystem irregular() {
        ScriptedSystem s = new ScriptedSystem("r")
                .edge("r", ch(1, 0), "r0")
                .edge("r", ch(1, 1), "r1")
                .edge("r", ch(1, 2), "r2")
                .edge("r1", ch(1, 0), "r10")
                .edge("r1", ch(1, 1), "r11")
                .edge("r10", ch(1, 0), "r100")
                .blocked("r11");
        for (int j = 0; j < 4; j++) {
            s.edge("r2", ch(1, j), "r2" + j);
        }
        return s;
    }

    private static List<String> ends(List<ScriptedSystem.Iteration> its) {
        List<String> out = new ArrayList<>();
        its.forEach(i -> out.add(i.end()));
        return out;
    }

    private static List<List<Decision>> paths(List<ScriptedSystem.Iteration> its) {
        List<List<Decision>> out = new ArrayList<>();
        its.forEach(i -> out.add(i.path()));
        return out;
    }

    // ---------------------------------------------------------------------------------------------
    // Diamond and cycle
    // ---------------------------------------------------------------------------------------------

    /** Store on: 4 states, 2 iterations, 1 cut (at s3 in the second), 1 terminal, 4 transitions. */
    @Test
    void diamondWithStore() {
        ScriptedSystem sys = diamond();
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.COMPLETE, search.status());
        assertEquals(4, search.states());
        assertEquals(2, search.iterations());
        assertEquals(1, search.cuts());
        assertEquals(1, search.completeTerminals());
        assertEquals(0, search.blockedTerminals());
        assertEquals(4, search.transitions());
        assertEquals(Set.of(ScriptedSystem.key("s3")), search.terminalKeys());
        assertEquals(List.of("TERMINAL:s3", "CUT:s3"), ends(its));
        assertEquals(List.of(List.of(ch(1, 0), ch(1, 1)), List.of(ch(1, 1), ch(1, 0))), paths(its));
    }

    /**
     * Store off: nothing is cut, so the second iteration runs to s3 as well. States counts the
     * stable configurations met past the recorded path: s0, s1, s3, then s2, s3 = 5. Two terminals
     * reported, one terminal key.
     */
    @Test
    void diamondWithoutStore() {
        ScriptedSystem sys = diamond();
        Search search = new Search(null, 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.COMPLETE, search.status());
        assertEquals(5, search.states());
        assertEquals(2, search.iterations());
        assertEquals(0, search.cuts());
        assertEquals(2, search.completeTerminals());
        assertEquals(4, search.transitions());
        assertEquals(Set.of(ScriptedSystem.key("s3")), search.terminalKeys());
        assertEquals(List.of("TERMINAL:s3", "TERMINAL:s3"), ends(its));
    }

    /** {@code s0 -a-> s1 -b-> s0}: 2 states, 1 iteration, 1 cut at the revisit of s0. */
    @Test
    void cycleOfLengthTwo() {
        ScriptedSystem sys = new ScriptedSystem("s0").edge("s0", ch(1, 0), "s1").edge("s1", ch(2, 0), "s0");
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.COMPLETE, search.status());
        assertEquals(2, search.states());
        assertEquals(1, search.iterations());
        assertEquals(1, search.cuts());
        assertEquals(2, search.transitions());
        assertEquals(0, search.completeTerminals() + search.blockedTerminals());
        assertEquals(List.of("CUT:s0"), ends(its));
    }

    /**
     * The same cycle without a store never closes; with a depth bound of 5 the frames are
     * s0, s1, s0, s1, s0 and the sixth stable configuration (s1) is bounded: 6 states, 1 iteration.
     */
    @Test
    void cycleWithoutStoreIsBounded() {
        ScriptedSystem sys = new ScriptedSystem("s0").edge("s0", ch(1, 0), "s1").edge("s1", ch(2, 0), "s0");
        Search search = new Search(null, 5, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(6, search.states());
        assertEquals(1, search.iterations());
        assertEquals(0, search.cuts());
        assertEquals(List.of("BOUND:s1"), ends(its));
    }

    // ---------------------------------------------------------------------------------------------
    // Trees
    // ---------------------------------------------------------------------------------------------

    /**
     * Branching 3, depth 2: 13 states, 9 iterations, 9 complete terminals, 12 transitions, 0 cuts.
     * The iterations take the 9 root-to-leaf paths, each once, in lexicographic order, so every
     * edge is fired. Store on and off give the same numbers (no two states share a key).
     */
    @Test
    void tree3x2FiresEveryTransitionOnce() {
        for (StateStore store : new StateStore[] {new StateStore(), null}) {
            ScriptedSystem sys = tree3x2();
            Search search = new Search(store, 100, 1000);
            List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

            List<List<Decision>> expected = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < 3; j++) {
                    expected.add(List.of(ch(1, i), ch(1, j)));
                }
            }
            assertEquals(Search.Status.COMPLETE, search.status());
            assertEquals(expected, paths(its));
            assertEquals(13, search.states());
            assertEquals(9, search.iterations());
            assertEquals(9, search.completeTerminals());
            assertEquals(9, search.terminalKeys().size());
            assertEquals(12, search.transitions());
            assertEquals(0, search.cuts());
            Set<String> fired = new HashSet<>();
            its.forEach(i -> fired.addAll(i.fired()));
            assertEquals(sys.allEdges(), fired);
        }
    }

    /**
     * The irregular tree: 11 states, 10 edges, 7 leaves (one blocked), so 7 iterations, 6 complete
     * and 1 blocked terminal, 10 transitions, in the order [0], [1,0,0], [1,1], [2,0] .. [2,3].
     */
    @Test
    void irregularTreeFiresEveryTransitionOnce() {
        for (StateStore store : new StateStore[] {new StateStore(), null}) {
            ScriptedSystem sys = irregular();
            Search search = new Search(store, 100, 1000);
            List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

            assertEquals(Search.Status.COMPLETE, search.status());
            assertEquals(
                    List.of(
                            List.of(ch(1, 0)),
                            List.of(ch(1, 1), ch(1, 0), ch(1, 0)),
                            List.of(ch(1, 1), ch(1, 1)),
                            List.of(ch(1, 2), ch(1, 0)),
                            List.of(ch(1, 2), ch(1, 1)),
                            List.of(ch(1, 2), ch(1, 2)),
                            List.of(ch(1, 2), ch(1, 3))),
                    paths(its));
            assertEquals(11, search.states());
            assertEquals(7, search.iterations());
            assertEquals(6, search.completeTerminals());
            assertEquals(1, search.blockedTerminals());
            assertEquals(7, search.terminalKeys().size());
            assertEquals(10, search.transitions());
            Set<String> fired = new HashSet<>();
            its.forEach(i -> fired.addAll(i.fired()));
            assertEquals(sys.allEdges(), fired);
        }
    }

    /**
     * Decisions are tried in their natural order whatever order the caller lists them in: listing
     * them reversed in every iteration gives the same paths as the script order.
     */
    @Test
    void decisionsAreTriedInNaturalOrder() {
        ScriptedSystem sys = tree3x2();
        sys.reversed = (it, s) -> true;
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);
        assertEquals(Search.Status.COMPLETE, search.status());
        assertEquals(List.of(ch(1, 0), ch(1, 0)), its.get(0).path());
        assertEquals(List.of(ch(1, 2), ch(1, 2)), its.get(8).path());
        assertEquals(9, its.size());
    }

    /**
     * A listing order that changes between iterations is not a drift: only the order of the
     * decisions as a set matters.
     */
    @Test
    void listingOrderChangeIsNotDrift() {
        ScriptedSystem sys = diamond();
        sys.reversed = (it, s) -> it == 2;
        Search search = new Search(new StateStore(), 100, 1000);
        sys.explore(search, CAP);
        assertEquals(Search.Status.COMPLETE, search.status());
        assertEquals(4, search.states());
    }

    /**
     * Driving the diamond by hand: the second iteration is replaying until s0 is reported and
     * expanding after; the store holds the four states.
     */
    @Test
    void replayingAndStoreContents() {
        StateStore store = new StateStore();
        Search search = new Search(store, 100, 1000);
        List<Decision> xy = List.of(ch(1, 0), ch(1, 1));
        Object t = List.of("t");
        search.beginIteration();
        assertFalse(search.replaying());
        assertEquals(ch(1, 0), search.onStable(ScriptedSystem.key("s0"), xy, t).decision());
        assertEquals(ch(1, 1), search.onStable(ScriptedSystem.key("s1"), List.of(ch(1, 1)), t).decision());
        assertEquals(Search.Step.Kind.TERMINAL, search.onStable(ScriptedSystem.key("s3"), List.of(), t).kind());
        search.terminal(false);
        assertTrue(search.endIteration());
        assertFalse(search.replaying());

        search.beginIteration();
        assertTrue(search.replaying());
        assertEquals(ch(1, 1), search.onStable(ScriptedSystem.key("s0"), xy, t).decision());
        assertFalse(search.replaying());
        assertEquals(ch(1, 0), search.onStable(ScriptedSystem.key("s2"), List.of(ch(1, 0)), t).decision());
        assertEquals(Search.Step.Kind.CUT, search.onStable(ScriptedSystem.key("s3"), List.of(), t).kind());
        assertFalse(search.endIteration());
        assertEquals(Search.Status.COMPLETE, search.status());
        assertEquals(4, store.size());
        for (String s : List.of("s0", "s1", "s2", "s3")) {
            assertTrue(store.contains(ScriptedSystem.key(s)), s);
        }
        assertFalse(store.contains(ScriptedSystem.key("s4")));
        assertThrows(IllegalStateException.class, () -> search.onStable(ScriptedSystem.key("s0"), xy, t));
    }

    /** A system whose initial state is terminal: 1 state, 1 iteration, 1 terminal. */
    @Test
    void initialStateTerminal() {
        ScriptedSystem sys = new ScriptedSystem("s").blocked("s");
        Search search = new Search(new StateStore(), 1, 1);
        sys.explore(search, CAP);
        assertEquals(Search.Status.COMPLETE, search.status());
        assertEquals(1, search.states());
        assertEquals(1, search.iterations());
        assertEquals(1, search.blockedTerminals());
        assertEquals(0, search.transitions());
    }

    // ---------------------------------------------------------------------------------------------
    // Drift
    // ---------------------------------------------------------------------------------------------

    /**
     * The second iteration of the diamond replays s0 with the same key and decisions, but one value
     * of the transcript differs: drift at step 0; nothing further runs.
     */
    @Test
    void driftOnTranscriptValue() {
        ScriptedSystem sys = diamond();
        sys.transcript = (it, s) -> List.of("events of", s, ValueKey.of(it == 2 && s.equals("s0") ? 2 : 1));
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.DRIFT, search.status());
        assertEquals(List.of("TERMINAL:s3", "DRIFT:s0"), ends(its));
        assertNotNull(search.driftMessage());
        assertTrue(search.driftMessage().contains("step 0"), search.driftMessage());
        assertNull(search.counterexample());
        assertThrows(IllegalStateException.class, search::beginIteration);
    }

    /** The same at depth 1 of the 3x2 tree: the second iteration replays r and r0; r0 differs. */
    @Test
    void driftOnTranscriptValueAtDepthOne() {
        ScriptedSystem sys = tree3x2();
        sys.transcript = (it, s) -> List.of("events of", s, ValueKey.of(it == 2 && s.equals("r0") ? 2 : 1));
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.DRIFT, search.status());
        assertEquals(2, its.size());
        assertEquals("DRIFT:r0", its.get(1).end());
        assertTrue(search.driftMessage().contains("step 1"), search.driftMessage());
    }

    /**
     * The second iteration of the diamond meets s0 with equal key and transcript but only x
     * enabled (y was the decision to take): drift.
     */
    @Test
    void driftOnDecisions() {
        ScriptedSystem sys = diamond();
        sys.enabledOverride = (it, s) -> it == 2 && s.equals("s0") ? List.of(ch(1, 0)) : null;
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.DRIFT, search.status());
        assertEquals(List.of("TERMINAL:s3", "DRIFT:s0"), ends(its));
        assertTrue(search.driftMessage().contains("decisions"), search.driftMessage());
    }

    /**
     * A decision set of the same size with one decision replaced (y by a choice of another task)
     * is a drift too.
     */
    @Test
    void driftOnDecisionsSameSize() {
        ScriptedSystem sys = diamond();
        sys.enabledOverride = (it, s) -> it == 2 && s.equals("s0") ? List.of(ch(1, 0), ch(2, 1)) : null;
        Search search = new Search(new StateStore(), 100, 1000);
        sys.explore(search, CAP);
        assertEquals(Search.Status.DRIFT, search.status());
    }

    /**
     * The second iteration of the 3x2 tree ends by itself after firing the root's decision: it
     * reports r0 (same key, same transcript) with no decision enabled, where the recorded frame has
     * three. That is a drift on the decisions at step 1; nothing further runs.
     */
    @Test
    void driftWhenExecutionEndsEarly() {
        ScriptedSystem sys = tree3x2();
        sys.endsAt = (it, n) -> it == 2 && n == 1;
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.DRIFT, search.status());
        assertEquals(List.of("TERMINAL:r00", "DRIFT:r0"), ends(its));
        assertNotNull(search.driftMessage());
        assertTrue(search.driftMessage().contains("step 1"), search.driftMessage());
        assertTrue(search.driftMessage().contains("decisions"), search.driftMessage());
        assertNull(search.counterexample());
        assertEquals(1, search.completeTerminals());
        assertThrows(IllegalStateException.class, search::beginIteration);
    }

    /**
     * Only the key differs: the second iteration of the diamond reports s0 with its recorded
     * transcript (which names s0) and its recorded decisions, but under the key of another state.
     * Drift at step 0, naming the state.
     */
    @Test
    void driftOnKeyOnly() {
        ScriptedSystem sys = diamond();
        sys.keyOverride = (it, s) -> it == 2 && s.equals("s0") ? ScriptedSystem.key("s0'") : null;
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.DRIFT, search.status());
        assertEquals(List.of("TERMINAL:s3", "DRIFT:s0"), ends(its));
        assertTrue(search.driftMessage().contains("step 0"), search.driftMessage());
        assertTrue(search.driftMessage().contains("state differs"), search.driftMessage());
        assertNull(search.counterexample());
    }

    // ---------------------------------------------------------------------------------------------
    // Error
    // ---------------------------------------------------------------------------------------------

    /**
     * {@code s0 -0-> s1} (terminal), {@code s0 -1-> s2 -0-> E} (error), {@code s0 -2-> s3}
     * (terminal, never reached). Iteration 1 ends at s1; iteration 2 reaches E. The search stops
     * with the counterexample [choose(1,1), choose(2,0)], which leads to E in the script; s3 is
     * never visited.
     */
    @Test
    void errorStopsWithCounterexample() {
        ScriptedSystem sys = new ScriptedSystem("s0")
                .edge("s0", ch(1, 0), "s1")
                .edge("s0", ch(1, 1), "s2")
                .edge("s0", ch(1, 2), "s3")
                .edge("s2", ch(2, 0), "E")
                .error("E");
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.ERROR, search.status());
        assertEquals(List.of("TERMINAL:s1", "ERROR:E"), ends(its));
        assertEquals(List.of(ch(1, 1), ch(2, 0)), search.counterexample());
        assertTrue(sys.isError(sys.replay(search.counterexample())));
        assertEquals(2, search.iterations());
        assertEquals(3, search.states());
        assertNull(search.driftMessage());
        assertFalse(search.endIteration());
        assertThrows(IllegalStateException.class, search::beginIteration);
    }

    /** An error deep in the irregular tree (r100) gives the path [1, 0, 0]. */
    @Test
    void errorDeepCounterexampleReplays() {
        ScriptedSystem sys = irregular().error("r100");
        Search search = new Search(new StateStore(), 100, 1000);
        sys.explore(search, CAP);
        assertEquals(Search.Status.ERROR, search.status());
        assertEquals(List.of(ch(1, 1), ch(1, 0), ch(1, 0)), search.counterexample());
        assertTrue(sys.isError(sys.replay(search.counterexample())));
        assertEquals(2, search.iterations());
    }

    /** An error at the initial state: the counterexample is empty. */
    @Test
    void errorAtStartHasEmptyCounterexample() {
        ScriptedSystem sys = new ScriptedSystem("E").error("E");
        Search search = new Search(new StateStore(), 100, 1000);
        sys.explore(search, CAP);
        assertEquals(Search.Status.ERROR, search.status());
        assertEquals(List.of(), search.counterexample());
    }

    /**
     * An error while the iteration still repeats the recorded path is a drift, not an error: the
     * recording iteration passed that point without one. 3x2 tree, iteration 2 (two frames, r and
     * r0): an error after r is replayed (1 of 2 steps), and in a second run an error before r is
     * reported (0 of 2). DRIFT, no counterexample, no further iteration.
     */
    @Test
    void errorDuringReplayIsDrift() {
        for (int at = 0; at <= 1; at++) {
            int n = at;
            ScriptedSystem sys = tree3x2();
            sys.errorBefore = (it, k) -> it == 2 && k == n;
            Search search = new Search(new StateStore(), 100, 1000);
            List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

            assertEquals(Search.Status.DRIFT, search.status(), "error before step " + n);
            assertEquals(2, its.size());
            assertTrue(its.get(1).end().startsWith("ERROR:"), its.get(1).end());
            assertNull(search.counterexample());
            assertNotNull(search.driftMessage());
            assertTrue(search.driftMessage().contains(n + " of 2"), search.driftMessage());
            assertFalse(search.replaying());
            assertFalse(search.endIteration());
            assertThrows(IllegalStateException.class, search::beginIteration);
        }
    }

    /**
     * The first point past the recorded path is not replay: an error there is an error. 3x2 tree,
     * iteration 2 replays r and r0 (2 of 2 steps) and fires choose(1,1); the error comes in place
     * of r01. ERROR with the counterexample [choose(1,0), choose(1,1)].
     */
    @Test
    void errorJustPastReplayIsError() {
        ScriptedSystem sys = tree3x2();
        sys.errorBefore = (it, k) -> it == 2 && k == 2;
        Search search = new Search(new StateStore(), 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.ERROR, search.status());
        assertEquals(List.of("TERMINAL:r00", "ERROR:r01"), ends(its));
        assertEquals(List.of(ch(1, 0), ch(1, 1)), search.counterexample());
        assertNull(search.driftMessage());
    }

    // ---------------------------------------------------------------------------------------------
    // Budgets
    // ---------------------------------------------------------------------------------------------

    /**
     * Diamond, depth bound 1: s0 gets the only frame; s1 (iteration 1) and s2 (iteration 2) would
     * need a second frame and are bounded. 3 states visited, 2 iterations, no terminal, BOUNDED.
     * With bound 2 every frame fits and the result is the unbounded one.
     */
    @Test
    void depthBound() {
        Search search = new Search(new StateStore(), 1, 1000);
        List<ScriptedSystem.Iteration> its = diamond().explore(search, CAP);
        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(List.of("BOUND:s1", "BOUND:s2"), ends(its));
        assertEquals(3, search.states());
        assertEquals(0, search.completeTerminals());

        Search exact = new Search(new StateStore(), 2, 1000);
        diamond().explore(exact, CAP);
        assertEquals(Search.Status.COMPLETE, exact.status());
        assertEquals(4, exact.states());
    }

    /**
     * Diamond, state bound 3: s0, s1, s3 in iteration 1; s2 in iteration 2 is the fourth new state
     * and is bounded, neither stored nor counted. BOUNDED, 3 states, store {s0, s1, s3}. With bound
     * 4 the fourth fits; in iteration 2, s3 is met with the bound reached and is cut, since a
     * visited state is cut before the bound is looked at: COMPLETE, 4 states, 1 cut.
     */
    @Test
    void stateBound() {
        StateStore store = new StateStore();
        Search search = new Search(store, 100, 3);
        List<ScriptedSystem.Iteration> its = diamond().explore(search, CAP);
        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(List.of("TERMINAL:s3", "BOUND:s2"), ends(its));
        assertEquals(3, search.states());
        assertEquals(3, store.size());
        assertFalse(store.contains(ScriptedSystem.key("s2")));

        StateStore exactStore = new StateStore();
        Search exact = new Search(exactStore, 100, 4);
        List<ScriptedSystem.Iteration> exactIts = diamond().explore(exact, CAP);
        assertEquals(Search.Status.COMPLETE, exact.status());
        assertEquals(List.of("TERMINAL:s3", "CUT:s3"), ends(exactIts));
        assertEquals(4, exact.states());
        assertEquals(4, exactStore.size());
        assertEquals(1, exact.cuts());
    }

    /**
     * A state the depth bound keeps from expansion is recorded and counted, so a second path to it
     * is cut. {@code s0 -a-> s1}, {@code s0 -b-> s1}, {@code s1 -c-> s2}; depth bound 1. Iteration
     * 1: s0 takes the frame, s1 is new with a decision and is bounded (stored, counted). Iteration
     * 2: s0 replayed, b fired, s1 is in the store: cut. BOUNDED, 2 states, 1 cut, store {s0, s1}.
     */
    @Test
    void depthBoundedStateIsRecorded() {
        ScriptedSystem sys = new ScriptedSystem("s0")
                .edge("s0", ch(1, 0), "s1")
                .edge("s0", ch(1, 1), "s1")
                .edge("s1", ch(1, 0), "s2");
        StateStore store = new StateStore();
        Search search = new Search(store, 1, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(List.of("BOUND:s1", "CUT:s1"), ends(its));
        assertEquals(2, search.states());
        assertEquals(1, search.cuts());
        assertEquals(2, search.transitions());
        assertEquals(2, store.size());
        assertTrue(store.contains(ScriptedSystem.key("s1")));
    }

    /**
     * A new state met once the state bound is reached is neither recorded nor counted, so a second
     * path to it is bounded again, not cut. {@code s0 -a-> s1} (terminal), {@code s0 -b-> s2},
     * {@code s0 -c-> s2}, {@code s2 -d-> s3}; state bound 2. Iteration 1: s0, s1 (2 states).
     * Iterations 2 and 3: s2 is bounded. BOUNDED, 2 states, 0 cuts, store {s0, s1}. Without a store
     * the same ends and counts.
     */
    @Test
    void stateBoundedStateIsNotRecorded() {
        for (StateStore store : new StateStore[] {new StateStore(), null}) {
            ScriptedSystem sys = new ScriptedSystem("s0")
                    .edge("s0", ch(1, 0), "s1")
                    .edge("s0", ch(1, 1), "s2")
                    .edge("s0", ch(1, 2), "s2")
                    .edge("s2", ch(1, 0), "s3");
            Search search = new Search(store, 100, 2);
            List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

            assertEquals(Search.Status.BOUNDED, search.status());
            assertEquals(List.of("TERMINAL:s1", "BOUND:s2", "BOUND:s2"), ends(its));
            assertEquals(2, search.states());
            assertEquals(0, search.cuts());
            assertEquals(3, search.iterations());
            if (store != null) {
                assertEquals(2, store.size());
                assertFalse(store.contains(ScriptedSystem.key("s2")));
            }
        }
    }

    /**
     * A bound met in one iteration, with every later iteration unbounded, still gives BOUNDED at the
     * end. Irregular tree, depth bound 2: r10 would need a third frame and is bounded in iteration
     * 2; iterations 3 to 7 reach their leaves. 10 states (r100 never reached), 7 iterations,
     * 5 complete terminals and 1 blocked.
     */
    @Test
    void boundedIsSticky() {
        Search search = new Search(new StateStore(), 2, 1000);
        List<ScriptedSystem.Iteration> its = irregular().explore(search, CAP);
        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals("BOUND:r10", its.get(1).end());
        assertEquals("TERMINAL:r23", its.get(6).end());
        assertEquals(7, search.iterations());
        assertEquals(10, search.states());
        assertEquals(5, search.completeTerminals());
        assertEquals(1, search.blockedTerminals());
    }

    /** Budgets below 1 are refused. */
    @Test
    void budgetsMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new Search(null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Search(null, 1, 0));
    }

    // ---------------------------------------------------------------------------------------------
    // The protocol of an iteration
    // ---------------------------------------------------------------------------------------------

    private static final Decision X = ch(1, 0);
    private static final Decision Y = ch(1, 1);
    private static final List<Decision> XY = List.of(X, Y);
    private static final Object T = List.of("t");

    private static StateKey key(String s) {
        return ScriptedSystem.key(s);
    }

    /** Everything a caller can read of a search. */
    private static List<Object> snapshot(Search s) {
        return Arrays.asList(s.status(), s.states(), s.transitions(), s.iterations(), s.cuts(),
                s.completeTerminals(), s.blockedTerminals(), Set.copyOf(s.terminalKeys()), s.replaying(),
                s.counterexample(), s.driftMessage());
    }

    /** A call that must be refused with {@code type} and leave everything readable unchanged. */
    private static void refused(Search s, Class<? extends Throwable> type, String what,
            Executable call) {
        List<Object> before = snapshot(s);
        assertThrows(type, call, what);
        assertEquals(before, snapshot(s), what + " changed the search");
    }

    /**
     * The diamond driven by hand, one call per step, with the answers asserted. Steps: 0 begin;
     * 1 s0 FIRE x; 2 s1 FIRE y; 3 s3 TERMINAL; 4 terminal(complete); 5 endIteration (true); 6 begin;
     * 7 s0 FIRE y (replay); 8 s2 FIRE x (the first step past the recorded path); 9 s3 CUT;
     * 10 endIteration (false).
     */
    private static List<Consumer<Search>> diamondSteps() {
        return List.of(
            Search::beginIteration,
            s -> assertEquals(new Search.Step(Search.Step.Kind.FIRE, X, null), s.onStable(key("s0"), XY, T)),
            s -> assertEquals(new Search.Step(Search.Step.Kind.FIRE, Y, null), s.onStable(key("s1"), List.of(Y), T)),
            s -> assertEquals(Search.Step.Kind.TERMINAL, s.onStable(key("s3"), List.of(), T).kind()),
            s -> s.terminal(false),
            s -> assertTrue(s.endIteration()),
            Search::beginIteration,
            s -> assertEquals(new Search.Step(Search.Step.Kind.FIRE, Y, null), s.onStable(key("s0"), XY, T)),
            s -> assertEquals(new Search.Step(Search.Step.Kind.FIRE, X, null), s.onStable(key("s2"), List.of(X), T)),
            s -> assertEquals(Search.Step.Kind.CUT, s.onStable(key("s3"), List.of(), T).kind()),
            s -> assertFalse(s.endIteration()));
    }

    /**
     * Runs the hand-driven diamond; before step {@code at} (11 = after the last step) every call of
     * {@code bad} must be refused with {@code type} and change nothing; the rest of the run must
     * then give the result of the undisturbed diamond: COMPLETE, 4 states, 2 iterations, 1 cut,
     * 4 transitions, 1 complete terminal.
     */
    @SafeVarargs
    private static void diamondWithRefusals(int at, Class<? extends Throwable> type,
            Consumer<Search>... bad) {
        Search search = new Search(new StateStore(), 100, 1000);
        List<Consumer<Search>> steps = diamondSteps();
        for (int i = 0; i <= steps.size(); i++) {
            if (i == at) {
                for (int b = 0; b < bad.length; b++) {
                    Consumer<Search> call = bad[b];
                    refused(search, type, "call " + b + " before step " + at, () -> call.accept(search));
                }
            }
            if (i < steps.size()) {
                steps.get(i).accept(search);
            }
        }
        assertEquals(Search.Status.COMPLETE, search.status(), "after refusals before step " + at);
        assertEquals(4, search.states());
        assertEquals(2, search.iterations());
        assertEquals(1, search.cuts());
        assertEquals(4, search.transitions());
        assertEquals(1, search.completeTerminals());
        assertEquals(0, search.blockedTerminals());
    }

    private static final Consumer<Search> END = Search::endIteration;
    private static final Consumer<Search> TERM = s -> s.terminal(false);
    private static final Consumer<Search> TERM_BLOCKED = s -> s.terminal(true);
    private static final Consumer<Search> ERROR = Search::error;
    private static final Consumer<Search> BOUND = Search::bound;
    private static final Consumer<Search> STABLE = s -> s.onStable(key("s3"), List.of(), T);
    private static final Consumer<Search> STABLE_FIRE = s -> s.onStable(key("s1"), List.of(Y), T);
    private static final Consumer<Search> BEGIN = Search::beginIteration;

    /**
     * {@code endIteration} is accepted only after the iteration has ended. Refused: before any
     * iteration (step 0); right after {@code beginIteration} (1); after a FIRE (2); during replay
     * (7); at the replay/expansion boundary, after the last recorded decision was fired (8); between
     * iterations (6).
     */
    @Test
    void protocolEndIterationWhileExecuting() {
        for (int at : new int[] {0, 1, 2, 6, 7, 8}) {
            diamondWithRefusals(at, IllegalStateException.class, END);
        }
    }

    /** After CUT the iteration has ended: onStable, error, bound and terminal are refused. */
    @Test
    void protocolOnStableAfterCut() {
        diamondWithRefusals(10, IllegalStateException.class, STABLE, STABLE_FIRE, ERROR, BOUND, TERM, BEGIN);
    }

    /**
     * After TERMINAL and before {@code terminal}: onStable, endIteration, error, bound and
     * beginIteration are refused (step 4). After {@code terminal}: a second {@code terminal}, either
     * kind, is refused (step 5), so the terminal is counted once.
     */
    @Test
    void protocolTerminalExactlyOnce() {
        diamondWithRefusals(4, IllegalStateException.class, STABLE, STABLE_FIRE, END, ERROR, BOUND, BEGIN);
        diamondWithRefusals(5, IllegalStateException.class, TERM, TERM_BLOCKED, STABLE);
    }

    /**
     * {@code terminal} without a TERMINAL answer is refused: before any iteration (0), right after
     * {@code beginIteration} (1), after a FIRE (2), between iterations (6), at the replay boundary
     * (8), after CUT (10), after the search is complete (11).
     */
    @Test
    void protocolTerminalWithoutTerminal() {
        for (int at : new int[] {0, 1, 2, 6, 8, 10, 11}) {
            diamondWithRefusals(at, IllegalStateException.class, TERM, TERM_BLOCKED);
        }
    }

    /**
     * {@code error} (and {@code bound}) out of an executing iteration is refused: before any
     * iteration (0), after {@code terminal} (5), between
     * iterations (6), after CUT (10), after the search is complete (11). Nothing is reported as an
     * error: the search still completes, with no counterexample.
     */
    @Test
    void protocolErrorAfterIterationEnded() {
        for (int at : new int[] {0, 5, 6, 10, 11}) {
            diamondWithRefusals(at, IllegalStateException.class, ERROR, BOUND);
        }
    }

    /** After the search is complete, only endIteration (false) and stop (no effect) are accepted. */
    @Test
    void protocolAfterCompletion() {
        diamondWithRefusals(11, IllegalStateException.class, BEGIN, STABLE, ERROR, BOUND, TERM);
        Search search = new Search(new StateStore(), 100, 1000);
        diamondSteps().forEach(step -> step.accept(search));
        List<Object> before = snapshot(search);
        assertFalse(search.endIteration());
        search.stop();
        assertEquals(before, snapshot(search));
        assertEquals(Search.Status.COMPLETE, search.status());
    }

    /**
     * After BOUND the iteration has ended. Diamond, depth bound 1: s0 FIRE x, s1 BOUND; then
     * onStable, error, bound and terminal are refused and change nothing; the search goes on to
     * its usual end: s2 BOUND in iteration 2, BOUNDED, 3 states.
     */
    @Test
    void protocolOnStableAfterBound() {
        Search search = new Search(new StateStore(), 1, 1000);
        search.beginIteration();
        assertEquals(X, search.onStable(key("s0"), XY, T).decision());
        assertEquals(Search.Step.Kind.BOUND, search.onStable(key("s1"), List.of(Y), T).kind());
        refused(search, IllegalStateException.class, "onStable", () -> search.onStable(key("s3"), List.of(), T));
        refused(search, IllegalStateException.class, "onStable", () -> search.onStable(key("s1"), List.of(Y), T));
        refused(search, IllegalStateException.class, "error", search::error);
        refused(search, IllegalStateException.class, "bound", search::bound);
        refused(search, IllegalStateException.class, "terminal", () -> search.terminal(false));
        refused(search, IllegalStateException.class, "beginIteration", search::beginIteration);
        assertTrue(search.endIteration());
        search.beginIteration();
        assertEquals(Y, search.onStable(key("s0"), XY, T).decision());
        assertEquals(Search.Step.Kind.BOUND, search.onStable(key("s2"), List.of(X), T).kind());
        assertFalse(search.endIteration());
        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(3, search.states());
        assertEquals(0, search.completeTerminals() + search.blockedTerminals());
    }

    /**
     * A decision enabled twice is refused with IllegalArgumentException and changes nothing, in
     * expansion (step 1) and in replay (step 7), adjacent or not in the listing.
     */
    @Test
    void protocolDuplicateDecisions() {
        Consumer<Search> twice = s -> s.onStable(key("s0"), List.of(X, X), T);
        Consumer<Search> apart = s -> s.onStable(key("s0"), List.of(Y, X, Y), T);
        diamondWithRefusals(1, IllegalArgumentException.class, twice, apart);
        diamondWithRefusals(7, IllegalArgumentException.class, twice, apart);
    }

    // ---------------------------------------------------------------------------------------------
    // Budgets of the caller: bound() and stop()
    // ---------------------------------------------------------------------------------------------

    /**
     * {@code bound()} before the first stable configuration of the first iteration: nothing is
     * recorded, nothing is terminal, the stack is empty, so the search ends BOUNDED with 0 states,
     * 1 iteration, no counterexample and no drift.
     */
    @Test
    void boundBeforeFirstStable() {
        ScriptedSystem sys = diamond();
        sys.boundBefore = (it, n) -> it == 1 && n == 0;
        StateStore store = new StateStore();
        Search search = new Search(store, 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(List.of("STOPPED:s0"), ends(its));
        assertEquals(0, search.states());
        assertEquals(1, search.iterations());
        assertEquals(0, search.transitions());
        assertEquals(0, search.completeTerminals() + search.blockedTerminals());
        assertEquals(Set.of(), search.terminalKeys());
        assertNull(search.counterexample());
        assertNull(search.driftMessage());
        assertEquals(0, store.size());
    }

    /**
     * {@code bound()} in expansion: the diamond's second iteration replays s0, fires y, and the
     * caller stops before s2. s2 was never visited, so the search must end BOUNDED, not COMPLETE:
     * 3 states (s0, s1, s3), 3 transitions, 2 iterations, no cut, 1 terminal, s2 not stored.
     */
    @Test
    void boundInExpansion() {
        ScriptedSystem sys = diamond();
        sys.boundBefore = (it, n) -> it == 2 && n == 1;
        StateStore store = new StateStore();
        Search search = new Search(store, 100, 1000);
        List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(List.of("TERMINAL:s3", "STOPPED:s2"), ends(its));
        assertEquals(3, search.states());
        assertEquals(3, search.transitions());
        assertEquals(2, search.iterations());
        assertEquals(0, search.cuts());
        assertEquals(1, search.completeTerminals());
        assertNull(search.counterexample());
        assertNull(search.driftMessage());
        assertFalse(store.contains(key("s2")));
        assertEquals(3, store.size());
    }

    /**
     * {@code bound()} during replay is a drift: the recording iteration passed that point within
     * the budget. 3x2 tree, iteration 2 (frames r, r0): a stop before r (0 of 2) and after r is
     * replayed (1 of 2); diamond, iteration 2 (frame s0): a stop before s0 (0 of 1). DRIFT, no
     * counterexample, no further iteration.
     */
    @Test
    void boundDuringReplayIsDrift() {
        for (int at = 0; at <= 2; at++) {
            int n = at == 2 ? 0 : at;
            ScriptedSystem sys = at == 2 ? diamond() : tree3x2();
            String recorded = at == 2 ? "1" : "2";
            sys.boundBefore = (it, k) -> it == 2 && k == n;
            Search search = new Search(new StateStore(), 100, 1000);
            List<ScriptedSystem.Iteration> its = sys.explore(search, CAP);

            String what = "stop before " + n + " of " + recorded;
            assertEquals(Search.Status.DRIFT, search.status(), what);
            assertEquals(2, its.size(), what);
            assertTrue(its.get(1).end().startsWith("STOPPED:"), its.get(1).end());
            assertNull(search.counterexample(), what);
            assertTrue(search.driftMessage().contains(n + " of " + recorded), search.driftMessage());
            assertFalse(search.replaying());
            assertFalse(search.endIteration());
            assertThrows(IllegalStateException.class, search::beginIteration);
        }
    }

    /**
     * {@code stop()} in the middle of an iteration (after s0 FIRE x): BOUNDED at once; every
     * further report is refused and changes nothing; endIteration answers false; a second stop has
     * no effect. Counts are those at the stop: 1 state, 1 transition, 1 iteration.
     */
    @Test
    void stopMidIteration() {
        Search search = new Search(new StateStore(), 100, 1000);
        search.beginIteration();
        assertEquals(X, search.onStable(key("s0"), XY, T).decision());
        search.stop();
        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(1, search.states());
        assertEquals(1, search.transitions());
        assertEquals(1, search.iterations());
        assertFalse(search.replaying());
        refused(search, IllegalStateException.class, "onStable", () -> search.onStable(key("s1"), List.of(Y), T));
        refused(search, IllegalStateException.class, "error", search::error);
        refused(search, IllegalStateException.class, "bound", search::bound);
        refused(search, IllegalStateException.class, "terminal", () -> search.terminal(false));
        refused(search, IllegalStateException.class, "beginIteration", search::beginIteration);
        List<Object> before = snapshot(search);
        assertFalse(search.endIteration());
        search.stop();
        assertEquals(before, snapshot(search));
        assertNull(search.counterexample());
        assertNull(search.driftMessage());
    }

    /**
     * {@code stop()} between iterations (after the diamond's first iteration, whose endIteration
     * asked for another): BOUNDED; no iteration can start; 3 states, 1 iteration, 1 terminal.
     */
    @Test
    void stopBetweenIterations() {
        Search search = new Search(new StateStore(), 100, 1000);
        List<Consumer<Search>> steps = diamondSteps();
        for (int i = 0; i <= 5; i++) {
            steps.get(i).accept(search);
        }
        search.stop();
        assertEquals(Search.Status.BOUNDED, search.status());
        assertEquals(3, search.states());
        assertEquals(1, search.iterations());
        assertEquals(1, search.completeTerminals());
        refused(search, IllegalStateException.class, "beginIteration", search::beginIteration);
        refused(search, IllegalStateException.class, "terminal", () -> search.terminal(false));
        assertFalse(search.endIteration());
        assertEquals(Search.Status.BOUNDED, search.status());
    }

    /** {@code stop()} after the search ended in an error or a drift changes nothing. */
    @Test
    void stopAfterErrorOrDrift() {
        Search err = new Search(new StateStore(), 100, 1000);
        new ScriptedSystem("E").error("E").explore(err, CAP);
        List<Object> before = snapshot(err);
        err.stop();
        assertEquals(before, snapshot(err));
        assertEquals(Search.Status.ERROR, err.status());

        ScriptedSystem sys = diamond();
        sys.keyOverride = (it, s) -> it == 2 && s.equals("s0") ? key("other") : null;
        Search drift = new Search(new StateStore(), 100, 1000);
        sys.explore(drift, CAP);
        before = snapshot(drift);
        drift.stop();
        assertEquals(before, snapshot(drift));
        assertEquals(Search.Status.DRIFT, drift.status());
    }
}
