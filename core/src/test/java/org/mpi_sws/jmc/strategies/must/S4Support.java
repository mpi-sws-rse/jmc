package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/**
 * What the tests of the maximality of conditions share: programs whose processes have names, run with the ids in any
 * order. The log of an execution is written with the names, in the order of the program's text, so it is the same in
 * every order; it has the notation of the enumerator whose sets are in s4-sets.txt.
 */
final class S4Support {

    private S4Support() {}

    /** How {@link W#eval} asks: these must not change what a program does. */
    enum Way { PLAIN, NEGATED, TWICE }

    static volatile Way way = Way.PLAIN;

    interface Body {
        void run(W w);
    }

    /** A process. */
    record Role(String name, Body body) {}

    static Role role(String name, Body body) {
        return new Role(name, body);
    }

    /** A program with its expected numbers of complete and blocked executions. */
    record Row(String id, int complete, int blocked, CommunicationModel model, SymBool base, List<Role> roles) {
        Row base(SymBool b) {
            return new Row(id, complete, blocked, model, b, roles);
        }

        Row model(CommunicationModel m) {
            return new Row(id, complete, blocked, m, base, roles);
        }
    }

    static Row row(String id, int complete, int blocked, Role... roles) {
        return new Row(id, complete, blocked, CommunicationModel.ASYN, null, List.of(roles));
    }

    /** What a process does, over the interpreter of S3Support, with a log of its own. */
    static final class W {
        final StringBuilder log = new StringBuilder();
        /** Each condition met with its outcome. */
        final List<SymBool> held = Collections.synchronizedList(new ArrayList<>());
        private final S3Support.Ctx c;
        private final List<Role> roles;
        private final List<Integer> order;

        W(S3Support.Ctx c, List<Role> roles, List<Integer> order) {
            this.c = c;
            this.roles = roles;
            this.order = order;
        }

        private void put(String s) {
            log.append(s);
            c.log.setLength(0);
            c.log.append(log);
        }

        private int position(String name) {
            for (int i = 0; i < roles.size(); i++) {
                if (roles.get(i).name().equals(name)) {
                    return order.indexOf(i);
                }
            }
            throw new IllegalArgumentException(name);
        }

        boolean eval(SymBool f) {
            boolean b;
            switch (way) {
                case NEGATED -> b = !c.eval(f.not());
                case TWICE -> {
                    b = c.eval(f);
                    assertEquals(b, c.eval(f), f.toString());
                }
                default -> b = c.eval(f);
            }
            held.add(b ? f : f.not());
            put(b ? "t" : "f");
            return b;
        }

        void assume(SymBool f) {
            held.add(f.not());
            put("fW");
            c.assume(f);
            held.set(held.size() - 1, f);
            log.setLength(log.length() - 2);
            put("t");
        }

        int choose(int n) {
            int i = c.choose(n);
            put(String.valueOf(i));
            return i;
        }

        void send(String to, SymInt... v) {
            c.send(position(to), v.length == 0 ? new SymInt[] {SymInt.of(7)} : v);
            put("");
        }

        void sendAll(String... to) {
            for (String t : to) {
                send(t);
            }
        }

        String name(S3Support.Msg m) {
            return roles.get(order.get(m.from())).name();
        }

        S3Support.Msg recv() {
            put("W");
            S3Support.Msg m = c.recv();
            log.setLength(log.length() - 1);
            put(name(m) + "." + m.nr());
            return m;
        }

        /** {@code null} for no message. */
        S3Support.Msg poll() {
            S3Support.Msg m = c.tryRecv();
            put(m == null ? "_" : name(m) + "." + m.nr());
            return m;
        }

        void fail(String message) {
            put("F");
            JmcAssert.check(false, message);
        }
    }

    /** The processes of all iterations, in the order in which they started. */
    static final class Trace {
        final List<W> all = Collections.synchronizedList(new ArrayList<>());
    }

