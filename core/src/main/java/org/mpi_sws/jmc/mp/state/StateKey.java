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
 * <p>The pending messages are compared in the form the delivery rules read them: per destination a
 * bag under {@code asyn} and {@code cd}, per channel a sequence under {@code p2p}, per destination a
 * sequence in emission order under {@code mbox}. Under {@link Identity#VALUE} an entry is the
 * {@link ValueKey} of the message and its clock; the send index is left out, and so is the sender
 * where the structure does not hold it (a receiver is given the message only, never its sender).
 * Under {@link Identity#FINE} an entry also holds the sender and the send index.
 */
public final class StateKey {

    private final Map<Long, LocalKey> locals;
    private final Object buffers;
    private final Object clocks;
    private final int hash;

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
        Map<Long, LocalKey> ls = Collections.unmodifiableMap(new TreeMap<>(locals));
        return new StateKey(ls, bufferKey(buffers, ls.keySet(), identity), clocks == null ? null : clocks.asMap());
    }

    private static Object bufferKey(Buffers b, Collection<Long> tasks, Identity identity) {
        Map<Long, Map<Object, Integer>> asyn = new TreeMap<>();
        Map<Long, Map<Object, Integer>> cd = new TreeMap<>();
        Map<Long, List<Object>> mbox = new TreeMap<>();
        Map<List<Long>, List<Object>> p2p = new HashMap<>();
        for (long dst : tasks) {
            Tid d = Tid.of(dst);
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

    private static List<Object> sequence(List<Pending> ps, Identity identity) {
        List<Object> out = new ArrayList<>(ps.size());
        for (Pending p : ps) {
            out.add(entry(p, identity));
        }
        return out;
    }

    private static void requireKnownSenders(List<Pending> ps, Collection<Long> tasks) {
        for (Pending p : ps) {
            if (!tasks.contains(p.envelope().src().raw())) {
                throw new IllegalArgumentException("a pending message has sender " + p.envelope().src().raw()
                        + ", which is not among the tasks " + tasks);
            }
        }
    }

    private static Object entry(Pending p, Identity identity) {
        ValueKey v = ValueKey.of(p.envelope().value());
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

    @Override
    public boolean equals(Object o) {
        return o instanceof StateKey k
                && k.hash == hash
                && k.locals.equals(locals)
                && k.buffers.equals(buffers)
                && Objects.equals(k.clocks, clocks);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return "StateKey{locals=" + locals + ", buffers=" + buffers + ", clocks=" + clocks + "}";
    }
}
