package org.mpi_sws.jmc.strategies.jmt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Explores the valid executions of a program under the Java memory model (JLS §17.4.8) as the
 * executions of the reachable {@link LazyState lazy states}, and reports each of them once.
 *
 * <p>The exploration is a depth-first traversal of a tree. Its roots are the lazy states of
 * the executions without unjustified reads. A state is visited from its <em>parent</em> only:
 * the first state, in a fixed order of candidate predecessors, that has a lazy step to it and
 * is itself reachable. No set of visited states is kept. Whether a candidate predecessor is
 * reachable is decided by the same rule; these decisions are remembered.
 *
 * <p>An execution can be the execution of several lazy states. It is reported at the least
 * reachable one, in a fixed order of obligations and frozen edges.
 *
 * <p>The executions themselves come from runs of the program, which the explorer requests
 * through {@link Runs}: the roots, the successors of a state (the <em>extensions</em> of its
 * execution) and its candidate predecessors (the executions with fewer pinned reads).
 */
final class JmtExplorer {

    /** Runs the program. */
    interface Runs {
        /**
         * Performs one run for a request, with the choices of a trail.
         *
         * @return the execution of the run, or {@code null} if the run does not satisfy the
         *     request
         */
        KeyedExecution run(RunRequest request, ChoiceTrail trail) throws InterruptedException;
    }

    /** Thrown to end the exploration when a reported execution has an assertion failure. */
    static final class FailureReported extends RuntimeException {
        FailureReported(Throwable failure) {
            // Not the text of the failure, which can be code of the program.
            super("a valid execution has a failure", failure);
        }
    }

    /** The largest number of frozen edges whose subsets are enumerated. */
    private static final int MAX_EDGES = 20;

    private final Runs runs;

    /** The executions seen so far, by signature: equal executions are one object. */
    private final Map<String, KeyedExecution> executions = new HashMap<>();

    /** The executions generated for each set of pins asked for. */
    private final Map<String, List<KeyedExecution>> generated = new HashMap<>();

    /** The extensions generated so far, by what the search for them depends on. */
    private final Map<String, List<KeyedExecution>> extended = new HashMap<>();

    /** The decisions on reachability made so far. */
    private final Map<LazyState, Boolean> reachable = new HashMap<>();

    private int reported;
    private int visited;

    JmtExplorer(Runs runs) {
        this.runs = runs;
    }

    /** The number of executions reported so far. */
    int reported() {
        return reported;
    }

    /** The number of lazy states visited so far. */
    int visited() {
        return visited;
    }

    /**
     * Explores all valid executions.
     *
     * @throws FailureReported if a valid execution has an assertion failure
     * @throws InterruptedException if the thread is interrupted while it waits for a run
     */
    void explore() throws InterruptedException {
        for (KeyedExecution e : generate(new RunRequest(new TreeMap<>(), null, Set.of()))) {
            explore(new LazyState(e, Map.of(), Set.of()));
        }
    }

    private void explore(LazyState s) throws InterruptedException {
        visited++;
        if (isCanonical(s)) {
            reported++;
            if (s.execution.failure() != null) {
                throw new FailureReported(s.execution.failure());
            }
        }
        for (LazyState t : successors(s)) {
            if (s.equals(parent(t))) {
                explore(t);
            }
        }
    }

    private KeyedExecution intern(KeyedExecution e) {
        KeyedExecution known = executions.putIfAbsent(e.signature, e);
        if (known == null) {
            return e;
        }
        if (known.failure() == null) {
            known.setFailure(e.failure());
        }
        return known;
    }

    /** All executions of a request, ordered by their signatures. */
    private List<KeyedExecution> generate(RunRequest request) throws InterruptedException {
        Set<KeyedExecution> out = new LinkedHashSet<>();
        ChoiceTrail trail = new ChoiceTrail();
        do {
            KeyedExecution e = runs.run(request, trail);
            if (e != null) {
                out.add(intern(e));
            }
        } while (trail.advance());
        List<KeyedExecution> sorted = new ArrayList<>(out);
        sorted.sort(Comparator.comparing(e -> e.signature));
        return sorted;
    }

