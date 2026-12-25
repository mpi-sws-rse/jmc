package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.strategies.must.C5Program.Act;
import org.mpi_sws.jmc.strategies.must.C5Program.Behaviour;
import org.mpi_sws.jmc.strategies.must.C5Program.Env;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A program whose processes are automata: the next action is a function of a state, and the state after an event one of
 * the state before and the answer. A process declares its state in the states chosen by {@code declares}; so O-D holds
 * by construction. A state in which it fails, or stands at a failed assume, can be declared like any other, as in {@code
 * loop { checkpoint(s); check(inv(s)); s = f(s, recv()) }}: premise (E) of T0.md 12.1 forbids only a declaration after
 * the failure or the assume. No machine has a choice with one option.
 *
 * <p>{@link #reach} searches the original program, without any cut and without keys of executions, over the vectors of
 * states and pending messages. If it ends, its results are exact for the unbounded program: the future of an execution
 * is a function of that vector (h of T0.md). So the claim of T0 can be tested, and not only the enumeration. It is made
 * in breadth and gives up at a number of vectors, of pending messages, or of steps: a program may have no bound.
 *
 * <p>With a {@link C6Oracle.Mode} it searches over the keys of T0.md 1.3 or 12.1 in place of the states: over the
 * abstraction alpha. By Lemma 1.1 the key after an event is a function of the key before it and the answer; here it is
 * computed so, step by step, and not from an execution as in {@link C6Oracle}. The search in breadth finds for each
 * value the least number of events of an execution that has it.
 */
record C6Machine(String name, List<Proc> processes) {

    /** The action in a state. */
    interface Action {
        Act of(Env env, String state);
    }

    /** The state after an answer. */
    interface Step {
        String after(String state, Object answer);
    }

    record Proc(String first, Action action, Step step, Predicate<String> declares) {
        String state(List<Object> got) {
            String s = first;
            for (Object a : got) {
                s = step.after(s, a);
            }
            return s;
        }
    }

    static Env env(int processes) {
        List<Tid> tids = new ArrayList<>();
        for (int p = 0; p < processes; p++) {
            tids.add(Tid.of(C5Program.task(p), "r" + p));
        }
        return new Env(tids);
    }

    C5Program program(CommunicationModel model) {
        List<Behaviour> all = new ArrayList<>();
        for (Proc p : processes) {
            all.add((env, got) -> {
                String s = p.state(got);
                Act a = p.action().of(env, s);
                return p.declares().test(s) ? new C5Program.Declare(C5Program.state(s), a) : a;
            });
        }
        return new C5Program(name, model, all);
    }

    /** The vector of states and pending messages of an execution, as {@link #reach} names it. */
    String value(List<List<Object>> got, String pending) {
        StringBuilder b = new StringBuilder();
        for (int p = 0; p < processes.size(); p++) {
            b.append(processes.get(p).state(got.get(p))).append('|');
        }
        return b.append(' ').append(pending).toString();
    }

    private static String declared(String state) {
        return "declared<" + state + ">";
    }

    /** The key of a process without events. */
    private String firstKey(int p, C6Oracle.Mode mode) {
        Proc q = processes.get(p);
        return mode == C6Oracle.Mode.DECLARED && q.declares().test(q.first()) ? declared(q.first()) : "start";
    }

    /** The key after an answer; {@code before} and {@code after} are the states. */
    private String nextKey(int p, C6Oracle.Mode mode, String key, String before, Object answer, String after) {
        Predicate<String> declares = processes.get(p).declares();
        if (mode == C6Oracle.Mode.DECLARED && declares.test(after)) {
            return declared(after);
        }
        String text = answer instanceof Integer i ? "n" + i : answer instanceof MpMessage m ? C6Oracle.canon(m) : "-";
        return (mode == C6Oracle.Mode.RAW && declares.test(before) ? declared(before) : key) + ";" + text;
    }

    /** alpha of an execution with these answers, as {@link #reach} names it. */
    String value(C6Oracle.Mode mode, List<List<Object>> got, String pending) {
        StringBuilder b = new StringBuilder();
        for (int p = 0; p < processes.size(); p++) {
            String key = firstKey(p, mode);
            String state = processes.get(p).first();
            for (Object answer : got.get(p)) {
                String after = processes.get(p).step().after(state, answer);
                key = nextKey(p, mode, key, state, answer, after);
                state = after;
            }
            b.append(key).append('|');
        }
        return b.append(' ').append(pending).toString();
    }

    /**
     * @param sizes all reachable vectors, each with the least number of events after which it is reached
     * @param kinds the reachable failures
     * @param deadlock whether an execution ends with a process stuck at a receive: Corollary 6.1 (i)
     * @param assumeOnly whether one ends with a process at a failed assume, and none stuck at a receive
     * @param infinite whether there is an infinite execution
     * @param gaveUp why the search was given up, or null; then the other results are lower bounds
     */
    record Reach(Map<String, Integer> sizes, Set<C5Program.Kind> kinds, boolean deadlock, boolean assumeOnly,
                 boolean infinite, String gaveUp) {
        boolean finite() {
            return gaveUp == null;
        }

        Set<String> values() {
            return sizes.keySet();
        }
    }

    private record Pend(int src, int dst, MpMessage value) {}

    /** The keys are those of the mode of the search; without a mode they are the states. */
    private record Config(List<String> states, List<String> keys, List<Pend> pending, int size) {}

    private String text(Config c, CommunicationModel model) {
        List<List<String>> bySender = new ArrayList<>();
        for (int p = 0; p < processes.size(); p++) {
            bySender.add(new ArrayList<>());
        }
        c.pending().forEach(m -> bySender.get(m.src()).add(C6Oracle.pendingText(m.dst(), m.value())));
        return String.join("|", c.keys()) + "| " + C6Oracle.pendingText(bySender, model);
    }

    /** With at most 64 pending messages, and 50 million steps times pending messages. */
    Reach reach(CommunicationModel model, int limit) {
        return reach(model, limit, 64, 50_000_000);
    }

    Reach reach(CommunicationModel model, int limit, int maxPending, long maxWork) {
        return reach(model, null, limit, maxPending, maxWork, Integer.MAX_VALUE);
    }

    /**
     * Searches.
     *
     * @param mode the keys, or null for the states
     * @param limit the largest number of vectors
     * @param maxPending the largest number of pending messages in one
     * @param maxWork the largest sum of the pending messages and processes over all steps
     * @param maxSize executions with so many events are not continued; if there are any, only {@code sizes} is right,
     *     and only for the executions up to this size
     */
    Reach reach(CommunicationModel model, C6Oracle.Mode mode, int limit, int maxPending, long maxWork, int maxSize) {
        Env env = env(processes.size());
        List<String> states = processes.stream().map(Proc::first).toList();
        List<String> keys = new ArrayList<>(states);
        for (int p = 0; mode != null && p < keys.size(); p++) {
            keys.set(p, firstKey(p, mode));
        }
        Config first = new Config(states, keys, List.of(), 0);
        // The number of each vector: its place in the queue and in the list of edges.
        Map<String, Integer> seen = new HashMap<>(Map.of(text(first, model), 0));
        Map<String, Integer> sizes = new HashMap<>(Map.of(text(first, model), 0));
        List<Set<Integer>> edges = new ArrayList<>();
        Set<C5Program.Kind> kinds = EnumSet.noneOf(C5Program.Kind.class);
        boolean deadlock = false;
        boolean assumeOnly = false;
        Deque<Config> open = new ArrayDeque<>(List.of(first));
        long work = 0;
        while (!open.isEmpty()) {
            Config c = open.poll();
            String why = seen.size() > limit ? "more than " + limit + " vectors"
                    : c.pending().size() > maxPending ? "more than " + maxPending + " pending messages"
                    : work > maxWork ? "more than " + maxWork + " units of work" : null;
            if (why != null) {
                return new Reach(sizes, kinds, deadlock, assumeOnly, false, why);
            }
            if (c.size() >= maxSize) {
                edges.add(Set.of());
                continue;
            }
            List<Config> next = new ArrayList<>();
            boolean receives = false;
            boolean assumes = false;
            for (int p = 0; p < processes.size(); p++) {
                Act a = processes.get(p).action().of(env, c.states().get(p));
                receives |= a instanceof C5Program.Recv;
                assumes |= a instanceof C5Program.Assume;
                if (a instanceof C5Program.Fail f) {
                    kinds.add(f.kind());
                }
                steps(c, p, a, model, mode, next);
            }
            work += (next.size() + 1L) * (c.pending().size() + processes.size());
            deadlock |= next.isEmpty() && receives;
            assumeOnly |= next.isEmpty() && assumes && !receives;
            Set<Integer> successors = new HashSet<>();
            for (Config n : next) {
                String t = text(n, model);
                Integer number = seen.get(t);
                if (number == null) {
                    number = seen.size();
                    seen.put(t, number);
                    sizes.put(t, n.size());
                    open.add(n);
                }
                successors.add(number);
            }
            edges.add(successors);
        }
        return new Reach(sizes, kinds, deadlock, assumeOnly, cyclic(edges), null);
    }

    private void steps(Config c, int p, Act a, CommunicationModel model, C6Oracle.Mode mode, List<Config> out) {
        if (a instanceof C5Program.Send s) {
            List<Pend> pending = new ArrayList<>(c.pending());
            pending.add(new Pend(p, s.dst(), s.value()));
            out.add(after(c, p, mode, C5Program.SENT, pending));
        } else if (a instanceof C5Program.Choose n) {
            for (int i = 0; i < n.options(); i++) {
                out.add(after(c, p, mode, i, c.pending()));
            }
        } else if (a instanceof C5Program.Recv r) {
            if (!r.blocking()) {
                out.add(after(c, p, mode, C5Program.BOTTOM, c.pending()));
            }
            Set<Integer> senders = new HashSet<>();
            Set<String> values = new HashSet<>();
            for (int i = 0; i < c.pending().size(); i++) {
                Pend m = c.pending().get(i);
                // p2p: of each sender the first one that is accepted. asyn: equal messages give the same vector.
                if (m.dst() == p && r.guard().test(m.value()) && (model == CommunicationModel.P2P
                        ? senders.add(m.src()) : values.add(C6Oracle.canon(m.value())))) {
                    List<Pend> pending = new ArrayList<>(c.pending());
                    pending.remove(i);
                    out.add(after(c, p, mode, m.value(), pending));
                }
            }
        }
    }

    private Config after(Config c, int p, C6Oracle.Mode mode, Object answer, List<Pend> pending) {
        String before = c.states().get(p);
        String after = processes.get(p).step().after(before, answer);
        List<String> states = new ArrayList<>(c.states());
        states.set(p, after);
        List<String> keys = new ArrayList<>(c.keys());
        keys.set(p, mode == null ? after : nextKey(p, mode, keys.get(p), before, answer, after));
        return new Config(states, keys, pending, c.size() + 1);
    }

    /** Whether something is left after taking away, again and again, the vectors without a predecessor. */
    private static boolean cyclic(List<Set<Integer>> edges) {
        int[] in = new int[edges.size()];
        edges.forEach(to -> to.forEach(t -> in[t]++));
        Deque<Integer> free = new ArrayDeque<>();
        for (int v = 0; v < in.length; v++) {
            if (in[v] == 0) {
                free.add(v);
            }
        }
        int taken = 0;
        while (!free.isEmpty()) {
            taken++;
            for (int t : edges.get(free.pop())) {
                if (--in[t] == 0) {
                    free.add(t);
                }
            }
        }
        return taken < in.length;
    }

    /** All states declare. */
    static Proc proc(String first, Action action, Step step) {
        return new Proc(first, action, step, s -> true);
    }

    /** Only the given states declare. */
    static Proc heads(String first, Action action, Step step, String... declaring) {
        return new Proc(first, action, step, Set.of(declaring)::contains);
    }

    /** For steps that depend on the state only. */
    static Step then(Function<String, String> f) {
        return (s, answer) -> f.apply(s);
    }
}
