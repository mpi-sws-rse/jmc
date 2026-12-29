package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Random machines of the fragment against the evaluator with numbers: S5-TESTS.md 9. */
class S5OracleTest {

    /** A sum: base 0 is nothing, 1 the own datum, 2 the datum of the answer. */
    private record Sum(int base, int plus) {}

    private record Cond(int op, Sum a, Sum b) {}

    /** One case of a transition: a condition (or null), and the next shape and datum for each outcome; "" is err. */
    private record Case(Cond when, String yes, Sum yesData, String no, Sum noData) {}

    private static SymInt put(Sum t, SymInt own, SymInt got) {
        return t.base() == 0 ? c(t.plus()) : (t.base() == 1 ? own : got).plus(t.plus());
    }

    private static SymBool put(Cond f, SymInt own, SymInt got) {
        SymInt a = put(f.a(), own, got);
        SymInt b = put(f.b(), own, got);
        return f.op() == 0 ? a.eq(b) : f.op() == 1 ? a.lt(b) : a.le(b);
    }

    private static Sum data(Random r, boolean got) {
        int base = got && r.nextInt(3) > 0 ? 2 : 1;
        return switch (r.nextInt(6)) {
            case 0 -> new Sum(0, r.nextInt(3) - 1);
            case 1, 2 -> new Sum(base, r.nextInt(3) - 1);
            default -> new Sum(base, 0);
        };
    }

    private static Case transition(Random r, int controls, boolean got) {
        Cond f = null;
        if (r.nextInt(2) == 0) {
            Sum b = got && r.nextInt(3) > 0 ? new Sum(1, r.nextInt(3) - 1) : new Sum(0, r.nextInt(3) - 1);
            f = new Cond(r.nextInt(3), new Sum(got ? 2 : 1, 0), b);
        }
        return new Case(f, "k" + r.nextInt(controls), data(r, got),
                r.nextInt(4) == 0 ? "" : "k" + r.nextInt(controls), data(r, got));
    }

    /** What a random process does: at each control point an operation, and a case for each kind of answer. */
    private record Table(int[] what, String[] to, String[] kind, int[] offset, Case[][] cases) {
        Operation operation(int i, State s) {
            return what[i] < 3 ? Operation.send(to[i], val(kind[i], s.get(0).plus(offset[i])))
                    : what[i] == 3 ? COIN
                    : what[i] < 7 ? Operation.receive("v", "w") : Operation.tryReceive("v", "w");
        }
    }

    private static Proc process(Random r, int me, int n, int shape) {
        int controls = 2 + r.nextInt(2);
        Table t = new Table(new int[controls], new String[controls], new String[controls], new int[controls],
                new Case[controls][]);
        for (int i = 0; i < controls; i++) {
            t.what[i] = r.nextInt(10);
            t.to[i] = "P" + (me + 1 + r.nextInt(n - 1)) % n;
            t.kind[i] = r.nextInt(3) == 0 ? "w" : "v";
            t.offset[i] = r.nextInt(3) - 1;
            t.cases[i] = new Case[] {transition(r, controls, true), transition(r, controls, true),
                transition(r, controls, false)};
        }
        State init = st("k0", c(r.nextInt(2)));
        return shape == 1 ? new Proc("P" + me, init, new BySwitch(t))
                : shape == 2 ? new Proc("P" + me, init, new ByRules(t))
                : shape == 3 ? new Proc("P" + me, init, new ByPlaces(t))
                : proc("P" + me, init, s -> t.operation(s.control().charAt(1) - '0', s), (s, a) -> {
                    Case x = t.cases[s.control().charAt(1) - '0'][a.isBottom() ? 2 : a.kind().equals("w") ? 1 : 0];
                    SymInt got = a.isBottom() ? s.get(0) : a.get(0);
                    boolean yes = x.when() == null || eval(put(x.when(), s.get(0), got));
                    String to = yes ? x.yes() : x.no();
                    return to.isEmpty() ? State.ERR : st(to, put(yes ? x.yesData() : x.noData(), s.get(0), got));
                });
    }

