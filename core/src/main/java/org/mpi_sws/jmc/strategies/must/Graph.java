package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * The Must strategy's working execution graph (an execution graph of the Must paper, together
 * with its insertion order {@code ≤_G}): per task the nodes in program order, each with its label,
 * its receive predicate, its rf (a send, ⊥, or none yet), its insertion <em>stamp</em>, and its
 * porf prefix (the events porf-before it, {@code porf = (po ∪ rf)⁺}) as a vector clock. Mutable and small; the
 * strategy copies it for the exploration stack and restricts it for backward revisits.
 * {@link #toExecutionGraph()} gives the immutable {@code mp.graph} form used by
 * {@code MpConsistency}, {@code GraphCanon} and the summary exporter.
 *
 * <p>Stamps are never renumbered: a restriction keeps the surviving nodes' stamps, and the next
 * node appended gets a stamp above every stamp ever handed out in this graph's lineage — the
 * revisit conditions compare stamps, so a replayed event must keep the stamp it had.
 *
 * <p>Spawn and join edges ({@link Node#hbIn}) are part of porf: a node's prefix includes them,
 * and {@link #toExecutionGraph()} emits them as {@code hb} edges.
 *
 * <p><b>Shared memory.</b> A read's source is held in the same fields as a receive's: {@link Node#rf} is the write
 * it reads and {@link Node#bottom} says that it reads the initial value of its location. Memory reads-from is part
 * of porf ({@code porf = (po ∪ rf ∪ mrf)⁺}), so the clocks include it; a write may be read by several reads, and
 * {@link #readerOf} holds receives only. The coherence order of each location's writes is kept in {@link #co}
 * (the initial value implicitly first); it is not part of porf.
 *
 * <p><b>Prefixes as vector clocks.</b> A node's prefix is po-downward-closed (each source enters
 * with its own prefix, which holds its po predecessor), so it is stored as a clock: per thread
 * slot ({@link Slots}), the largest po index in the prefix, −1 for none. The clock is computed
 * once, from the stored clocks of the node's sources (po predecessor, present rf, present hbIn),
 * when the node is appended and when its rf changes; it is never recomputed for other nodes. That
 * is exact because a {@link #setRf}/{@link #setBottom} target never has a porf successor (it was
 * just appended, or it is the receive of a backward revisit, whose kept later events are the
 * revisiting send and its prefix, which excludes the receive), and because a backward revisit's
 * restriction ({@link #restrictTo}) removes no porf ancestor of a kept event. With
 * {@code -Djmc.must.checkPrefixes=true} (not by {@code -ea} alone), every update is checked
 * against a from-scratch computation of all prefixes ({@link #checkPrefixes}).
 *
 * <p><b>Declared states.</b> What a process declared in the local segment after an event is kept at that event
 * ({@link Node#after}), and for the segment before its first event in {@link #initial}. It is no part of the graph's
 * identity or of {@link #toExecutionGraph()}. A copy and a restriction keep it, also when the process's next event is
 * deleted; a receive whose answer changes loses its own, and no other event does. {@link PrefixKey} reads it.
 */
final class Graph {

    /**
     * Whether every prefix update is checked against a from-scratch computation: only with
     * {@code -Djmc.must.checkPrefixes=true} (the differential tests), never by {@code -ea} alone,
     * since the check costs more than the old recomputation. A failed check inside a Must run is
     * thrown on whichever thread made the update; on the scheduler thread JMC does not end the run,
     * so a guarded run should be given a timeout.
     */
    static final boolean CHECK = checkProperty();

    /** The diagnostic property; a denied read (a security manager) means the check is off. */
    private static boolean checkProperty() {
        try {
            return Boolean.getBoolean("jmc.must.checkPrefixes");
        } catch (SecurityException e) {
            return false;
        }
    }


    /** No prefix: the clock of a node with no porf predecessor. */
    private static final int[] NO_CLOCK = new int[0];

    /**
     * The thread slots of a graph lineage: task id → dense clock index, append-only and shared by
     * every copy and restriction of the graph (a clock shorter than the slot count reads −1 for the
     * slots it lacks).
     */
    static final class Slots {
        private final Map<Long, Integer> slotOf = new HashMap<>();
        private final List<Long> tidOf = new ArrayList<>();

        /** The slot of a task, assigned on first use. */
        int slot(long tid) {
            Integer s = slotOf.get(tid);
            if (s == null) {
                s = tidOf.size();
                slotOf.put(tid, s);
                tidOf.add(tid);
            }
            return s;
        }

        /** The slot of a task, or −1 if it has none. */
        int find(long tid) {
            Integer s = slotOf.get(tid);
            return s == null ? -1 : s;
        }

        /** The task of a slot. */
        long tid(int slot) {
            return tidOf.get(slot);
        }

        /** The number of slots. */
        int count() {
            return tidOf.size();
        }
    }

    /** One event of the graph, with its label, reads-from choice and porf prefix. */
    static final class Node {
        /** The event's identity: task id and index in the task's program order. */
        final EventKey key;
        /** What the event does (send, receive, nondet, block, ...). */
        final MpLabel label;
        /** For a receive, the program's predicate on the messages it accepts; else {@code null}. */
        final Predicate<MpMessage> guard;
        /** Insertion order in the graph; the revisit conditions compare stamps. */
        final int stamp;
        /** The send read; {@code null} with {@link #bottom} false means "no rf yet". */
        EventKey rf;
        /** Whether this receive reads ⊥ (finds no message). */
        boolean bottom;
        /**
         * The events porf-before this one (excluding itself), as a clock over {@link #slots}: per
         * slot the largest po index in the prefix, −1 for none. Invariant: an array once stored here
         * is never written (copies share it); every update stores a fresh array.
         */
        int[] clock = NO_CLOCK;
        /** The thread slots of the graph lineage this node belongs to. */
        final Slots slots;
        /** The events ordered before this one by a spawn or a join (immutable). */
        final Set<EventKey> hbIn;
        /**
         * What the process declared between this event and its next request; written by {@link Graph#setAfter} only,
         * and unknown again when this receive's answer changes.
         */
        Declaration after = Declaration.UNKNOWN;
        /**
         * The key of this event with its prefix, once {@link PrefixKey} has computed it, else {@code null}. It depends
         * on the prefix alone, so only a change of this receive's answer clears it.
         */
        PrefixKey prefixKey;
        /** For a send, the key of its message, once installed, else {@code null}. */
        private ValueKey messageKey;

        /** Creates a node with no rf yet and an empty prefix; {@code hbIn} is copied. */
        Node(EventKey key, MpLabel label, Predicate<MpMessage> guard, int stamp, Set<EventKey> hbIn,
                Slots slots) {
            this.key = key;
            this.label = label;
            this.guard = guard;
            this.stamp = stamp;
            this.hbIn = Set.copyOf(hbIn);
            this.slots = slots;
        }

        /** A copy with the same stamp, rf, prefix, declaration and keys (all immutable and shared). */
        Node copy() {
            Node n = new Node(key, label, guard, stamp, hbIn, slots);
            n.rf = rf;
            n.bottom = bottom;
            n.clock = clock;
            n.after = after;
            n.prefixKey = prefixKey;
            n.messageKey = messageKey;
            return n;
        }

        /**
         * The key of a send's message, or {@code null} if none was installed. It is not computed here: that runs code
         * of the program, and reading a graph must not change it (DESIGN-A 4.8 (9), helper 2).
         */
        ValueKey messageKey() {
            return messageKey;
        }

        /** Stores the key of this send's message; a stored one is kept. */
        void installMessageKey(ValueKey k) {
            if (!isSend()) {
                throw new IllegalArgumentException("not a send: " + key);
            }
            if (messageKey == null) {
                messageKey = k;
            }
        }

        /** This receive's answer changed: its prefix is another one, and the segment after it has not run. */
        private void answerChanged() {
            after = Declaration.UNKNOWN;
            prefixKey = null;
        }

        /** Whether {@code e} is porf-before this node. */
        boolean inPrefix(EventKey e) {
            int s = slots.find(e.tid());
            return e.idx() >= 0 && s >= 0 && s < clock.length && e.idx() <= clock[s];
        }

        /** The prefix as a set, enumerated from the clock. */
        Set<EventKey> prefix() {
            Set<EventKey> out = new HashSet<>();
            for (int s = 0; s < clock.length; s++) {
                long tid = slots.tid(s);
                for (int i = 0; i <= clock[s]; i++) {
                    out.add(new EventKey(tid, i));
                }
            }
            return out;
        }

        boolean isRecv() {
            return label instanceof MpLabel.Recv;
        }

        boolean isSend() {
            return label instanceof MpLabel.Send;
        }

        boolean isRead() {
            return label instanceof MpLabel.Read;
        }

        boolean isWrite() {
            return label instanceof MpLabel.Write;
        }

        /** The location of a read or a write, else {@code null}. */
        String location() {
            return label instanceof MpLabel.Read r ? r.location()
                    : label instanceof MpLabel.Write w ? w.location() : null;
        }

        boolean isBlockingRecv() {
            return label instanceof MpLabel.Recv r && r.blocking();
        }

        @Override
        public String toString() {
            return key + "@" + stamp + ":" + label + (rf != null ? "<-" + rf : bottom ? "<-⊥" : "");
        }
    }

    /** The nodes of each task in program order, by task id. */
    private final TreeMap<Long, List<Node>> tasks = new TreeMap<>();
    /** All nodes by stamp, i.e. in insertion order. */
    private final TreeMap<Integer, Node> byStamp = new TreeMap<>();
    /** For each send that is read, the receive reading it (receives only; a write's readers are not kept). */
    private final Map<EventKey, EventKey> readerOf = new HashMap<>();
    /** Per location, its writes in coherence order (the initial value implicitly first). */
    private final TreeMap<String, List<EventKey>> co = new TreeMap<>();
    /** Per process, what it declared before its first request; an entry for every process added. */
    private final Map<Long, Declaration> initial = new HashMap<>();
    /** The stamp the next appended node gets; it never decreases along a graph's lineage. */
    private int nextStamp;
    /** The thread slots of this graph's lineage, shared with its copies and restrictions. */
    private final Slots slots;

    Graph() {
        this(new Slots());
    }

    private Graph(Slots slots) {
        this.slots = slots;
    }

    /** The stamp the next appended node will get. */
    int nextStamp() {
        return nextStamp;
    }

    /** A deep copy (nodes are copied; clocks are shared immutable arrays). */
    Graph copy() {
        Graph g = new Graph(slots);
        for (Map.Entry<Long, List<Node>> e : tasks.entrySet()) {
            List<Node> l = new ArrayList<>(e.getValue().size());
            for (Node n : e.getValue()) {
                Node c = n.copy();
                l.add(c);
                g.byStamp.put(c.stamp, c);
            }
            g.tasks.put(e.getKey(), l);
        }
        g.readerOf.putAll(readerOf);
        co.forEach((x, l) -> g.co.put(x, new ArrayList<>(l)));
        g.initial.putAll(initial);
        g.nextStamp = nextStamp;
        if (CHECK) {
            g.checkPrefixes("copy");
        }
        return g;
    }

    /**
     * The graph restricted to {@code keep} (Must's {@code G|_E}). The kept events of each task must
     * form a prefix of the task in program order, which the caller guarantees (as it does when
     * {@code keep} is the complement of the set deleted by a backward revisit). Stamps are kept.
     *
     * <p>Contract: the kept set must be closed under porf predecessors of its events — a
     * backward revisit's restriction is (see the class comment) — because the kept nodes keep
     * their clocks; an arbitrary restriction that removes a porf ancestor of a kept event would
     * leave a stale clock, which {@link #CHECK} reports. In particular a restriction must not
     * remove the send a kept receive reads (that send is a porf ancestor of the receive).
     *
     * @param keep the events to keep
     * @return the restricted graph; the kept nodes keep their prefixes (a backward revisit's
     *     restriction removes no porf ancestor of a kept event, checked under {@link #CHECK})
     * @throws IllegalStateException if the kept events of a task are not a program-order prefix
     */
    Graph restrictTo(Set<EventKey> keep) {
        Graph g = new Graph(slots);
        for (Node n : byStamp.values()) {
            if (!keep.contains(n.key)) {
                continue;
            }
            List<Node> l = g.tasks.computeIfAbsent(n.key.tid(), t -> new ArrayList<>());
            if (n.key.idx() != l.size()) {
                throw new IllegalStateException("restriction breaks program order at " + n.key);
            }
            Node c = n.copy();
            l.add(c);
            g.byStamp.put(c.stamp, c);
            if (c.rf != null && c.isRecv()) {
                g.readerOf.put(c.rf, c.key);
            }
        }
        co.forEach((x, l) -> {
            List<EventKey> kept = new ArrayList<>();
            for (EventKey w : l) {
                if (keep.contains(w)) {
                    kept.add(w);
                }
            }
            if (!kept.isEmpty()) {
                g.co.put(x, kept);
            }
        });
        g.initial.putAll(initial);
        g.nextStamp = nextStamp;
        if (CHECK) {
            g.checkPrefixes("restrictTo");
        }
        return g;
    }

    /**
     * Appends the next event of a task with a fresh stamp and no spawn/join predecessors.
     *
     * @param task the task id
     * @param label the event's label
     * @param guard the receive predicate, or {@code null} for a non-receive
     * @return the node
     */
    Node append(long task, MpLabel label, Predicate<MpMessage> guard) {
        return append(task, label, guard, Set.of());
    }

    /**
     * Appends the next event of a task with a fresh stamp and its spawn/join predecessors.
     *
     * @param task the task id
     * @param label the event's label
     * @param guard the receive predicate, or {@code null} for a non-receive
     * @param hbIn the events ordered before this one by a spawn or a join
     * @return the node
     */
    Node append(long task, MpLabel label, Predicate<MpMessage> guard, Set<EventKey> hbIn) {
        List<Node> l = tasks.computeIfAbsent(task, t -> new ArrayList<>());
        slots.slot(task);
        Node n = new Node(new EventKey(task, l.size()), label, guard, nextStamp++, hbIn, slots);
        l.add(n);
        byStamp.put(n.stamp, n);
        n.clock = clockOf(n);
        if (CHECK) {
            checkPrefixes("append " + n.key);
        }
        return n;
    }

    /**
     * Points a receive at a send and recomputes the receive's prefix (the receive has no porf
     * successor, so no other prefix changes).
     *
     * <p>Contract: {@code recv} has no porf successor (a just-appended receive, or a backward
     * revisit's receive), and {@code send} is in the graph; otherwise a clock would go stale (a
     * successor's, or the receive's once the send is appended), which {@link #CHECK} reports.
     *
     * @throws IllegalStateException if the receive is porf-before the send (a porf cycle)
     */
    void setRf(EventKey recv, EventKey send) {
        Node r = node(recv);
        if (CHECK) {
            checkNoSuccessor(r);
            if (!contains(send)) {
                throw new IllegalStateException("prefix check: rf target " + recv + " reads the absent send " + send);
            }
        }
        // Unreachable under the contract above (the receive has no successor, so the send cannot
        // have it in its prefix); kept as the defensive form of the old DFS's cycle error.
        if (contains(send) && node(send).inPrefix(recv)) {
            throw new IllegalStateException("porf cycle through " + recv);
        }
        if (r.rf != null) {
            readerOf.remove(r.rf);
        }
        r.rf = send;
        r.bottom = false;
        readerOf.put(send, recv);
        r.clock = clockOf(r);
        r.answerChanged();
        if (CHECK) {
            checkPrefixes("setRf " + recv + " <- " + send);
        }
    }

    /**
     * Makes a receive read ⊥ and recomputes the receive's prefix (no other prefix changes).
     * Contract: as {@link #setRf}, {@code recv} has no porf successor.
     */
    void setBottom(EventKey recv) {
        Node r = node(recv);
        if (CHECK) {
            checkNoSuccessor(r);
        }
        if (r.rf != null) {
            readerOf.remove(r.rf);
        }
        r.rf = null;
        r.bottom = true;
        r.clock = clockOf(r);
        r.answerChanged();
        if (CHECK) {
            checkPrefixes("setBottom " + recv);
        }
    }

    /**
     * Points a read at a write of its location and recomputes the read's prefix. Contract: as {@link #setRf}, the
     * read has no porf successor and the write is in the graph.
     *
     * @throws IllegalStateException if the read is porf-before the write (a porf cycle)
     */
    void setMrf(EventKey read, EventKey write) {
        Node r = node(read);
        if (CHECK) {
            checkNoSuccessor(r);
            if (!contains(write)) {
                throw new IllegalStateException(
                        "prefix check: mrf target " + read + " reads the absent write " + write);
            }
        }
        if (contains(write) && node(write).inPrefix(read)) {
            throw new IllegalStateException("porf cycle through " + read);
        }
        r.rf = write;
        r.bottom = false;
        r.clock = clockOf(r);
        r.answerChanged();
        if (CHECK) {
            checkPrefixes("setMrf " + read + " <- " + write);
        }
    }

    /**
     * Makes a read read the initial value of its location and recomputes its prefix. Contract: as
     * {@link #setRf}, the read has no porf successor.
     */
    void setInit(EventKey read) {
        Node r = node(read);
        if (CHECK) {
            checkNoSuccessor(r);
        }
        r.rf = null;
        r.bottom = true;
        r.clock = clockOf(r);
        r.answerChanged();
        if (CHECK) {
            checkPrefixes("setInit " + read);
        }
    }

    /**
     * Places a write of the graph in the coherence order of its location: after {@code position} writes of the
     * location (0 = immediately after the initial value). The write is first taken out of the list if it is there.
     *
     * @param write the write
     * @param position its index in the list without it, from 0 to the list's size
     * @throws IndexOutOfBoundsException if the position is outside the list
     */
    void placeCo(EventKey write, int position) {
        String x = node(write).location();
        List<EventKey> l = co.computeIfAbsent(x, k -> new ArrayList<>());
        l.remove(write);
        l.add(position, write);
    }

    /** The writes to a location in coherence order (empty if none); a read-only view. */
    List<EventKey> co(String location) {
        return Collections.unmodifiableList(co.getOrDefault(location, List.of()));
    }

    /** The coherence lists by location; a read-only view of the lists. */
    SortedMap<String, List<EventKey>> coLists() {
        TreeMap<String, List<EventKey>> out = new TreeMap<>();
        co.forEach((x, l) -> out.put(x, Collections.unmodifiableList(l)));
        return Collections.unmodifiableSortedMap(out);
    }

    /** The reads of the graph that read the write {@code w}. */
    List<EventKey> readersOfWrite(EventKey w) {
        List<EventKey> out = new ArrayList<>();
        for (Node n : byStamp.values()) {
            if (n.isRead() && w.equals(n.rf)) {
                out.add(n.key);
            }
        }
        return out;
    }

    /** Whether the graph has a read or a write. */
    boolean hasMemory() {
        for (Node n : byStamp.values()) {
            if (n.isRead() || n.isWrite()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Makes a process known to the graph before its first event, its initial segment not complete. A process that has
     * neither been added nor has an event is in no {@link PrefixKey}.
     */
    void addProcess(long task) {
        initial.putIfAbsent(task, Declaration.UNKNOWN);
    }

    /** The processes added or with an event, in id order. */
    Set<Long> processes() {
        Set<Long> out = new TreeSet<>(initial.keySet());
        out.addAll(tasks.keySet());
        return out;
    }

    /** What a process declared before its first request. */
    Declaration initial(long task) {
        return initial.getOrDefault(task, Declaration.UNKNOWN);
    }

    /**
     * Records the result of a process's complete initial segment; a known result is never overwritten.
     *
     * @param task the process, which is added if the graph does not know it
     * @param d a known result
     * @return whether the graph now holds {@code d}: {@code false} if it already held another result
     */
    boolean setInitial(long task, Declaration d) {
        Declaration old = initial(task);
        if (checkKnown(d) && old == Declaration.UNKNOWN) {
            initial.put(task, d);
            return true;
        }
        return old.equals(d);
    }

    /**
     * Records the result of the complete segment after an event; a known result is never overwritten.
     *
     * @param e the event
     * @param d a known result
     * @return whether the event now holds {@code d}: {@code false} if it already held another result
     */
    boolean setAfter(EventKey e, Declaration d) {
        Node n = node(e);
        if (checkKnown(d) && n.after == Declaration.UNKNOWN) {
            n.after = d;
            return true;
        }
        return n.after.equals(d);
    }

    /**
     * Stores the result of a process's initial segment, or of the segment after its event {@code last}, which must be
     * unknown so far. Compares nothing, so it calls no program code (DESIGN-A 4.8 (9), helper 3).
     *
     * @param task the process
     * @param last its last event before the segment; {@code null} for the initial segment
     * @param d a known result
     * @throws IllegalStateException if the graph already holds a result
     */
    void installDeclaration(long task, EventKey last, Declaration d) {
        checkKnown(d);
        if (declaration(task, last) != Declaration.UNKNOWN) {
            throw new IllegalStateException("a declaration of task " + task + " is known already");
        }
        if (last == null) {
            initial.put(task, d);
        } else {
            node(last).after = d;
        }
    }

    /** The result of a process's segment after its event {@code last}; {@code null} for the initial segment. */
    Declaration declaration(long task, EventKey last) {
        return last == null ? initial(task) : node(last).after;
    }

    private static boolean checkKnown(Declaration d) {
        if (d == Declaration.UNKNOWN) {
            throw new IllegalArgumentException("an unknown declaration is not a result");
        }
        return true;
    }

    /** The event and its prefix, as a clock (per slot the largest index in the set, −1 for none). */
    static int[] cutOf(Node e) {
        int own = e.slots.find(e.key.tid());
        int[] cut = java.util.Arrays.copyOf(e.clock, Math.max(e.clock.length, own + 1));
        java.util.Arrays.fill(cut, e.clock.length, cut.length, -1);
        cut[own] = (int) e.key.idx();
        return cut;
    }

    /** The number of a task's events in a set given as a clock. */
    int eventsIn(int[] cut, long task) {
        int s = slots.find(task);
        return s < 0 || s >= cut.length ? 0 : cut[s] + 1;
    }

    /** Whether a receive in the set, given as a clock, reads the send. */
    boolean readIn(int[] cut, EventKey send) {
        EventKey r = readerOf(send);
        return r != null && r.idx() < eventsIn(cut, r.tid());
    }

    /**
     * What is wrong with the structure of a set given as a clock, or {@code null} if nothing is: a receive has at most
     * one of a source and ⊥; its source is a send of the set, which names it as its reader; a send of the set is read
     * by no other event; the spawn and join predecessors are in the set; and every clock is the one that these
     * predecessors give. Then the set is closed under the real edges, and so is the prefix of each of its events, by
     * induction along the clocks. The stored clocks alone would not show it: they may be out of date.
     *
     * <p>Whether a source has the destination and the model of its receive, and is accepted by its guard, is not tested
     * here; that belongs to the consistency check.
     *
     * <p>Reads the graph only and calls no code of the program (DESIGN-A 4.8 (9), validation).
     *
     * @param cut the set; it names no event that the graph does not have
     */
    String defect(int[] cut) {
        for (Map.Entry<Long, List<Node>> t : tasks.entrySet()) {
            int count = eventsIn(cut, t.getKey());
            for (int i = 0; i < count; i++) {
                Node n = t.getValue().get(i);
                if (!n.key.equals(new EventKey(t.getKey(), i))) {
                    return n.key + " is not at its position";
                }
                if (n.rf != null && n.bottom) {
                    return n.key + " has a source and reads ⊥";
                }
                if (n.rf != null && !(n.isRecv() && isIn(cut, n.rf) && node(n.rf).isSend())) {
                    return "the source of " + n.key + " is no send of the set";
                }
                if (n.rf != null && !n.key.equals(readerOf(n.rf))) {
                    return "the source of " + n.key + " has another reader";
                }
                EventKey reader = n.isSend() ? readerOf(n.key) : null;
                if (reader != null && !(contains(reader) && n.key.equals(node(reader).rf))) {
                    return n.key + " names a reader that does not read it";
                }
                for (EventKey h : n.hbIn) {
                    if (!isIn(cut, h)) {
                        return "a predecessor of " + n.key + " is not in the set";
                    }
                }
                if (!hasRightClock(n)) {
                    return "the clock of " + n.key + " is not that of its predecessors";
                }
            }
        }
        return null;
    }

    private boolean isIn(int[] cut, EventKey e) {
        return contains(e) && e.idx() < eventsIn(cut, e.tid());
    }

    /** Whether the clock of a node is the join of its predecessors, and does not contain the node itself. */
    private boolean hasRightClock(Node n) {
        int[] right = clockOf(n);
        for (int s = 0; s < Math.max(right.length, n.clock.length); s++) {
            if ((s < right.length ? right[s] : -1) != (s < n.clock.length ? n.clock[s] : -1)) {
                return false;
            }
        }
        return !n.inPrefix(n.key);
    }

    /** An object of a {@link #fingerprint}, compared by identity so that no {@code equals} of the program runs. */
    private record Same(Object object) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Same s && s.object == object;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(object);
        }
    }

    /**
     * All data stored in this graph, for the debug check that a queued item is not changed before it is popped (O6.2 of
     * DESIGN-A 7). Two fingerprints of one graph are equal iff nothing was stored in between. Calls no program code.
     */
    List<Object> fingerprint() {
        List<Object> out = new ArrayList<>();
        out.add(nextStamp);
        for (Node n : byStamp.values()) {
            List<Integer> prefix = new ArrayList<>();
            for (int i : n.clock) {
                prefix.add(i);
            }
            out.add(Arrays.asList(n.key, new Same(n.label), new Same(n.guard), n.stamp, n.rf, n.bottom, prefix, n.hbIn,
                    new Same(n.after), new Same(n.prefixKey), new Same(n.messageKey)));
        }
        out.add(new HashMap<>(readerOf));
        Map<Long, Same> declared = new HashMap<>();
        initial.forEach((t, d) -> declared.put(t, new Same(d)));
        out.add(declared);
        Map<String, List<EventKey>> coherence = new HashMap<>();
        co.forEach((x, l) -> coherence.put(x, List.copyOf(l)));
        out.add(coherence);
        return out;
    }

    /**
     * Checks that a set given as a clock is porf-closed ({@link #CHECK} only).
     *
     * @throws IllegalStateException if an event of the set has a porf predecessor outside it
     */
    void checkClosed(int[] cut) {
        for (Node n : byStamp.values()) {
            if (n.key.idx() >= eventsIn(cut, n.key.tid())) {
                continue;
            }
            for (EventKey x : n.prefix()) {
                if (x.idx() >= eventsIn(cut, x.tid())) {
                    throw new IllegalStateException("cut not porf-closed: " + n.key + " without " + x);
                }
            }
        }
    }

    /**
     * A node's clock from the stored clocks of its sources: its po predecessor, its rf source if
     * present in the graph, and its present spawn/join predecessors, each joined with its own
     * clock and its own position.
     */
    private int[] clockOf(Node n) {
        int[] c = new int[slots.count()];
        java.util.Arrays.fill(c, -1);
        if (n.key.idx() > 0) {
            include(c, node(new EventKey(n.key.tid(), n.key.idx() - 1)));
        }
        if (n.rf != null && contains(n.rf)) {
            include(c, node(n.rf));
        }
        for (EventKey h : n.hbIn) {
            if (contains(h)) {
                include(c, node(h));
            }
        }
        return c;
    }

    /** Joins a source event and its prefix into a clock under construction. */
    private void include(int[] c, Node src) {
        int[] sc = src.clock;
        for (int i = 0; i < sc.length; i++) {
            if (sc[i] > c[i]) {
                c[i] = sc[i];
            }
        }
        int s = slots.find(src.key.tid());
        if (src.key.idx() > c[s]) {
            c[s] = (int) src.key.idx();
        }
    }

    /**
     * The node of an event.
     *
     * @throws IllegalArgumentException if the graph has no such event
     */
    Node node(EventKey key) {
        List<Node> l = tasks.get(key.tid());
        if (l == null || key.idx() < 0 || key.idx() >= l.size()) {
            throw new IllegalArgumentException("no node " + key);
        }
        return l.get((int) key.idx());
    }

    /** Whether the graph has the event. */
    boolean contains(EventKey key) {
        List<Node> l = tasks.get(key.tid());
        return l != null && key.idx() >= 0 && key.idx() < l.size();
    }

    /** The nodes of a task in program order (empty if it has none). */
    List<Node> task(long task) {
        return tasks.getOrDefault(task, List.of());
    }

    /** A read-only view of all tasks' nodes, by task id. */
    SortedMap<Long, List<Node>> tasks() {
        return Collections.unmodifiableSortedMap(tasks);
    }

    /** All nodes in insertion (stamp) order. */
    Collection<Node> nodesByStamp() {
        return byStamp.values();
    }

    /** The receive reading a send, or {@code null}. */
    EventKey readerOf(EventKey send) {
        return readerOf.get(send);
    }

    /** {@code a porf b}. */
    boolean porfBefore(EventKey a, EventKey b) {
        return node(b).inPrefix(a);
    }

    /**
     * Index of a send among its task's sends (counting sends only), the {@code sendIndex} a
     * delivery names.
     *
     * @throws IllegalArgumentException if {@code send} is not a send of this graph
     */
    long sendIndexOf(EventKey send) {
        long i = 0;
        for (Node n : task(send.tid())) {
            if (n.key.equals(send)) {
                return i;
            }
            if (n.isSend()) {
                i++;
            }
        }
        throw new IllegalArgumentException("not a send of this graph: " + send);
    }

    /** The number of events. */
    int size() {
        return byStamp.size();
    }

    /** Whether some task ended in a {@link MpLabel.Block} event. */
    boolean hasBlock() {
        for (Node n : byStamp.values()) {
            if (n.label instanceof MpLabel.Block) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks every node's stored prefix against a from-scratch computation ({@link #CHECK} only).
     *
     * @param where the update just made, for the message
     * @throws IllegalStateException on the first node whose prefix differs, naming both sets
     */
    void checkPrefixes(String where) {
        Map<EventKey, Set<EventKey>> memo = new HashMap<>();
        for (Node n : byStamp.values()) {
            Set<EventKey> expected = prefix(n, memo, new HashSet<>());
            Set<EventKey> stored = n.prefix();
            if (!stored.equals(expected)) {
                throw new IllegalStateException("prefix check after " + where + ": node " + n.key + " has "
                        + new java.util.TreeSet<>(stored) + ", from scratch " + new java.util.TreeSet<>(expected));
            }
        }
    }

    /** Checks that no node has {@code r} in its prefix ({@link #CHECK} only). */
    private void checkNoSuccessor(Node r) {
        for (Node n : byStamp.values()) {
            if (n != r && n.inPrefix(r.key)) {
                throw new IllegalStateException(
                        "prefix check: rf target " + r.key + " has the porf successor " + n.key);
            }
        }
    }

    /**
     * The porf prefix of {@code n} computed from scratch ({@link #checkPrefixes}): the union, over
     * its po predecessor, its rf source and its spawn/join predecessors, of that event and its own
     * prefix.
     *
     * @param memo prefixes already computed in this pass
     * @param onPath the nodes being computed, to detect a porf cycle
     * @throws IllegalStateException if porf has a cycle through {@code n}
     */
    private Set<EventKey> prefix(Node n, Map<EventKey, Set<EventKey>> memo, Set<EventKey> onPath) {
        Set<EventKey> done = memo.get(n.key);
        if (done != null) {
            return done;
        }
        if (!onPath.add(n.key)) {
            throw new IllegalStateException("porf cycle through " + n.key);
        }
        Set<EventKey> out = new HashSet<>();
        if (n.key.idx() > 0) {
            Node pred = node(new EventKey(n.key.tid(), n.key.idx() - 1));
            out.add(pred.key);
            out.addAll(prefix(pred, memo, onPath));
        }
        if (n.rf != null && contains(n.rf)) {
            Node src = node(n.rf);
            out.add(src.key);
            out.addAll(prefix(src, memo, onPath));
        }
        for (EventKey h : n.hbIn) {
            if (contains(h)) {
                Node src = node(h);
                out.add(src.key);
                out.addAll(prefix(src, memo, onPath));
            }
        }
        onPath.remove(n.key);
        Set<EventKey> frozen = Set.copyOf(out);
        memo.put(n.key, frozen);
        return frozen;
    }

    /**
     * The immutable {@code mp.graph} form. A receive that has neither an rf nor ⊥ is left without
     * a reads-from edge, which the consistency check reports.
     */
    ExecutionGraph toExecutionGraph() {
        return toExecutionGraph(guard -> guard);
    }

    /**
     * As {@link #toExecutionGraph()}, where the guard of each receive is replaced by what {@code guards} gives for it,
     * for a caller that must see every evaluation of a guard. Evaluates none itself.
     */
    ExecutionGraph toExecutionGraph(UnaryOperator<Predicate<MpMessage>> guards) {
        ExecutionGraph.Builder b = new ExecutionGraph.Builder();
        for (Node n : byStamp.values()) {
            if (n.isRecv()) {
                b.add(GraphEvent.receive(n.key, (MpLabel.Recv) n.label, guards.apply(n.guard)));
            } else {
                b.add(GraphEvent.of(n.key, n.label));
            }
        }
        for (Node n : byStamp.values()) {
            if (n.isRecv()) {
                if (n.rf != null && contains(n.rf)) {
                    b.readsFrom(n.key, n.rf);
                } else if (n.bottom) {
                    b.readsBottom(n.key);
                }
            } else if (n.isRead()) {
                if (n.rf != null && contains(n.rf)) {
                    b.readsFromWrite(n.key, n.rf);
                } else if (n.bottom) {
                    b.readsInit(n.key);
                }
            }
            for (EventKey h : n.hbIn) {
                if (contains(h)) {
                    b.hb(h, n.key);
                }
            }
        }
        co.forEach(b::co);
        ExecutionGraph eg = b.build();
        if (CHECK) {
            for (Node x : byStamp.values()) {
                for (Node y : byStamp.values()) {
                    if (y.inPrefix(x.key) != eg.porfBefore(x.key, y.key)) {
                        throw new IllegalStateException("prefix check: " + x.key + " porf " + y.key + " is "
                                + y.inPrefix(x.key) + " by the clocks, " + eg.porfBefore(x.key, y.key)
                                + " in the ExecutionGraph");
                    }
                }
            }
        }
        return eg;
    }

    @Override
    public String toString() {
        return "Graph" + byStamp.values();
    }
}
