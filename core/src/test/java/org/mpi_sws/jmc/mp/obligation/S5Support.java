package org.mpi_sws.jmc.mp.obligation;

import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * What the tests of the obligation layer share: a description of candidates, and a second evaluator that applies the
 * definition of the obligations with numbers, by all interleavings. It uses no engine, no solver and, of the layer
 * under test, only the data classes of states, values and operations.
 */
final class S5Support {


    private S5Support() {}

    /** Outcomes of the conditions while the evaluator with numbers computes a transition; {@code null} in a run. */
    private static StringBuilder numbers;

    /** A condition of a transition, for both evaluators. */
    static boolean eval(SymBool f) {
        boolean b = Symbolic.eval(f);
        if (numbers != null) {
            numbers.append(b ? 't' : 'f');
        }
        return b;
    }

    static void check(SymBool f) {
        if (numbers == null) {
            Symbolic.check(f, "s5 check");
        } else if (!eval(f)) {
            throw new AssertionError("s5 check");
        }
    }

    static State st(String c, SymInt... d) {
        return State.of(c, d);
    }

    static Value val(String k, SymInt... d) {
        return Value.of(k, d);
    }

    static SymInt c(long v) {
        return SymInt.of(v);
    }

    static SymInt big(String v) {
        return SymInt.of(new BigInteger(v));
    }

    interface Op {
        Operation of(State s);
    }

    interface Next {
        State of(State s, Value a);
    }

    static StateMachine machine(Op op, Next next) {
        return new StateMachine() {
            @Override
            public Operation operation(State s) {
                return op.of(s);
            }

            @Override
            public State next(State s, Value a) {
                return next.of(s, a);
            }
        };
    }

    /** A pending message. */
    record Msg(String to, Value v) {}

    static Msg msg(String to, String kind, SymInt... d) {
        return new Msg(to, val(kind, d));
    }

    /** A template: the states in the order of the processes. */
    record Tmpl(String name, List<State> states, List<Msg> pending, SymBool where) {
        Tmpl where(SymBool c) {
            return new Tmpl(name, states, pending, c);
        }

        Tmpl pending(Msg... m) {
            return new Tmpl(name, states, List.of(m), where);
        }

        Tmpl states(State... s) {
            return new Tmpl(name, List.of(s), pending, where);
        }

        Tmpl named(String n) {
            return new Tmpl(n, states, pending, where);
        }
    }

    static Tmpl tmpl(String name, State... states) {
        return new Tmpl(name, List.of(states), List.of(), TRUE);
    }

    record Proc(String name, State init, StateMachine machine) {}

    /** Processes in the order of the ids, and templates. */
    record Cand(String name, List<Proc> procs, List<Tmpl> templates) {
        Cand templates(Tmpl... t) {
            return new Cand(name, procs, List.of(t));
        }

        Cand templates(List<Tmpl> t) {
            return new Cand(name, procs, t);
        }

        Cand named(String n) {
            return new Cand(n, procs, templates);
        }

        /** The template at a position replaced. */
        Cand with(int i, Tmpl t) {
            List<Tmpl> l = new ArrayList<>(templates);
            l.set(i, t);
            return templates(l);
        }

        Cand without(int i) {
            List<Tmpl> l = new ArrayList<>(templates);
            l.remove(i);
            return templates(l);
        }

        Cand init(State... s) {
            List<Proc> p = new ArrayList<>();
            for (int i = 0; i < s.length; i++) {
                p.add(new Proc(procs.get(i).name(), s[i], procs.get(i).machine()));
            }
            return new Cand(name, p, templates);
        }

        /** The processes, and the states of the templates, in another order: position i has the old number order[i]. */
        Cand order(int... order) {
            List<Proc> p = Arrays.stream(order).mapToObj(procs::get).toList();
            List<Tmpl> t = templates.stream().map(x -> new Tmpl(x.name(),
                    Arrays.stream(order).mapToObj(x.states()::get).toList(), x.pending(), x.where())).toList();
            return new Cand(name + Arrays.toString(order), p, t);
        }

        int index(String process) {
            for (int i = 0; i < procs.size(); i++) {
                if (procs.get(i).name().equals(process)) {
                    return i;
                }
            }
            throw new IllegalArgumentException(process);
        }

        StateMachineProgram program() {
            StateMachineProgram.Builder b = StateMachineProgram.builder();
            for (Proc p : procs) {
                b = b.process(p.name(), p.init(), p.machine());
            }
            return b.build();
        }

