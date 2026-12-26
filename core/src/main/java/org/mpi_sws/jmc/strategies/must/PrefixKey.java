package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.state.Identity;
import org.mpi_sws.jmc.mp.state.LocalKey;
import org.mpi_sws.jmc.mp.state.TraceEvent;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The key of a porf-closed set of events ({@code C}) of a graph: per process, the last state it declared (its
 * <em>anchor</em>, {@link #START} if there is none) and its events in {@code C} since then; and the pending messages,
 * the sends of {@code C} that no receive <em>of {@code C}</em> reads. {@link KeyMode} says which declarations count.
 * Pending messages are a multiset of (destination, value) under asyn; under p2p they are, per sender, the sequence
 * of (destination, value) over all its destinations.
 *
 * <p>Two keys are equal iff their anchors, the <em>answers</em> of the events after them (the value received, ⊥, or the
 * index chosen; ⊥ for a send) and their pending messages are equal. If the declarations are right, the actions of
 * those events (destination, value sent, mode, number of options) then agree too; {@link #sameActions} tells whether
 * they do. Receive guards are in neither comparison.
 *
 * <p>Position {@code 0} of a process is the segment before its first event ({@link Graph#initial}); position
 * {@code j ≥ 1} is {@link Graph.Node#after} of its event with index {@code j - 1}. Only this class converts.
 *
 * <p>Spawn and join edges enter a key only through the set of events; the key is meant for graphs without them. Only
 * sends, receives and choices of one model, asyn or p2p, have a key; every event of the set is checked for this, also
 * those before an anchor.
 *
 * <p><b>For a verdict in the cutoff mode only.</b> With that mode off, the labels of the graphs that {@link
 * MustStrategy} builds hold normalised copies of the messages. A copy keeps the roles of its {@code Tid}s, but not the
 * class of a container, for example. Two messages that the program can tell apart can then have one key, and {@link
 * #isCutoff} can be wrongly true. In the cutoff mode the labels hold the program's own messages, and the keys decide
 * which processes are cut.
 *
 * <p><b>Computing and installing are separate</b> (DESIGN-A 4.8 (9)), since a computation runs {@code equals} and
 * {@code hashCode} of the program and may only return a value. The order for an event {@code e} is: {@link #validate},
 * which runs no program code; {@link #messageKeys}, then {@link #install}; {@link #test}, then {@link
 * CutoffTest#install}. The other methods do all of it at once, for use outside a cutoff run.
 */
final class PrefixKey {

    /**
     * The result when a value the key needs is unknown. It is no key: it equals only itself, and it must be tested by
     * {@link #isUnknown} before any comparison.
     */
    static final PrefixKey UNKNOWN = new PrefixKey(null, Map.of(), Map.of(), Map.of());

    /** The anchor of a process without a declaration that counts. */
    static final Object START = new Object() {
        @Override
        public String toString() {
            return "start";
        }
    };

    /** The answer of a send, and of a receive that read nothing. */
    private static final Object BOTTOM = new Object() {
        @Override
        public String toString() {
            return "⊥";
        }
    };

    /** A cutoff test cannot be answered, because a declaration that one of its keys needs is unknown. */
    static final class UnknownKeyException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        UnknownKeyException(String message) {
            super(message);
        }
    }

    /** Two keys of a cutoff test are equal but have different actions: a declaration of the program is wrong. */
    static final class InconsistentDeclarationException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        InconsistentDeclarationException(String message) {
            super(message);
        }
    }

    private static final int[] EMPTY_CUT = new int[0];

    /** A pending message: its destination and its value. */
    private record Message(long dst, ValueKey value) {}

    private final KeyMode mode;
    /** Per process, its anchor and the answers after it. */
    private final Map<Long, LocalKey> locals;
    /** Per process, its anchor and the events after it, each an action with its answer. */
    private final Map<Long, LocalKey> events;
    /** asyn: each pending message with its multiplicity; p2p: per sender its pending messages in send order. */
    private final Map<?, ?> pending;
    private final int hash;

    private PrefixKey(KeyMode mode, Map<Long, LocalKey> locals, Map<Long, LocalKey> events, Map<?, ?> pending) {
        this.mode = mode;
        this.locals = locals;
        this.events = events;
        this.pending = pending;
        this.hash = Objects.hash(locals, pending);
    }

    /**
     * The key of a porf-closed set of events.
     *
     * @param g the graph
     * @param cut the set, as a clock over the graph's thread slots: per slot the largest index in the set, −1 for
     *     none; slots beyond its length have none. The empty array is the empty set
     * @param mode which declarations count
     * @return the key, or {@link #UNKNOWN} if a declaration it needs is unknown
     * @throws IllegalArgumentException if the set names an event the graph does not have, or holds, before or after an
     *     anchor, an event without a key (another kind, another or a second model, a receive without an answer,
     *     a blocking receive that reads ⊥); this goes before {@link #UNKNOWN}
     */
    static PrefixKey of(Graph g, int[] cut, KeyMode mode) {
        if (Graph.CHECK) {
            g.checkClosed(cut);
        }
        checkEvents(g, cut);
        install(messageKeys(g, cut));
        return compute(g, cut, mode);
    }

    /**
     * The key of {@code [e]}, the event and its porf prefix. A known key is kept at the event
     * ({@link Graph.Node#prefixKey}); an unknown one is not.
     *
     * @param g the graph
     * @param e an event of {@code g}
     * @param mode which declarations count
     * @return the key, or {@link #UNKNOWN}
     * @throws IllegalArgumentException as {@link #of(Graph, int[], KeyMode)}
     */
    static PrefixKey of(Graph g, Graph.Node e, KeyMode mode) {
        PrefixKey k = kept(g, e, mode);
        if (k == null) {
            k = of(g, Graph.cutOf(e), mode);
            if (!k.isUnknown()) {
                e.prefixKey = k;
            }
        }
        return k;
    }

    /**
     * The key of the empty set or of the set of an event, as {@link #of(Graph, int[], KeyMode)}, but changes nothing:
     * the keys of the set's messages must be installed ({@link #install}).
     */
    static PrefixKey compute(Graph g, int[] cut, KeyMode mode) {
        CommunicationModel model = checkEvents(g, cut);
        Map<Long, LocalKey> locals = new HashMap<>();
        Map<Long, LocalKey> events = new HashMap<>();
        for (long p : g.processes()) {
            int m = g.eventsIn(cut, p);
            List<Graph.Node> nodes = g.task(p);
            if (mode == KeyMode.RAW && m == 0) {
                continue; // always (start, no events)
            }
            int at = anchorAt(g, p, mode == KeyMode.RAW ? m - 1 : m);
            if (at == UNKNOWN_ANCHOR) {
                return UNKNOWN;
            }
            Object anchor = anchor(g, p, at);
            int from = Math.max(at, 0);
            List<Object> answers = new ArrayList<>(m - from);
            List<Object> actions = new ArrayList<>(m - from);
            for (Graph.Node n : nodes.subList(from, m)) {
                answers.add(answer(g, n));
                actions.add(event(g, n).key(Identity.VALUE));
            }
            locals.put(p, new LocalKey(anchor, answers, null));
            events.put(p, new LocalKey(anchor, actions, null));
        }
        return new PrefixKey(mode, locals, events, pending(g, cut, model));
    }

    /** In place of a position: a declaration that decides it is unknown. */
    private static final int UNKNOWN_ANCHOR = -2;

    /**
     * The last position up to {@code from} at which a process declared a state; −1 if there is none, {@link
     * #UNKNOWN_ANCHOR} if that is not known.
     */
    private static int anchorAt(Graph g, long p, int from) {
        for (int j = from; j >= 0; j--) {
            Declaration d = declarationAt(g, p, j);
            if (d == Declaration.UNKNOWN) {
                return UNKNOWN_ANCHOR;
            }
            if (d.isDeclared()) {
                return j;
            }
        }
        return -1;
    }

    private static Declaration declarationAt(Graph g, long p, int position) {
        return position == 0 ? g.initial(p) : g.task(p).get(position - 1).after;
    }

    /** The anchor for a position given by {@link #anchorAt}. */
    private static Object anchor(Graph g, long p, int at) {
        return at < 0 ? START : declarationAt(g, p, at).state();
    }

    /**
     * The raw key {@code κ} of the trace of one process, all its events in the graph, by its anchor and answers only
     * (DESIGN-A 3.1); for the tables of {@link SegmentTable}, whatever the key mode of the run is. The declaration of
     * the segment after the last event is not read; it may be unknown. The keys of the messages read must be installed.
     * Calls no code of the program.
     *
     * @throws UnknownKeyException if a declaration it needs is unknown
     */
    static LocalKey rawKey(Graph g, long p) {
        List<Graph.Node> nodes = g.task(p);
        int at = anchorAt(g, p, nodes.size() - 1);
        if (at == UNKNOWN_ANCHOR) {
            throw new UnknownKeyException("a declaration of task " + p + " before its last event is unknown");
        }
        return new LocalKey(anchor(g, p, at), answers(g, p, Math.max(at, 0)), null);
    }

    /** The answers of a process after its first {@code from} events; as {@link #rawKey}, no code of the program. */
    static List<Object> answers(Graph g, long p, int from) {
        List<Graph.Node> nodes = g.task(p);
        List<Object> answers = new ArrayList<>();
        for (Graph.Node n : nodes.subList(from, nodes.size())) {
            answers.add(answer(g, n));
        }
        return answers;
    }

    /** The key kept at an event, if it is one of this mode for this graph; else {@code null}. */
    private static PrefixKey kept(Graph g, Graph.Node e, KeyMode mode) {
        PrefixKey k = e.prefixKey;
        // A DECLARED key names every process, so one made before a process was added does not count.
        return k != null && k.mode == mode && (mode == KeyMode.RAW || k.locals.keySet().equals(g.processes()))
                ? k : null;
    }

    /**
     * Checks that {@code [e]} can have a key (DESIGN-A 4.8 (9)): every event has a kind, a model and an answer that a
     * key can have, and no blocking receive reads ⊥; sources, readers and clocks are right, so that {@code [e]} and
     * the prefixes of its events are porf-closed ({@link Graph#defect}); the declaration of every initial
     * segment, also of a process without events, and of every segment after an event of the set is known. Looks at the
     * strategy's own data only and calls no program code, so it belongs outside an evaluation. After it, the
     * computation of the key of {@code [e]} and of its witnesses, which are prefixes of {@code [e]}, cannot fail for
     * one of these reasons.
     *
     * @param g the graph
     * @param e an event of {@code g}
     * @throws IllegalArgumentException as {@link #of(Graph, int[], KeyMode)}, or if the structure of the set is wrong
     * @throws UnknownKeyException if a declaration is unknown
     */
    static void validate(Graph g, Graph.Node e) {
        int[] cut = Graph.cutOf(e);
        checkEvents(g, cut);
        String defect = g.defect(cut);
        if (defect != null) {
            throw new IllegalArgumentException("no key for " + e.key + ": " + defect);
        }
        for (long p : g.processes()) {
            if (g.initial(p) == Declaration.UNKNOWN) {
                throw new UnknownKeyException("the initial declaration of task " + p + " is unknown");
            }
            for (Graph.Node n : g.task(p).subList(0, g.eventsIn(cut, p))) {
                if (n.after == Declaration.UNKNOWN) {
                    throw new UnknownKeyException("the declaration after " + n.key + " is unknown");
                }
            }
        }
    }

    /**
     * Computes the keys of the messages of the set that have none yet; changes nothing (DESIGN-A 4.8 (9), helper 2).
     * A porf-closed set has the sources of its receives, and all events of the witnesses.
     *
     * @return the keys by send, for {@link #install}
     */
    static Map<Graph.Node, ValueKey> messageKeys(Graph g, int[] cut) {
        Map<Graph.Node, ValueKey> keys = new IdentityHashMap<>();
        for (long p : g.processes()) {
            for (Graph.Node n : g.task(p).subList(0, g.eventsIn(cut, p))) {
                if (n.label instanceof MpLabel.Send s && n.messageKey() == null) {
                    keys.put(n, ValueKey.of(s.value()));
                }
            }
        }
        return keys;
    }

    /** Stores computed message keys at their sends; calls no program code. */
    static void install(Map<Graph.Node, ValueKey> messageKeys) {
        messageKeys.forEach(Graph.Node::installMessageKey);
    }

    /**
     * The key of the graph without events, where every process has run its initial segment only.
     *
     * @param g a graph that has the processes
     * @param mode which declarations count
     * @return the key, or {@link #UNKNOWN}
     */
    static PrefixKey initial(Graph g, KeyMode mode) {
        return of(g, EMPTY_CUT, mode);
    }

    /**
     * Whether an event is a causal cutoff: the key of {@code [e]} is that of {@code [e']} for some {@code e'} strictly
     * porf-before {@code e}, or that of the initial graph. The answer is a function of {@code [e]} and its
     * declarations.
     *
     * @param g the graph
     * @param e an event of {@code g}
     * @param mode which declarations count
     * @return whether {@code e} is a cutoff
     * @throws UnknownKeyException if the answer is not known, since the key of {@code [e]}, of a possible witness or
     *     of the initial graph is unknown
     * @throws InconsistentDeclarationException if two equal keys have different actions, which shows that a
     *     declaration of the program is wrong
     * @throws IllegalArgumentException as {@link #of(Graph, int[], KeyMode)}
     */
    static boolean isCutoff(Graph g, Graph.Node e, KeyMode mode) {
        int[] cut = Graph.cutOf(e);
        if (Graph.CHECK) {
            g.checkClosed(cut);
        }
        checkEvents(g, cut);
        install(messageKeys(g, cut));
        CutoffTest t = test(g, e, mode);
        t.install();
        if (t.inconsistent() != null) {
            throw t.inconsistent();
        }
        return t.cutoff();
    }

    /**
     * The result of a cutoff test that has changed nothing.
     *
     * @param cutoff whether the event is a cutoff; {@code false} if {@code inconsistent} is given
     * @param inconsistent the evidence of a wrong declaration, returned as a value since it is neither a failure of
     *     the program's {@code equals} nor a defect of the strategy; {@code null} for none
     * @param keys the keys computed, by event
     */
    record CutoffTest(boolean cutoff, InconsistentDeclarationException inconsistent,
                      Map<Graph.Node, PrefixKey> keys) {

        /** Stores the keys at their events; calls no program code. */
        void install() {
            keys.forEach((n, k) -> n.prefixKey = k);
        }
    }

    /**
     * {@link #isCutoff} as a computation that changes nothing (DESIGN-A 4.8 (9), helper 1): the keys it makes, also
     * those of the witnesses, are returned. The keys of the messages of {@code [e]} must be installed.
     *
     * @throws UnknownKeyException as {@link #isCutoff}; not after {@link #validate}
     * @throws IllegalArgumentException as {@link #isCutoff}; not after {@link #validate}
     */
    static CutoffTest test(Graph g, Graph.Node e, KeyMode mode) {
        Map<Graph.Node, PrefixKey> made = new IdentityHashMap<>();
        try {
            return new CutoffTest(matchesAWitness(g, e, mode, made), null, made);
        } catch (InconsistentDeclarationException x) {
            return new CutoffTest(false, x, made);
        }
    }

    private static boolean matchesAWitness(Graph g, Graph.Node e, KeyMode mode, Map<Graph.Node, PrefixKey> made) {
        PrefixKey k = known(keyOf(g, e, mode, made), e);
        // Every witness is looked at, also after a match, so that an unknown or inconsistent one is always reported.
        boolean cutoff = k.matches(known(compute(g, EMPTY_CUT, mode), e), e);
        for (int s = 0; s < e.clock.length; s++) {
            if (e.clock[s] < 0) {
                continue;
            }
            for (Graph.Node w : g.task(e.slots.tid(s)).subList(0, e.clock[s] + 1)) {
                cutoff |= k.matches(known(keyOf(g, w, mode, made), e), e);
            }
        }
        return cutoff;
    }

    /** The key of an event's prefix, kept or made now; a new one goes to {@code made} and not to the event. */
    private static PrefixKey keyOf(Graph g, Graph.Node e, KeyMode mode, Map<Graph.Node, PrefixKey> made) {
        PrefixKey k = kept(g, e, mode);
        if (k == null) {
            k = compute(g, Graph.cutOf(e), mode);
            if (!k.isUnknown()) {
                made.put(e, k);
            }
        }
        return k;
    }

    /**
     * Whether the key kept at an event, if there is one, is the key computed anew (O8 of DESIGN-A 7, debug checks).
     * Changes nothing; the keys of the messages of {@code [e]} must be installed.
     */
    static boolean keptIsRight(Graph g, Graph.Node e) {
        PrefixKey k = e.prefixKey;
        if (k == null || kept(g, e, k.mode) == null) {
            return true;
        }
        PrefixKey anew = compute(g, Graph.cutOf(e), k.mode);
        return k.equals(anew) && k.sameActions(anew);
    }

    private static PrefixKey known(PrefixKey k, Graph.Node e) {
        if (k.isUnknown()) {
            throw new UnknownKeyException("cutoff test of " + e.key + ": a declaration it needs is unknown");
        }
        return k;
    }

    /** Equality with a witness's key for the test of {@code e}, refusing equal keys with different actions. */
    private boolean matches(PrefixKey witness, Graph.Node e) {
        if (!equals(witness)) {
            return false;
        }
        if (!sameActions(witness)) {
            throw new InconsistentDeclarationException("cutoff test of " + e.key
                    + ": declaration inconsistent: equal states and answers, different actions");
        }
        return true;
    }

    /** Whether this is {@link #UNKNOWN}. */
    boolean isUnknown() {
        return this == UNKNOWN;
    }

    /** Whether the events after the anchors agree as a whole, with their actions and not only their answers. */
    boolean sameActions(PrefixKey other) {
        return events.equals(other.events);
    }

    /** What the process learned from an event. */
    private static Object answer(Graph g, Graph.Node n) {
        if (n.label instanceof MpLabel.Nondet nd) {
            return nd.chosen();
        }
        return n.isRecv() && n.rf != null ? messageKey(g.node(n.rf)) : BOTTOM;
    }

    /** The installed key of a send's message. */
    private static ValueKey messageKey(Graph.Node send) {
        ValueKey k = send.messageKey();
        if (k == null) {
            throw new IllegalStateException("the message of " + send.key + " has no key yet");
        }
        return k;
    }

    /**
     * An event with its answer, to be read as {@link Identity#VALUE} only: where {@link TraceEvent} wants the index of
     * a message among its sender's sends, which that identity ignores, this gives the index among all its events.
     */
    private static TraceEvent event(Graph g, Graph.Node n) {
        if (n.label instanceof MpLabel.Send s) {
            return TraceEvent.send(s.model(), s.dst().raw(), messageKey(n), n.key.idx());
        }
        if (n.label instanceof MpLabel.Nondet nd) {
            return TraceEvent.chose(nd.optionCount(), nd.chosen());
        }
        if (n.label instanceof MpLabel.Recv r) {
            if (n.rf != null) {
                return TraceEvent.recv(r.model(), r.blocking(), messageKey(g.node(n.rf)), n.rf.tid(), n.rf.idx());
            }
            if (n.bottom) {
                return TraceEvent.recvBottom(r.model());
            }
        }
        throw new IllegalArgumentException("no key for the event " + n.key);
    }

    /**
     * Checks that every event of the set can be in a key, whatever the anchors are.
     *
     * @return the one model of the set's sends and receives; {@code null} if it has none
     * @throws IllegalArgumentException as {@link #of(Graph, int[], KeyMode)}
     */
    private static CommunicationModel checkEvents(Graph g, int[] cut) {
        CommunicationModel model = null;
        for (long p : g.processes()) {
            int m = g.eventsIn(cut, p);
            List<Graph.Node> nodes = g.task(p);
            if (m > nodes.size()) {
                throw new IllegalArgumentException("the cut has " + m + " events of task " + p + ", the graph "
                        + nodes.size());
            }
            for (Graph.Node n : nodes.subList(0, m)) {
                CommunicationModel of;
                if (n.label instanceof MpLabel.Nondet) {
                    continue;
                } else if (n.label instanceof MpLabel.Send s) {
                    of = s.model();
                } else if (n.label instanceof MpLabel.Recv r) {
                    of = r.model();
                    if (n.rf == null && !n.bottom) {
                        throw new IllegalArgumentException("no key for " + n.key + ": a receive without an answer");
                    }
                    if (n.bottom && r.blocking()) {
                        throw new IllegalArgumentException("no key for " + n.key + ": a blocking receive reads ⊥");
                    }
                } else {
                    throw new IllegalArgumentException("no key for " + n.key + ": not a send, receive or choice");
                }
                if (of != CommunicationModel.ASYN && of != CommunicationModel.P2P || model != null && model != of) {
                    throw new IllegalArgumentException("no key for " + n.key + ": model " + of
                            + (model == null ? "" : " beside " + model));
                }
                model = of;
            }
        }
        return model;
    }

    /** The pending messages of the set, whose sends are all of {@code model}. */
    private static Map<?, ?> pending(Graph g, int[] cut, CommunicationModel model) {
        Map<Message, Integer> bag = new HashMap<>();
        Map<Long, List<Message>> sequences = new HashMap<>();
        for (long p : g.processes()) {
            for (Graph.Node n : g.task(p).subList(0, g.eventsIn(cut, p))) {
                if (n.label instanceof MpLabel.Send s && !g.readIn(cut, n.key)) {
                    Message msg = new Message(s.dst().raw(), messageKey(n));
                    if (model == CommunicationModel.P2P) {
                        sequences.computeIfAbsent(p, t -> new ArrayList<>()).add(msg);
                    } else {
                        bag.merge(msg, 1, Integer::sum);
                    }
                }
            }
        }
        return model == CommunicationModel.P2P ? sequences : bag;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof PrefixKey k && k.mode == mode && k.hash == hash && k.locals.equals(locals)
                && k.pending.equals(pending);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return isUnknown() ? "unknown" : mode + " " + events + " pending " + pending;
    }
}