    /** The same behaviour with a switch, helper methods and an exception for the failure. */
    private static final class BySwitch implements StateMachine {
        private static final class Dead extends RuntimeException {
            private static final long serialVersionUID = 1L;
        }

        private final Table t;

        BySwitch(Table t) {
            this.t = t;
        }

        private static int place(State s) {
            return switch (s.control()) {
                case "k0" -> 0;
                case "k1" -> 1;
                case "k2" -> 2;
                default -> 3;
            };
        }

        @Override
        public Operation operation(State s) {
            return t.operation(place(s), s);
        }

        @Override
        public State next(State s, Value a) {
            try {
                return step(t.cases[place(s)], s, a);
            } catch (Dead e) {
                return State.ERR;
            }
        }

        private static State step(Case[] cases, State s, Value a) {
            if (a.isBottom()) {
                return apply(cases[2], s.get(0), s.get(0));
            }
            switch (a.kind()) {
                case "w":
                    return apply(cases[1], s.get(0), a.get(0));
                default:
                    return apply(cases[0], s.get(0), a.get(0));
            }
        }

        private static State apply(Case x, SymInt own, SymInt got) {
            String to = x.yes();
            Sum data = x.yesData();
            if (x.when() != null && !eval(put(x.when(), own, got))) {
                to = x.no();
                data = x.noData();
            }
            if (to.isEmpty()) {
                throw new Dead();
            }
            return State.of(to, List.of(put(data, own, got)));
        }
    }

    /** The same behaviour as a list of rules; the first that fits is taken. */
    private static final class ByRules implements StateMachine {
        private interface Rule {
            boolean fits(State s, Value a);

            State apply(State s, Value a);
        }

        private record Nothing(String at, Case x) implements Rule {
            @Override
            public boolean fits(State s, Value a) {
                return s.control().equals(at) && a.isBottom();
            }

            @Override
            public State apply(State s, Value a) {
                return go(x, s.get(0), s.get(0));
            }
        }

        private record Got(String at, String kind, Case x) implements Rule {
            @Override
            public boolean fits(State s, Value a) {
                return s.control().equals(at) && !a.isBottom() && (kind.isEmpty() || a.kind().equals(kind));
            }

            @Override
            public State apply(State s, Value a) {
                return go(x, s.get(0), a.get(0));
            }
        }

        private static State go(Case x, SymInt own, SymInt got) {
            if (x.when() == null || eval(put(x.when(), own, got))) {
                return State.of(x.yes(), put(x.yesData(), own, got));
            }
            return x.no().isEmpty() ? State.ERR : State.of(x.no(), put(x.noData(), own, got));
        }

        private final Table t;
        private final List<Rule> rules = new ArrayList<>();

        ByRules(Table t) {
            this.t = t;
            for (int i = 0; i < t.cases.length; i++) {
                rules.add(new Nothing("k" + i, t.cases[i][2]));
                rules.add(new Got("k" + i, "w", t.cases[i][1]));
                rules.add(new Got("k" + i, "", t.cases[i][0]));
            }
        }

        @Override
        public Operation operation(State s) {
            int i = 0;
            while (!s.control().equals("k" + i)) {
                i++;
            }
            return t.operation(i, s);
        }

        @Override
        public State next(State s, Value a) {
            for (Rule r : rules) {
                if (r.fits(s, a)) {
                    return r.apply(s, a);
                }
            }
            throw new IllegalStateException("no rule");
        }
    }

    /** The same behaviour with an enum of the control points and an ordered map. */
    private static final class ByPlaces implements StateMachine {
        private enum Place { K0, K1, K2, K3 }

        private final Table t;
        private final TreeMap<String, Case> cases = new TreeMap<>();

