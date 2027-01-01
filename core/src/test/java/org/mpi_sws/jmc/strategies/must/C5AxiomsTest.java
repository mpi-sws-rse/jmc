package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** The checks of the recorder themselves: {@link C5Axioms} and the fingerprint, on graphs made by hand. */
class C5AxiomsTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final EventKey FIRST = new EventKey(3, 0);
    private static final EventKey SECOND = new EventKey(3, 1);

    /** Task 3 sends 1 and 2 to task 2. */
    private static Graph sends(CommunicationModel model) {
        Graph g = new Graph();
        for (int i = 1; i <= 2; i++) {
            g.append(3, new MpLabel.Send(model, Tid.of(2), C5Program.msg(i)), null);
        }
        return g;
    }

    private static Graph.Node receive(Graph g, CommunicationModel model, Predicate<MpMessage> guard, EventKey source) {
        Graph.Node r = g.append(2, new MpLabel.Recv(model, true), guard);
        if (source != null) {
            r.rf = source;
        }
        return r;
    }

    private static void assertViolates(String axiom, Graph g) {
        String found = C5Axioms.violation(C5Axioms.events(g));
        assertNotNull(found, axiom);
        assertTrue(found.startsWith(axiom + ":"), found);
    }

    private static void assertConsistent(Graph g) {
        assertNull(C5Axioms.violation(C5Axioms.events(g)));
    }

    @Test
    void orderOfTheMessagesOfOneSender() {
        for (CommunicationModel model : new CommunicationModel[] {ASYN, P2P}) {
            Graph unread = sends(model);
            receive(unread, model, m -> true, SECOND);
            Graph later = sends(model);
            receive(later, model, m -> true, SECOND);
            receive(later, model, m -> true, FIRST);
            if (model == P2P) {
                assertViolates("p2p", unread);
                assertViolates("p2p", later);
            } else {
                assertConsistent(unread);
                assertConsistent(later);
            }
            Graph rejected = sends(model);
            receive(rejected, model, m -> C5Program.n(m) == 2, SECOND);
            receive(rejected, model, m -> true, FIRST);
            assertConsistent(rejected);
            Graph inOrder = sends(model);
            receive(inOrder, model, m -> true, FIRST);
            receive(inOrder, model, m -> true, SECOND);
            assertConsistent(inOrder);
        }
    }

    @Test
    void otherAxioms() {
        Graph twice = sends(ASYN);
        receive(twice, ASYN, m -> true, FIRST);
        receive(twice, ASYN, m -> true, FIRST);
        assertViolates("injective", twice);
        Graph rejected = sends(ASYN);
        receive(rejected, ASYN, m -> C5Program.n(m) == 2, FIRST);
        assertViolates("guard", rejected);
        Graph model = sends(ASYN);
        receive(model, P2P, m -> true, FIRST);
        assertViolates("address", model);
        Graph open = sends(ASYN);
        receive(open, ASYN, m -> true, null);
        assertViolates("answer", open);
        Graph bottom = sends(ASYN);
        receive(bottom, ASYN, m -> true, null).bottom = true;
        assertViolates("answer", bottom);
        Graph absent = sends(ASYN);
        receive(absent, ASYN, m -> true, new EventKey(9, 0));
        assertViolates("answer", absent);
        Graph cycle = new Graph();
        cycle.append(2, new MpLabel.Recv(ASYN, true), m -> true).rf = new EventKey(2, 1);
        cycle.append(2, new MpLabel.Send(ASYN, Tid.of(2), C5Program.msg(1)), null);
        assertViolates("acyclic", cycle);
    }

    /** Every single change of what a graph stores changes the fingerprint, also of the map of readers alone. */
    @Test
    void fingerprintSeesEveryChange() {
        EventKey read = new EventKey(2, 0);
        changed(g -> C5Adapter.readers(g).remove(FIRST));
        changed(g -> C5Adapter.readers(g).put(SECOND, read));
        changed(g -> C5Adapter.readers(g).put(FIRST, SECOND));
        changed(g -> g.node(read).rf = SECOND);
        changed(g -> g.node(read).bottom = true);
        changed(g -> g.node(read).clock = new int[0]);
        changed(g -> g.node(read).after = Declaration.NONE);
        changed(g -> g.node(FIRST).installMessageKey(ValueKey.of("k")));
        changed(g -> g.node(read).prefixKey = PrefixKey.UNKNOWN);
        changed(g -> C5Adapter.setPredecessors(g.node(read), java.util.Set.of(SECOND)));
        changed(g -> g.setInitial(2, Declaration.NONE));
        changed(g -> g.addProcess(4));
        changed(g -> g.append(3, new MpLabel.Nondet(2, 0), null));
        changed(g -> { }, false);
    }

    private static void changed(Consumer<Graph> change) {
        changed(change, true);
    }

    private static void changed(Consumer<Graph> change, boolean expected) {
        Graph g = sends(ASYN);
        g.setRf(g.append(2, new MpLabel.Recv(ASYN, true), m -> true).key, FIRST);
        String before = C5Recorder.fingerprint(g);
        change.accept(g);
        if (expected) {
            assertNotEquals(before, C5Recorder.fingerprint(g));
        } else {
            assertEquals(before, C5Recorder.fingerprint(g));
        }
    }
}
