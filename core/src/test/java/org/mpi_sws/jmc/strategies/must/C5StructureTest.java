package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * A blocking receive marked bottom has no key (DESIGN-A.md 4.8 (10): {@code PrefixKey.checkEvents}), wherever it stands
 * in the prefix; a non-blocking one has. The replay side, with the verdict ENGINE, is {@code tamper/guided-bottom}.
 *
 * <p>Mutant killed: {@code checkEvents} accepts the bottom, or tests only the last event or the suffix.
 */
class C5StructureTest {

    private static final Declaration D = Declaration.of(ValueKey.of("d"));

    /** Three events of task 1, with an anchor at the second; a non-blocking or blocking ⊥ at one place. */
    private static Graph graph(CommunicationModel model, int at, boolean blocking) {
        Graph g = new Graph();
        g.setInitial(1, D);
        for (int i = 0; i < 3; i++) {
            Graph.Node n;
            if (i == at) {
                n = g.append(1, new MpLabel.Recv(model, blocking), m -> true);
                g.setBottom(n.key);
            } else {
                n = g.append(1, new MpLabel.Nondet(2, 0), null);
            }
            g.setAfter(n.key, i == 1 ? D : Declaration.NONE);
        }
        return g;
    }

    @Test
    void blockingReceiveMarkedBottomHasNoKey() {
        for (CommunicationModel model : List.of(CommunicationModel.ASYN, CommunicationModel.P2P)) {
            for (int at = 0; at < 3; at++) {
                Graph g = graph(model, at, true);
                Graph.Node last = g.task(1).get(2);
                for (KeyMode mode : KeyMode.values()) {
                    String where = model + " " + at + " " + mode;
                    assertThrows(IllegalArgumentException.class, () -> PrefixKey.of(g, Graph.cutOf(last), mode), where);
                    assertThrows(IllegalArgumentException.class, () -> PrefixKey.of(g, last, mode), where);
                    assertThrows(IllegalArgumentException.class, () -> PrefixKey.isCutoff(g, last, mode), where);
                }
            }
        }
    }

    @Test
    void nonBlockingReceiveOfBottomHasAKey() {
        for (int at = 0; at < 3; at++) {
            Graph g = graph(CommunicationModel.ASYN, at, false);
            for (KeyMode mode : KeyMode.values()) {
                assertFalse(PrefixKey.of(g, g.task(1).get(2), mode).isUnknown());
            }
        }
    }

    // ---------------------------------------------------------------- PrefixKey.validate, PrefixKey.test

    /** A message that reports every use of its methods. */
    private record Watched(int n) implements MpMessage {
        private static int calls;

        @Override
        public boolean equals(Object o) {
            calls++;
            return o instanceof Watched w && w.n == n;
        }

        @Override
        public int hashCode() {
            calls++;
            return n;
        }
    }

    private static final EventKey CHOICE = new EventKey(2, 0);
    private static final EventKey AFTER_THE_CUT = new EventKey(2, 2);

