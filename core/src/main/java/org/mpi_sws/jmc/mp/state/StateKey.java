package org.mpi_sws.jmc.mp.state;

import org.mpi_sws.jmc.mp.consistency.TaskClocks;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.semantics.Buffers;
import org.mpi_sws.jmc.mp.semantics.Pending;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * The key of a global state: the {@link LocalKey} of every task, the pending messages, and the task
 * clocks if the program uses causal delivery. Two configurations with equal keys are the same state
 * for the search.
 *
 * <p>The pending messages are compared in the form the delivery rules ({@link
 * org.mpi_sws.jmc.mp.semantics.Delivery}) read them: per destination a bag under {@code asyn} ({@link
 * CommunicationModel#ASYN}) and {@code cd} ({@link CommunicationModel#CD}, causal delivery), per channel a
 * sequence under {@code p2p} ({@link CommunicationModel#P2P}), per destination a sequence in emission order
 * under {@code mbox} ({@link CommunicationModel#MBOX}). Under {@link Identity#VALUE} an entry is the {@link
 * ValueKey} of the message and its clock; the send index is left out, and so is the sender where the
 * structure does not hold it (a receiver is given the message only, never its sender). Under {@link
 * Identity#FINE} an entry also holds the sender and the send index.
 */
public final class StateKey {

    /** The key of every task, by task id; unmodifiable. */
    private final Map<Long, LocalKey> locals;

    /**
     * The pending messages in comparable form, as {@link #bufferKey} builds them. Held as an {@code Object}
     * because it is only ever compared and printed.
     */
    private final Object buffers;

    /**
     * The clock of every task, by task id, where a task without an entry has the empty clock; {@code null} if
     * the program uses no causal delivery.
     */
    private final Object clocks;

    /**
     * The hash code, computed once: a key is hashed at every lookup among the visited states, and its parts
     * can be large.
     */
    private final int hash;

    /**
     * Creates a key from parts that no longer change.
     *
     * @param locals the key of every task
     * @param buffers the pending messages in comparable form
     * @param clocks the task clocks, or {@code null}
     */
    private StateKey(Map<Long, LocalKey> locals, Object buffers, Object clocks) {
        this.locals = locals;
        this.buffers = buffers;
        this.clocks = clocks;
        this.hash = Objects.hash(locals, buffers, clocks);
    }

    /**
     * Builds the key of a configuration.
     *
     * @param locals the key of every task created so far, by task id
     * @param buffers the pending messages
     * @param clocks the task clocks, or {@code null} if the program uses no causal delivery
     * @param identity the identity in force
     * @return the key
     * @throws IllegalArgumentException if a pending message has a sender or a destination that is not a
     *     key of {@code locals}
     */
    public static StateKey of(Map<Long, LocalKey> locals, Buffers buffers, TaskClocks clocks, Identity identity) {
        Objects.requireNonNull(identity, "identity");
        // Copied, since the caller may go on using its map. The ids double as the set of tasks whose messages
        // are collected.
        Map<Long, LocalKey> ls = Collections.unmodifiableMap(new TreeMap<>(locals));
        return new StateKey(ls, bufferKey(buffers, ls.keySet(), identity), clocks == null ? null : clocks.asMap());
    }

    /**
     * Brings the pending messages into comparable form: one map per communication model. Under {@code asyn}
     * and {@code cd} it maps a destination to a bag (an entry to its number of occurrences), under {@code
     * mbox} a destination to a sequence, under {@code p2p} a pair (sender, destination) to a sequence. A
     * destination or channel without messages has no entry.
     *
     * @param b the pending messages
     * @param tasks the ids of all tasks of the configuration
     * @param identity the identity in force
     * @return an object with value equality
     * @throws IllegalArgumentException if a message has a sender or a destination that is not in {@code
     *     tasks}
     */
    private static Object bufferKey(Buffers b, Collection<Long> tasks, Identity identity) {
        Map<Long, Map<Object, Integer>> asyn = new TreeMap<>();
        Map<Long, Map<Object, Integer>> cd = new TreeMap<>();
        Map<Long, List<Object>> mbox = new TreeMap<>();
        // A hash map: the pairs that name a channel are lists, which have no order to sort by.
        Map<List<Long>, List<Object>> p2p = new HashMap<>();
        for (long dst : tasks) {
            Tid d = Tid.of(dst);
            // Under these three models an entry need not show its sender, so an unknown sender would pass
            // unnoticed into the key. Under p2p the channels are looked up by sender, and a message of an
            // unknown one is found by the count below.
            requireKnownSenders(b.pending(CommunicationModel.ASYN, d), tasks);
            requireKnownSenders(b.pending(CommunicationModel.CD, d), tasks);
            requireKnownSenders(b.pending(CommunicationModel.MBOX, d), tasks);
            bag(asyn, dst, b.pending(CommunicationModel.ASYN, d), identity);
            bag(cd, dst, b.pending(CommunicationModel.CD, d), identity);
            List<Object> m = sequence(b.pending(CommunicationModel.MBOX, d), identity);
            if (!m.isEmpty()) {
                mbox.put(dst, m);
            }
            for (long src : tasks) {
                List<Object> q = sequence(b.pendingP2p(Tid.of(src), d), identity);
                if (!q.isEmpty()) {
                    p2p.put(List.of(src, dst), q);
                }
            }
        }
        // The buffers were queried task by task, so a message to an unknown destination, or on a channel of
        // an unknown sender, was never seen. Dropping it would give two different states the same key.
        // Comparing the number of messages collected with the number pending detects it.
        int counted = 0;
        for (Map<Object, Integer> bag : asyn.values()) {
            counted += bag.values().stream().mapToInt(Integer::intValue).sum();
        }
        for (Map<Object, Integer> bag : cd.values()) {
            counted += bag.values().stream().mapToInt(Integer::intValue).sum();
        }
        for (List<Object> q : mbox.values()) {
            counted += q.size();
        }
        for (List<Object> q : p2p.values()) {
            counted += q.size();
        }
        if (counted != b.size()) {
            throw new IllegalArgumentException("a pending message has a sender or a destination that is not among"
                    + " the tasks " + tasks + " (" + counted + " of " + b.size() + " messages found)");
        }
        return List.of(asyn, cd, mbox, p2p);
    }

    /**
     * Adds the bag of one destination to a map; nothing is added for an empty list, so that maps with the
     * same messages are equal.
     *
     * @param into the map to add to
     * @param dst the destination
     * @param ps the messages pending for it
     * @param identity the identity in force
     */
    private static void bag(Map<Long, Map<Object, Integer>> into, long dst, List<Pending> ps, Identity identity) {
        if (ps.isEmpty()) {
            return;
        }
        Map<Object, Integer> bag = new HashMap<>();
        for (Pending p : ps) {
            bag.merge(entry(p, identity), 1, Integer::sum);
        }
        into.put(dst, bag);
    }

    /**
     * The entries of a list of messages, in its order.
     *
     * @param ps the messages
     * @param identity the identity in force
     * @return a new list, empty if there is no message
     */
    private static List<Object> sequence(List<Pending> ps, Identity identity) {
        List<Object> out = new ArrayList<>(ps.size());
        for (Pending p : ps) {
            out.add(entry(p, identity));
        }
        return out;
    }

    /**
     * Checks that every message comes from a task of the configuration.
     *
     * @param ps the messages
     * @param tasks the ids of all tasks
     * @throws IllegalArgumentException if a sender is not in {@code tasks}
     */
    private static void requireKnownSenders(List<Pending> ps, Collection<Long> tasks) {
        for (Pending p : ps) {
            if (!tasks.contains(p.envelope().src().raw())) {
                throw new IllegalArgumentException("a pending message has sender " + p.envelope().src().raw()
                        + ", which is not among the tasks " + tasks);
            }
        }
    }

    /**
     * What the key holds of one message: its value and clock, and under {@link Identity#FINE} also the send
     * it is.
     *
     * @param p the message
     * @param identity the identity in force
     * @return a list with value equality
     */
    private static Object entry(Pending p, Identity identity) {
        ValueKey v = ValueKey.of(p.envelope().value());
        // Not List.of, which refuses null: the clock is null if the program uses no causal delivery.
        return identity == Identity.FINE
                ? Arrays.asList(p.envelope().src().raw(), p.envelope().sendIndex(), v, p.clock())
                : Arrays.asList(v, p.clock());
    }

    /**
     * The key of one task.
     *
     * @param task the task id
     * @return its key, or {@code null} if the configuration has no such task
     */
    public LocalKey local(long task) {
        return locals.get(task);
    }

    /**
     * Whether the argument is the key of the same state: equal task keys, pending messages and clocks.
     *
     * @param o the object to compare with
     * @return {@code true} iff {@code o} is an equal key
     */
    @Override
    public boolean equals(Object o) {
        return o instanceof StateKey k
                // The stored hash codes come first: they tell most different keys apart without comparing the
                // parts.
                && k.hash == hash
                && k.locals.equals(locals)
                && k.buffers.equals(buffers)
                && Objects.equals(k.clocks, clocks);
    }

    /**
     * The hash code computed at construction.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return hash;
    }

    /**
     * The parts of the key as text, for messages about two states that differ.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return "StateKey{locals=" + locals + ", buffers=" + buffers + ", clocks=" + clocks + "}";
    }
}
