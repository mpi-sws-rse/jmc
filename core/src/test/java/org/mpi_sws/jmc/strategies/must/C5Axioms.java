package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The axioms of an execution graph under asyn (Definition 3.4 of the Must paper) and p2p (Definition 3.5), written for
 * the tests from the definitions and without {@code MpConsistency}: the reason for which an item may be dropped (O6.4).
 * It uses the labels, guards and sources of a graph, not its clocks and not its map of readers.
 */
final class C5Axioms {

    /** An event with its answer. */
    record Event(EventKey key, MpLabel label, Predicate<MpMessage> guard, EventKey rf, boolean bottom) {
        private boolean isBefore(Event e) {
            return key.tid() == e.key.tid() && key.idx() < e.key.idx();
        }
    }

    private C5Axioms() {}

    static List<Event> events(Graph g) {
        List<Event> out = new ArrayList<>();
        for (Graph.Node n : g.nodesByStamp()) {
            if (!(n.label instanceof MpLabel.Block)) {
                out.add(new Event(n.key, n.label, n.guard, n.rf, n.bottom));
            }
        }
        return out;
    }

    /** The first axiom that does not hold, beginning with its name, or {@code null} for a consistent graph. */
    static String violation(Collection<Event> events) {
        Map<EventKey, Event> byKey = new HashMap<>();
        events.forEach(e -> byKey.put(e.key(), e));
        Map<EventKey, Event> readers = new HashMap<>();
        for (Event r : events) {
            if (!(r.label() instanceof MpLabel.Recv label)) {
                continue;
            }
            if (r.rf() == null) {
                if (!r.bottom() || label.blocking()) {
                    return "answer: " + r.key() + " has none that its kind allows";
                }
                continue;
            }
            Event s = byKey.get(r.rf());
            if (r.bottom() || s == null || !(s.label() instanceof MpLabel.Send send)) {
                return "answer: the source of " + r.key() + " is no send of the graph, or it reads nothing too";
            }
            if (send.dst().raw() != r.key().tid() || send.model() != label.model()) {
                return "address: " + r.key() + " reads a send to another process or of another model";
            }
            if (!r.guard().test(send.value())) {
                return "guard: " + r.key() + " rejects " + s.key();
            }
            if (readers.put(s.key(), r) != null) {
                return "injective: " + s.key() + " is read twice";
            }
        }
        if (isCyclic(events, byKey)) {
            return "acyclic: porf has a cycle";
        }
        for (Event r : events) {
            if (r.rf() != null && ((MpLabel.Recv) r.label()).model() == CommunicationModel.P2P) {
                String order = order(events, readers, r, byKey.get(r.rf()));
                if (order != null) {
                    return order;
                }
            }
        }
        return null;
    }

    /**
     * Definition 3.5 (b), (c): a send po-before the source, to the same process and accepted by the receive, is read,
     * and not po-after the receive.
     */
    private static String order(Collection<Event> events, Map<EventKey, Event> readers, Event r, Event source) {
        for (Event s : events) {
            if (s.label() instanceof MpLabel.Send send && s.isBefore(source) && send.dst().raw() == r.key().tid()
                    && r.guard().test(send.value())) {
                Event reader = readers.get(s.key());
                if (reader == null || r.isBefore(reader)) {
                    return "p2p: " + r.key() + " reads " + source.key() + " before " + s.key();
                }
            }
        }
        return null;
    }

    /** Whether some event cannot be reached by adding events after their po-predecessors and sources. */
    private static boolean isCyclic(Collection<Event> events, Map<EventKey, Event> byKey) {
        Set<EventKey> done = new HashSet<>();
        boolean more = true;
        while (more) {
            more = false;
            for (Event e : events) {
                EventKey before = new EventKey(e.key().tid(), e.key().idx() - 1);
                if (!done.contains(e.key()) && (e.key().idx() == 0 || done.contains(before))
                        && (e.rf() == null || done.contains(e.rf()))) {
                    more |= done.add(e.key());
                }
            }
        }
        return done.size() < byKey.size();
    }
}