    /** Task 1 receives; task 2 has a choice, the send that is read, and one more send that is not in the prefix. */
    private static Graph.Node receive(Graph g, boolean blocking) {
        g.setInitial(1, Declaration.NONE);
        g.setInitial(2, Declaration.NONE);
        g.setInitial(3, Declaration.NONE);
        g.append(2, new MpLabel.Nondet(2, 0), null);
        Graph.Node s = g.append(2, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(1), new Watched(1)), null);
        Graph.Node r = g.append(1, new MpLabel.Recv(CommunicationModel.ASYN, blocking), m -> {
            throw new AssertionError("a guard was tested");
        });
        g.setRf(r.key, s.key);
        g.append(2, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(1), new Watched(2)), null);
        for (Graph.Node n : g.nodesByStamp()) {
            g.setAfter(n.key, Declaration.NONE);
        }
        return r;
    }

    /** The damage is found by {@code validate} alone, which calls nothing of the program. */
    private static void assertInvalid(Class<? extends Throwable> kind, boolean blocking,
                                      BiConsumer<Graph, Graph.Node> damage) {
        Graph g = new Graph();
        Graph.Node r = receive(g, blocking);
        Watched.calls = 0;
        assertDoesNotThrow(() -> PrefixKey.validate(g, r));
        damage.accept(g, r);
        assertThrows(kind, () -> PrefixKey.validate(g, r));
        assertEquals(0, Watched.calls, "calls of the program");
    }

    private static void assertDefect(boolean blocking, BiConsumer<Graph, Graph.Node> damage) {
        assertInvalid(IllegalArgumentException.class, blocking, damage);
    }

    // In the next three the map of readers and the clock keep their old values, so other checks reject the graph too.
    // The check of the source alone: sourceCheckAlone, sourceOutsideTheCutAlone.

    @Test
    void validateRejectsAnAbsentSource() {
        assertDefect(true, (g, r) -> r.rf = new EventKey(2, 9));
        assertDefect(true, (g, r) -> r.rf = new EventKey(9, 0));
    }

    @Test
    void validateRejectsASourceThatIsNoSend() {
        assertDefect(true, (g, r) -> r.rf = CHOICE);
        assertDefect(false, (g, r) -> r.rf = r.key);
    }

    /** The clock is left as it was, so the set looks closed. */
    @Test
    void validateRejectsASourceOutsideTheCut() {
        assertDefect(true, (g, r) -> r.rf = AFTER_THE_CUT);
    }

    /**
     * Task 1 receives from {@code source}; task 2 has one event with this label. The map of readers names the receive,
     * all clocks are those of the predecessors, and all declarations are known. So only the source can be wrong.
     */
    private static Graph.Node reading(Graph g, MpLabel label, EventKey source) {
        for (long p = 1; p <= 3; p++) {
            g.setInitial(p, Declaration.NONE);
        }
        Graph.Node x = g.append(2, label, label instanceof MpLabel.Recv ? m -> true : null);
        if (x.isRecv()) {
            g.setBottom(x.key);
        }
        Graph.Node r = g.append(1, new MpLabel.Recv(CommunicationModel.ASYN, true), m -> true);
        r.rf = source;
        C5Adapter.readers(g).put(source, r.key);
        if (source.equals(x.key)) {
            setClock(r, 2, 0);
        }
        g.setAfter(x.key, Declaration.NONE);
        g.setAfter(r.key, Declaration.NONE);
        return r;
    }

    /** The kind of the source is the only defect; the text of the exception is not looked at. */
    @Test
    void sourceCheckAlone() {
        EventKey x = new EventKey(2, 0);
        MpLabel send = new MpLabel.Send(CommunicationModel.ASYN, Tid.of(1), new Watched(1));
        // The control: the same graph is right if the event is a send.
        Graph right = new Graph();
        Graph.Node reader = reading(right, send, x);
        assertDoesNotThrow(() -> PrefixKey.validate(right, reader));
        for (MpLabel noSend : List.of(new MpLabel.Nondet(2, 0), new MpLabel.Recv(CommunicationModel.ASYN, false))) {
            assertSourceRejected(noSend, x);
        }
        // No such event, of a process with events, of one without, and of no process.
        assertSourceRejected(send, new EventKey(2, 1));
        assertSourceRejected(send, new EventKey(3, 0));
        assertSourceRejected(send, new EventKey(9, 0));
    }

    private static void assertSourceRejected(MpLabel label, EventKey source) {
        Graph g = new Graph();
        Graph.Node r = reading(g, label, source);
        assertThrows(IllegalArgumentException.class, () -> PrefixKey.validate(g, r), label + " " + source);
    }

    /**
     * A source that is in the graph and not in the set. The set that {@code validate} makes from a right clock always
     * has the source, so with it a clock would be wrong too. The set is given here, and the graph has no defect.
     */
    @Test
    void sourceOutsideTheCutAlone() {
        Graph g = new Graph();
        Graph.Node r = receive(g, true);
        int[] cut = Graph.cutOf(r);
        assertNull(g.defect(cut));
        int[] without = cut.clone();
        without[r.slots.find(2)] = 0;
        assertNotNull(g.defect(without));
    }

    @Test
    void validateRejectsSourceAndBottom() {
        assertDefect(false, (g, r) -> r.bottom = true);
        assertDefect(true, (g, r) -> r.bottom = true);
    }

    /** The answer is the only defect: no send names the receive, and its clock is that of an event without source. */
    @Test
    void validateRejectsABlockingBottomAndAMissingAnswer() {
        assertDefect(true, (g, r) -> answerNothing(g, r, true));
        assertDefect(true, (g, r) -> answerNothing(g, r, false));
        assertDefect(false, (g, r) -> answerNothing(g, r, false));
        // The control: a non-blocking receive may read nothing.
        Graph g = new Graph();
        Graph.Node r = receive(g, false);
        answerNothing(g, r, true);
        assertDoesNotThrow(() -> PrefixKey.validate(g, r));
    }

    private static void answerNothing(Graph g, Graph.Node r, boolean bottom) {
        C5Adapter.readers(g).remove(r.rf);
        r.rf = null;
        r.bottom = bottom;
        r.clock = new int[0];
    }

    @Test
    void validateRejectsUnknownDeclarations() {
        Class<PrefixKey.UnknownKeyException> unknown = PrefixKey.UnknownKeyException.class;
        assertInvalid(unknown, true, (g, r) -> r.after = Declaration.UNKNOWN);
        assertInvalid(unknown, true, (g, r) -> g.node(r.rf).after = Declaration.UNKNOWN);
        assertInvalid(unknown, true, (g, r) -> C5Adapter.forgetInitial(g, 1));
        assertInvalid(unknown, true, (g, r) -> C5Adapter.forgetInitial(g, 2));
    }

    /** {@code validate} rejects the prefix of {@code e} for the reason with this text of {@code Graph.defect}. */
    private static void assertDefect(String word, EventKey e, BiConsumer<Graph, Graph.Node> damage) {
        Graph g = new Graph();
        Graph.Node r = receive(g, false);
        Watched.calls = 0;
        assertDoesNotThrow(() -> PrefixKey.validate(g, g.node(e)));
        damage.accept(g, r);
        String text = assertThrows(IllegalArgumentException.class, () -> PrefixKey.validate(g, g.node(e))).getMessage();
        assertTrue(text.contains(word), text);
        assertEquals(0, Watched.calls, "calls of the program");
    }

    private static final EventKey SEND = new EventKey(2, 1);
    private static final EventKey RECEIVE = new EventKey(1, 0);

    /** From the receive to the send: the send names no reader, or another one. */
    @Test
    void validateRejectsASourceWithAnotherReader() {
        assertDefect("another reader", RECEIVE, (g, r) -> C5Adapter.readers(g).remove(SEND));
        assertDefect("another reader", RECEIVE, (g, r) -> C5Adapter.readers(g).put(SEND, AFTER_THE_CUT));
    }

    /** From the send to the receive: the reader reads nothing, reads another send, or does not exist. */
    @Test
    void validateRejectsAReaderThatDoesNotRead() {
        assertDefect("names a reader", SEND, (g, r) -> {
            r.rf = null;
            r.bottom = true;
        });
        assertDefect("names a reader", SEND, (g, r) -> r.rf = AFTER_THE_CUT);
        assertDefect("names a reader", SEND, (g, r) -> C5Adapter.readers(g).put(SEND, new EventKey(9, 0)));
    }

    /** A spawn or join predecessor that is not in the set, or not in the graph; the clock is left as it was. */
    @Test
    void validateRejectsAMissingPredecessor() {
        assertDefect("is not in the set", RECEIVE, (g, r) -> C5Adapter.setPredecessors(r, Set.of(AFTER_THE_CUT)));
        assertDefect("is not in the set", RECEIVE, (g, r) -> C5Adapter.setPredecessors(r, Set.of(new EventKey(9, 0))));
        assertDefect("is not in the set", RECEIVE, (g, r) -> C5Adapter.setPredecessors(g.node(SEND),
                Set.of(AFTER_THE_CUT)));
    }

    /** Only a clock is wrong: too large, at a predecessor, or containing the event itself. */
    @Test
    void validateRejectsAWrongClock() {
        assertDefect("clock", RECEIVE, (g, r) -> setClock(r, 2, 2));
        assertDefect("clock", RECEIVE, (g, r) -> g.node(SEND).clock = new int[0]);
        assertDefect("clock", RECEIVE, (g, r) -> setClock(r, 1, 0));
        // Too small: the source is then outside the set too, so either check may reject it.
        assertDefect(false, (g, r) -> r.clock = new int[0]);
    }

    private static void setClock(Graph.Node n, long task, int index) {
        int slot = n.slots.find(task);
        int[] clock = new int[Math.max(n.clock.length, slot + 1)];
        Arrays.fill(clock, -1);
        System.arraycopy(n.clock, 0, clock, 0, n.clock.length);
        clock[slot] = index;
        n.clock = clock;
    }

    @Test
    void validateRejectsAnEventAtAnotherPosition() {
        assertDefect("position", SEND, (g, r) -> Collections.swap(C5Adapter.tasks(g, 2), 0, 1));
    }

    /** A process that is in the inventory, but has no event and no known initial declaration. */
    @Test
    void validateRejectsAnUnknownProcessWithoutEvents() {
        assertInvalid(PrefixKey.UnknownKeyException.class, true, (g, r) -> g.addProcess(4));
    }

    /** Equal states and answers, but a choice of 2 and one of 3: a value, and nothing is stored before the install. */
    @Test
    void inconsistentDeclarationIsAValue() {
        Graph g = new Graph();
        g.setInitial(1, D);
        Graph.Node first = g.append(1, new MpLabel.Nondet(2, 0), null);
        g.setAfter(first.key, D);
        Graph.Node second = g.append(1, new MpLabel.Nondet(3, 0), null);
        g.setAfter(second.key, Declaration.NONE);
        PrefixKey.CutoffTest t = assertDoesNotThrow(() -> PrefixKey.test(g, second, KeyMode.RAW));
        assertNotNull(t.inconsistent());
        assertFalse(t.cutoff());
        assertNull(first.prefixKey);
        assertNull(second.prefixKey);
        assertThrows(PrefixKey.InconsistentDeclarationException.class,
                () -> PrefixKey.isCutoff(g, second, KeyMode.RAW));
    }

    /** A test without that finding: no exception, and the keys are stored by {@code install} only. */
    @Test
    void keysAreStoredByInstallOnly() {
        Graph g = new Graph();
        g.setInitial(1, D);
        Graph.Node first = g.append(1, new MpLabel.Nondet(2, 0), null);
        g.setAfter(first.key, D);
        Graph.Node second = g.append(1, new MpLabel.Nondet(2, 0), null);
        g.setAfter(second.key, Declaration.NONE);
        PrefixKey.CutoffTest t = PrefixKey.test(g, second, KeyMode.RAW);
        assertNull(t.inconsistent());
        assertNull(second.prefixKey);
        t.install();
        assertNotNull(second.prefixKey);
    }
}
