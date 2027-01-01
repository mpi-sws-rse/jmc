package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.List;

/**
 * A key exists only for a set of sends, answered receives and choices of one model, asyn or p2p. Any other event of
 * the set is refused with {@code IllegalArgumentException} wherever it stands, also before the anchor, where it is in
 * no suffix, and never answered with a cutoff. An event outside the set does not matter. Expected values from the
 * documented contract of {@code PrefixKey.of} and {@code DESIGN-A.md} 3.1, for both key modes.
 *
 * <p>The graph: task 1 has three events, and declares d after the second. In both modes that is the anchor of the
 * whole graph. The refused event is the first (before the anchor), the second (at it) or the third (after it).
 *
 * <p>Mutants killed: only the suffix is checked (positions 0 and 1); labels other than sends and receives are skipped
 * in the scan of the set ({@code unsupportedLabels*}); an unanswered receive is accepted ({@code
 * unansweredReceiveIsRefused}); the check of the model removed ({@code *Model*}); the whole graph is checked instead
 * of the set ({@code eventOutsideTheSetDoesNotMatter}).
 */
class PrefixKeyValidationTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final Declaration D = Declaration.of(ValueKey.of("d"));
    private static final MpLabel CHOICE = new MpLabel.Nondet(2, 0);

    private static MpLabel send(CommunicationModel model) {
        return new MpLabel.Send(model, Tid.of(2), new KeyGraph.Msg("m", null));
    }

    private static Graph graph(MpLabel... labels) {
        Graph g = new Graph();
        g.setInitial(1, D);
        g.setInitial(2, Declaration.NONE);
        for (int i = 0; i < labels.length; i++) {
            Graph.Node n = g.append(1, labels[i], labels[i] instanceof MpLabel.Recv ? m -> true : null);
            g.setAfter(n.key, i == 1 ? D : Declaration.NONE);
        }
        return g;
    }

    private static void assertRefused(Graph g, long task) {
        List<Graph.Node> nodes = g.task(task);
        Graph.Node last = nodes.get(nodes.size() - 1);
        for (KeyMode mode : KeyMode.values()) {
            assertThrows(IllegalArgumentException.class, () -> PrefixKey.of(g, Graph.cutOf(last), mode));
            assertThrows(IllegalArgumentException.class, () -> PrefixKey.of(g, last, mode));
            assertThrows(IllegalArgumentException.class, () -> PrefixKey.isCutoff(g, last, mode));
        }
    }

    private static void refusedAtEveryPosition(MpLabel bad) {
        for (int at = 0; at < 3; at++) {
            MpLabel[] labels = {CHOICE, CHOICE, CHOICE};
            labels[at] = bad;
            assertRefused(graph(labels), 1);
        }
    }

    /** The graph without a refused event has keys: what is refused below is the event, not the set-up. */
    @Test
    void supportedEventsAreAccepted() {
        Graph g = graph(CHOICE, send(ASYN), CHOICE);
        Graph.Node last = g.node(new EventKey(1, 2));
        for (KeyMode mode : KeyMode.values()) {
            assertFalse(PrefixKey.of(g, last, mode).isUnknown());
            assertFalse(PrefixKey.isCutoff(g, last, mode));
        }
    }

    /** The reviewers' input: initial d, a write, d again. The key (d, empty) would be that of the empty graph. */
    @Test
    void writeBetweenEqualDeclarationsIsNoCutoff() {
        for (KeyMode mode : KeyMode.values()) {
            Graph g = new Graph();
            g.setInitial(1, D);
            Graph.Node w = g.append(1, new MpLabel.Write("x", "I:1"), null);
            g.setAfter(w.key, D);
            assertThrows(IllegalArgumentException.class, () -> PrefixKey.isCutoff(g, w, mode));
        }
    }

    @Test
    void unsupportedLabelsWrite() {
        refusedAtEveryPosition(new MpLabel.Write("x", "I:1"));
    }

    @Test
    void unsupportedLabelsRead() {
        refusedAtEveryPosition(new MpLabel.Read("x"));
    }

    @Test
    void unsupportedLabelsBlock() {
        refusedAtEveryPosition(new MpLabel.Block());
    }

    @Test
    void unsupportedLabelsError() {
        refusedAtEveryPosition(new MpLabel.Error("e"));
    }

    /** Neither a send nor bottom is read. */
    @Test
    void unansweredReceiveIsRefused() {
        refusedAtEveryPosition(new MpLabel.Recv(ASYN, true));
        refusedAtEveryPosition(new MpLabel.Recv(ASYN, false));
    }

    @Test
    void unsupportedModelIsRefused() {
        refusedAtEveryPosition(send(CommunicationModel.CD));
        refusedAtEveryPosition(send(CommunicationModel.MBOX));
    }

    @Test
    void secondModelIsRefused() {
        assertRefused(graph(send(ASYN), send(CommunicationModel.P2P), CHOICE), 1);
        assertRefused(graph(send(CommunicationModel.P2P), CHOICE, send(ASYN)), 1);
    }

    /** Task 2 writes, sends and declares; task 1 reads the message. The write is in the set through the read. */
    @Test
    void unsupportedEventOfAnotherProcess() {
        Graph g = new Graph();
        g.setInitial(1, D);
        g.setInitial(2, D);
        g.setAfter(g.append(2, new MpLabel.Write("x", "I:1"), null).key, Declaration.NONE);
        Graph.Node s = g.append(2, new MpLabel.Send(ASYN, Tid.of(1), new KeyGraph.Msg("m", null)), null);
        g.setAfter(s.key, D);
        Graph.Node r = g.append(1, new MpLabel.Recv(ASYN, true), m -> true);
        g.setRf(r.key, s.key);
        g.setAfter(r.key, D);
        assertRefused(g, 1);
    }

    /**
     * A refused event is reported also where a declaration is unknown. The documentation of {@code of} says so; the
     * design leaves the order open.
     */
    @Test
    void refusalGoesBeforeUnknown() {
        Graph g = new Graph();
        g.addProcess(1);
        g.append(1, new MpLabel.Write("x", "I:1"), null);
        g.append(1, CHOICE, null);
        assertRefused(g, 1);
    }

    @Test
    void eventOutsideTheSetDoesNotMatter() {
        Graph g = graph(CHOICE, new MpLabel.Write("x", "I:1"), new MpLabel.Recv(ASYN, true));
        Graph.Node first = g.node(new EventKey(1, 0));
        Graph alone = graph(CHOICE);
        for (KeyMode mode : KeyMode.values()) {
            assertEquals(PrefixKey.of(alone, alone.node(first.key), mode), PrefixKey.of(g, first, mode));
            assertFalse(PrefixKey.isCutoff(g, first, mode));
        }
    }
}
