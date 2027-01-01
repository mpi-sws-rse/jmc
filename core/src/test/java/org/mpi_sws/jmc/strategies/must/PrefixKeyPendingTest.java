package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.KeyGraph.NONE;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.List;

/**
 * The pending part of a key ({@code DESIGN-A.md} 3.1, {@code T0.md} section 8) and what a key distinguishes. Expected
 * values derived from the specification before the implementation was read.
 *
 * <p>The method for pending messages: the senders declare {@code d} at the start and after every send, so under
 * DECLARED their process key is {@code (d, empty)} whatever they sent, and two keys differ only by the pending
 * messages.
 *
 * <p>Expected: a send whose reader is outside the cut is pending in the cut; a send read inside it is not; a sender
 * without pending messages is as one that sent nothing. asyn: the multiset of (destination, value), without the
 * sender, so orders and senders do not matter and multiplicities do. p2p: one sequence per sender over all
 * destinations, so {@code [(A,a),(B,b)]} and {@code [(B,b),(A,a)]} differ though each channel holds the same.
 *
 * <p>Equality of keys: by anchor and answers, values as {@code ValueKey} sees them. Actions are not compared: two
 * keys with equal anchors, answers and pending messages are equal also if the actions differ (mode of a receive,
 * number of options); {@code sameActions} is then false, the declaration is contradicted, and {@code isCutoff}
 * reports it (INCONSISTENT) and gives no answer.
 *
 * <p>Mutants killed: pending omitted ({@code pendingMessagesAreInTheKey}); reader outside the cut treated as read
 * ({@code sendReadOutsideTheCutIsPending}); sends read inside kept pending ({@code
 * sendReadInsideTheCutIsNotPending}); per channel for per sender ({@code p2pOrderIsPerSenderNotPerChannel}); set for
 * multiset ({@code asynMultiplicityCounts}); concurrent events compared ({@code
 * equalValueOfAConcurrentEventIsNoWitness}).
 */
class PrefixKeyPendingTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final KeyMode DECLARED = KeyMode.DECLARED;
    private static final KeyMode RAW = KeyMode.RAW;
    private static final long A = 3;
    private static final long B = 4;

    record State(String name, Object value) {}

    private static KeyGraph.Msg msg(Object v) {
        return new KeyGraph.Msg("m", v);
    }

    /** Senders 1 and 2, receivers A and B, each with initial state d. */
    private static KeyGraph graph(CommunicationModel model) {
        return new KeyGraph(model).initial(1, "d").initial(2, "d").initial(A, "d").initial(B, "d");
    }

    private static void assertSameKey(Object a, Object b) {
        assertEquals(a, b);
        assertEquals(b, a);
        assertEquals(a.hashCode(), b.hashCode(), "equal keys have equal hash codes");
    }

    private static void assertDifferent(Object a, Object b) {
        assertNotEquals(a, b);
        assertNotEquals(b, a);
    }

    // ---- pending

    @Test
    void pendingMessagesAreInTheKey() {
        for (CommunicationModel m : List.of(ASYN, P2P)) {
            KeyGraph g = graph(m);
            g.send(1, A, msg("a"), "d");
            assertDifferent(g.fullKey(DECLARED), graph(m).fullKey(DECLARED));
            KeyGraph other = graph(m);
            other.send(1, A, msg("b"), "d");
            assertDifferent(g.fullKey(DECLARED), other.fullKey(DECLARED));
        }
    }

    @Test
    void sendReadOutsideTheCutIsPending() {
        for (CommunicationModel m : List.of(ASYN, P2P)) {
            for (KeyMode mode : KeyMode.values()) {
                KeyGraph read = graph(m);
                EventKey s = read.send(1, A, msg("a"), "d");
                read.recv(A, s, "d");
                KeyGraph unread = graph(m);
                EventKey s2 = unread.send(1, A, msg("a"), "d");
                assertSameKey(read.key(s, mode), unread.key(s2, mode));
                assertDifferent(read.key(s, mode), read.fullKey(mode));
            }
        }
    }

    @Test
    void sendReadInsideTheCutIsNotPending() {
        for (CommunicationModel m : List.of(ASYN, P2P)) {
            KeyGraph g = graph(m);
            EventKey r = g.recv(A, g.send(1, A, msg("a"), "d"), "d");
            assertSameKey(g.key(r, DECLARED), graph(m).fullKey(DECLARED));
        }
    }

    @Test
    void asynOrderDoesNotCount() {
        assertSameKey(twoSends(ASYN, A, "a", A, "b"), twoSends(ASYN, A, "b", A, "a"));
        assertSameKey(twoSends(ASYN, A, "a", B, "b"), twoSends(ASYN, B, "b", A, "a"));
    }

    @Test
    void asynMultiplicityCounts() {
        KeyGraph one = graph(ASYN);
        one.send(1, A, msg("a"), "d");
        assertDifferent(twoSends(ASYN, A, "a", A, "a"), one.fullKey(DECLARED));
    }

    @Test
    void destinationCounts() {
        for (CommunicationModel m : List.of(ASYN, P2P)) {
            assertDifferent(twoSends(m, A, "a", B, "b"), twoSends(m, B, "a", A, "b"));
        }
    }

    @Test
    void p2pOrderOnOneChannelCounts() {
        assertDifferent(twoSends(P2P, A, "a", A, "b"), twoSends(P2P, A, "b", A, "a"));
    }

    @Test
    void p2pOrderIsPerSenderNotPerChannel() {
        assertDifferent(twoSends(P2P, A, "a", B, "b"), twoSends(P2P, B, "b", A, "a"));
        assertSameKey(twoSends(P2P, A, "a", B, "b"), twoSends(P2P, A, "a", B, "b"));
    }

    private static Object twoSends(CommunicationModel m, long dst1, String v1, long dst2, String v2) {
        KeyGraph g = graph(m);
        g.send(1, dst1, msg(v1), "d");
        g.send(1, dst2, msg(v2), "d");
        return g.fullKey(DECLARED);
    }

    /** Sender 1 sends a and sender 2 sends b, or the reverse: one multiset, but other sequences per sender. */
    @Test
    void senderCountsUnderP2pOnly() {
        assertSameKey(oneSendEach(ASYN, "a", "b"), oneSendEach(ASYN, "b", "a"));
        assertDifferent(oneSendEach(P2P, "a", "b"), oneSendEach(P2P, "b", "a"));
    }

    private static Object oneSendEach(CommunicationModel m, String of1, String of2) {
        KeyGraph g = graph(m);
        g.send(1, A, msg(of1), "d");
        g.send(2, A, msg(of2), "d");
        return g.fullKey(DECLARED);
    }

    /** The insertion order of sends of different senders is no part of a key, under p2p either. */
    @Test
    void insertionOrderOfTwoSendersDoesNotCount() {
        for (CommunicationModel m : List.of(ASYN, P2P)) {
            KeyGraph g = graph(m);
            g.send(2, A, msg("b"), "d");
            g.send(1, A, msg("a"), "d");
            assertSameKey(g.fullKey(DECLARED), oneSendEach(m, "a", "b"));
        }
    }

    /** Sends a, b, a with the first read: the rest is the sequence b, a. */
    @Test
    void p2pRestOfAPartlyReadSequence() {
        KeyGraph g = graph(P2P);
        EventKey first = g.send(1, A, msg("a"), "d");
        g.send(1, A, msg("b"), "d");
        g.send(1, A, msg("a"), "d");
        g.recv(A, first, "d");
        assertSameKey(g.fullKey(DECLARED), twoSends(P2P, A, "b", A, "a"));
        assertDifferent(g.fullKey(DECLARED), twoSends(P2P, A, "a", A, "b"));
    }

    /**
     * asyn, tasks 1 and 2 each send x to A and declare d again. [e1] and [e2] have the value (all at d; {x}), which
     * is not that of the empty graph. They are concurrent, so neither is a cutoff.
     */
    @Test
    void equalValueOfAConcurrentEventIsNoWitness() {
        KeyGraph g = graph(ASYN);
        EventKey e1 = g.send(1, A, msg("x"), "d");
        EventKey e2 = g.send(2, A, msg("x"), "d");
        assertSameKey(g.key(e1, DECLARED), g.key(e2, DECLARED));
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(e1, DECLARED));
        assertEquals(KeyGraph.Verdict.NOT, g.verdict(e2, DECLARED));
    }

    // ---- what a key distinguishes

    /** The DECLARED key of one process that made a choice and then declared {@code state}. */
    private static Object declaring(Object state) {
        KeyGraph g = new KeyGraph(ASYN).initial(1, NONE);
        g.choose(1, 1, 0, state);
        return g.fullKey(DECLARED);
    }

    @Test
    void nullStateIsADeclaration() {
        assertSameKey(declaring(null), declaring(null));
        assertDifferent(declaring(null), declaring(NONE));
        assertDifferent(declaring(null), declaring("null"));
    }

    @Test
    void recordStatesAreComparedByValue() {
        assertSameKey(declaring(new State("n", 1)), declaring(new State("n", 1)));
        assertDifferent(declaring(new State("n", 1)), declaring(new State("n", 2)));
        assertDifferent(declaring(new State("n", null)), declaring(new State(null, "n")));
    }

    @Test
    void rolesInStatesCount() {
        assertDifferent(declaring(Tid.of(5, "x")), declaring(Tid.of(5, "y")));
        assertDifferent(declaring(new State("n", Tid.of(5, "x"))), declaring(new State("n", Tid.of(5))));
        assertSameKey(declaring(Tid.of(5, "x")), declaring(Tid.of(5, "x")));
    }

    @Test
    void rolesInPendingMessagesCount() {
        for (CommunicationModel m : List.of(ASYN, P2P)) {
            KeyGraph x = graph(m);
            x.send(1, A, msg(Tid.of(5, "x")), "d");
            KeyGraph y = graph(m);
            y.send(1, A, msg(Tid.of(5, "y")), "d");
            assertDifferent(x.fullKey(DECLARED), y.fullKey(DECLARED));
        }
    }

    /** The sender is back at d and nothing is pending: the keys differ only by the answer of the receive. */
    @Test
    void rolesInReceivedMessagesCount() {
        assertDifferent(received(msg(Tid.of(5, "x")), true), received(msg(Tid.of(5, "y")), true));
        assertSameKey(received(msg(Tid.of(5, "x")), true), received(msg(Tid.of(5, "x")), true));
    }

    private static PrefixKey received(KeyGraph.Msg v, boolean blocking) {
        KeyGraph g = graph(ASYN);
        EventKey s = g.send(1, A, v, "d");
        if (blocking) {
            g.recv(A, s, NONE);
        } else {
            g.recvNonBlocking(A, s, NONE);
        }
        return g.fullKey(DECLARED);
    }

    @Test
    void bottomIsNotAMessage() {
        KeyGraph g = graph(ASYN);
        g.bottom(A, NONE);
        assertDifferent(g.fullKey(DECLARED), received(msg("⊥"), false));
        assertDifferent(g.fullKey(DECLARED), received(msg(null), false));
    }

    /** Equal anchors and answers, different modes: equal keys whose actions differ ({@code DESIGN-A.md} 3.1). */
    @Test
    void receiveModeIsInTheActionsNotInTheEquality() {
        PrefixKey blocking = received(msg("a"), true);
        PrefixKey nonBlocking = received(msg("a"), false);
        assertSameKey(blocking, nonBlocking);
        assertFalse(blocking.sameActions(nonBlocking));
        assertFalse(nonBlocking.sameActions(blocking));
        assertTrue(blocking.sameActions(received(msg("a"), true)));
    }

    @Test
    void choiceValuesCount() {
        for (KeyMode mode : KeyMode.values()) {
            KeyGraph zero = new KeyGraph(ASYN).initial(1, "d");
            zero.choose(1, 2, 0, NONE);
            KeyGraph one = new KeyGraph(ASYN).initial(1, "d");
            one.choose(1, 2, 1, NONE);
            assertDifferent(zero.fullKey(mode), one.fullKey(mode));
        }
    }

    @Test
    void guardsDoNotCount() {
        KeyGraph g = graph(ASYN);
        g.recvGuarded(A, g.send(1, A, msg("a"), "d"), m -> m instanceof KeyGraph.Msg, NONE);
        KeyGraph h = graph(ASYN);
        h.recvGuarded(A, h.send(1, A, msg("a"), "d"), m -> true, NONE);
        assertSameKey(g.fullKey(DECLARED), h.fullKey(DECLARED));
    }

    /** The anchor of a process without a declaration is not a value a program can declare. */
    @Test
    void startAnchorIsNotAState() {
        KeyGraph none = new KeyGraph(ASYN).initial(1, NONE);
        KeyGraph start = new KeyGraph(ASYN).initial(1, "start");
        none.choose(1, 1, 0, NONE);
        start.choose(1, 1, 0, NONE);
        assertDifferent(none.fullKey(RAW), start.fullKey(RAW));
        assertDifferent(none.fullKey(DECLARED), start.fullKey(DECLARED));
    }

    @Test
    void processKeysBelongToTheirProcess() {
        KeyGraph g = new KeyGraph(ASYN).initial(1, "x").initial(2, "y");
        KeyGraph h = new KeyGraph(ASYN).initial(1, "y").initial(2, "x");
        assertDifferent(g.fullKey(DECLARED), h.fullKey(DECLARED));
    }

    /**
     * One process declares d, chooses 0 of 2, declares d, chooses 0 of 3: equal anchors and answers, different
     * actions. This contradicts the declaration; {@code isCutoff} must report it, neither yes nor no.
     */
    @Test
    void sameAnchorAndAnswersWithAnotherActionIsReported() {
        KeyGraph g = new KeyGraph(ASYN).initial(1, "d");
        g.choose(1, 2, 0, "d");
        EventKey e = g.choose(1, 3, 0, NONE);
        assertEquals(KeyGraph.Verdict.INCONSISTENT, g.verdict(e, RAW));
    }

    /**
     * Added after the implementation was read; the value is that of {@code DESIGN-A.md} 3.1. Task 1 reads x twice
     * from task 2, blocking and then non-blocking, from the same declared state: equal anchors and answers, different
     * modes.
     */
    @Test
    void receiveOfAnotherModeIsReported() {
        KeyGraph g = new KeyGraph(ASYN).initial(1, "d").initial(2, "t");
        g.recv(1, g.send(2, 1, msg("x"), "t"), "d");
        EventKey e = g.recvNonBlocking(1, g.send(2, 1, msg("x"), "t"), NONE);
        assertEquals(KeyGraph.Verdict.INCONSISTENT, g.verdict(e, RAW));
    }
}