        List<Template> built() {
            List<Template> r = new ArrayList<>();
            for (Tmpl t : templates) {
                Template.Builder b = Template.named(t.name());
                for (int i = 0; i < procs.size(); i++) {
                    b = b.state(procs.get(i).name(), t.states().get(i));
                }
                for (Msg m : t.pending()) {
                    b = b.pending(m.to(), m.v());
                }
                r.add(b.where(t.where()).build());
            }
            return r;
        }
    }

    static Proc proc(String name, State init, Op op, Next next) {
        return new Proc(name, init, machine(op, next));
    }

    static Cand cand(String name, Proc... p) {
        return new Cand(name, List.of(p), List.of());
    }

    // ---- the runner

    /** Whether the code of the machines is scanned before the runs, as it is for a user. */
    static boolean scan = true;

    static Report run(Cand c, int k) {
        return run(c, k, r -> { });
    }

    static Report run(Cand c, int k, Consumer<ObligationRunner> options) {
        ObligationRunner r = new ObligationRunner(c.program(), k, c.built());
        r.reportPath("build/test-results/s5");
        r.scanCode = scan;
        options.accept(r);
        Report report = r.run();
        System.out.println("S5 " + c.name() + " K=" + k + ": " + summary(report));
        return report;
    }

    static String summary(Report r) {
        StringBuilder s = new StringBuilder(r.answer() + " O1=" + r.initial().answer() + " programs=" + r.programs()
                + " executions=" + r.executions());
        for (Result x : r.results()) {
            if (x.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS || r.results().size() <= 8) {
                s.append("\n   ").append(x.template()).append(x.budget()).append(' ').append(x.answer()).append(' ')
                        .append(x.lengths());
                if (x.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS) {
                    s.append(' ').append(x.reason() == null ? "null" : x.reason().replace('\n', '|'));
                }
                if (x.counterexample() != null) {
                    s.append(' ').append(x.counterexample().kind()).append(" length ")
                            .append(x.counterexample().length()).append(' ').append(x.counterexample().values());
                }
            }
        }
        return s.toString();
    }

    /** Every pair of a template and a budget is reported once. */
    static void pairs(Cand c, int k, Report r) {
        List<String> wanted = new ArrayList<>();
        for (Tmpl t : c.templates()) {
            for (int[] b : budgets(c.procs().size(), k)) {
                wanted.add(t.name() + Arrays.toString(b));
            }
        }
        List<String> got = new ArrayList<>(r.results().stream().map(x -> x.template() + x.budget()).toList());
        Collections.sort(wanted);
        Collections.sort(got);
        assertEquals(wanted, got, c.name());
    }

    static void neverProved(Report r) {
        assertTrue(r.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, "a wrong PROVED: " + r);
        assertTrue(r.answer() != null, "no answer");
    }