        ByPlaces(Table t) {
            this.t = t;
            for (int i = 0; i < t.cases.length; i++) {
                cases.put(i + "v", t.cases[i][0]);
                cases.put(i + "w", t.cases[i][1]);
                cases.put(i + "", t.cases[i][2]);
            }
        }

        private static Place place(State s) {
            for (Place p : Place.values()) {
                if (s.control().endsWith("" + p.ordinal())) {
                    return p;
                }
            }
            throw new IllegalStateException("no place");
        }

        @Override
        public Operation operation(State s) {
            Place p = place(s);
            return t.operation(p == Place.K0 ? 0 : p == Place.K1 ? 1 : p.ordinal(), s);
        }

        @Override
        public State next(State s, Value a) {
            Case x = cases.get(place(s).ordinal() + (a.isBottom() ? "" : a.kind().equals("w") ? "w" : "v"));
            SymInt own = s.get(0);
            SymInt got = a.isBottom() ? own : a.get(0);
            State yes = State.of(x.yes(), put(x.yesData(), own, got));
            if (x.when() == null) {
                return yes;
            }
            State no = x.no().isEmpty() ? State.ERR : State.of(x.no(), put(x.noData(), own, got));
            return eval(put(x.when(), own, got).not()) ? no : yes;
        }
    }

    private static Tmpl free(Random r, String name, List<State> states, List<Msg> pending) {
        List<State> s = new ArrayList<>();
        List<Msg> p = new ArrayList<>();
        List<SymInt> v = new ArrayList<>();
        for (State x : states) {
            SymInt q = SymInt.variable("q" + v.size());
            v.add(q);
            s.add(st(x.control(), q));
        }
        for (Msg m : pending) {
            SymInt q = SymInt.variable("q" + v.size());
            v.add(q);
            p.add(msg(m.to(), m.v().kind(), q));
        }
        SymInt a = v.get(r.nextInt(v.size()));
        SymInt b = v.get(r.nextInt(v.size()));
        SymBool c = switch (r.nextInt(12)) {
            case 0 -> a.le(b);
            case 1 -> a.eq(b);
            case 2 -> a.ge(0);
            case 3 -> a.lt(b.plus(1)).or(a.ge(1));
            default -> TRUE;
        };
        return new Tmpl(name, s, p, c);
    }

    private static int[] range(Tmpl t) {
        return switch (parameters(t).size()) {
            case 2, 3 -> new int[] {-3, 3};
            case 4 -> new int[] {-2, 2};
            case 5 -> new int[] {-1, 1};
            default -> new int[] {0, 1};
        };
    }

    /** Templates for the shapes of the ends of length k, until no new shape comes or there are too many. */
    static Cand candidate(long seed, int k, int shape) {
        Random r = new Random(seed);
        int n = 2 + r.nextInt(2);
        Proc[] p = new Proc[n];
        for (int i = 0; i < n; i++) {
            p[i] = process(r, i, n, shape);
        }
        Cand c = cand("random " + seed, p);
        List<Tmpl> t = new ArrayList<>(List.of(free(r, "t0", Arrays.stream(p).map(Proc::init).toList(), List.of())));
        Set<String> known = new TreeSet<>();
        known.add(k + " " + t.get(0).states().stream().map(State::control).toList() + " []");
        for (int i = 0; i < t.size() && t.size() < 6; i++) {
            Tmpl x = t.get(i);
            for (Map<String, java.math.BigInteger> v : valuations(x, -1, 1)) {
                for (int[] b : budgets(n, k)) {
                    for (End e : explore(c, x, v, b)) {
                        if (e.length() == k && !e.error() && e.pending().size() <= 2 && t.size() < 6
                                && known.add(e.shape())) {
                            t.add(free(r, "t" + t.size(), e.states(), e.pending()));
                        }
                    }
                }
            }
        }
        return c.templates(t);
    }

    private static void random(long from, int count, int k) {
        random(from, count, k, 0);
    }

