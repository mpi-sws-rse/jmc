package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Must's delivery options and revisit tie with shared memory, asserted directly on graphs built by hand (stable ids
 * 2, 3, 4 for threads 0, 1, 2). The witnesses check whole explorations, where the consistency check can mask a
 * weakened delivery rule; these check the rules themselves.
 */
class MemoryDeliveryTest {

    record V(int v) implements MpMessage {}

    private static final Predicate<MpMessage> ANY = m -> true;

    @SuppressWarnings("unchecked")
    private static List<EventKey> deliverable(Graph g, long task, CommunicationModel model, Set<EventKey> within)
            throws ReflectiveOperationException {
        Method m = MustStrategy.class.getDeclaredMethod("deliverable", Graph.class, long.class,
                CommunicationModel.class, Predicate.class, Set.class);
        m.setAccessible(true);
        return (List<EventKey>) m.invoke(null, g, task, model, ANY, within);
    }

    /**
     * PW5R at the point where the receiver runs: thread 0 has sent 1 to thread 2 and written x := 1; thread 1 has
     * read x (from thread 0's write if {@code readsOne}, else the initial value) and sent 2 to thread 2.
     */
    private static Graph pw5r(CommunicationModel m, boolean readsOne) {
        Graph g = new Graph();
        g.append(2, new MpLabel.Send(m, Tid.of(4), new V(1)), null);
        Graph.Node w = g.append(2, new MpLabel.Write("x", MpLabel.Write.render(1)), null);
        g.placeCo(w.key, 0);
        Graph.Node r = g.append(3, new MpLabel.Read("x"), null);
        if (readsOne) {
            g.setMrf(r.key, w.key);
        } else {
            g.setInit(r.key);
        }
        g.append(3, new MpLabel.Send(m, Tid.of(4), new V(2)), null);
        return g;
    }

    private static final EventKey S0 = new EventKey(2, 0);
    private static final EventKey S1 = new EventKey(3, 1);

    /** Reading 1 puts thread 0's send porf-before thread 1's: cd offers only the first, p2p and asyn both. */
    @Test
    void readOfOne_cdOffersOnlyTheEarlierSend() throws Exception {
        assertEquals(List.of(S0), deliverable(pw5r(CommunicationModel.CD, true), 4, CommunicationModel.CD, null));
        assertEquals(List.of(S0, S1), deliverable(pw5r(CommunicationModel.P2P, true), 4, CommunicationModel.P2P, null));
        assertEquals(List.of(S0, S1),
                deliverable(pw5r(CommunicationModel.ASYN, true), 4, CommunicationModel.ASYN, null));
    }

    /** Reading the initial value orders nothing: cd offers both sends. */
    @Test
    void readOfInit_cdOffersBothSends() throws Exception {
        assertEquals(List.of(S0, S1), deliverable(pw5r(CommunicationModel.CD, false), 4, CommunicationModel.CD, null));
    }

    /**
     * A restricted context (the candidates and readers counted within a previous set, as in the revisit condition):
     * the order through the read still holds although the read and the write are outside the set, since porf is
     * taken from the whole graph's clocks.
     */
    @Test
    void restrictedContext_keepsTheOrderThroughMemory() throws Exception {
        Set<EventKey> within = Set.of(S0, S1);
        assertEquals(List.of(S0), deliverable(pw5r(CommunicationModel.CD, true), 4, CommunicationModel.CD, within));
        assertEquals(List.of(S0, S1),
                deliverable(pw5r(CommunicationModel.P2P, true), 4, CommunicationModel.P2P, within));
    }

