package org.mpi_sws.jmc.mp.state;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

import org.mpi_sws.jmc.mp.semantics.Buffers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;

/**
 * A finite transition system written out by hand, executed the way the JMC runtime executes a
 * program: from its initial state in every iteration, reporting each stable configuration to a
 * {@link Search} and taking the decision the search answers.
 *
 * <p>A state is a name. Its key is a one-task {@link StateKey} whose only local event is the name,
 * so two states have equal keys iff they have equal names. A state is terminal iff it has no edge;
 * a terminal may be marked blocked. A state may be marked as an error: reaching it is reported with
 * {@link Search#error()} instead of {@link Search#onStable}.
 *
 * <p>Hooks let a test make one iteration behave differently from the recorded one (a drift): a
 * different transcript, a different key, a different set of enabled decisions, an execution that
 * ends early (it reports a stable configuration without decisions), an error or a budget stop of the
 * caller at a given point of an iteration, or a different order in which the enabled decisions are
 * listed.
 */
final class ScriptedSystem {

    /** One edge: a decision and the state it leads to. */
    record Edge(Decision decision, String target) {}

    /** What one iteration did: the decisions it took, the edges it fired, and how it ended. */
    record Iteration(List<Decision> path, List<String> fired, String end) {}

    private final String initial;
    private final Map<String, List<Edge>> edges = new LinkedHashMap<>();
    private final Set<String> blocked = new HashSet<>();
    private final Set<String> errors = new HashSet<>();

    /** The transcript reported at a state in a given iteration (1-based). */
    BiFunction<Integer, String, Object> transcript = (it, s) -> List.of("events of", s, ValueKey.of(1));

    /** Replaces the enabled decisions at a state in a given iteration; {@code null} keeps the script's. */
    BiFunction<Integer, String, List<Decision>> enabledOverride = (it, s) -> null;

    /** Replaces the key reported at a state in a given iteration; {@code null} keeps the script's. */
    BiFunction<Integer, String, StateKey> keyOverride = (it, s) -> null;

    /**
     * Whether an iteration ends by itself at its n-th stable configuration (0-based): the state is
     * reported with no decision enabled, whatever its edges.
     */
    BiPredicate<Integer, Integer> endsAt = (it, n) -> false;

    /**
     * Whether the caller stops an iteration on a budget of its own before its n-th stable
     * configuration (0-based), reported with {@link Search#bound()}.
     */
    BiPredicate<Integer, Integer> boundBefore = (it, n) -> false;

    /**
     * Whether an iteration reports an error before its n-th stable configuration (0-based), in place
     * of that configuration, whatever state it is in.
     */
    BiPredicate<Integer, Integer> errorBefore = (it, n) -> false;

    /** Whether the enabled decisions of a given iteration are listed in reverse script order. */
    BiPredicate<Integer, String> reversed = (it, s) -> false;

    ScriptedSystem(String initial) {
        this.initial = initial;
        edges.put(initial, new ArrayList<>());
    }

    /** Adds an edge, creating both states if needed. */
    ScriptedSystem edge(String from, Decision d, String to) {
        edges.computeIfAbsent(from, k -> new ArrayList<>()).add(new Edge(d, to));
        edges.computeIfAbsent(to, k -> new ArrayList<>());
        return this;
    }

    ScriptedSystem blocked(String state) {
        blocked.add(state);
        return this;
    }

    ScriptedSystem error(String state) {
        errors.add(state);
        return this;
    }

    /** The key of a state: one task whose trace is the state's name. */
    static StateKey key(String state) {
        return StateKey.of(
                Map.of(1L, new LocalKey(LocalKey.MAIN, List.of(state), null)),
                Buffers.withoutClocks(),
                null,
                Identity.VALUE);
    }

    /** Every edge as {@code "state-decision"}. */
    Set<String> allEdges() {
        Set<String> out = new HashSet<>();
        edges.forEach((s, es) -> es.forEach(e -> out.add(s + "-" + e.decision())));
        return out;
    }

    /** The state a decision leads to from a state, or {@code null} if no such edge exists. */
    String target(String from, Decision d) {
        for (Edge e : edges.get(from)) {
            if (e.decision().equals(d)) {
                return e.target();
            }
        }
        return null;
    }

    /** Follows a path of decisions from the initial state. */
    String replay(List<Decision> path) {
        String cur = initial;
        for (Decision d : path) {
            cur = target(cur, d);
            assertNotNull(cur, "the path " + path + " does not exist in the script");
        }
        return cur;
    }

    boolean isError(String state) {
        return errors.contains(state);
    }

    /**
     * Runs the search to its end, one execution per iteration.
     *
     * @param search the search
     * @param maxIterations a cap that turns a search that never ends into a test failure
     * @return the iterations, in order
     */
    List<Iteration> explore(Search search, int maxIterations) {
        List<Iteration> out = new ArrayList<>();
        int it = 0;
        while (true) {
            it++;
            if (it > maxIterations) {
                fail("the search did not end within " + maxIterations + " iterations");
            }
            search.beginIteration();
            String cur = initial;
            List<Decision> path = new ArrayList<>();
            List<String> fired = new ArrayList<>();
            String end;
            int stable = 0;
            while (true) {
                if (errors.contains(cur) || errorBefore.test(it, stable)) {
                    search.error();
                    end = "ERROR:" + cur;
                    break;
                }
                if (boundBefore.test(it, stable)) {
                    search.bound();
                    end = "STOPPED:" + cur;
                    break;
                }
                List<Decision> enabled = endsAt.test(it, stable) ? List.of() : enabledOverride.apply(it, cur);
                if (enabled == null) {
                    enabled = new ArrayList<>();
                    for (Edge e : edges.get(cur)) {
                        enabled.add(e.decision());
                    }
                    if (reversed.test(it, cur)) {
                        java.util.Collections.reverse(enabled);
                    }
                }
                StateKey key = keyOverride.apply(it, cur);
                Search.Step step = search.onStable(key == null ? key(cur) : key, enabled, transcript.apply(it, cur));
                stable++;
                Search.Step.Kind kind = step.kind();
                if (kind == Search.Step.Kind.FIRE) {
                    Decision d = step.decision();
                    String next = target(cur, d);
                    if (next == null) {
                        fail("the search fired " + d + " at " + cur + ", which has no such edge");
                    }
                    path.add(d);
                    fired.add(cur + "-" + d);
                    cur = next;
                    continue;
                }
                if (kind == Search.Step.Kind.TERMINAL) {
                    search.terminal(blocked.contains(cur));
                }
                end = kind + ":" + cur;
                break;
            }
            out.add(new Iteration(List.copyOf(path), List.copyOf(fired), end));
            if (!search.endIteration()) {
                return out;
            }
        }
    }
}