    private static void random(long from, int count, int k, int shape) {
        int[] pairs = new int[Answer.values().length];
        int[] totals = new int[Answer.values().length];
        for (long seed = from; seed < from + count; seed++) {
            Cand c = candidate(seed, k, shape);
            Report r = run(c, k);
            if (shape > 0) {
                Report first = run(candidate(seed, k, 0), k);
                assertEquals(first.results().size(), r.results().size(), c.name());
                for (int i = 0; i < r.results().size(); i++) {
                    Result a = first.results().get(i);
                    Result b = r.results().get(i);
                    assertEquals(a.template() + a.budget(), b.template() + b.budget(), c.name());
                    // The branch that is taken first differs, and with it where a condition would have to be deleted.
                    assertTrue(a.answer() == b.answer() || a.answer() == Answer.UNSUPPORTED
                            || b.answer() == Answer.UNSUPPORTED, c.name() + ": " + a.answer() + ", " + b.answer());
                }
            }
            totals[r.answer().ordinal()]++;
            for (Tmpl t : c.templates()) {
                int[] range = range(t);
                // The pairs of this template only; the total and the list are compared below.
                for (int[] b : budgets(c.procs().size(), k)) {
                    Result x = at(r, t.name(), b);
                    pairs[x.answer().ordinal()]++;
                    Truth truth = truth(c, t, b, k, range[0], range[1]);
                    String where = c.name() + " " + t + Arrays.toString(b) + ": " + x + " against " + truth.failure;
                    switch (x.answer()) {
                        case PROVED_UNDER_THE_ASSUMPTIONS -> {
                            assertTrue(truth.failure == null, "a wrong PROVED: " + where);
                            truth.lengths().forEach((len, many) ->
                                    assertTrue(x.executionsOfLength(len) >= many, "too few executions: " + where));
                        }
                        case FAILED -> replay(c, t, b, k, x.counterexample());
                        case UNSUPPORTED -> assertTrue(x.reason().contains("deletes a symbolic condition"), where);
                        default -> throw new AssertionError("unexpected: " + where);
                    }
                }
            }
            pairs(c, k, r);
            boolean start = instance(c, c.procs().stream().map(Proc::init).toList(), List.of());
            assertEquals(start && r.results().stream().allMatch(x -> x.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS),
                    r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
        }
        System.out.println("S5 ORACLE shape " + shape + " K=" + k + " from " + from + ": pairs " + Arrays.toString(pairs) + " totals "
                + Arrays.toString(totals) + " of " + Arrays.toString(Answer.values()));
        int proved = pairs[Answer.PROVED_UNDER_THE_ASSUMPTIONS.ordinal()];
        int failed = pairs[Answer.FAILED.ordinal()];
        assertTrue(5 * failed >= proved + failed && 5 * proved >= proved + failed, "one-sided: " + Arrays.toString(pairs));
        assertTrue(totals[Answer.PROVED_UNDER_THE_ASSUMPTIONS.ordinal()] > 0 || k > 1, "no candidate is proved");
        assertTrue(totals[Answer.UNSUPPORTED.ordinal()] <= Math.max(1, count / 50),
                "too many unsupported: " + Arrays.toString(totals));
    }

    @Test
    void strideOne() {
        random(0, 150, 1);
    }

    @Test
    void strideTwo() {
        random(1000, 100, 2);
    }

    @Test
    void strideThree() {
        random(2000, 60, 3);
    }

    @Test
    void strideFour() {
        random(3000, 30, 4);
    }

    private static void shape(int shape) {
        random(4000 + 1000 * shape, 80, 1, shape);
        random(4300 + 1000 * shape, 50, 2, shape);
        random(4600 + 1000 * shape, 20, 3, shape);
    }

    @Test
    void shapeBySwitch() {
        shape(1);
    }

    @Test
    void shapeByRules() {
        shape(2);
    }

    @Test
    void shapeByPlaces() {
        shape(3);
    }
}