    /** The missing-write example below: the graph, and the revisiting second send last. */
    private static Graph missingWrite(boolean revisited) {
        Graph g = new Graph();
        Graph.Node rd = g.append(2, new MpLabel.Read("x"), null);
        Graph.Node s0 = g.append(4, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(3), new V(1)), null);
        Graph.Node rc = g.append(3, new MpLabel.Recv(CommunicationModel.ASYN, true), ANY);
        g.setRf(rc.key, s0.key);
        Graph.Node w = g.append(3, new MpLabel.Write("x", MpLabel.Write.render(1)), null);
        g.placeCo(w.key, 0);
        if (revisited) {
            g.setMrf(rd.key, w.key);
        } else {
            g.setInit(rd.key);
        }
        g.append(4, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(3), new V(2)), null);
        return g;
    }

    private static Set<EventKey> previous(Graph g, Graph.Node e, Graph.Node s) {
        Set<EventKey> previous = new HashSet<>();
        for (Graph.Node x : g.nodesByStamp()) {
            if (x.stamp <= e.stamp || s.inPrefix(x.key)) {
                previous.add(x.key);
            }
        }
        return previous;
    }

    private static final EventKey RD = new EventKey(2, 0);
    private static final EventKey RC = new EventKey(3, 0);
    private static final EventKey FIRST = new EventKey(4, 0);
    private static final EventKey SECOND = new EventKey(4, 1);

    /**
     * The revisit tie when the previous events hold a read whose write was inserted later: {@code T0: read x ‖ T1:
     * recv; x := 1 ‖ T2: send(T1, 1); send(T1, 2)}, inserted as read, first send, receive (reading it), write (which
     * revisited the read), second send. When the second send considers the receive, the previous events are those
     * up to the receive and the second send's prefix; the read's write is not among them, so their graph is not
     * well formed and no send is the tie (the least deliverable send, unfiltered, would be the first send). With the
     * read reading the initial value the previous events are closed and the tie is the first send.
     */
    @Test
    void revisitTie_noTieWhenAPreviousReadsSourceIsOutside() {
        for (boolean revisited : new boolean[] {true, false}) {
            Graph g = missingWrite(revisited);
            Graph.Node rc = g.node(RC);
            EventKey tie = MustStrategy.consistentTie(g, rc, previous(g, rc, g.node(SECOND)), List.of(FIRST));
            if (revisited) {
                assertNull(tie, "a previous read's write is outside the previous events");
            } else {
                assertEquals(FIRST, tie);
            }
        }
    }

    /**
     * The revisit condition itself (not only the tie) on the same graphs, under shared memory: with the read's write
     * outside the previous events the receive does not meet it (no tie), in the closed variant it does (it reads the
     * tie, the first send).
     */
    @Test
    void revisitCondition_followsTheConsistentTie() throws Exception {
        String old = System.getProperty("jmc.must.memory");
        System.setProperty("jmc.must.memory", "true");
        try {
            for (boolean revisited : new boolean[] {true, false}) {
                MustStrategy m = new MustStrategy(1L, "build/test-results/memory-delivery");
                Graph g = missingWrite(revisited);
                Field f = MustStrategy.class.getDeclaredField("graph");
                f.setAccessible(true);
                f.set(m, g);
                Method rc = MustStrategy.class.getDeclaredMethod("revisitCondition", Graph.Node.class,
                        Graph.Node.class);
                rc.setAccessible(true);
                boolean holds = (Boolean) rc.invoke(m, g.node(RC), g.node(SECOND));
                if (revisited) {
                    assertFalse(holds, "no tie among the previous events");
                } else {
                    assertTrue(holds, "the receive reads the tie");
                }
            }
        } finally {
            if (old == null) {
                System.clearProperty("jmc.must.memory");
            } else {
                System.setProperty("jmc.must.memory", old);
            }
        }
    }

    /**
     * The tie when the receive's own source was moved by an earlier revisit and has a later stamp: {@code T0: read x;
     * recv ‖ A ‖ B ‖ C}, each of A, B, C sending to T0. The receive first read A, then B revisited it (the receive
     * keeps its stamp, B's is later). When C considers the receive, the previous events are the read, A and the
     * receive; B is not among them, so the receive's source is no option and there is no tie, and the restriction is
     * not attempted (its contract, checked under {@code -Djmc.must.checkPrefixes=true}, would refuse a receive whose
     * prefix runs through B).
     */
    @Test
    void revisitTie_noTieWhenTheReceivesSourceIsOutside() {
        Graph g = new Graph();
        Graph.Node rd = g.append(2, new MpLabel.Read("x"), null);
        g.setInit(rd.key);
        Graph.Node a = g.append(3, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(2), new V(1)), null);
        Graph.Node rc = g.append(2, new MpLabel.Recv(CommunicationModel.ASYN, true), ANY);
        g.setRf(rc.key, a.key);
        Graph.Node b = g.append(4, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(2), new V(2)), null);
        g.setRf(rc.key, b.key);
        Graph.Node c = g.append(5, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(2), new V(3)), null);
        Set<EventKey> previous = previous(g, g.node(rc.key), c);
        assertEquals(Set.of(rd.key, a.key, rc.key), previous);
        assertNull(MustStrategy.consistentTie(g, g.node(rc.key), previous, List.of(a.key)));
    }
}