    /** The executions in which exactly the pinned reads are unjustified; remembered. */
    private List<KeyedExecution> generate(Map<ActionKey, RunRequest.Pin> pins)
            throws InterruptedException {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<ActionKey, RunRequest.Pin> pin : pins.entrySet()) {
            text.append(pin.getKey()).append('<').append(pin.getValue().source).append('=');
            text.append(pin.getValue().name).append('\n');
        }
        List<KeyedExecution> known = generated.get(text.toString());
        if (known == null) {
            known = generate(new RunRequest(pins, null, Set.of()));
            generated.put(text.toString(), known);
        }
        return known;
    }

    /**
     * The extensions of an execution for a committed set; remembered. The search uses the
     * execution only through its pins, its reads outside the committed set, its writes with
     * their values, and the order of the committed accesses to volatile fields, so that
     * executions that agree on these have the same extensions.
     */
    private List<KeyedExecution> extensions(KeyedExecution e, Set<ActionKey> committed)
            throws InterruptedException {
        Map<ActionKey, RunRequest.Pin> pins = RunRequest.pinsOf(e);
        StringBuilder text = new StringBuilder();
        for (Map.Entry<ActionKey, RunRequest.Pin> pin : pins.entrySet()) {
            text.append(pin.getKey()).append('<').append(pin.getValue().source).append('=');
            text.append(pin.getValue().name).append('\n');
        }
        text.append("committed ").append(committed).append('\n');
        List<ActionKey> ordered = new ArrayList<>();
        for (ActionKey k : committed) {
            if (e.position.containsKey(k)) {
                ordered.add(k);
            }
        }
        ordered.sort(Comparator.comparing(e.position::get));
        text.append("order ").append(ordered).append('\n');
        for (ActionKey r : e.reads) {
            if (!committed.contains(r)) {
                text.append("read ").append(r).append('\n');
            }
        }
        for (ActionKey w : e.writes) {
            if (w.kind != ActionKey.Kind.INIT) {
                text.append(w).append('=').append(e.valueName.get(w)).append('\n');
            }
        }
        List<KeyedExecution> known = extended.get(text.toString());
        if (known == null) {
            known = generate(new RunRequest(pins, e, committed));
            extended.put(text.toString(), known);
        }
        return known;
    }

    /** The states with a lazy step from {@code s}. */
    private List<LazyState> successors(LazyState s) throws InterruptedException {
        KeyedExecution e = s.execution;
        List<LazyState> out = new ArrayList<>();
        Set<ActionKey> committed = s.committed();
        if (!canExtend(e, committed)) {
            return out;
        }
        for (KeyedExecution next : extensions(e, committed)) {
            Set<ActionKey> batch = new TreeSet<>(next.unjustified);
            batch.removeAll(e.unjustified);
            LazyState t = s.step(batch, next);
            if (t != null) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * Whether an execution has a read that an extension can pin: a read of a field that is not
     * volatile, outside the committed set, with a write of its location other than the
     * initialization that is not ordered with the read by happens-before. A lazy step commits
     * the read and the write and keeps the happens-before order of committed actions, and the
     * source of an unjustified read is not ordered with it. Without such a read the search for
     * extensions needs no run.
     */
    private static boolean canExtend(KeyedExecution e, Set<ActionKey> committed) {
        for (ActionKey r : e.reads) {
            if (committed.contains(r) || e.position.containsKey(r)) {
                continue;
            }
            for (ActionKey w : e.writes) {
                if (w.kind == ActionKey.Kind.WRITE
                        && w.location.equals(r.location)
                        && !e.happensBefore(w, r)
                        && !e.happensBefore(r, w)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The non-empty subsets of a set, smaller ones first, in a fixed order. */
    private static <T extends Comparable<T>> List<Set<T>> subsets(Set<T> set, boolean withEmpty) {
        List<T> items = new ArrayList<>(new TreeSet<>(set));
        if (items.size() > MAX_EDGES) {
            throw new IllegalStateException(
                    "the exploration enumerates the subsets of a set of "
                            + items.size()
                            + " elements; at most "
                            + MAX_EDGES
                            + " are supported");
        }
        List<Set<T>> out = new ArrayList<>();
        for (int mask = withEmpty ? 0 : 1; mask < (1 << items.size()); mask++) {
            Set<T> subset = new TreeSet<>();
            for (int i = 0; i < items.size(); i++) {
                if ((mask & (1 << i)) != 0) {
                    subset.add(items.get(i));
                }
            }
            out.add(subset);
        }
        out.sort(Comparator.<Set<T>>comparingInt(Set::size).thenComparing(Object::toString));
        return out;
    }

    /**
     * The parent of a state with an unjustified read, or {@code null} if the state is not
     * reachable. A candidate predecessor has the unjustified reads of the state without a
     * batch, the obligations of the remaining ones, and a subset of the frozen edges.
     */
    private LazyState parent(LazyState c) throws InterruptedException {
        KeyedExecution next = c.execution;
        Map<ActionKey, RunRequest.Pin> pins = RunRequest.pinsOf(next);
        for (Set<ActionKey> batch : subsets(next.unjustified, false)) {
            Map<ActionKey, RunRequest.Pin> fewerPins = new TreeMap<>(pins);
            Map<ActionKey, ActionKey> fewer = new TreeMap<>(c.obligations);
            fewerPins.keySet().removeAll(batch);
            fewer.keySet().removeAll(batch);
            for (KeyedExecution e : generate(fewerPins)) {
                for (Set<ActionKey.Edge> z : subsets(c.frozen, true)) {
                    LazyState p = new LazyState(e, fewer, z);
                    if (c.equals(p.step(batch, next)) && isReachable(p)) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    private boolean isReachable(LazyState s) throws InterruptedException {
        if (s.execution.unjustified.isEmpty()) {
            return s.obligations.isEmpty() && s.frozen.isEmpty();
        }
        Boolean known = reachable.get(s);
        if (known == null) {
            known = parent(s) != null;
            reachable.put(s, known);
        }
        return known;
    }

    /**
     * Whether {@code s} is the least reachable lazy state with its execution, in the order that
     * compares the obligations and then the frozen edges. The other lazy states with this
     * execution are enumerated: an obligation of a read is the initialization or a write of
     * its location, and the frozen edges are a set of synchronizes-with edges.
     */
    private boolean isCanonical(LazyState s) throws InterruptedException {
        KeyedExecution e = s.execution;
        if (e.unjustified.isEmpty()) {
            return true;
        }
        List<Map<ActionKey, ActionKey>> assignments = new ArrayList<>();
        assignments.add(new TreeMap<>());
        for (ActionKey r : e.unjustified) {
            List<Map<ActionKey, ActionKey>> more = new ArrayList<>();
            for (ActionKey w : e.writes) {
                if (!w.equals(ActionKey.INIT) && !w.location.equals(r.location)) {
                    continue;
                }
                for (Map<ActionKey, ActionKey> o : assignments) {
                    Map<ActionKey, ActionKey> o2 = new TreeMap<>(o);
                    o2.put(r, w);
                    more.add(o2);
                }
            }
            assignments = more;
        }
        String own = s.obligations.toString();
        String ownFrozen = s.frozen.toString();
        List<Set<ActionKey.Edge>> edgeSets = subsets(e.synchronizesWith, true);
        for (Map<ActionKey, ActionKey> o : assignments) {
            int c = o.toString().compareTo(own);
            if (c > 0) {
                continue;
            }
            for (Set<ActionKey.Edge> z : edgeSets) {
                if (c == 0 && z.toString().compareTo(ownFrozen) >= 0) {
                    continue;
                }
                if (isReachable(new LazyState(e, o, z))) {
                    return false;
                }
            }
        }
        return true;
    }
}
