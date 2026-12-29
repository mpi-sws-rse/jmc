package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.lang.reflect.Field;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * What the tests of symbolic branching share: programs whose processes log what they see, a run of them under {@code
 * must} with symbols, and the same run with numbers in place of the symbols, which raises no symbolic condition.
 */
final class S3Support {

    static final String THREAD = "jmc-path-solver";
    static final String REPORT = "build/test-results/s3";
    static final SymInt X = SymInt.variable("x");
    static final SymInt Y = SymInt.variable("y");
    static final SymInt Z = SymInt.variable("z");

    private S3Support() {}

    /** A message; {@code nr} counts the sends of its sender, so that a log tells the messages apart. */
    record Msg(int from, int nr, List<SymInt> v) implements MpMessage {
        SymInt first() {
            return v.get(0);
        }
    }

    interface Proc {
        void run(Ctx c);
    }

    /** A program: one body for each process, in the order of the ids. */
    record Prog(String name, CommunicationModel model, int daemon, List<Proc> procs) {
        Prog p2p() {
            return new Prog(name + "/p2p", CommunicationModel.P2P, daemon, procs);
        }

        /** The process at this position is a daemon. */
        Prog daemon(int position) {
            return new Prog(name, model, position, procs);
        }
    }

    static Prog prog(String name, Proc... procs) {
        return new Prog(name, CommunicationModel.ASYN, -1, List.of(procs));
    }

    /** What a process does; each action is written to its log. A trailing {@code ?} is a receive without an answer. */
    static final class Ctx {
        final int me;
        final StringBuilder log = new StringBuilder();
        private final Prog prog;
        private final Tid[] ids;
        private final Map<String, BigInteger> numbers;
        private int sent;

        Ctx(int me, Prog prog, Tid[] ids, Map<String, BigInteger> numbers) {
            this.me = me;
            this.prog = prog;
            this.ids = ids;
            this.numbers = numbers;
        }

        boolean eval(SymBool f) {
            boolean b = numbers == null ? Symbolic.eval(f) : S2Support.holds(f, numbers);
            log.append(b ? 't' : 'f');
            return b;
        }

        void assume(SymBool f) {
            log.append('A');
            if (numbers == null) {
                Symbolic.assume(f);
            } else {
                MpProcess.assume(S2Support.holds(f, numbers));
            }
            log.append('+');
        }

        void check(SymBool f, String message) {
            log.append('C');
            if (numbers == null) {
                Symbolic.check(f, message);
            } else {
                JmcAssert.check(S2Support.holds(f, numbers), message);
            }
            log.append('+');
        }

        int choose(int n) {
            int i = Nondet.chooseIndex(n);
            log.append(i);
            return i;
        }

        /** Sends to the process at a position. */
        void send(int to, SymInt... v) {
            Channel.send(prog.model(), ids[to], new Msg(me, sent++, List.of(v)));
            log.append('s');
        }

        Msg recv() {
            return recv(m -> true);
        }

        Msg recv(Predicate<Msg> guard) {
            log.append('?');
            Msg m = (Msg) Channel.recv(prog.model(), a -> guard.test((Msg) a));
            log.append(m.from()).append('.').append(m.nr());
            return m;
        }

        /** {@code null} for no message. */
        Msg tryRecv() {
            return tryRecv(m -> true);
        }

        Msg tryRecv(Predicate<Msg> guard) {
            Msg m = (Msg) Channel.tryRecv(prog.model(), a -> guard.test((Msg) a)).orElse(null);
            log.append(m == null ? "_" : m.from() + "." + m.nr());
            return m;
        }
    }

    /** The strategy, which takes the logs of each iteration at its end. */
    static final class Recorder extends MustStrategy {
        volatile Ctx[] now;
        final List<String> logs = new ArrayList<>();
        final Set<Object> graphs = new HashSet<>();

        Recorder() {
            super(1L, REPORT);
        }

        Recorder(List<String> roles) {
            super(1L, REPORT, roles, roles);
        }