    /** Position i has the role number order[i]. */
    static S3Support.Prog prog(Row r, List<Integer> order, Trace trace) {
        List<S3Support.Proc> p = new ArrayList<>();
        for (int i : order) {
            p.add(c -> {
                W w = new W(c, r.roles(), order);
                if (trace != null) {
                    trace.all.add(w);
                }
                r.roles().get(i).body().run(w);
            });
        }
        return new S3Support.Prog(r.id() + order, r.model(), -1, p);
    }

    static List<Integer> listed(Row r) {
        return IntStream.range(0, r.roles().size()).boxed().toList();
    }

    /** All orders, or {@code limit} of them spread over all, the listed one first. */
    static List<List<Integer>> orders(Row r, int limit) {
        List<List<Integer>> all = new ArrayList<>(S3Support.orders(r.roles().size()));
        all.remove(listed(r));
        all.add(0, listed(r));
        if (all.size() <= limit) {
            return all;
        }
        List<List<Integer>> some = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            some.add(all.get((int) ((long) i * all.size() / limit)));
        }
        return some;
    }

    /** The logs in the order of the program's text; without the marks that the interpreter of S3Support adds. */
    static String normal(String log, List<Integer> order) {
        String[] at = log.substring(1, log.length() - 1).replace("?", "").replace("WA", "W").split(", ", -1);
        assertEquals(order.size(), at.length, log);
        String[] out = new String[at.length];
        for (int i = 0; i < at.length; i++) {
            out[order.get(i)] = at[i];
        }
        return String.join("|", out);
    }

    static List<String> sequence(S3Support.Run r, List<Integer> order) {
        return r.logs().stream().map(l -> normal(l, order)).toList();
    }

    static Set<String> set(S3Support.Run r, List<Integer> order) {
        return new TreeSet<>(sequence(r, order));
    }

    private static final Map<String, Set<String>> SETS = new HashMap<>();

    /** The executions that the enumerator of the abstract model found. */
    static synchronized Set<String> enumerated(String id) {
        if (SETS.isEmpty()) {
            try (InputStream in = S4Support.class.getResourceAsStream("/s4-sets.txt")) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                    String[] f = line.split("\t");
                    SETS.put(f[0], new TreeSet<>(Arrays.asList(f[1].split(";"))));
                }
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }
        Set<String> s = SETS.get(id);
        assertNotNull(s, id);
        return s;
    }

    static S3Support.Setup setup(Row r) {
        return new S3Support.Setup().base(r.base());
    }

    /** One order: the numbers, the set of executions, each once. */
    static S3Support.Run exact(Row r, List<Integer> order, S3Support.Setup u) {
        S3Support.Run x = S3Support.count(prog(r, order, null), u, r.complete(), r.blocked());
        assertEquals(enumerated(r.id()), set(x, order), x.text());
        return x;
    }

    /** Up to {@code limit} orders. */
    static void exact(Row r, int limit) {
        for (List<Integer> o : orders(r, limit)) {
            exact(r, o, setup(r));
        }
    }

    /** A program that makes its processes itself; it writes one log for each of the {@code n} texts. */
    static S3Support.Run raw(String name, int n, Consumer<S3Support.Ctx[]> body) {
        S3Support.Run r = new S3Support.Run();
        r.name = name;
        r.s = new S3Support.Recorder();
        r.s.setSolver("z3");
        r.s.newSolver = () -> {
            PathSolver p = new PathSolver(JmcRefusal::ownThread);
            r.solvers.add(p);
            return p;
        };
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                    .strategyConstructor(c -> r.s).numIterations(100_000).seed(1L).reportPath(S3Support.REPORT).build())
                    .check(new JmcFunctionalTestTarget(name, () -> {
                        S3Support.Ctx[] all = new S3Support.Ctx[n];
                        for (int i = 0; i < n; i++) {
                            all[i] = new S3Support.Ctx(i, null, null, null);
                        }
                        r.s.now = all;
                        MpProcess.runMain(() -> body.accept(all));
                    }));
        } catch (Throwable t) {
            r.thrown = t;
        }
        r.threads = S3Support.solverThreads();
        r.terminated = r.solvers.stream().allMatch(PathSolver::terminated);
        System.out.println(r.text());
        return r;
    }

    // ---- what the search does with conditions

    /** Counts of one or more runs: questions for deleted conditions, and what the revisits made delete. */
    static final class Deletions {
        /** Questions of a maximality test. */
        final AtomicInteger asked = new AtomicInteger();
        /** Revisits made, and those that delete a condition, or one with outcome false. */
        int made;
        int deleting;
        int deletingFalse;
        private int deletedByMade;

        /** Questions for revisits that were then not made because of a condition; 0: no such revisit. */
        int askedInVain() {
            return asked.get() - deletedByMade;
        }

        S3Support.Setup watch(S3Support.Setup u) {
            return u.configure(s -> {
                s.solverHook = step -> {
                    if (step == MustStrategy.SolverStep.DELETED) {
                        asked.incrementAndGet();
                    }
                };
                s.revisitLog = new ArrayList<>() {
                    @Override
                    public boolean add(List<EventKey> l) {
                        Graph g = (Graph) S3Support.field(MustStrategy.class, s, "graph");
                        int f = 0;
                        int n = 0;
                        for (EventKey k : l.subList(2, l.size())) {
                            if (g.node(k).label instanceof MpLabel.Constraint c) {
                                n++;
                                f += c.taken() ? 0 : 1;
                            }
                        }
                        made++;
                        deleting += n > 0 ? 1 : 0;
                        deletingFalse += f > 0 ? 1 : 0;
                        deletedByMade += n;
                        return true;
                    }
                };
            });
        }
    }

    // ---- the oracle

    static Map<String, BigInteger> numbers(Object... namesAndValues) {
        Map<String, BigInteger> m = new HashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            m.put((String) namesAndValues[i], BigInteger.valueOf((Integer) namesAndValues[i + 1]));
        }
        return m;
    }

    /**
     * The three requirements of S4-TESTS 10, O1: the symbolic run finds the union of the runs with numbers; each once;
     * and an execution has as many valuations as its conditions have solutions.
     */
    static S3Support.Run oracle(Row r, List<Integer> order, List<String> names, int range, Deletions d) {
        Trace trace = new Trace();
        S3Support.Run x = S3Support.run(prog(r, order, trace), d == null ? setup(r) : d.watch(setup(r)));
        assertEquals(null, x.thrown, x.text());
        assertTrue(x.s.exhausted(), x.text());
        List<String> logs = sequence(x, order);
        assertEquals(new TreeSet<>(logs).size(), x.s.iterations(), "each once: " + x.text());
        assertEquals(x.s.graphs.size(), x.s.iterations(), "each graph once: " + x.text());
        S3Support.released(x);
        List<Map<String, BigInteger>> all = S3Support.valuations(names, range).stream()
                .filter(v -> r.base() == null || S2Support.holds(r.base(), v)).toList();
        Map<String, Integer> many = new HashMap<>();
        S3Support.Prog numeric = prog(r, order, null);
        for (Map<String, BigInteger> v : all) {
            for (String l : S3Support.withNumbers(numeric, null, List.of(v))) {
                many.merge(normal(l, order), 1, Integer::sum);
            }
        }
        assertEquals(new TreeSet<>(many.keySet()), new TreeSet<>(logs), x.text());
        int n = r.roles().size();
        assertEquals(n * logs.size(), trace.all.size(), x.text());
        for (int i = 0; i < logs.size(); i++) {
            List<SymBool> path = trace.all.subList(n * i, n * (i + 1)).stream().flatMap(w -> w.held.stream()).toList();
            long solutions = all.stream().filter(v -> path.stream().allMatch(f -> S2Support.holds(f, v))).count();
            assertEquals(many.get(logs.get(i)).longValue(), solutions, logs.get(i) + " with " + path);
        }
        return x;
    }
}