    /** PROVED with these counts: programs, executions, and executions of each length from 0. */
    static Report proved(Cand c, int k, int programs, int executions, int... byLength) {
        Report r = run(c, k);
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
        assertEquals(programs, r.programs(), r.toString());
        assertEquals(executions, r.executions(), r.toString());
        for (int n = 0; n < byLength.length; n++) {
            assertEquals(byLength[n], r.executionsOfLength(n), "length " + n + " of " + r);
        }
        assertEquals(executions, Arrays.stream(byLength).sum(), "the test itself");
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.initial().answer());
        assertTrue(r.emptyTemplates().isEmpty());
        pairs(c, k, r);
        return r;
    }

    /** FAILED at exactly these pairs, written as {@code T1[0, 1]}; all others PROVED. */
    static Report failed(Cand c, int k, String... at) {
        Report r = run(c, k);
        assertEquals(Answer.FAILED, r.answer(), r.toString());
        pairs(c, k, r);
        Set<String> got = new TreeSet<>();
        for (Result x : r.results()) {
            if (x.answer() == Answer.FAILED) {
                got.add(x.template() + x.budget());
                assertNotNull(x.counterexample(), "no evidence for " + x);
            } else {
                assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, x.answer(), x.toString());
            }
        }
        assertEquals(new TreeSet<>(List.of(at)), got, r.toString());
        return r;
    }

    static Result at(Report r, String template, int[] budget) {
        return r.result(template, Arrays.stream(budget).boxed().toArray(Integer[]::new));
    }

    static Counterexample ce(Report r, String template, int... budget) {
        Counterexample e = at(r, template, budget).counterexample();
        assertNotNull(e, template + Arrays.toString(budget));
        return e;
    }

    static BigInteger value(Counterexample e, String name) {
        BigInteger v = e.values().get(name);
        assertNotNull(v, name + " in " + e.values());
        return v;
    }

    // ---- the second evaluator

    /** All vectors with sum k. */
    static List<int[]> budgets(int n, int k) {
        List<int[]> r = new ArrayList<>();
        for (int code = 0; code < Math.pow(k + 1, n); code++) {
            int[] b = new int[n];
            int rest = code;
            int sum = 0;
            for (int i = 0; i < n; i++) {
                b[i] = rest % (k + 1);
                sum += b[i];
                rest /= k + 1;
            }
            if (sum == k) {
                r.add(b);
            }
        }
        return r;
    }

    static BigInteger num(SymInt t, Map<String, BigInteger> v) {
        return switch (t.kind()) {
            case CONSTANT -> t.value();
            case VARIABLE -> {
                BigInteger n = v.get(t.name());
                if (n == null) {
                    throw new IllegalStateException("no value of " + t.name());
                }
                yield n;
            }
            case SUM -> num(t.left(), v).add(num(t.right(), v));
            case DIFFERENCE -> num(t.left(), v).subtract(num(t.right(), v));
            case NEGATION -> num(t.left(), v).negate();
            case MULTIPLE -> num(t.left(), v).multiply(t.value());
        };
    }

    static boolean holds(SymBool f, Map<String, BigInteger> v) {
        return switch (f.kind()) {
            case CONSTANT -> f.constantValue();
            case EQUAL -> num(f.leftTerm(), v).equals(num(f.rightTerm(), v));
            case LESS -> num(f.leftTerm(), v).compareTo(num(f.rightTerm(), v)) < 0;
            case LESS_EQUAL -> num(f.leftTerm(), v).compareTo(num(f.rightTerm(), v)) <= 0;
            case NOT -> !holds(f.left(), v);
            case AND -> holds(f.left(), v) && holds(f.right(), v);
            case OR -> holds(f.left(), v) || holds(f.right(), v);
        };
    }

    static void variables(SymInt t, Set<String> out) {
        switch (t.kind()) {
            case CONSTANT -> { }
            case VARIABLE -> out.add(t.name());
            case SUM, DIFFERENCE -> {
                variables(t.left(), out);
                variables(t.right(), out);
            }
            case NEGATION, MULTIPLE -> variables(t.left(), out);
        }
    }

    static Set<String> parameters(Tmpl t) {
        Set<String> r = new TreeSet<>();
        t.states().forEach(s -> s.data().forEach(d -> variables(d, r)));
        t.pending().forEach(m -> m.v().data().forEach(d -> variables(d, r)));
        return r;
    }

    private static State numbers(State s, Map<String, BigInteger> v) {
        return State.of(s.control(), s.data().stream().map(d -> SymInt.of(num(d, v))).toArray(SymInt[]::new));
    }

    /** A message on its way: its source (process or -1 for the environment, number), destination and value. */
    private record Sent(int from, int nr, int to, Value v) {}

    /** The end of a terminal fragment. */
    record End(String graph, int length, List<State> states, List<Msg> pending, boolean blocked) {
        boolean error() {
            return states.stream().anyMatch(State::isError);
        }

        String shape() {
            return length + " " + states.stream().map(State::control).toList() + " "
                    + pending.stream().map(m -> m.to() + ":" + m.v().kind()).sorted().toList();
        }
    }

    /** All terminal fragments from an instance under a budget, by all interleavings. */
    static List<End> explore(Cand c, Tmpl t, Map<String, BigInteger> v, int[] budget) {
        List<State> start = t.states().stream().map(s -> numbers(s, v)).toList();
        List<Sent> pool = new ArrayList<>();
        for (int i = 0; i < t.pending().size(); i++) {
            Msg m = t.pending().get(i);
            pool.add(new Sent(-1, i, c.index(m.to()), Value.of(m.v().kind(),
                    m.v().data().stream().map(d -> SymInt.of(num(d, v))).toArray(SymInt[]::new))));
        }
        Map<String, End> ends = new LinkedHashMap<>();
        int n = c.procs().size();
        List<String> traces = new ArrayList<>(Collections.nCopies(n, ""));
        step(c, budget, start, new int[n], traces, pool, ends, new HashSet<>());
        return new ArrayList<>(ends.values());
    }

    private static void step(Cand c, int[] budget, List<State> st, int[] done, List<String> tr, List<Sent> pool,
            Map<String, End> ends, Set<String> seen) {
        if (!seen.add(String.valueOf(tr))) {
            return;
        }
        boolean moved = false;
        boolean blocked = false;
        for (int p = 0; p < st.size(); p++) {
            State s = st.get(p);
            if (s.isError() || done[p] >= budget[p]) {
                continue;
            }
            Operation op = c.procs().get(p).machine().operation(s);
            if (op instanceof Operation.Send o) {
                moved = true;
                List<Sent> q = new ArrayList<>(pool);
                q.add(new Sent(p, done[p], c.index(o.to()), o.value()));
                answer(c, budget, st, done, tr, q, ends, seen, p, Value.BOTTOM, "s");
            } else if (op instanceof Operation.Choose o) {
                moved = true;
                for (int i = 0; i < o.options().size(); i++) {
                    answer(c, budget, st, done, tr, pool, ends, seen, p, o.options().get(i), "c" + i);
                }
            } else if (op instanceof Operation.Receive o) {
                boolean one = false;
                for (Sent m : pool) {
                    if (m.to() == p && o.kinds().contains(m.v().kind())) {
                        one = true;
                        List<Sent> q = new ArrayList<>(pool);
                        q.remove(m);
                        answer(c, budget, st, done, tr, q, ends, seen, p, m.v(), "r" + m.from() + "." + m.nr());
                    }
                }
                if (!o.blocking()) {
                    one = true;
                    answer(c, budget, st, done, tr, pool, ends, seen, p, Value.BOTTOM, "r_");
                }
                moved |= one;
                blocked |= !one;
            }
        }
        if (!moved) {
            List<Msg> pending = pool.stream().map(m -> new Msg(c.procs().get(m.to()).name(), m.v())).toList();
            ends.put(tr.toString(), new End(tr.toString(), Arrays.stream(done).sum(), st, pending, blocked));
        }
    }

    private static void answer(Cand c, int[] budget, List<State> st, int[] done, List<String> tr, List<Sent> pool,
            Map<String, End> ends, Set<String> seen, int p, Value a, String label) {
        StringBuilder log = new StringBuilder();
        numbers = log;
        State s;
        try {
            s = c.procs().get(p).machine().next(st.get(p), a);
        } catch (AssertionError e) {
            s = State.ERR;
        } finally {
            numbers = null;
        }
        List<State> st2 = new ArrayList<>(st);
        st2.set(p, s);
        int[] done2 = done.clone();
        done2[p]++;
        List<String> tr2 = new ArrayList<>(tr);
        tr2.set(p, tr.get(p) + " " + label + log);
        step(c, budget, st2, done2, tr2, pool, ends, seen);
    }

    /** Whether numbers are an instance of a template: each parameter is bound at a place where it stands alone. */
    static boolean instance(Cand c, List<State> states, List<Msg> pending) {
        for (Tmpl t : c.templates()) {
            if (t.pending().size() == pending.size() && fits(t, states, pending)) {
                return true;
            }
        }
        return false;
    }

    private static boolean fits(Tmpl t, List<State> states, List<Msg> pending) {
        List<SymInt> left = new ArrayList<>();
        List<SymInt> right = new ArrayList<>();
        for (int i = 0; i < states.size(); i++) {
            State a = t.states().get(i);
            State b = states.get(i);
            if (!a.control().equals(b.control()) || a.data().size() != b.data().size()) {
                return false;
            }
            left.addAll(a.data());
            right.addAll(b.data());
        }
        return messages(t, 0, new ArrayList<>(pending), left, right);
    }

    private static boolean messages(Tmpl t, int i, List<Msg> rest, List<SymInt> left, List<SymInt> right) {
        if (i == t.pending().size()) {
            Map<String, BigInteger> v = new HashMap<>();
            for (int j = 0; j < left.size(); j++) {
                if (left.get(j).kind() == SymInt.Kind.VARIABLE) {
                    v.put(left.get(j).name(), right.get(j).value());
                }
            }
            for (int j = 0; j < left.size(); j++) {
                if (!num(left.get(j), v).equals(right.get(j).value())) {
                    return false;
                }
            }
            return holds(t.where(), v);
        }
        Msg m = t.pending().get(i);
        for (int j = 0; j < rest.size(); j++) {
            Msg o = rest.get(j);
            if (o.to().equals(m.to()) && o.v().kind().equals(m.v().kind())
                    && o.v().data().size() == m.v().data().size()) {
                List<Msg> r = new ArrayList<>(rest);
                r.remove(j);
                List<SymInt> l2 = new ArrayList<>(left);
                List<SymInt> r2 = new ArrayList<>(right);
                l2.addAll(m.v().data());
                r2.addAll(o.v().data());
                if (messages(t, i + 1, r, l2, r2)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether an end breaks its obligation, (O2) or (O3). */
    static boolean breaks(Cand c, End e, int k) {
        return e.length() == k ? e.error() || !instance(c, e.states(), e.pending()) : e.error();
    }

    static List<Map<String, BigInteger>> valuations(Tmpl t, int lo, int hi) {
        List<Map<String, BigInteger>> r = new ArrayList<>(List.of(new TreeMap<>()));
        for (String p : parameters(t)) {
            List<Map<String, BigInteger>> q = new ArrayList<>();
            for (Map<String, BigInteger> m : r) {
                for (int i = lo; i <= hi; i++) {
                    Map<String, BigInteger> m2 = new TreeMap<>(m);
                    m2.put(p, BigInteger.valueOf(i));
                    q.add(m2);
                }
            }
            r = q;
        }
        r.removeIf(m -> !holds(t.where(), m));
        return r;
    }

    /** What the second evaluator says of a pair. */
    static final class Truth {
        final Map<String, Integer> graphs = new LinkedHashMap<>();
        final Set<String> shapes = new LinkedHashSet<>();
        String failure;

        /** Executions by length. */
        Map<Integer, Integer> lengths() {
            Map<Integer, Integer> m = new TreeMap<>();
            graphs.values().forEach(n -> m.merge(n, 1, Integer::sum));
            return m;
        }
    }

    static Truth truth(Cand c, Tmpl t, int[] budget, int k, int lo, int hi) {
        Truth r = new Truth();
        for (Map<String, BigInteger> v : valuations(t, lo, hi)) {
            for (End e : explore(c, t, v, budget)) {
                r.graphs.put(e.graph(), e.length());
                r.shapes.add(e.shape());
                if (r.failure == null && breaks(c, e, k)) {
                    r.failure = v + " -> " + e;
                }
            }
        }
        return r;
    }

    /**
     * Compares a report with the second evaluator on the values from lo to hi. PROVED where a failure exists is wrong; so
     * is a failure whose numbers do not fail. With {@code complete}, the range realises every combination of outcomes,
     * and the executions of each proved pair must be equal by length; otherwise the report may have more.
     */
    static Report compare(Cand c, int k, int lo, int hi, boolean complete, Report r) {
        pairs(c, k, r);
        boolean start = instance(c, c.procs().stream().map(Proc::init).toList(), List.of());
        boolean all = start;
        assertEquals(start, r.initial().answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS, "(O1) of " + c.name() + ": " + r);
        for (Tmpl t : c.templates()) {
            for (int[] b : budgets(c.procs().size(), k)) {
                Truth truth = truth(c, t, b, k, lo, hi);
                Result x = at(r, t.name(), b);
                String where = c.name() + " " + t.name() + Arrays.toString(b) + ": " + x + " against " + truth.failure;
                all &= x.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS || x.answer() == Answer.EMPTY_TEMPLATE;
                if (x.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS) {
                    assertTrue(truth.failure == null, "a wrong PROVED, " + where);
                    if (complete) {
                        assertEquals(truth.lengths(), new TreeMap<>(x.lengths()), where);
                    } else {
                        truth.lengths().forEach((n, count) ->
                                assertTrue(x.executionsOfLength(n) >= count, "too few executions, " + where));
                    }
                } else if (x.answer() == Answer.EMPTY_TEMPLATE) {
                    assertTrue(truth.graphs.isEmpty(), "not empty, " + where);
                } else if (x.answer() == Answer.FAILED) {
                    replay(c, t, b, k, x.counterexample());
                }
            }
        }
        assertEquals(all, r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS, "the total of " + c.name() + ": " + r);
        return r;
    }

    /** The numbers of a counterexample must satisfy the template and give a failing fragment of its length and kind. */
    static void replay(Cand c, Tmpl t, int[] budget, int k, Counterexample e) {
        assertNotNull(e, "a failure without evidence");
        Map<String, BigInteger> v = new HashMap<>(e.values());
        assertTrue(v.keySet().containsAll(parameters(t)), "not every parameter has a value: " + v);
        assertTrue(holds(t.where(), v), "the start is no instance: " + v + " of " + t);
        boolean found = false;
        for (End end : explore(c, t, v, budget)) {
            if (end.length() == e.length() && breaks(c, end, k)
                    && end.error() == (e.kind() == Counterexample.Kind.ERROR_STATE)) {
                found = true;
            }
        }
        assertTrue(found, "the counterexample does not fail with numbers: " + c.name() + " " + t.name()
                + Arrays.toString(budget) + " " + e);
    }

    static Report both(Cand c, int k, int lo, int hi, boolean complete) {
        return compare(c, k, lo, hi, complete, run(c, k));
    }

    // ---- the examples of TS.md 4

    static Operation clientOp(String server, String kind, State s) {
        return s.control().equals("S") ? Operation.send(server, val(kind, s.get(0))) : Operation.receive("ack");
    }

    static State clientNext(State s, Value a) {
        if (s.control().equals("S")) {
            return st("R", s.get(0));
        }
        return eval(a.get(0).eq(s.get(0))) ? st("S", s.get(0).plus(1)) : State.ERR;
    }

    static final Proc CLIENT = proc("Cl", st("S", c(1)), s -> clientOp("Sv", "req", s), S5Support::clientNext);

    static Operation serverOp(State s) {
        return s.control().equals("R") ? Operation.receive("req") : Operation.send("Cl", val("ack", s.get(0)));
    }

    static Proc server(Next onRequest) {
        return proc("Sv", st("R", c(0)), S5Support::serverOp,
                (s, a) -> s.control().equals("A") ? st("R", s.get(0)) : onRequest.of(s, a));
    }

    static final Next FRESH = (s, a) -> eval(a.get(0).gt(s.get(0))) ? st("A", a.get(0)) : State.ERR;


    /** 4.1 with T0 to T3. */
    static Cand requestReply() {
        return cand("4.1", CLIENT, server(FRESH)).templates(T0, T1, T2, T3);
    }

    /** 4.2; the phases of a template are two of I, Q, A, D. */
    static Cand twoClients(String... phases) {
        SymInt[] x = {SymInt.variable("x1"), SymInt.variable("x2")};
        SymInt[] l = {SymInt.variable("l1"), SymInt.variable("l2")};
        Proc c1 = proc("C1", st("S", c(1)), s -> clientOp("Sv", "req1", s), S5Support::clientNext);
        Proc c2 = proc("C2", st("S", c(1)), s -> clientOp("Sv", "req2", s), S5Support::clientNext);
        Proc sv = proc("Sv", st("R", c(0), c(0)), s -> switch (s.control()) {
            case "R" -> Operation.receive("req1", "req2");
            case "A1" -> Operation.send("C1", val("ack", s.get(0)));
            default -> Operation.send("C2", val("ack", s.get(1)));
        }, (s, a) -> {
            if (!s.control().equals("R")) {
                return st("R", s.get(0), s.get(1));
            }
            boolean first = a.kind().equals("req1");
            if (!eval(a.get(0).gt(s.get(first ? 0 : 1)))) {
                return State.ERR;
            }
            return first ? st("A1", a.get(0), s.get(1)) : st("A2", s.get(0), a.get(0));
        });
        List<Tmpl> t = new ArrayList<>();
        for (String ph : phases) {
            State[] cl = new State[2];
            List<Msg> pending = new ArrayList<>();
            String control = "R";
            SymBool where = TRUE;
            for (int i = 0; i < 2; i++) {
                char p = ph.charAt(i);
                cl[i] = st(p == 'I' ? "S" : "R", x[i]);
                SymBool f = p == 'I' || p == 'Q' ? l[i].lt(x[i]) : l[i].eq(x[i]);
                where = i == 0 ? f : where.and(f);
                if (p == 'Q') {
                    pending.add(msg("Sv", "req" + (i + 1), x[i]));
                } else if (p == 'D') {
                    pending.add(msg("C" + (i + 1), "ack", x[i]));
                } else if (p == 'A') {
                    control = "A" + (i + 1);
                }
            }
            t.add(new Tmpl(ph, List.of(cl[0], cl[1], st(control, l[0], l[1])), pending, where));
        }
        return cand("4.2 " + String.join(",", phases), c1, c2, sv).templates(t);
    }

    static final String[] ALL_PHASES = {"II", "IQ", "IA", "ID", "QI", "QQ", "QA", "QD", "AI", "AQ", "AD", "DI", "DQ",
        "DA", "DD"};

    /** 4.3 with U0 to U3. */
    static Cand token() {
        Proc p1 = proc("P1", st("S", c(0)),
                s -> s.control().equals("S") ? Operation.send("P2", val("tok", s.get(0).plus(1)))
                        : Operation.receive("tok"),
                (s, a) -> s.control().equals("S") ? st("R", s.get(0).plus(1))
                        : eval(a.get(0).eq(s.get(0))) ? st("S", s.get(0)) : State.ERR);
        Proc p2 = proc("P2", st("R", c(0)),
                s -> s.control().equals("S") ? Operation.send("P1", val("tok", s.get(0))) : Operation.receive("tok"),
                (s, a) -> s.control().equals("S") ? st("R", s.get(0))
                        : eval(a.get(0).eq(s.get(0).plus(1))) ? st("S", a.get(0)) : State.ERR);
        return cand("4.3", p1, p2).templates(
                tmpl("U0", st("S", A), st("R", B)).where(A.eq(B)),
                tmpl("U1", st("R", A), st("R", B)).pending(msg("P2", "tok", A)).where(A.eq(B.plus(1))),
                tmpl("U2", st("R", A), st("S", B)).where(A.eq(B)),
                tmpl("U3", st("R", A), st("R", B)).pending(msg("P1", "tok", B)).where(A.eq(B)));
    }

    // ---- my programs, S5-TESTS.md 2


    /** G1. */
    static Cand pair() {
        Proc p = proc("P", st("A", c(1)), s -> switch (s.control()) {
            case "A" -> Operation.send("C", val("v", s.get(0)));
            case "B" -> Operation.send("C", val("v", s.get(0).plus(1)));
            default -> Operation.receive("done");
        }, (s, a) -> switch (s.control()) {
            case "A" -> st("B", s.get(0));
            case "B" -> st("W", s.get(0));
            default -> st("A", s.get(0).plus(2));
        });
        Proc q = proc("C", st("I"), s -> s.control().equals("D") ? Operation.send("P", val("done"))
                : Operation.receive("v"), (s, a) -> switch (s.control()) {
            case "I" -> st("J", a.get(0));
            case "J" -> eval(s.get(0).ne(a.get(0))) ? st("D") : State.ERR;
            default -> st("I");
        });
        return cand("G1", p, q).templates(
                tmpl("V0", st("A", X), st("I")),
                tmpl("V1", st("B", X), st("I")).pending(msg("C", "v", X)),
                tmpl("V2", st("B", X), st("J", X)),
                tmpl("V3", st("W", X), st("I")).pending(msg("C", "v", X.plus(1)), msg("C", "v", X)),
                tmpl("V4", st("W", X), st("J", M)).pending(msg("C", "v", N)).where(EITHER_ORDER),
                tmpl("V5", st("W", X), st("D")),
                tmpl("V6", st("W", X), st("I")).pending(msg("P", "done")));
    }

    /** G2. */
    static Cand bug(SymBool where) {
        return cand("G2 " + where, CLIENT, server((s, a) -> eval(a.get(0).le(3)) ? st("A", a.get(0)) : State.ERR))
                .templates(T0.where(where));
    }

    /** G3. */
    static Cand blockedEnd() {
        return cand("G3",
                proc("A", st("S", c(1)), s -> s.control().equals("S") ? Operation.send("B", val("h", s.get(0)))
                        : Operation.receive("ack"), (s, a) -> st("W", s.get(0))),
                proc("B", st("R"), s -> Operation.receive("h"), (s, a) -> st("Q", a.get(0)))).templates(
                tmpl("a", st("S", X), st("R")),
                tmpl("b", st("W", X), st("R")).pending(msg("B", "h", X)),
                tmpl("c", st("W", X), st("Q", X)));
    }

    /** G4. */
    static Cand choice(boolean strict, int... offsets) {
        Value[] values = Arrays.stream(offsets).mapToObj(i -> val("i", c(i))).toArray(Value[]::new);
        return cand("G4" + (strict ? " strict" : "") + Arrays.toString(offsets),
                proc("W", st("C", c(0)), s -> switch (s.control()) {
                    case "C" -> Operation.choose(values);
                    case "T" -> Operation.send("M", val("v", s.get(0)));
                    default -> Operation.receive("ok");
                }, (s, a) -> switch (s.control()) {
                    case "C" -> st("T", s.get(0).plus(a.get(0)));
                    case "T" -> st("U", s.get(0));
                    default -> st("C", s.get(0));
                }),
                proc("M", st("I", c(0)), s -> s.control().equals("I") ? Operation.receive("v")
                        : Operation.send("W", val("ok")), (s, a) -> {
                    if (s.control().equals("K")) {
                        return st("I", s.get(0));
                    }
                    return eval(strict ? a.get(0).gt(s.get(0)) : a.get(0).ge(s.get(0))) ? st("K", a.get(0)) : State.ERR;
                })).templates(tmpl("T", st("C", X), st("I", L)).where(L.le(X)));
    }

    /** G5. */
    static Cand polling(boolean bottomFails) {
        return cand("G5" + (bottomFails ? " bottom fails" : ""), CLIENT, proc("Sv", st("R", c(0)),
                s -> s.control().equals("R") ? Operation.tryReceive("req") : Operation.send("Cl", val("ack", s.get(0))),
                (s, a) -> s.control().equals("A") ? st("R", s.get(0))
                        : a.isBottom() ? (bottomFails ? State.ERR : st("R", s.get(0))) : FRESH.of(s, a)))
                .templates(T0, T1, T2, T3);
    }

    /** G6: the next value is replaced by 0 if it is less than a bound. */
    static Cand clamp(int bound) {
        return cand("G6 " + bound, proc("P", st("C", c(0)), s -> Operation.choose(val("i", c(1)), val("i", c(-1))),
                (s, a) -> eval(s.get(0).plus(a.get(0)).lt(bound)) ? st("C", c(0)) : st("C", s.get(0).plus(a.get(0)))))
                .templates(tmpl("C", st("C", X)).where(X.ge(0)));
    }

    static final Operation COIN = Operation.choose(val("i", c(0)), val("i", c(1)));

    /** G7. */
    static Cand swap(SymBool where) {
        return cand("G7 " + where, proc("P", st("S", c(0), c(1)), s -> COIN, (s, a) -> st("S", s.get(1), s.get(0))))
                .templates(tmpl("S", st("S", A, B)).where(where));
    }

    /** Waits for a message that nobody sends; any answer is an error. */
    static Proc idle(String name) {
        return proc(name, st("r"), s -> Operation.receive("go"), (s, a) -> State.ERR);
    }

    /** G9. */
    static Cand theta(SymBool where) {
        return cand("G9 " + where, proc("P", st("s", c(0), c(1)), s -> switch (s.control()) {
            case "s" -> Operation.send("Q", val("v", s.get(1)));
            case "s2" -> Operation.send("Q", val("v", s.get(0)));
            default -> Operation.stop();
        }, (s, a) -> s.control().equals("s") ? st("s2", s.get(0)) : st("z")), idle("Q")).templates(
                tmpl("Z0", st("s", A, B), st("r")),
                tmpl("Z2", st("z"), st("r")).pending(msg("Q", "v", M), msg("Q", "v", N)).where(where));
    }

    /** G10. */
    static Cand union(int from) {
        return cand("G10 " + from, proc("P", st("s", c(0)),
                s -> s.control().equals("s") ? Operation.send("Q", val("v", s.get(0))) : Operation.stop(),
                (s, a) -> st("z")), idle("Q")).templates(
                tmpl("a", st("s", A), st("r")),
                tmpl("b", st("z"), st("r")).pending(msg("Q", "v", M)).where(M.le(0)),
                tmpl("c", st("z"), st("r")).pending(msg("Q", "v", M)).where(M.ge(from)));
    }

    /** F1: four phases in a cycle, each a choice of two; value 1 at step j is an error. */
    static Cand errorAt(int j) {
        return cand("F1 " + j, proc("P", st("p0"), s -> COIN, (s, a) -> {
            int phase = s.control().charAt(1) - '0';
            return phase == j - 1 && eval(a.get(0).eq(1)) ? State.ERR : st("p" + (phase + 1) % 4);
        })).templates(tmpl("P", st("p0")));
    }

    /** N2: process t makes steps[t] choices and stops. */
    static Cand counted(int... steps) {
        Proc[] p = new Proc[steps.length];
        State[] start = new State[steps.length];
        for (int t = 0; t < steps.length; t++) {
            start[t] = st("p" + steps[t]);
            p[t] = proc("P" + t, start[t], s -> s.control().equals("p0") ? Operation.stop() : COIN,
                    (s, a) -> st("p" + (s.control().charAt(1) - '1')));
        }
        return cand("N2 " + Arrays.toString(steps), p).templates(tmpl("start", start));
    }
}
