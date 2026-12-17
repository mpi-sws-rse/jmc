package org.mpi_sws.jmc.strategies.jmt;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A state of the exploration of the valid executions (JLS §17.4.8): an execution, one
 * <em>obligation</em> for each of its unjustified reads, and a set of frozen
 * synchronizes-with edges.
 *
 * <p>The causality requirements of the Java memory model define an execution as valid if a
 * sequence of executions with growing sets of <em>committed</em> actions leads to it. A lazy
 * state stands for the point of such a sequence at which the committed actions are
 *
 * <ul>
 *   <li>the initialization of memory,
 *   <li>the unjustified reads of the execution (the reads whose source does not happen before
 *       them),
 *   <li>their obligations: for each such read, the write it read when it was committed,
 *   <li>and the source of every committed read.
 * </ul>
 *
 * <p>A <em>lazy step</em> ({@link #step}) commits a batch of further reads and replaces the
 * execution by one in which exactly these reads become unjustified. An execution is valid iff
 * it is the execution of a lazy state reachable from a state without unjustified reads.
 */
final class LazyState {

    final KeyedExecution execution;

    /** For each unjustified read of the execution, its obligation. */
    final Map<ActionKey, ActionKey> obligations;

    final Set<ActionKey.Edge> frozen;

    LazyState(
            KeyedExecution execution,
            Map<ActionKey, ActionKey> obligations,
            Set<ActionKey.Edge> frozen) {
        this.execution = execution;
        this.obligations = Collections.unmodifiableMap(new TreeMap<>(obligations));
        this.frozen = Collections.unmodifiableSet(new TreeSet<>(frozen));
    }

    /** The committed actions of this state. */
    Set<ActionKey> committed() {
        Set<ActionKey> k = new TreeSet<>(execution.unjustified);
        k.add(ActionKey.INIT);
        k.addAll(obligations.values());
        return execution.closure(k);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof LazyState)) {
            return false;
        }
        LazyState other = (LazyState) o;
        return execution == other.execution
                && obligations.equals(other.obligations)
                && frozen.equals(other.frozen);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * System.identityHashCode(execution) + obligations.hashCode())
                + frozen.hashCode();
    }

    /**
     * Whether an execution with two sets of committed actions and a set of frozen edges is a
     * stage of a justification: the unjustified reads were committed before; a read committed
     * now reads a write committed before; the frozen edges are synchronizes-with edges.
     */
    private static boolean isStage(
            KeyedExecution e,
            Set<ActionKey> before,
            Set<ActionKey> commit,
            Set<ActionKey.Edge> frozen) {
        if (!before.contains(ActionKey.INIT)
                || !commit.containsAll(before)
                || !e.actions.containsAll(commit)
                || !before.containsAll(e.unjustified)
                || !e.synchronizesWith.containsAll(frozen)) {
            return false;
        }
        for (ActionKey r : commit) {
            if (r.isRead() && !before.contains(r) && !before.contains(e.source.get(r))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the execution may change from {@code e} to {@code next} when {@code before} and
     * {@code commit} are the committed sets: the committed actions keep their happens-before
     * and synchronization order and the values they write; a read committed before keeps its
     * source; a read committed now reads, in {@code next}, a write committed before.
     */
    private static boolean mayChange(
            KeyedExecution e, Set<ActionKey> before, Set<ActionKey> commit, KeyedExecution next) {
        if (!next.actions.containsAll(commit)) {
            return false;
        }
        for (ActionKey a : commit) {
            for (ActionKey b : commit) {
                if (e.happensBefore(a, b) != next.happensBefore(a, b)
                        || e.synchronizedBefore(a, b) != next.synchronizedBefore(a, b)) {
                    return false;
                }
            }
            if (a.isWrite()
                    && a.kind != ActionKey.Kind.INIT
                    && !e.valueName.get(a).equals(next.valueName.get(a))) {
                return false;
            }
            if (a.isRead()) {
                ActionKey source = next.source.get(a);
                if (before.contains(a) ? !source.equals(e.source.get(a)) : !before.contains(source)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Set<ActionKey.Edge> union(Set<ActionKey.Edge> a, Set<ActionKey.Edge> b) {
        Set<ActionKey.Edge> out = new TreeSet<>(a);
        out.addAll(b);
        return out;
    }

    /**
     * The lazy state reached from this one by committing the reads of {@code batch} and
     * changing the execution to {@code next}, or {@code null} if there is no such lazy step.
     *
     * <p>The step commits the sources of the batch in the old and in the new execution (with
     * the sources of their reads, a source before its read), then the batch, then changes the
     * execution. The obligation of a read of the batch is its source in the old execution.
     */
    LazyState step(Set<ActionKey> batch, KeyedExecution next) {
        KeyedExecution e = execution;
        Set<ActionKey> expected = new TreeSet<>(e.unjustified);
        expected.addAll(batch);
        if (batch.isEmpty()
                || !next.unjustified.equals(expected)
                || !Collections.disjoint(e.unjustified, batch)
                || !e.actions.containsAll(batch)
                || !next.actions.containsAll(batch)) {
            return null;
        }
        Set<ActionKey> k = committed();
        if (!Collections.disjoint(batch, k)) {
            return null;
        }
        Map<ActionKey, ActionKey> newObligations = new TreeMap<>(obligations);
        Set<ActionKey> sources = new TreeSet<>();
        for (ActionKey r : batch) {
            newObligations.put(r, e.source.get(r));
            sources.add(e.source.get(r));
            sources.add(next.source.get(r));
        }
        if (!e.actions.containsAll(sources)) {
            return null;
        }
        Set<ActionKey> withSources = new TreeSet<>(k);
        withSources.addAll(sources);
        Set<ActionKey> k1 = e.closure(withSources);
        Set<ActionKey> k2 = new TreeSet<>(k1);
        k2.addAll(batch);
        if (!isStage(e, k, k, frozen)) {
            return null;
        }
        // Commit the new actions of k1 in layers: a read is committed after its source.
        Set<ActionKey> before = k;
        Set<ActionKey> done = k;
        Set<ActionKey.Edge> z = frozen;
        while (!done.equals(k1)) {
            Set<ActionKey> grown = new TreeSet<>(done);
            for (ActionKey x : k1) {
                if (!done.contains(x) && (!x.isRead() || done.contains(e.source.get(x)))) {
                    grown.add(x);
                }
            }
            if (grown.equals(done)) {
                return null;
            }
            z = union(z, e.frozen(grown));
            if (!mayChange(e, before, done, e) || !isStage(e, done, grown, z)) {
                return null;
            }
            before = done;
            done = grown;
        }
        Set<ActionKey.Edge> zb = union(z, e.frozen(k2));
        if (!mayChange(e, before, done, e) || !isStage(e, k1, k2, zb)) {
            return null;
        }
        Set<ActionKey.Edge> zc = union(zb, next.frozen(k2));
        if (!mayChange(e, k1, k2, next) || !isStage(next, k2, k2, zc)) {
            return null;
        }
        return new LazyState(next, newObligations, zc);
    }
}