        /** What the solver kept that the graph does not say, or the reverse; see {@link #compareSolver}. */
        final List<String> disagreements = Collections.synchronizedList(new ArrayList<>());
        /** Set by a test that breaks the agreement itself, by a fault between the solver and the graph. */
        boolean mayDisagree;
        /** The graph at the end of the last iteration. */
        Graph last;
        /** How often the two were compared. */
        final AtomicInteger comparisons = new AtomicInteger();

        /** The solver must keep the base and the conditions of the graph with their outcomes, in order, no more. */
        void compareSolver(String when) {
            PathSolver p = (PathSolver) field(MustStrategy.class, this, "solver");
            if (p == null || mayDisagree) {
                return;
            }
            List<SymBool> wanted = new ArrayList<>();
            SymBool base = (SymBool) field(MustStrategy.class, this, "baseConstraint");
            wanted.add(base == null ? SymBool.of(true) : base);
            for (Graph.Node n : ((Graph) field(MustStrategy.class, this, "graph")).nodesByStamp()) {
                if (n.label instanceof MpLabel.Constraint c) {
                    wanted.add(c.taken() ? c.formula() : c.formula().not());
                }
            }
            comparisons.incrementAndGet();
            if (!wanted.equals(kept(p))) {
                disagreements.add(when + ": the graph has " + wanted + ", the solver " + kept(p));
            }
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            super.initIteration(iteration, report);
            compareSolver("start of iteration " + iteration);
        }

        @Override
        public void resetIteration(int iteration) {
            compareSolver("end of iteration " + iteration);
            last = ((Graph) field(MustStrategy.class, this, "graph")).copy();
            Ctx[] c = now;
            now = null;
            if (c != null) {
                logs.add(Arrays.stream(c).map(x -> x.log.toString()).toList().toString());
                graphs.add(currentGraph().canon());
            }
            super.resetIteration(iteration);
        }
    }

    /** How to run: the setting of the solver, the base, faults at a question, the limit of iterations. */
    static final class Setup {
        String solver = "z3";
        SymBool base;
        Map<String, BigInteger> numbers;
        int iterations = 100_000;
        /** The time-out of the check; {@code null} for none. */
        Duration timeout;
        /** The number, from 1, of the question to Z3 at which {@link #fault} is thrown. */
        int faultAt;
        Throwable fault = new IllegalStateException("injected");
        List<String> roles;
        /** A system property that is "true" while the strategy is made. */
        String property;
        /** What main does before it makes the processes. */
        Runnable main = () -> { };
        /** Main awaits each process before it starts the next one. */
        boolean oneByOne;
        /** What main sends to the first process before it starts it; {@code null} for nothing. */
        SymInt mainSends;
        Supplier<PathSolver> solverMaker = PathSolver::new;
        Consumer<Recorder> configure = s -> { };

        Setup base(SymBool b) {
            base = b;
            return this;
        }

        Setup solver(String name) {
            solver = name;
            return this;
        }

        Setup faultAt(int k, Throwable t) {
            faultAt = k;
            fault = t;
            return this;
        }

        Setup iterations(int n) {
            iterations = n;
            return this;
        }

        Setup roles(String... names) {
            roles = List.of(names);
            return this;
        }

        Setup property(String name) {
            property = name;
            return this;
        }

        Setup main(Runnable body) {
            main = body;
            return this;
        }

        Setup solverMaker(Supplier<PathSolver> maker) {
            solverMaker = maker;
            return this;
        }

        Setup configure(Consumer<Recorder> c) {
            configure = c;
            return this;
        }
    }

    static final class Run {
        String name;
        Recorder s;
        Throwable thrown;
        JmcModelCheckerReport report;
        /** How often the program was started. */
        int started;
        int questions;
        /** Questions asked while an iteration ran, by iteration. */
        final Map<Integer, Integer> perIteration = new HashMap<>();
        final List<PathSolver> solvers = new ArrayList<>();
        /** The threads that asked for a solver. */
        final List<Thread> madeBy = new ArrayList<>();
        int startedWhenMade;
        /** Whether every solver was terminated when the check had returned. */
        boolean terminated;
        List<String> threads;

