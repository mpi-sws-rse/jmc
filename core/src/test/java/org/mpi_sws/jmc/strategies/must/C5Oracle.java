package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.strategies.must.C5Program.Act;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * All executions of a {@link C5Program}, from the definition and without any code of {@code must} (O6.1 of DESIGN-A.md
 * section 7). An execution is, for each process, its events with their answers; one is made from another by adding the
 * next action of any process.
 *
 * <p>A receive reads a send to its process that nobody has read and that its guard accepts. asyn: any (Definition 3.4 of
 * the Must paper). p2p (Definition 3.5): none that has a po-earlier send of the same process to the same destination
 * which the receive accepts and which is unread now. That test at the moment of the receive is exact: the receives of a
 * process are po-ordered, so what is unread now is unread in the end or read po-later, which is clauses (b) and (c); and
 * a send added later is not po-earlier. Reading ⊥ has no condition. Every consistent graph is reached, since porf is
 * acyclic, and a porf-prefix of a consistent graph is consistent.
 */
final class C5Oracle {

    /** A message sent. */
    static final class Msg {
        final int dst;
        final MpMessage value;
        /** The index of the send among the events of its process. */
        final int event;
        boolean read;
        /** Whether the send is in the graph; always so in the oracle. */
        boolean in = true;

        Msg(int dst, MpMessage value, int event) {
            this.dst = dst;
            this.value = value;
            this.event = event;
        }

        private Msg copy() {
            Msg m = new Msg(dst, value, event);
            m.read = read;
            return m;
        }
    }

    /**
     * @param terminals the executions that cannot go on, each with the status of each process: {@code .} ended, {@code
     *     ?} at a receive, {@code ~} at a failed assume, {@code !} failed
     * @param complete how many terminals have only ended processes
     * @param reachable all executions, without status
     * @param failing for each execution and process at a failure: {@code process kind execution}
     * @param kinds the failures that some execution reaches
     * @param overflow whether the search was given up; then nothing else means anything
     */
    record Result(Set<String> terminals, int complete, Set<String> reachable, Set<String> failing,
                  Set<C5Program.Kind> kinds, boolean overflow) {
        int blocked() {
            return terminals.size() - complete;
        }
    }

    private static final class Ex {
        final List<List<Object>> got = new ArrayList<>();
        final List<List<String>> events = new ArrayList<>();
        final List<List<Msg>> sends = new ArrayList<>();

        Ex copy() {
            Ex e = new Ex();
            got.forEach(l -> e.got.add(new ArrayList<>(l)));
            events.forEach(l -> e.events.add(new ArrayList<>(l)));
            sends.forEach(l -> {
                List<Msg> c = new ArrayList<>();
                l.forEach(m -> c.add(m.copy()));
                e.sends.add(c);
            });
            return e;
        }
    }

    private C5Oracle() {}

    /** The sends that a receive of {@code p} may read now, as (process, index among its sends), in this order. */
    static List<int[]> sources(List<List<Msg>> sends, int p, Predicate<MpMessage> guard, CommunicationModel model) {
        List<int[]> out = new ArrayList<>();
        for (int q = 0; q < sends.size(); q++) {
            for (int i = 0; i < sends.get(q).size(); i++) {
                Msg m = sends.get(q).get(i);
                if (!m.in || m.read || m.dst != p || !guard.test(m.value)) {
                    continue;
                }
                out.add(new int[] {q, i});
                if (model == CommunicationModel.P2P) {
                    break; // every later one of q has this one before it
                }
            }
        }
        return out;
    }

    /** The next action of a process, without checkpoints; a choice with one option is made, since it is no event. */
    private static Act act(C5Program program, C5Program.Env env, Ex e, int p) {
        while (true) {
            Act a = program.processes().get(p).next(env, List.copyOf(e.got.get(p)));
            while (a instanceof C5Program.Declare d) {
                a = d.then();
            }
            if (!(a instanceof C5Program.Choose c) || c.options() > 1) {
                return a;
            }
            e.got.get(p).add(0);
        }
    }

    static Result explore(C5Program program, int limit) {
        int n = program.processes().size();
        List<Tid> tids = new ArrayList<>();
        Ex first = new Ex();
        for (int p = 0; p < n; p++) {
            tids.add(Tid.of(C5Program.task(p), "r" + p));
            first.got.add(new ArrayList<>());
            first.events.add(new ArrayList<>());
            first.sends.add(new ArrayList<>());
        }
        C5Program.Env env = new C5Program.Env(tids);
        Set<String> reachable = new HashSet<>();
        Set<String> terminals = new HashSet<>();
        Set<String> failing = new HashSet<>();
        Set<C5Program.Kind> kinds = EnumSet.noneOf(C5Program.Kind.class);
        int complete = 0;
        Deque<Ex> open = new ArrayDeque<>();
        open.push(first);
        reachable.add(C5Program.join(first.events));
        while (!open.isEmpty()) {
            if (reachable.size() > limit) {
                return new Result(Set.of(), 0, Set.of(), Set.of(), kinds, true);
            }
            Ex e = open.pop();
            List<Ex> next = new ArrayList<>();
            StringBuilder status = new StringBuilder();
            for (int p = 0; p < n; p++) {
                Act a = act(program, env, e, p);
                if (a instanceof C5Program.End) {
                    status.append('.');
                } else if (a instanceof C5Program.Assume) {
                    status.append('~');
                } else if (a instanceof C5Program.Fail f) {
                    status.append('!');
                    kinds.add(f.kind());
                    failing.add(p + " " + f.kind() + " " + C5Program.join(e.events));
                } else {
                    int before = next.size();
                    steps(program, e, p, a, next);
                    status.append(next.size() == before ? '?' : ' ');
                }
            }
            if (next.isEmpty()) {
                terminals.add(C5Program.join(e.events) + " " + status);
                if (status.chars().allMatch(c -> c == '.')) {
                    complete++;
                }
            }
            for (Ex x : next) {
                if (reachable.add(C5Program.join(x.events))) {
                    open.push(x);
                }
            }
        }
        return new Result(terminals, complete, reachable, failing, kinds, false);
    }

    private static void steps(C5Program program, Ex e, int p, Act a, List<Ex> out) {
        if (a instanceof C5Program.Send s) {
            Ex x = e.copy();
            x.sends.get(p).add(new Msg(s.dst(), s.value(), x.events.get(p).size()));
            add(x, p, C5Program.SENT, C5Program.sendText(s.dst(), s.value()));
            out.add(x);
        } else if (a instanceof C5Program.Choose c) {
            for (int i = 0; i < c.options(); i++) {
                Ex x = e.copy();
                add(x, p, i, C5Program.choiceText(c.options(), i));
                out.add(x);
            }
        } else if (a instanceof C5Program.Recv r) {
            if (!r.blocking()) {
                Ex x = e.copy();
                add(x, p, C5Program.BOTTOM, C5Program.BOTTOM_TEXT);
                out.add(x);
            }
            for (int[] s : sources(e.sends, p, r.guard(), program.model())) {
                Ex x = e.copy();
                Msg m = x.sends.get(s[0]).get(s[1]);
                m.read = true;
                add(x, p, m.value, C5Program.readText(r.blocking(), s[0], s[1]));
                out.add(x);
            }
        } else {
            throw new IllegalArgumentException("no step: " + a.getClass());
        }
    }

    private static void add(Ex e, int p, Object answer, String text) {
        e.got.get(p).add(answer);
        e.events.get(p).add(text);
    }
}
