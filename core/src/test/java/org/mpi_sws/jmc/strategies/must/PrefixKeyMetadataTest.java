package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.KeyGraph.NONE;
import static org.mpi_sws.jmc.strategies.must.KeyGraph.UNKNOWN;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.List;

/**
 * The metadata {@code after} and {@code initial} ({@code DESIGN-A.md} 2.2, {@code T0.md} 12.4), its life through the
 * operations of {@link Graph}, and the cached key. Expected values derived from the specification before the
 * implementation was read.
 *
 * <p>Expected: a needed value that is unknown gives no key and the verdict UNKNOWN, and nothing is cached; RAW does
 * not need {@code after} of the last event. <em>None</em> is not a declaration, and a declaration stays at its
 * position: after the choices {@code c0} (then x) and {@code c1} (then none) the DECLARED key is {@code (x, c1)}, not
 * {@code (x, empty)}. The loop {@code checkpoint(d); choose {0}} ({@code T0.md} 12.1): under DECLARED the first
 * choice has the value of the empty graph and is a cutoff; under RAW the second is the first cutoff. Copy and
 * restriction keep all metadata, also at an event whose successor was deleted and for a process left without events.
 * {@code setRf} and {@code setBottom} make {@code after} of that receive unknown and drop its cached key, and nothing
 * else. A key is a function of [e].
 *
 * <p>Mutants killed: unknown treated as none ({@code unknownIsNotNone}); unknown cached ({@code unknownIsNotCached});
 * leak ({@code declarationDoesNotLeak}); declaration stored at or read from the next node ({@code
 * restrictionKeepsMetadataWhenTheSuccessorIsDeleted}, {@code declarationBelongsToTheEventBeforeIt}); initial key
 * ignored ({@code loopWithOneChoice*}); cache or metadata not cleared ({@code setRf*}, {@code setBottom*});
 * porf-before not strict ({@code loopWithOneChoiceRaw}); consumed declaration kept ({@code
 * consumedDeclarationIsRemoved}).
 */
class PrefixKeyMetadataTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final KeyMode DECLARED = KeyMode.DECLARED;
    private static final KeyMode RAW = KeyMode.RAW;
    private static final KeyGraph.Msg MA = new KeyGraph.Msg("a", null);
    private static final KeyGraph.Msg MB = new KeyGraph.Msg("b", null);

    private static KeyGraph one(Object initial) {
        return new KeyGraph(ASYN).initial(1, initial);
    }

    // ---- three values

    @Test
    void unknownAfterTheEventGivesNoDeclaredKey() {
        KeyGraph g = one("d");
        EventKey e = g.choose(1, 1, 0, UNKNOWN);
        assertTrue(g.keyIsUnknown(e, DECLARED));
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(e, DECLARED));
    }

    /** RAW does not read {@code after} of the last event. */
    @Test
    void unknownAfterTheLastEventDoesNotMatterForRaw() {
        KeyGraph g = one("d");
        EventKey c0 = g.choose(1, 1, 0, UNKNOWN);
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(c0, RAW));
        g.after(c0, "d");
        EventKey c1 = g.choose(1, 1, 0, UNKNOWN);
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(c1, RAW));
    }

    /** Read as none, the third choice would have the key (d, c) of the first and be a cutoff. */
    @Test
    void unknownIsNotNone() {
        KeyGraph g = one("d");
        g.choose(1, 1, 0, NONE);
        g.choose(1, 1, 0, "d");
        EventKey e = g.choose(1, 1, 0, UNKNOWN);
        assertTrue(g.keyIsUnknown(e, DECLARED));
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(e, DECLARED));
    }

    @Test
    void unknownInAnotherProcessOfThePrefix() {
        KeyGraph g = one("d").initial(2, "s");
        EventKey s = g.send(1, 2, MA, UNKNOWN);
        EventKey r = g.recv(2, s, "s");
        assertTrue(g.keyIsUnknown(r, DECLARED));
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(r, DECLARED));
    }

    @Test
    void unknownInitialOfAProcessWithoutEvents() {
        KeyGraph g = one("d").initial(2, UNKNOWN);
        EventKey e = g.choose(1, 1, 0, "d");
        assertTrue(g.keyIsUnknown(e, DECLARED));
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(e, DECLARED));
    }

    /** RAW needs every value but the last. */
    @Test
    void unknownBeforeTheLastEventGivesNoRawKey() {
        KeyGraph g = one("d");
        g.choose(1, 1, 0, UNKNOWN);
        EventKey e = g.choose(1, 1, 0, "d");
        assertTrue(g.keyIsUnknown(e, RAW));
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(e, RAW));
    }

    @Test
    void unknownIsNotCached() {
        KeyGraph g = one("d");
        EventKey e = g.choose(1, 1, 0, UNKNOWN);
        assertTrue(g.keyIsUnknown(e, DECLARED));
        assertNull(g.graph().node(e).prefixKey);
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(e, DECLARED));
        assertNull(g.graph().node(e).prefixKey);
        g.after(e, "d");
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(e, DECLARED));
        assertNotNull(g.graph().node(e).prefixKey);
    }

    /** The key (d, empty) of the choice is known; that of the empty graph, a possible witness, is not. */
    @Test
    void unknownKeyOfTheEmptyGraph() {
        KeyGraph g = one(UNKNOWN);
        EventKey e = g.choose(1, 1, 0, "d");
        assertFalse(g.keyIsUnknown(e, DECLARED));
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(e, DECLARED));
    }

    /**
     * The key of the last choice is known, that of an earlier one is not. Under DECLARED the last one even has the
     * value of the empty graph: the answer is unknown all the same ({@code T0.md} 12.4, item 2).
     */
    @Test
    void unknownKeyOfAnEarlierEvent() {
        KeyGraph g = one("d");
        g.choose(1, 1, 0, UNKNOWN);
        EventKey e = g.choose(1, 1, 0, "d");
        assertEquals(g.emptyKey(DECLARED), g.key(e, DECLARED));
        assertEquals(KeyGraph.Verdict.UNKNOWN, g.verdict(e, DECLARED));

        KeyGraph h = one("d");
        h.choose(1, 1, 0, UNKNOWN);
        h.choose(1, 1, 0, "d");
        EventKey last = h.choose(1, 1, 0, NONE);
        assertFalse(h.keyIsUnknown(last, RAW));
        assertEquals(KeyGraph.Verdict.UNKNOWN, h.verdict(last, RAW));
    }

    /** A DECLARED key names every process: one cached before a process was added is not used after it. */
    @Test
    void processAddedAfterAKeyWasCached() {
        KeyGraph g = one("d");
        EventKey e = g.choose(1, 1, 0, NONE);
        g.key(e, DECLARED);
        g.initial(2, "y");
        KeyGraph h = one("d").initial(2, "y");
        assertEquals(h.key(h.choose(1, 1, 0, NONE), DECLARED), g.key(e, DECLARED));
    }

    @Test
    void noneIsNotADeclaration() {
        KeyGraph none = one("d");
        EventKey a = none.choose(1, 1, 0, NONE);
        KeyGraph declared = one("d");
        EventKey b = declared.choose(1, 1, 0, "x");
        assertNotEquals(none.key(a, DECLARED), declared.key(b, DECLARED));
        assertEquals(none.key(a, RAW), declared.key(b, RAW), "RAW does not see the last segment");
    }

    /** c0 (then x), c1 (then none): (x, empty) and (x, c1). With a leak c1 would be a cutoff. */
    @Test
    void declarationDoesNotLeak() {
        KeyGraph g = one("d");
        EventKey c0 = g.choose(1, 1, 0, "x");
        EventKey c1 = g.choose(1, 1, 0, NONE);
        assertNotEquals(g.key(c0, DECLARED), g.key(c1, DECLARED));
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(c1, DECLARED));
    }

    /** The key (x, c1) of c1 is that of a process that declares x at the start and makes one choice. */
    @Test
    void declarationBelongsToTheEventBeforeIt() {
        for (KeyMode mode : KeyMode.values()) {
            KeyGraph g = one("d");
            g.choose(1, 2, 1, "x");
            EventKey c1 = g.choose(1, 1, 0, NONE);
            KeyGraph h = one("x");
            EventKey c = h.choose(1, 1, 0, NONE);
            assertEquals(h.key(c, mode), g.key(c1, mode));
            assertEquals(h.key(c, mode).hashCode(), g.key(c1, mode).hashCode());
        }
    }

    // ---- initial checkpoints

    @Test
    void loopWithOneChoiceDeclared() {
        KeyGraph g = one("d");
        EventKey c = g.choose(1, 1, 0, "d");
        assertEquals(g.emptyKey(DECLARED), g.key(c, DECLARED));
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(c, DECLARED));
    }

    @Test
    void loopWithOneChoiceRaw() {
        KeyGraph g = one("d");
        EventKey c0 = g.choose(1, 1, 0, "d");
        EventKey c1 = g.choose(1, 1, 0, "d");
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(c0, RAW));
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(c1, RAW));
    }

    /** Without an initial checkpoint the empty graph has (start, empty): c0 is new, c1 repeats c0. */
    @Test
    void withoutAnInitialCheckpointTheFirstChoiceIsNew() {
        KeyGraph g = one(NONE);
        EventKey c0 = g.choose(1, 1, 0, "d");
        EventKey c1 = g.choose(1, 1, 0, "d");
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(c0, DECLARED));
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(c1, DECLARED));
    }

    /** The initial checkpoint of a process absent from [e] is in the DECLARED key. */
    @Test
    void initialOfAnAbsentProcessCounts() {
        KeyGraph g = one("d").initial(2, "x");
        KeyGraph h = one("d").initial(2, "y");
        assertNotEquals(g.key(g.choose(1, 1, 0, NONE), DECLARED), h.key(h.choose(1, 1, 0, NONE), DECLARED));
    }

    // ---- graph operations

    /** Tasks 1 (two choices), 2 (no event), 3 (one choice). */
    private static KeyGraph three() {
        KeyGraph g = one("d").initial(2, "s").initial(3, "t");
        g.choose(1, 1, 0, "x");
        g.choose(1, 1, 0, NONE);
        g.choose(3, 1, 0, "u");
        return g;
    }

    @Test
    void copyKeepsMetadata() {
        for (KeyMode mode : KeyMode.values()) {
            assertEquals(three().fullKey(mode), three().copy().fullKey(mode));
        }
    }

    /** No key is asked for before the restriction, so a cached key cannot hide lost metadata. */
    @Test
    void restrictionKeepsMetadataWhenTheSuccessorIsDeleted() {
        KeyGraph cut = three().restrict(new EventKey(1, 0));
        KeyGraph expected = one("d").initial(2, "s").initial(3, "t");
        expected.choose(1, 1, 0, "x");
        assertEquals(expected.fullKey(DECLARED), cut.fullKey(DECLARED));
        assertEquals(expected.fullKey(RAW), cut.fullKey(RAW));
    }

    @Test
    void restrictionToNothingKeepsTheInitialStates() {
        KeyGraph empty = three().restrict();
        KeyGraph expected = one("d").initial(2, "s").initial(3, "t");
        assertEquals(expected.fullKey(DECLARED), empty.fullKey(DECLARED));
    }

    @Test
    void metadataOfACopyIsItsOwn() {
        KeyGraph g = one("d");
        EventKey e = g.choose(1, 1, 0, UNKNOWN);
        KeyGraph c = g.copy();
        c.after(e, "d");
        assertEquals(KeyGraph.Verdict.CUTOFF, c.verdict(e, DECLARED));
        assertTrue(g.keyIsUnknown(e, DECLARED));
    }

    /** Task 3 sends a and b to task 1, whose non-blocking receive reads a and is followed by "one". */
    private static KeyGraph receiving(CommunicationModel model, KeyGraph.Msg read, Object after) {
        KeyGraph g = new KeyGraph(model).initial(1, "d").initial(3, "t");
        EventKey a = g.send(3, 1, MA, "t");
        EventKey b = g.send(3, 1, MB, "t");
        if (read == null) {
            g.bottom(1, after);
        } else {
            g.recvNonBlocking(1, read == MA ? a : b, after);
        }
        return g;
    }

    private static final EventKey SEND_A = new EventKey(3, 0);
    private static final EventKey SEND_B = new EventKey(3, 1);
    private static final EventKey RECV = new EventKey(1, 0);

    @Test
    void setRfMakesAfterOfTheReceiveUnknownAndKeepsTheOthers() {
        KeyGraph g = receiving(ASYN, MA, "one");
        g.setRf(RECV, SEND_B);
        assertTrue(g.keyIsUnknown(RECV, DECLARED));
        g.after(RECV, NONE);
        assertEquals(receiving(ASYN, MB, NONE).fullKey(DECLARED), g.fullKey(DECLARED));
    }

    @Test
    void setBottomMakesAfterOfTheReceiveUnknownAndKeepsTheOthers() {
        KeyGraph g = receiving(ASYN, MA, "one");
        g.setBottom(RECV);
        assertTrue(g.keyIsUnknown(RECV, DECLARED));
        g.after(RECV, NONE);
        assertEquals(receiving(ASYN, null, NONE).fullKey(DECLARED), g.fullKey(DECLARED));
    }

    @Test
    void setRfDropsTheCachedKey() {
        for (KeyMode mode : KeyMode.values()) {
            KeyGraph g = receiving(ASYN, MA, NONE);
            Object old = g.key(RECV, mode);
            g.setRf(RECV, SEND_B);
            g.after(RECV, NONE);
            assertNotEquals(old, g.key(RECV, mode));
            assertEquals(receiving(ASYN, MB, NONE).key(RECV, mode), g.key(RECV, mode));
        }
    }

    @Test
    void setBottomDropsTheCachedKey() {
        for (KeyMode mode : KeyMode.values()) {
            KeyGraph g = receiving(ASYN, MA, NONE);
            Object old = g.key(RECV, mode);
            g.setBottom(RECV);
            g.after(RECV, NONE);
            assertNotEquals(old, g.key(RECV, mode));
            assertEquals(receiving(ASYN, null, NONE).key(RECV, mode), g.key(RECV, mode));
        }
    }

    @Test
    void setRfOnACopyLeavesTheOriginal() {
        KeyGraph g = receiving(ASYN, MA, "one");
        Object old = g.key(RECV, DECLARED);
        KeyGraph c = g.copy();
        c.setRf(RECV, SEND_B);
        assertEquals(old, g.key(RECV, DECLARED));
        assertEquals(receiving(ASYN, MA, "one").fullKey(DECLARED), g.fullKey(DECLARED));
    }

    /** The field {@code Node.prefixKey} of the specification (3.2): kept by copy, cleared at the receive only. */
    @Test
    void cacheFieldIsClearedAtTheReceiveOnly() {
        KeyGraph g = receiving(ASYN, MA, NONE);
        g.key(RECV, DECLARED);
        g.key(SEND_A, DECLARED);
        Object ofSend = g.graph().node(SEND_A).prefixKey;
        assertNotNull(ofSend);
        assertNotNull(g.graph().node(RECV).prefixKey);
        KeyGraph c = g.copy();
        assertSame(ofSend, c.graph().node(SEND_A).prefixKey);
        assertNotNull(c.graph().node(RECV).prefixKey);
        c.setRf(RECV, SEND_B);
        assertNull(c.graph().node(RECV).prefixKey);
        assertSame(ofSend, c.graph().node(SEND_A).prefixKey);
        assertNotNull(g.graph().node(RECV).prefixKey);
    }

    /** One graph asked in both modes: {@code KeyMode} is an argument of every call, so the cache must not mix them. */
    @Test
    void theModesDoNotShareAKey() {
        KeyGraph g = one("d");
        EventKey c = g.choose(1, 1, 0, "d");
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(c, RAW));
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(c, DECLARED));
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(c, RAW));
    }

    // ---- a function of [e]

    /**
     * r = the receive of task 3 from task 1. In the second graph task 2 comes first (other thread slots), all
     * processes go on after [r] and declare other states, one of them unknown, and the initial states are given in
     * another order.
     */
    @Test
    void eventsOutsideThePrefixDoNotCount() {
        for (CommunicationModel model : List.of(ASYN, P2P)) {
            for (KeyMode mode : KeyMode.values()) {
                KeyGraph g = new KeyGraph(model).initial(1, "d").initial(2, "e").initial(3, "s");
                EventKey r = g.recv(3, g.send(1, 3, MA, "sent"), NONE);

                KeyGraph h = new KeyGraph(model).initial(3, "s").initial(2, "e").initial(1, "d");
                h.choose(2, 2, 1, "later");
                EventKey toThree = h.send(2, 3, MB, "later2");
                EventKey r2 = h.recv(3, h.send(1, 3, MA, "sent"), NONE);
                h.send(1, 2, MB, "later3");
                h.recv(3, toThree, "later4");
                h.choose(1, 1, 0, UNKNOWN);

                assertEquals(r, r2);
                assertEquals(g.key(r, mode), h.key(r, mode));
                assertEquals(g.key(r, mode).hashCode(), h.key(r, mode).hashCode());
                assertEquals(g.verdict(r, mode), h.verdict(r, mode));
            }
        }
    }

    /** The verdict of the first choice is the same before and after its process goes on. */
    @Test
    void theVerdictDoesNotChangeWhenTheGraphGrows() {
        KeyGraph g = one("d").initial(2, "s");
        EventKey c = g.choose(1, 1, 0, "d");
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(c, DECLARED));
        g.choose(2, 1, 0, "other");
        g.choose(1, 1, 0, "other");
        assertEquals(KeyGraph.Verdict.CUTOFF, g.verdict(c, DECLARED));
        KeyGraph late = one("d").initial(2, "s");
        late.choose(1, 1, 0, "d");
        late.choose(2, 1, 0, "other");
        late.choose(1, 1, 0, "other");
        assertEquals(KeyGraph.Verdict.CUTOFF, late.verdict(c, DECLARED));
    }

    // ---- consumption of a segment. Added after the implementation was read; the values are those of DESIGN-A.md 2.2

    private static final Declaration X = Declaration.of(ValueKey.of("x"));
    private static final Declaration Y = Declaration.of(ValueKey.of("y"));

    /** A graph of one process with two choices whose metadata is unknown. */
    private static Graph twoChoices() {
        KeyGraph g = one(UNKNOWN);
        g.choose(1, 1, 0, UNKNOWN);
        g.choose(1, 1, 0, UNKNOWN);
        return g.graph();
    }

    /** The declaration of the initial segment is removed when consumed: the next segment, without one, has none. */
    @Test
    void consumedDeclarationIsRemoved() {
        Graph g = twoChoices();
        SegmentDeclarations s = new SegmentDeclarations();
        s.declare(1, "x");
        assertTrue(s.complete(g, 1, 0));
        assertTrue(s.complete(g, 1, 1));
        assertEquals(X, g.initial(1));
        assertSame(Declaration.NONE, g.node(new EventKey(1, 0)).after);
        assertSame(Declaration.UNKNOWN, g.node(new EventKey(1, 1)).after);
    }

    @Test
    void lastDeclarationOfASegmentWins() {
        Graph g = twoChoices();
        SegmentDeclarations s = new SegmentDeclarations();
        s.declare(1, "x");
        s.declare(1, "y");
        assertTrue(s.complete(g, 1, 1));
        assertEquals(Y, g.node(new EventKey(1, 0)).after);
        assertSame(Declaration.UNKNOWN, g.initial(1));
    }

    /** Replay: the same result is accepted, another one (also none) is drift, and the stored one stays. */
    @Test
    void replayComparesAndNeverOverwrites() {
        Graph g = twoChoices();
        SegmentDeclarations s = new SegmentDeclarations();
        s.declare(1, "x");
        assertTrue(s.complete(g, 1, 1));
        s.declare(1, "x");
        assertTrue(s.complete(g, 1, 1));
        s.declare(1, "y");
        assertFalse(s.complete(g, 1, 1));
        assertFalse(s.complete(g, 1, 1));
        assertEquals(X, g.node(new EventKey(1, 0)).after);
    }

    @Test
    void replayComparesTheInitialSegmentToo() {
        Graph g = twoChoices();
        SegmentDeclarations s = new SegmentDeclarations();
        s.declare(1, "x");
        assertTrue(s.complete(g, 1, 0));
        s.declare(1, "x");
        assertTrue(s.complete(g, 1, 0));
        s.declare(1, "y");
        assertFalse(s.complete(g, 1, 0));
        assertFalse(s.complete(g, 1, 0));
        assertEquals(X, g.initial(1));
    }
}