        List<String> logs() {
            return s.logs;
        }

        /** The counts, which a split run does not give. */
        String counts() {
            try {
                return "(" + s.distinctCompleteGraphs() + "," + s.distinctBlockedGraphs() + ")";
            } catch (IllegalStateException split) {
                return "(split)";
            }
        }

        String text() {
            return "S3 " + name + " " + counts() + " iterations="
                    + s.iterations() + " skipped=" + s.skippedIterations() + " exhausted=" + s.exhausted() + " unknown="
                    + s.unknown() + " empty=" + s.emptyTemplate() + " started=" + started + " questions=" + questions
                    + " solvers=" + solvers.size() + " kind=" + s.failureKind() + " threads=" + threads + " logs="
                    + (s.logs.size() > 40 ? s.logs.size() + " logs" : s.logs) + " thrown=" + chain(thrown);
        }
    }

    static String chain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (Throwable x = t; x != null && depth++ < 10; x = x.getCause()) {
            sb.append(x.getClass().getSimpleName()).append(": ").append(x.getMessage()).append(" | ");
        }
        return t == null ? "none" : sb.toString();
    }

    static Object field(Class<?> c, Object o, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** The conditions that the solver keeps. */
    static List<?> kept(PathSolver p) {
        Object state = field(PathSolver.class, p, "state");
        return (List<?>) field(state.getClass(), state, "kept");
    }

    static List<String> solverThreads() {
        return Thread.getAllStackTraces().keySet().stream().map(Thread::getName).filter(n -> n.startsWith(THREAD))
                .toList();
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> void sneak(Throwable t) throws T {
        throw (T) t;
    }

    /** The body of main: creates all processes, starts them in order and awaits them. */
    static void body(Prog p, Ctx[] all, Setup u) {
        int n = p.procs().size();
        MpProcess.Pending[] made = new MpProcess.Pending[n];
        Tid[] ids = new Tid[n];
        for (int i = 0; i < n; i++) {
            made[i] = i == p.daemon() ? MpProcess.createDaemon() : MpProcess.create("p" + i);
            ids[i] = made[i].tid();
            all[i] = new Ctx(i, p, ids, u.numbers);
        }
        if (u.mainSends != null) {
            Channel.send(p.model(), ids[0], new Msg(9, 0, List.of(u.mainSends)));
        }
        List<MpProcess.Handle> handles = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Proc body = p.procs().get(i);
            Ctx c = all[i];
            MpProcess.Handle h = made[i].start(() -> body.run(c));
            if (u.oneByOne) {
                h.await();
            } else if (i != p.daemon()) {
                handles.add(h);
            }
        }
        handles.forEach(MpProcess.Handle::await);
    }

    static Run run(Prog p, Setup u) {
        Run r = new Run();
        r.name = p.name();
        if (u.property != null) {
            System.setProperty(u.property, "true");
        }
        try {
            r.s = u.roles == null ? new Recorder() : new Recorder(u.roles);
        } finally {
            if (u.property != null) {
                System.clearProperty(u.property);
            }
        }
        if (u.solver != null) {
            r.s.setSolver(u.solver);
        }
        if (u.base != null) {
            r.s.setBaseConstraint(u.base);
        }
        r.s.newSolver = () -> {
            r.madeBy.add(Thread.currentThread());
            r.startedWhenMade = r.started;
            PathSolver made = u.solverMaker.get();
            r.solvers.add(made);
            made.beforeQuery(() -> {
                r.questions++;
                r.perIteration.merge(r.s.iterations(), 1, Integer::sum);
                r.s.compareSolver("question " + r.questions);
                if (r.questions == u.faultAt) {
                    S3Support.<RuntimeException>sneak(u.fault);
                }
            });
            return made;
        };
        u.configure.accept(r.s);
        r.thrown = check(p, u, r);
        r.threads = solverThreads();
        r.terminated = r.solvers.stream().allMatch(PathSolver::terminated);
        System.out.println(r.text());
        return r;
    }

    private static Throwable check(Prog p, Setup u, Run r) {
        try {
            JmcCheckerConfiguration.Builder b = new JmcCheckerConfiguration.Builder().strategyType("must")
                    .strategyConstructor(c -> r.s).numIterations(u.iterations).seed(1L).reportPath(REPORT);
            if (u.timeout != null) {
                b.timeout(u.timeout);
            }
            r.report = new JmcModelChecker(b.build()).check(new JmcFunctionalTestTarget(p.name(), () -> {
                r.started++;
                Ctx[] all = new Ctx[p.procs().size()];
                for (int i = 0; i < all.length; i++) {
                    all[i] = new Ctx(i, p, null, null);
                }
                r.s.now = all;
                MpProcess.runMain(() -> {
                    u.main.run();
                    body(p, all, u);
                });
            }));
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    /**
     * Whether nothing of the solver is left; holds after every kind of end. The solver is terminated when the check
     * returns. Its thread has done all its work then, and has ended a moment later.
     */
    static void released(Run r) {
        assertEquals(List.of(), r.s.disagreements, r.text());
        for (PathSolver p : r.solvers) {
            assertTrue(r.terminated && p.terminated(), "the solver is not terminated: " + r.text());
        }
        if (!r.threads.isEmpty()) {
            long from = System.nanoTime();
            while (!solverThreads().isEmpty()) {
                assertTrue(System.nanoTime() - from < 1_000_000_000L, "a solver thread is left: " + r.text());
                Thread.onSpinWait();
            }
            System.out.println("S3 the thread ended " + (System.nanoTime() - from) / 1000 + " us after the first look");
        }
    }

    /** A complete exploration with these counts, each graph once. */
    static Run counted(Run r, int complete, int blocked) {
        assertNull(r.thrown, r.text());
        assertNull(r.s.unknown(), r.text());
        assertFalse(r.s.emptyTemplate(), r.text());
        assertEquals("(" + complete + "," + blocked + ")",
                r.counts(), r.text());
        assertEquals(complete + blocked, r.s.iterations(), "each graph once: " + r.text());
        assertEquals(complete + blocked, r.s.graphs.size(), "different graphs, taken by the test: " + r.text());
        assertEquals(complete + blocked, new HashSet<>(r.logs()).size(), "different logs: " + r.text());
        assertTrue(r.s.exhausted(), r.text());
        assertEquals(0, r.s.skippedIterations(), r.text());
        released(r);
        return r;
    }

    static Run count(Prog p, Setup u, int complete, int blocked) {
        return counted(run(p, u), complete, blocked);
    }

    static Run count(Prog p, int complete, int blocked) {
        return count(p, new Setup(), complete, blocked);
    }

    /** As {@link #count(Prog, int, int)}, with the decision points: two questions for each, none in replay. */
    static Run count(Prog p, int complete, int blocked, int points) {
        Run r = count(p, complete, blocked);
        assertEquals(2 * points, r.questions, "questions: " + r.text());
        return r;
    }

    static void logs(Run r, String... expected) {
        assertEquals(new TreeSet<>(List.of(expected)), new TreeSet<>(r.logs()), r.text());
    }

    /** The run gave no complete count but this error. */
    static Run failed(Run r, String... texts) {
        assertNotNull(r.thrown, "no error: " + r.text());
        for (String t : texts) {
            assertTrue(chain(r.thrown).contains(t), "\"" + t + "\" is missing: " + r.text());
        }
        released(r);
        return r;
    }

    static Run unknown(Run r) {
        failed(r, "must: verdict unknown: ");
        assertNotNull(r.s.unknown(), r.text());
        assertFalse(r.s.exhausted(), r.text());
        assertFalse(r.s.emptyTemplate(), r.text());
        return r;
    }

    static Run halted(Prog p) {
        Run r = failed(run(p, new Setup()), "a backward revisit that deletes a symbolic condition", "is not supported");
        assertNull(r.s.unknown(), r.text());
        return r;
    }

    static Run empty(Prog p, SymBool base) {
        Run r = run(p, new Setup().base(base));
        // A run that checks nothing must not end like a passed check (order of the coordinator, step C5).
        assertNotNull(r.thrown, "a silent end: " + r.text());
        assertTrue(chain(r.thrown).contains("nothing was checked"), r.text());
        assertTrue(chain(r.thrown).contains("base constraint"), r.text());
        assertTrue(r.s.emptyTemplate(), r.text());
        assertNull(r.s.unknown(), r.text());
        assertEquals(0, r.started, "the program was run: " + r.text());
        assertEquals(0, r.s.iterations(), r.text());
        assertFalse(r.s.exhausted(), r.text());
        released(r);
        return r;
    }

    /** All orders of 0..n-1. */
    static List<List<Integer>> orders(int n) {
        if (n == 0) {
            return List.of(List.of());
        }
        List<List<Integer>> out = new ArrayList<>();
        for (List<Integer> o : orders(n - 1)) {
            for (int i = 0; i <= o.size(); i++) {
                List<Integer> x = new ArrayList<>(o);
                x.add(i, n - 1);
                out.add(x);
            }
        }
        return out;
    }

    // ---- the oracle

    /** All assignments of -range..range to the names. */
    static List<Map<String, BigInteger>> valuations(List<String> names, int range) {
        List<Map<String, BigInteger>> out = new ArrayList<>(List.of(Map.of()));
        for (String n : names) {
            List<Map<String, BigInteger>> next = new ArrayList<>();
            for (Map<String, BigInteger> m : out) {
                for (int v = -range; v <= range; v++) {
                    Map<String, BigInteger> x = new HashMap<>(m);
                    x.put(n, BigInteger.valueOf(v));
                    next.add(x);
                }
            }
            out = next;
        }
        return Collections.unmodifiableList(out);
    }

    /** The logs of all executions with numbers; {@code null} if one of the runs is no complete exploration. */
    static Set<String> withNumbers(Prog p, SymBool base, List<Map<String, BigInteger>> valuations) {
        Set<String> out = new TreeSet<>();
        for (Map<String, BigInteger> v : valuations) {
            if (base != null && !S2Support.holds(base, v)) {
                continue;
            }
            Setup u = new Setup().solver(null);
            u.numbers = v;
            Run r = quiet(p, u);
            assertNull(r.thrown, "with numbers " + v + ": " + r.text());
            assertTrue(r.s.exhausted(), r.text());
            assertEquals(0, r.solvers.size(), r.text());
            assertEquals(new HashSet<>(r.logs()).size(), r.s.iterations(), r.text());
            out.addAll(r.logs());
        }
        return out;
    }

    private static Run quiet(Prog p, Setup u) {
        Run r = new Run();
        r.name = p.name();
        r.s = new Recorder();
        r.s.newSolver = () -> {
            throw new AssertionError("a solver for a run with numbers");
        };
        r.thrown = check(p, u, r);
        r.threads = List.of();
        return r;
    }

    /** The symbolic run finds exactly the paths of the runs with numbers. */
    static Run compare(Prog p, SymBool base, List<String> names, int range) {
        Run r = run(p, new Setup().base(base));
        assertNull(r.thrown, r.text());
        same(r, p, base, names, range);
        return r;
    }

    static void same(Run r, Prog p, SymBool base, List<String> names, int range) {
        assertTrue(r.s.exhausted(), r.text());
        assertEquals(new HashSet<>(r.logs()).size(), r.s.iterations(), "each path once: " + r.text());
        assertEquals(withNumbers(p, base, valuations(names, range)), new TreeSet<>(r.logs()), r.text());
        released(r);
    }
}
