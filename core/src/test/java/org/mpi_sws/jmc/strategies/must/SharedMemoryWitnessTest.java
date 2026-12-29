package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.consistency.MpConsistency;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Shared memory under Must, stage S1 (reads and writes under sequential consistency, asyn messages), against the
 * witnesses of the proved search.
 *
 * <p>Programs are written as terms of the reference explorer's language (one constructor per action, a load and a
 * receive continue by the value they return) and run by a small interpreter: thread {@code t} of a term is the
 * process main creates {@code t}-th. A location is a test-only shared location ({@link Loc}) with a given initial
 * value and no constructor event; the search runs with {@code -Djmc.must.memory=true}, set by the test.
 *
 * <p>Every finished graph is turned into the explorer's signature notation: {@code t.i L[src]} a load reading
 * {@code init} or the write {@code t'.i'}, {@code t.i Wv[pred]} a store with its coherence predecessor, {@code t.i
 * S(d,v)} a send, {@code t.i R[src]} a receive reading {@code bot} or a send, {@code t.i Cv} a choice, {@code t.i B}
 * a block, {@code t.i E} an error (a failed check of a process, summarised). The set of signatures must equal the
 * expected set, each reported once ({@code iterations} equals the distinct graphs), the run must be exhaustive, and
 * every finished graph must be consistent and agree on porf between the clocks and the graph.
 *
 * <p>Expected sets: K1-K12 are the explorer's hand-written sets X1-X12 (Mixed/Witness.lean, checked there by
 * {@code #guard} against the explorer and the operational oracle). PW5, PW10, PW11, PW13 and OW1 under asyn are
 * derived by hand below; their sizes are the proved counts (Mixed/Proof/MixCount.lean: 4, 3, 4, 4, 2).
 */
class SharedMemoryWitnessTest {

    private static final String REPORT = "build/test-results/shared-memory-witness";

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;

    /**
     * A message with one value.
     *
     * @param v the value
     */
    record V(int v) implements MpMessage {}

    // ---------------------------------------------------------------- the shared location (test-only API)

    /**
     * A shared integer location of the search, named explicitly and with a given initial value; it raises read and
     * write events without a constructor event, and a read returns the value the strategy supplies.
     */
    static final class Loc {
        private final String name;
        private final int initial;

        Loc(String name, int initial) {
            this.name = name;
            this.initial = initial;
        }

        int read() {
            Map<String, Object> ps = new HashMap<>();
            ps.put("location", name);
            ps.put("initial", initial);
            ps.put("descriptor", "I");
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.READ_EVENT)
                    .taskId(JmcRuntime.currentTask()).params(ps).build());
            Object v = JmcRuntimeUtils.yieldRead(null);
            if (!(v instanceof Integer i)) {
                throw new IllegalStateException("read of " + name + " was given " + v);
            }
            return i;
        }

        /**
         * An atomic operation: one read event that carries whether the operation writes for the value read and what,
         * as the atomic wrappers raise it. Returns the value read.
         */
        int update(Predicate<Integer> writes, UnaryOperator<Integer> newValue) {
            Map<String, Object> ps = new HashMap<>();
            ps.put("location", name);
            ps.put("initial", initial);
            ps.put("descriptor", "I");
            ps.put("updateWrites", (Predicate<Object>) v -> writes.test((Integer) v));
            ps.put("updateValue", (UnaryOperator<Object>) v -> newValue.apply((Integer) v));
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.READ_EVENT)
                    .taskId(JmcRuntime.currentTask()).params(ps).build());
            Object v = JmcRuntimeUtils.yieldRead(null);
            if (!(v instanceof Integer i)) {
                throw new IllegalStateException("update of " + name + " was given " + v);
            }
            return i;
        }

        void write(int v) {
            Map<String, Object> ps = new HashMap<>();
            ps.put("location", name);
            ps.put("value", v);
            ps.put("descriptor", "I");
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.WRITE_EVENT)
                    .taskId(JmcRuntime.currentTask()).params(ps).build());
            JmcRuntime.yield();
        }
    }

    // ---------------------------------------------------------------- program terms

    /** A thread's code. */
    sealed interface Code permits Done, Blk, Err, St, Sd, Ld, Faa, Cas, Rb, Rn, Ch {}

    /** The thread ends. */
    record Done() implements Code {}

    /** The thread blocks ({@code assume(false)}). */
    record Blk() implements Code {}

    /** The thread fails a check (summarised as an error of the thread). */
    record Err() implements Code {}

    /** {@code loc := v; k}. */
    record St(String loc, int v, Code k) implements Code {}

    /** {@code send(t, v); k} under model {@code m} (asyn if not given). */
    record Sd(int t, int v, Code k, CommunicationModel m) implements Code {
        Sd(int t, int v, Code k) {
            this(t, v, k, ASYN);
        }
    }

    /** {@code a := loc; k(a)}. */
    record Ld(String loc, IntFunction<Code> k) implements Code {}

    /** Fetch-and-add one: {@code a := loc; loc := a + 1} atomically; {@code k(a)}. */
    record Faa(String loc, IntFunction<Code> k) implements Code {}

    /** Compare-and-swap: {@code a := loc; if (a == expected) loc := v} atomically; {@code k(a)}. */
    record Cas(String loc, int expected, int v, IntFunction<Code> k) implements Code {}

    /**
     * A blocking receive under model {@code m} (asyn if not given) accepting {@code only} (or any value if
     * {@code null}); continues with the value.
     */
    record Rb(Integer only, IntFunction<Code> k, CommunicationModel m) implements Code {
        Rb(Integer only, IntFunction<Code> k) {
            this(only, k, ASYN);
        }
    }

    /** A non-blocking receive under model {@code m} (asyn if not given): {@code kb} after {@code ⊥}, else as Rb. */
    record Rn(Integer only, Code kb, IntFunction<Code> k, CommunicationModel m) implements Code {
        Rn(Integer only, Code kb, IntFunction<Code> k) {
            this(only, kb, k, ASYN);
        }
    }

    /** A choice of 0 or 1. */
    record Ch(IntFunction<Code> k) implements Code {}

    static final Code DONE = new Done();

    /** The continuation by a value 0 or 1. */
    static IntFunction<Code> by(Code k0, Code k1) {
        return v -> {
            if (v == 0) {
                return k0;
            }
            if (v == 1) {
                return k1;
            }
            throw new IllegalStateException("value " + v + " outside {0, 1}");
        };
    }

    /** The same continuation for every value. */
    static IntFunction<Code> any(Code k) {
        return v -> k;
    }

    /** Runs a thread's code. */
    static void exec(Code c, Tid[] tids, Map<String, Loc> locs) {
        while (true) {
            if (c instanceof Done) {
                return;
            }
            if (c instanceof Blk) {
                MpProcess.assume(false);
                return;
            }
            if (c instanceof Err) {
                JmcAssert.check(false, "error");
                return;
            }
            if (c instanceof St s) {
                locs.get(s.loc()).write(s.v());
                c = s.k();
            } else if (c instanceof Sd s) {
                Channel.send(s.m(), tids[s.t()], new V(s.v()));
                c = s.k();
            } else if (c instanceof Ld l) {
                c = l.k().apply(locs.get(l.loc()).read());
            } else if (c instanceof Faa f) {
                c = f.k().apply(locs.get(f.loc()).update(a -> true, a -> a + 1));
            } else if (c instanceof Cas u) {
                c = u.k().apply(locs.get(u.loc()).update(a -> a == u.expected(), a -> u.v()));
            } else if (c instanceof Rb r) {
                Integer only = r.only();
                MpMessage m = Channel.recv(r.m(), x -> x instanceof V v && (only == null || v.v() == only));
                c = r.k().apply(((V) m).v());
            } else if (c instanceof Rn r) {
                Integer only = r.only();
                Optional<MpMessage> m =
                        Channel.tryRecv(r.m(), x -> x instanceof V v && (only == null || v.v() == only));
                c = m.isEmpty() ? r.kb() : r.k().apply(((V) m.get()).v());
            } else {
                c = ((Ch) c).k().apply(Nondet.chooseIndex(2));
            }
        }
    }

    /** The program: main creates the threads in order, starts them, and awaits them. */
    static Runnable program(List<String> locations, Code... threads) {
        return () -> {
            Map<String, Loc> locs = new HashMap<>();
            for (String x : locations) {
                locs.put(x, new Loc(x, 0));
            }
            MpProcess.Pending[] pending = new MpProcess.Pending[threads.length];
            Tid[] tids = new Tid[threads.length];
            for (int t = 0; t < threads.length; t++) {
                pending[t] = MpProcess.create("t" + t);
                tids[t] = pending[t].tid();
            }
            MpProcess.Handle[] handles = new MpProcess.Handle[threads.length];
            for (int t = 0; t < threads.length; t++) {
                Code c = threads[t];
                handles[t] = pending[t].start(() -> exec(c, tids, locs));
            }
            for (MpProcess.Handle h : handles) {
                h.await();
            }
        };
    }

    // ---------------------------------------------------------------- signatures

    static String ini() {
        return "init";
    }

    static String bot() {
        return "bot";
    }

    static String e(int t, int i) {
        return t + "." + i;
    }

    static String ld(int t, int i, String s) {
        return t + "." + i + " L[" + s + "]";
    }

    static String st(int t, int i, int v, String s) {
        return t + "." + i + " W" + v + "[" + s + "]";
    }

    static String sd(int t, int i, int d, int v) {
        return t + "." + i + " S(" + d + "," + v + ")";
    }

    static String rb(int t, int i, String s) {
        return t + "." + i + " R[" + s + "]";
    }

    static String rn(int t, int i, String s) {
        return rb(t, i, s);
    }

    static String ch(int t, int i, int v) {
        return t + "." + i + " C" + v;
    }

    static String bl(int t, int i) {
        return t + "." + i + " B";
    }

    static String er(int t, int i) {
        return t + "." + i + " E";
    }

    /** A signature: its entries sorted by event, joined. */
    static String sig(String... entries) {
        List<String> l = new ArrayList<>(List.of(entries));
        l.sort(SharedMemoryWitnessTest::byEvent);
        return String.join(", ", l);
    }

    private static int byEvent(String a, String b) {
        String[] ia = a.substring(0, a.indexOf(' ')).split("\\.");
        String[] ib = b.substring(0, b.indexOf(' ')).split("\\.");
        int c = Integer.compare(Integer.parseInt(ia[0]), Integer.parseInt(ib[0]));
        return c != 0 ? c : Integer.compare(Integer.parseInt(ia[1]), Integer.parseInt(ib[1]));
    }

    /** The thread index of a stable id: main is 1, the t-th created process is t + 2. */
    private static int th(long stable) {
        return (int) (stable - 2);
    }

    private static String src(EventKey k) {
        return e(th(k.tid()), (int) k.idx());
    }

    /**
     * The signature of a finished graph, with the processes whose check failed and those blocked at a failed assume
     * (a {@code block} of the term). A Block of a process waiting at a receive with nothing to read is no event of the
     * explorer (it adds nothing for a pending receive) and is left out.
     */
    static String signature(Graph g, Set<Long> failed, Set<Long> assumed) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<Long, List<Graph.Node>> e : g.tasks().entrySet()) {
            if (e.getKey() == 1L) {
                // Main is not a thread of the term; its only event is the Block of an await of a blocked thread.
                for (Graph.Node n : e.getValue()) {
                    if (!(n.label instanceof MpLabel.Block)) {
                        out.add("main ?" + n.label);
                    }
                }
                continue;
            }
            int t = th(e.getKey());
            for (Graph.Node n : e.getValue()) {
                int i = (int) n.key.idx();
                if (n.label instanceof MpLabel.Read) {
                    out.add(ld(t, i, n.bottom ? ini() : src(n.rf)));
                } else if (n.label instanceof MpLabel.Write w) {
                    List<EventKey> c = g.co(w.location());
                    int at = c.indexOf(n.key);
                    String v = w.value().substring(w.value().indexOf(':') + 1);
                    out.add(t + "." + i + " W" + v + "[" + (at == 0 ? ini() : src(c.get(at - 1))) + "]");
                } else if (n.label instanceof MpLabel.Send s) {
                    out.add(sd(t, i, th(s.dst().raw()), ((V) s.value()).v()));
                } else if (n.label instanceof MpLabel.Recv) {
                    out.add(rb(t, i, n.bottom ? bot() : src(n.rf)));
                } else if (n.label instanceof MpLabel.Nondet nd) {
                    out.add(ch(t, i, nd.chosen()));
                } else if (n.label instanceof MpLabel.Block) {
                    if (assumed.contains(e.getKey())) {
                        out.add(bl(t, i));
                    }
                } else {
                    out.add(t + "." + i + " ?" + n.label);
                }
            }
            if (failed.contains(e.getKey())) {
                out.add(er(t, e.getValue().size()));
            }
        }
        for (long f : failed) {
            if (!g.tasks().containsKey(f)) {
                out.add(er(th(f), 0));
            }
        }
        return sig(out.toArray(new String[0]));
    }

    /** The Lean number of a location: {@code x} is 0, {@code x<k>} is k. */
    private static int leanLoc(String location) {
        return location.equals("x") ? 0 : Integer.parseInt(location.substring(1));
    }

    /**
     * The signature of a finished graph in the notation of the Lean oracle's {@code MixOracle.sigOf}: the events of
     * the threads sorted by (thread, index), each with its source ({@code <-bot} or {@code <-t.i} for a receive,
     * {@code <-init} or {@code <-t.i} for a read, {@code =v} for a choice), then {@code " | "} and, per written
     * location in increasing order, {@code co<loc>=} and its writes in coherence order. Main and Block labels are
     * left out (the explorer adds nothing for a pending receive); the witnesses that use it have neither errors nor
     * failed assumptions.
     */
    static String leanSignature(Graph g) {
        List<String> evs = new ArrayList<>();
        TreeMap<Integer, String> co = new TreeMap<>();
        for (Map.Entry<Long, List<Graph.Node>> e : g.tasks().entrySet()) {
            if (e.getKey() == 1L) {
                continue;
            }
            int t = th(e.getKey());
            for (Graph.Node n : e.getValue()) {
                String id = t + "." + n.key.idx();
                if (n.label instanceof MpLabel.Read) {
                    evs.add(id + "<-" + (n.bottom ? "init" : src(n.rf)));
                } else if (n.label instanceof MpLabel.Recv) {
                    evs.add(id + "<-" + (n.bottom ? "bot" : src(n.rf)));
                } else if (n.label instanceof MpLabel.Nondet nd) {
                    evs.add(id + "=" + nd.chosen());
                } else if (n.label instanceof MpLabel.Write w) {
                    evs.add(id);
                    List<String> c = new ArrayList<>();
                    for (EventKey k : g.co(w.location())) {
                        c.add(src(k));
                    }
                    co.put(leanLoc(w.location()), String.join(",", c));
                } else if (!(n.label instanceof MpLabel.Block)) {
                    evs.add(id);
                }
            }
        }
        evs.sort(SharedMemoryWitnessTest::byLeanEvent);
        List<String> cos = new ArrayList<>();
        co.forEach((x, l) -> cos.add("co" + x + "=" + l));
        return String.join(" ", evs) + " | " + String.join(" ", cos);
    }

    private static int byLeanEvent(String a, String b) {
        return byEvent(a.replaceFirst("(<-|=|$)", " $1"), b.replaceFirst("(<-|=|$)", " $1"));
    }

    // ---------------------------------------------------------------- the checked run

    /** A must strategy that records each finished graph's signature and checks it. */
    static final class Recorder extends MemoryMustStrategy {
        final List<String> signatures = new ArrayList<>();
        /**
         * Per finished graph, its signature in the Lean oracle's notation ({@link #leanSignature}), if
         * {@link #recordLean} (the notation names locations {@code x} and {@code x<k>} only).
         */
        final List<String> leanSignatures = new ArrayList<>();
        /** Whether to record {@link #leanSignatures}. */
        boolean recordLean;
        final List<String> problems = new ArrayList<>();
        /** Per finished graph, its events in insertion order, in the explorer's notation. */
        final List<String> orders = new ArrayList<>();
        private final Field graphField;
        private final Field assertedField;
        private final Field activeField;
        private final Field assumeField;
        private final Field collidedField;
        /** The finished iterations that ended at a collision (no graph is recorded for them). */
        int collided;

        Recorder() throws ReflectiveOperationException {
            super(1L, REPORT);
            graphField = MustStrategy.class.getDeclaredField("graph");
            graphField.setAccessible(true);
            assertedField = MustStrategy.class.getDeclaredField("asserted");
            assertedField.setAccessible(true);
            activeField = MustStrategy.class.getDeclaredField("active");
            activeField.setAccessible(true);
            assumeField = MustStrategy.class.getDeclaredField("assumeTasks");
            assumeField.setAccessible(true);
            collidedField = MustStrategy.class.getDeclaredField("collided");
            collidedField.setAccessible(true);
            setAssertionsAsErr(true);
            revisitLog = new ArrayList<>();
        }

        @Override
        public void resetIteration(int iteration) {
            try {
                Graph g = (Graph) graphField.get(this);
                @SuppressWarnings("unchecked")
                Map<Long, String> asserted = (Map<Long, String>) assertedField.get(this);
                // The checker's reset after the run's end finds no iteration running (and the last graph still set).
                if (g != null && activeField.getBoolean(this) && collidedField.getBoolean(this)) {
                    collided++;
                    if (MpConsistency.check(g.toExecutionGraph()).isEmpty()) {
                        problems.add(iteration + ": a collision with a consistent graph");
                    }
                } else if (g != null && activeField.getBoolean(this)) {
                    ExecutionGraph eg = g.toExecutionGraph();
                    MpConsistency.check(eg).ifPresent(v -> problems.add(iteration + ": inconsistent: " + v));
                    for (Graph.Node x : g.nodesByStamp()) {
                        for (Graph.Node y : g.nodesByStamp()) {
                            if (y.inPrefix(x.key) != eg.porfBefore(x.key, y.key)) {
                                problems.add(iteration + ": porf disagrees on " + x.key + " " + y.key);
                            }
                        }
                    }
                    @SuppressWarnings("unchecked")
                    Set<Long> assumed = (Set<Long>) assumeField.get(this);
                    signatures.add(signature(g, new TreeSet<>(asserted.keySet()), new TreeSet<>(assumed)));
                    if (recordLean) {
                        leanSignatures.add(leanSignature(g));
                    }
                    List<String> order = new ArrayList<>();
                    for (Graph.Node n : g.nodesByStamp()) {
                        if (n.key.tid() != 1L) {
                            order.add(src(n.key));
                        }
                    }
                    orders.add(String.join(" ", order));
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                problems.add(iteration + ": observer: " + e);
            }
            super.resetIteration(iteration);
        }
    }

    /** The last run's recorder (for the revisit and order assertions). */
    static Recorder last;

    /** The guard-passing revisits of the last run, as {@code r by e [deleted]} in the explorer's notation, sorted. */
    static List<String> revisits() {
        List<String> out = new ArrayList<>();
        for (List<EventKey> l : last.revisitLog) {
            List<String> d = new ArrayList<>();
            for (EventKey k : l.subList(2, l.size())) {
                d.add(src(k));
            }
            out.add(src(l.get(0)) + " by " + src(l.get(1)) + " " + d);
        }
        out.sort(null);
        return out;
    }

    /** Runs a program under must with shared memory; returns what failed, or {@code null}. */
    static String verify(String name, Runnable body, Set<String> expected) throws ReflectiveOperationException {
        String old = System.getProperty("jmc.must.memory");
        System.setProperty("jmc.must.memory", "true");
        Recorder s;
        Throwable thrown = null;
        try {
            s = new Recorder();
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                        .strategyConstructor(c -> s).numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L)
                        .reportPath(REPORT).build())
                        .check(new JmcFunctionalTestTarget(name, () -> MpProcess.runMain(body)));
            } catch (Throwable t) {
                thrown = t;
            }
        } finally {
            if (old == null) {
                System.clearProperty("jmc.must.memory");
            } else {
                System.setProperty("jmc.must.memory", old);
            }
        }
        last = s;
        Set<String> seen = new TreeSet<>(s.signatures);
        System.out.println("SMWITNESS " + name + " graphs=" + seen.size() + " iterations=" + s.iterations()
                + " complete=" + s.distinctCompleteGraphs() + " blocked=" + s.distinctBlockedGraphs()
                + " exhausted=" + s.exhausted() + " thrown=" + (thrown == null ? "none" : thrown));
        for (String g : seen) {
            System.out.println("SMWITNESS " + name + " {" + g + "}");
        }
        List<String> bad = new ArrayList<>();
        if (thrown != null) {
            StringBuilder all = new StringBuilder();
            for (Throwable t = thrown; t != null; t = t.getCause()) {
                all.append(" | ").append(t);
            }
            bad.add("threw" + all);
        }
        if (!seen.equals(new TreeSet<>(expected))) {
            Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(seen);
            Set<String> extra = new TreeSet<>(seen);
            extra.removeAll(expected);
            bad.add("graphs differ; missing " + missing + "; extra " + extra);
        }
        if (s.signatures.size() != seen.size()) {
            bad.add("a graph was reported twice: " + s.signatures.size() + " iterations, " + seen.size() + " graphs");
        }
        if (s.distinctCompleteGraphs() + s.distinctBlockedGraphs() != expected.size()) {
            bad.add("distinct graphs " + (s.distinctCompleteGraphs() + s.distinctBlockedGraphs()) + " != "
                    + expected.size());
        }
        if (!s.exhausted()) {
            bad.add("not exhausted");
        }
        if (!s.problems.isEmpty()) {
            bad.add("problems " + s.problems);
        }
        return bad.isEmpty() ? null : String.join("; ", bad);
    }

    private static void holds(String name, Runnable body, Set<String> expected) throws ReflectiveOperationException {
        String bad = verify(name, body, expected);
        assertNull(bad, name + ": " + bad);
    }

    private static final List<String> X = List.of("x");

    /**
     * The witness programs by name: K1-K12 as in Mixed/Witness.lean, W1-W5 as in Mixed/Proof/M0Corr.lean, PW5, PW10,
     * PW11, PW13 under asyn and OW1 as in Mixed/Proof/MixWitness.lean, XW1-XW7, XW10 and XW11 (atomic operations) as
     * in Mixed/Proof/ExclLock.lean, and two larger programs for the split runs with no expected set: XSB (increments,
     * a compare-and-swap and a write of one location) and SB3 (three threads each store to their location, load the
     * next one and send what they read to thread 0, which receives three times).
     */
    static final Map<String, Runnable> PROGRAMS = programs();

    /** One execution. */
    static Runnable twoWritesOfOneProcess() {
        return program(X, new St("x", 1, new St("x", 0, DONE)));
    }

    private static Map<String, Runnable> programs() {
        Map<String, Runnable> m = new java.util.LinkedHashMap<>();
        Code w = new St("x", 1, DONE);
        m.put("K1", program(X, new Ld("x", by(new Sd(1, 0, DONE), new Sd(1, 0, DONE))), new Rb(null, by(DONE, DONE)),
                new St("x", 1, DONE)));
        m.put("K2", program(X, new Rn(null, w, by(w, w)), new Ld("x", by(DONE, DONE)), new Sd(0, 0, DONE)));
        m.put("K3", program(X, new Rb(null, by(new Ld("x", by(DONE, DONE)), new Ld("x", by(DONE, DONE)))),
                new Ld("x", by(DONE, DONE)), new St("x", 1, new Sd(0, 0, DONE))));
        m.put("K4", program(X, new Ld("x", by(DONE, DONE)), new Rn(null, w, by(w, w)), new Sd(1, 0, DONE)));
        m.put("K5", program(X, new St("x", 1, new Sd(1, 0, DONE)),
                new Rb(null, by(new Ld("x", by(DONE, DONE)), new Ld("x", by(DONE, DONE))))));
        m.put("K6", program(X, new Sd(1, 0, new Sd(1, 1, DONE)), new Rb(null, by(DONE, DONE)), new Sd(1, 0, DONE)));
        m.put("K7", program(X, new Rb(null, by(DONE, DONE)), new Sd(0, 0, new St("x", 1, DONE))));
        m.put("K8", program(X, new Ld("x", by(DONE, new Err())), new St("x", 1, DONE)));
        m.put("K9", program(X, new Ch(by(new St("x", 1, DONE), DONE))));
        m.put("K10", program(X, new Rn(null, DONE, by(DONE, DONE)), new Sd(0, 1, DONE)));
        m.put("K11", program(X, new Blk(), new St("x", 1, DONE)));
        m.put("K12", program(X, new St("x", 1, DONE), new St("x", 0, DONE)));
        Code ld2 = new Ld("x", by(DONE, DONE));
        m.put("W1", program(X, new Rb(null, by(ld2, ld2)), new Sd(0, 0, DONE), new Sd(0, 1, new St("x", 1, DONE))));
        m.put("W2", program(X, new St("x", 1, new St("x", 0, DONE)), new Ld("x", by(ld2, ld2)),
                new St("x", 1, DONE)));
        m.put("W3", program(X, new Ld("x", by(new Sd(1, 0, DONE), new Sd(1, 1, DONE))),
                new Rb(null, by(new St("x", 0, DONE), new St("x", 0, DONE))), new St("x", 1, DONE)));
        m.put("W4", program(X, new Rn(null, new St("x", 1, DONE), by(new St("x", 0, DONE), new St("x", 1, DONE))),
                new Sd(0, 0, DONE), new Sd(0, 1, ld2)));
        m.put("W5", program(X, new Rn(null, new St("x", 1, ld2), by(ld2, ld2)), new St("x", 0, DONE),
                new Sd(0, 1, DONE)));
        Code recv2 = new Rb(null, any(new Rb(null, any(DONE))));
        m.put("PW5", program(X, recv2, new Sd(0, 1, new St("x", 1, DONE)), new Ld("x", any(new Sd(0, 2, DONE)))));
        m.put("PW10", program(X, new Ld("x", v -> new Sd(1, v, new Sd(1, 1, DONE))), new Rb(1, any(DONE)),
                new St("x", 1, DONE)));
        m.put("PW11", program(X, recv2, new Sd(0, 1, new St("x", 1, DONE)), new St("x", 2, new Sd(0, 2, DONE))));
        m.put("PW13", program(X, recv2, new Ld("x", any(new Sd(0, 2, DONE))), new Sd(0, 1, new St("x", 1, DONE))));
        m.put("OW1", program(List.of("x2"), new St("x2", 1, DONE), new St("x2", 2, DONE)));
        Code faa = new Faa("x", any(DONE));
        m.put("XW1", program(X, faa, faa));
        m.put("XW2", program(X, new St("x", 5, DONE), faa, faa));
        m.put("XW3", program(X, faa, new Ld("x", any(DONE)), faa));
        m.put("XW4", program(X, faa, faa, faa));
        m.put("XW5", program(X, faa, new St("x", 1, DONE)));
        m.put("XW6", program(X, recv2, faa, new Sd(0, 1, new St("x", 5, DONE))));
        m.put("XW7", program(X, new Cas("x", 0, 1, any(DONE)), new St("x", 2, DONE)));
        m.put("XW10", program(X, new Rn(null, DONE, any(DONE)), faa, new Sd(0, 0, DONE)));
        m.put("XW11", program(List.of("x", "x1"), new Rb(null, any(new Faa("x1", any(DONE)))),
                new Faa("x", any(new Sd(0, 0, DONE)))));
        m.put("XSB", program(X, new Faa("x", any(faa)), new Cas("x", 1, 3, any(faa)),
                new St("x", 1, new Ld("x", any(DONE)))));
        Code recv3 = new Rb(null, any(new Rb(null, any(new Rb(null, any(DONE))))));
        m.put("SB3", program(List.of("a", "b", "c"),
                new St("a", 1, new Ld("b", v -> new Sd(0, v, recv3))),
                new St("b", 1, new Ld("c", v -> new Sd(0, v, DONE))),
                new St("c", 1, new Ld("a", v -> new Sd(0, v, DONE)))));
        return java.util.Collections.unmodifiableMap(m);
    }

    // ---------------------------------------------------------------- K1-K12 (Mixed/Witness.lean)

    @Test
    void k1_storeRevisitsLoadBehindASend() throws Exception {
        Set<String> x1 = Set.of(
                sig(ld(0, 0, ini()), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), st(2, 0, 1, ini())),
                sig(ld(0, 0, e(2, 0)), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), st(2, 0, 1, ini())));
        holds("K1", PROGRAMS.get("K1"), x1);
    }

    @Test
    void k2_nonBlockingReceiveThenStore() throws Exception {
        Set<String> x2 = new java.util.HashSet<>();
        for (String r : List.of(bot(), e(2, 0))) {
            for (String l : List.of(ini(), e(0, 1))) {
                x2.add(sig(rn(0, 0, r), st(0, 1, 1, ini()), ld(1, 0, l), sd(2, 0, 0, 0)));
            }
        }
        holds("K2", PROGRAMS.get("K2"), x2);
    }

    @Test
    void k3_receiveWaitsForStoreThenSend() throws Exception {
        Set<String> x3 = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(2, 0))) {
            x3.add(sig(rb(0, 0, e(2, 1)), ld(0, 1, e(2, 0)), ld(1, 0, l), st(2, 0, 1, ini()), sd(2, 1, 0, 0)));
        }
        holds("K3", PROGRAMS.get("K3"), x3);
    }

    @Test
    void k4_twoRevisitsOfOneLoad() throws Exception {
        Set<String> x4 = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(1, 1))) {
            for (String r : List.of(bot(), e(2, 0))) {
                x4.add(sig(ld(0, 0, l), rn(1, 0, r), st(1, 1, 1, ini()), sd(2, 0, 1, 0)));
            }
        }
        holds("K4", PROGRAMS.get("K4"), x4);
    }

    @Test
    void k5_loadAfterAReceiveReadsTheStore() throws Exception {
        holds("K5", PROGRAMS.get("K5"),
                Set.of(sig(st(0, 0, 1, ini()), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), ld(1, 1, e(0, 0)))));
    }

    @Test
    void k6_threeSendsToOneReceive() throws Exception {
        Set<String> x6 = new java.util.HashSet<>();
        for (String r : List.of(e(0, 0), e(0, 1), e(2, 0))) {
            x6.add(sig(sd(0, 0, 1, 0), sd(0, 1, 1, 1), rb(1, 0, r), sd(2, 0, 1, 0)));
        }
        holds("K6", PROGRAMS.get("K6"), x6);
    }

    @Test
    void k7_receiveOfALowerThreadFirst() throws Exception {
        holds("K7", PROGRAMS.get("K7"), Set.of(sig(rb(0, 0, e(1, 0)), sd(1, 0, 0, 0), st(1, 1, 1, ini()))));
    }

    @Test
    void k8_errorAfterLoadingTheStore() throws Exception {
        holds("K8", PROGRAMS.get("K8"), Set.of(
                sig(ld(0, 0, ini()), st(1, 0, 1, ini())),
                sig(ld(0, 0, e(1, 0)), er(0, 1), st(1, 0, 1, ini()))));
    }

    @Test
    void k9_choice() throws Exception {
        holds("K9", PROGRAMS.get("K9"), Set.of(sig(ch(0, 0, 0), st(0, 1, 1, ini())), sig(ch(0, 0, 1))));
    }

    @Test
    void k10_nonBlockingReceiveRevisited() throws Exception {
        holds("K10", PROGRAMS.get("K10"),
                Set.of(sig(rn(0, 0, bot()), sd(1, 0, 0, 1)), sig(rn(0, 0, e(1, 0)), sd(1, 0, 0, 1))));
    }

    @Test
    void k11_blockAndStore() throws Exception {
        holds("K11", PROGRAMS.get("K11"), Set.of(sig(bl(0, 0), st(1, 0, 1, ini()))));
    }

    @Test
    void k12_twoCoherenceOrders() throws Exception {
        holds("K12", PROGRAMS.get("K12"), Set.of(
                sig(st(0, 0, 1, ini()), st(1, 0, 0, e(0, 0))),
                sig(st(0, 0, 1, e(1, 0)), st(1, 0, 0, ini()))));
    }

    // ---------------------------------------------------------------- revisits and insertion orders (Witness.lean)

    /**
     * The guard-passing revisits {@code (r by e, D)} of K1-K12 under thread order T0, T1, T2 and the least tie, as
     * the explorer's {@code rvIs} guards of Mixed/Witness.lean pin them (a multiset; K4 has one revisit twice), and
     * the insertion orders the file pins: K3's run reading init holds 1.0, 2.0, 2.1, 0.0, 0.1 (T0 deferred), K7's
     * only run is 1.0, 0.0, 1.1 (a usable receive of a lower thread runs first).
     */
    @Test
    void revisitsAndInsertionOrders_asTheExplorer() throws Exception {
        Map<String, List<String>> rv = new java.util.LinkedHashMap<>();
        rv.put("K1", List.of("0.0 by 2.0 [0.1, 1.0]"));
        rv.put("K2", List.of("0.0 by 2.0 [0.1, 1.0]"));
        rv.put("K3", List.of("1.0 by 2.0 []"));
        rv.put("K4", List.of("0.0 by 1.1 []", "0.0 by 1.1 []", "1.0 by 2.0 [1.1]"));
        rv.put("K6", List.of("1.0 by 2.0 []"));
        rv.put("K8", List.of("0.0 by 1.0 []"));
        rv.put("K10", List.of("0.0 by 1.0 []"));
        for (String k : List.of("K5", "K7", "K9", "K11", "K12")) {
            rv.put(k, List.of());
        }
        List<String> bad = new ArrayList<>();
        Map<String, List<String>> ordersOf = new HashMap<>();
        for (Map.Entry<String, List<String>> e : rv.entrySet()) {
            verify(e.getKey() + "-rv", PROGRAMS.get(e.getKey()), Set.of());
            List<String> got = revisits();
            System.out.println("SMREVISITS " + e.getKey() + " " + got + " orders " + last.orders);
            if (!got.equals(e.getValue())) {
                bad.add(e.getKey() + ": revisits " + got + " != " + e.getValue());
            }
            ordersOf.put(e.getKey(), new ArrayList<>(last.orders));
        }
        if (!ordersOf.get("K3").contains("1.0 2.0 2.1 0.0 0.1")) {
            bad.add("K3: orders " + ordersOf.get("K3") + " lack 1.0 2.0 2.1 0.0 0.1");
        }
        if (!ordersOf.get("K7").equals(List.of("1.0 0.0 1.1"))) {
            bad.add("K7: orders " + ordersOf.get("K7") + " != [1.0 0.0 1.1]");
        }
        assertEquals(List.of(), bad);
    }

    // ---------------------------------------------------------------- W1-W5 (Mixed/Proof/M0Corr.lean), hand-derived

    /**
     * W1: {@code recv; load ‖ send(0,0) ‖ send(0,1); x := 1}. The receive takes 1.0 or 2.0; the load reads init or 2.1
     * (reading init after taking 2.0 is consistent: 2.0, 0.0, 0.1 and then 2.1). 2 x 2 = 4.
     */
    @Test
    void w1_competingSendsAndAStore() throws Exception {
        Set<String> exp = new java.util.HashSet<>();
        for (String r : List.of(e(1, 0), e(2, 0))) {
            for (String l : List.of(ini(), e(2, 1))) {
                exp.add(sig(rb(0, 0, r), ld(0, 1, l), sd(1, 0, 0, 0), sd(2, 0, 0, 1), st(2, 1, 1, ini())));
            }
        }
        holds("W1", PROGRAMS.get("W1"), exp);
    }

    /**
     * W2: {@code x := 1; x := 0 ‖ a := x; b := x ‖ x := 1}. Coherence keeps 0.0 before 0.1 and puts 2.0 at one of
     * three places; under each order the two loads read a pair of sources that does not go back in coherence
     * (init first): 10 pairs of 4 sources. 3 x 10 = 30.
     */
    @Test
    void w2_severalCoherencePositionsAndTwoLoads() throws Exception {
        String w00 = e(0, 0);
        String w01 = e(0, 1);
        String w20 = e(2, 0);
        List<List<String>> orders = List.of(List.of(w20, w00, w01), List.of(w00, w20, w01), List.of(w00, w01, w20));
        Map<String, Integer> value = Map.of(w00, 1, w01, 0, w20, 1);
        Set<String> exp = new java.util.HashSet<>();
        for (List<String> co : orders) {
            List<String> sources = new ArrayList<>(List.of(ini()));
            sources.addAll(co);
            List<String> stores = new ArrayList<>();
            for (int i = 0; i < co.size(); i++) {
                String w = co.get(i);
                String[] ti = w.split("\\.");
                stores.add(st(Integer.parseInt(ti[0]), Integer.parseInt(ti[1]), value.get(w),
                        i == 0 ? ini() : co.get(i - 1)));
            }
            for (int a = 0; a < sources.size(); a++) {
                for (int b = a; b < sources.size(); b++) {
                    List<String> es = new ArrayList<>(stores);
                    es.add(ld(1, 0, sources.get(a)));
                    es.add(ld(1, 1, sources.get(b)));
                    exp.add(sig(es.toArray(new String[0])));
                }
            }
        }
        assertEquals(30, exp.size());
        holds("W2", PROGRAMS.get("W2"), exp);
    }

    /**
     * W3: {@code a := x; send(1,a) ‖ recv; x := 0 ‖ x := 1}. The load cannot read 1.1 (it is causally after the load);
     * reading init, 1.1 and 2.0 take either coherence order; reading 2.0 puts 2.0 causally before 1.1, so 2.0 comes
     * first. 2 + 1 = 3.
     */
    @Test
    void w3_storeRevisitsALoadAheadOfASendAndAReceive() throws Exception {
        Set<String> exp = Set.of(
                sig(ld(0, 0, ini()), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), st(1, 1, 0, ini()), st(2, 0, 1, e(1, 1))),
                sig(ld(0, 0, ini()), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), st(1, 1, 0, e(2, 0)), st(2, 0, 1, ini())),
                sig(ld(0, 0, e(2, 0)), sd(0, 1, 1, 1), rb(1, 0, e(0, 1)), st(1, 1, 0, e(2, 0)), st(2, 0, 1, ini())));
        holds("W3", PROGRAMS.get("W3"), exp);
    }

    /**
     * W4: {@code recv_nb; x := v' ‖ send(0,0) ‖ send(0,1); a := x}, where the store writes 1 after bot, 0 after
     * value 0, 1 after value 1. The receive reads bot, 1.0 or 2.0; the load reads init or 0.1 in each case. 3 x 2 = 6.
     */
    @Test
    void w4_competingSendsToANonBlockingReceive() throws Exception {
        Set<String> exp = new java.util.HashSet<>();
        for (String[] r : List.of(new String[] {bot(), "1"}, new String[] {e(1, 0), "0"},
                new String[] {e(2, 0), "1"})) {
            for (String l : List.of(ini(), e(0, 1))) {
                exp.add(sig(rn(0, 0, r[0]), st(0, 1, Integer.parseInt(r[1]), ini()), sd(1, 0, 0, 0), sd(2, 0, 0, 1),
                        ld(2, 1, l)));
            }
        }
        holds("W4", PROGRAMS.get("W4"), exp);
    }

    /**
     * W5: {@code recv_nb; (x := 1; a := x after bot | a := x) ‖ x := 0 ‖ send(0,1)}. After bot: with 0.1 before 1.0
     * in coherence the load reads 0.1 or 1.0, with 1.0 first only 0.1 (3). After receiving 2.0: the load reads init or
     * 1.0 (2). 3 + 2 = 5.
     */
    @Test
    void w5_sendRevisitsAReceiveAheadOfAStoreAndALoad() throws Exception {
        Set<String> exp = Set.of(
                sig(rn(0, 0, bot()), st(0, 1, 1, ini()), ld(0, 2, e(0, 1)), st(1, 0, 0, e(0, 1)), sd(2, 0, 0, 1)),
                sig(rn(0, 0, bot()), st(0, 1, 1, ini()), ld(0, 2, e(1, 0)), st(1, 0, 0, e(0, 1)), sd(2, 0, 0, 1)),
                sig(rn(0, 0, bot()), st(0, 1, 1, e(1, 0)), ld(0, 2, e(0, 1)), st(1, 0, 0, ini()), sd(2, 0, 0, 1)),
                sig(rn(0, 0, e(2, 0)), ld(0, 1, ini()), st(1, 0, 0, ini()), sd(2, 0, 0, 1)),
                sig(rn(0, 0, e(2, 0)), ld(0, 1, e(1, 0)), st(1, 0, 0, ini()), sd(2, 0, 0, 1)));
        holds("W5", PROGRAMS.get("W5"), exp);
    }

    // ---------------------------------------------------------------- PW5, PW10, PW11, PW13, OW1 under asyn

    /**
     * PW5: {@code recv; recv ‖ send(0,1); x := 1 ‖ r := x; send(0,2)}. Hand-derived: the read takes init or 1.1,
     * and the two receives take the two sends in either order (asyn): 2 x 2 = 4 (proved count 4).
     */
    @Test
    void pw5_asyn() throws Exception {
        Set<String> exp = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(1, 1))) {
            for (String[] r : List.of(new String[] {e(1, 0), e(2, 1)}, new String[] {e(2, 1), e(1, 0)})) {
                exp.add(sig(rb(0, 0, r[0]), rb(0, 1, r[1]), sd(1, 0, 0, 1), st(1, 1, 1, ini()), ld(2, 0, l),
                        sd(2, 1, 0, 2)));
            }
        }
        holds("PW5", PROGRAMS.get("PW5"), exp);
    }

    /**
     * PW10: {@code a := x; send(1,a); send(1,1) ‖ recv{1} ‖ x := 1}. Hand-derived: reading init, only 0.2 sends 1;
     * reading 2.0, both 0.1 and 0.2 send 1: 1 + 2 = 3 (proved count 3).
     */
    @Test
    void pw10_asyn() throws Exception {
        Set<String> exp = Set.of(
                sig(ld(0, 0, ini()), sd(0, 1, 1, 0), sd(0, 2, 1, 1), rb(1, 0, e(0, 2)), st(2, 0, 1, ini())),
                sig(ld(0, 0, e(2, 0)), sd(0, 1, 1, 1), sd(0, 2, 1, 1), rb(1, 0, e(0, 1)), st(2, 0, 1, ini())),
                sig(ld(0, 0, e(2, 0)), sd(0, 1, 1, 1), sd(0, 2, 1, 1), rb(1, 0, e(0, 2)), st(2, 0, 1, ini())));
        holds("PW10", PROGRAMS.get("PW10"), exp);
    }

    /**
     * PW11: {@code recv; recv ‖ send(0,1); x := 1 ‖ x := 2; send(0,2)}. Hand-derived: two coherence orders times
     * two receive orders = 4 (proved count 4).
     */
    @Test
    void pw11_asyn() throws Exception {
        Set<String> exp = new java.util.HashSet<>();
        for (boolean oneFirst : new boolean[] {true, false}) {
            for (String[] r : List.of(new String[] {e(1, 0), e(2, 1)}, new String[] {e(2, 1), e(1, 0)})) {
                exp.add(sig(rb(0, 0, r[0]), rb(0, 1, r[1]), sd(1, 0, 0, 1),
                        st(1, 1, 1, oneFirst ? ini() : e(2, 0)), st(2, 0, 2, oneFirst ? e(1, 1) : ini()),
                        sd(2, 1, 0, 2)));
            }
        }
        holds("PW11", PROGRAMS.get("PW11"), exp);
    }

    /**
     * PW13: {@code recv; recv ‖ r := x; send(0,2) ‖ send(0,1); x := 1}. Hand-derived: the read takes init or 2.1,
     * times two receive orders = 4 (proved count 4).
     */
    @Test
    void pw13_asyn() throws Exception {
        Set<String> exp = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(2, 1))) {
            for (String[] r : List.of(new String[] {e(1, 1), e(2, 0)}, new String[] {e(2, 0), e(1, 1)})) {
                exp.add(sig(rb(0, 0, r[0]), rb(0, 1, r[1]), ld(1, 0, l), sd(1, 1, 0, 2), sd(2, 0, 0, 1),
                        st(2, 1, 1, ini())));
            }
        }
        holds("PW13", PROGRAMS.get("PW13"), exp);
    }

    /** OW1: {@code x2 := 1 ‖ x2 := 2}. Two coherence orders (proved count 2). */
    @Test
    void ow1_twoCoherenceOrders() throws Exception {
        holds("OW1", PROGRAMS.get("OW1"), Set.of(
                sig(st(0, 0, 1, ini()), st(1, 0, 2, e(0, 0))),
                sig(st(0, 0, 1, e(1, 0)), st(1, 0, 2, ini()))));
    }

    // ---------------------------------------------------------------- refusals

    /**
     * A receive guard that throws while a held send is processed on the scheduler thread (the send's revisit of a
     * non-blocking receive evaluates it) fails the run naming the receiver, and does not hang it.
     */
    @Test
    void guardThrowingDuringAHeldSendsRevisit_failsNamingTheReceiver() throws Exception {
        String bad = verify("guard-throws", () -> {
            MpProcess.Pending pa = MpProcess.create("a");
            Tid ta = pa.tid();
            MpProcess.Handle a = pa.start(() -> Channel.tryRecv(ASYN, m -> {
                if (m instanceof V v && v.v() == 7) {
                    throw new IllegalStateException("guard refuses 7");
                }
                return true;
            }));
            MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(ASYN, ta, new V(7)));
            a.await();
            b.await();
        }, Set.of());
        assertTrue(bad != null && bad.contains("the receive guard of process m/0") && bad.contains("guard refuses 7"),
                bad);
    }

    /**
     * A held event whose processing is refused (a mailbox send, a model must does not support, in an execution with
     * shared memory) stops the execution: its process does not run on past it.
     */
    @Test
    void refusedHeldEvent_stopsItsProcess() throws Exception {
        boolean[] ranOn = new boolean[1];
        String bad = verify("refused-held", () -> {
            Loc x = new Loc("x", 0);
            MpProcess.Pending pa = MpProcess.create("a");
            Tid ta = pa.tid();
            MpProcess.Handle a = pa.start(() -> {
                x.write(1);
                Channel.send(CommunicationModel.MBOX, ta, new V(1));
                ranOn[0] = true;
            });
            a.await();
        }, Set.of());
        assertTrue(bad != null && bad.contains("which must does not support"), bad);
        assertTrue(!ranOn[0], "the process ran on past its refused event");
    }

    /**
     * A message whose payload is a record with one component.
     *
     * @param v the component
     */
    record Deep(Object v) implements MpMessage {}

    /**
     * An {@code Error} while a held event is processed on the scheduler thread (normalising a payload nested deeply
     * enough to overflow the stack) fails the run instead of ending the scheduler.
     */
    @Test
    void errorWhileProcessingAHeldEvent_failsTheRun() throws Exception {
        Object nested = 0;
        for (int i = 0; i < 200_000; i++) {
            nested = List.of(nested);
        }
        Object payload = nested;
        String bad = verify("held-error", () -> {
            MpProcess.Pending pa = MpProcess.create("a");
            Tid ta = pa.tid();
            MpProcess.Handle a = pa.start(() -> Channel.tryRecv(ASYN, m -> false));
            MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(ASYN, ta, new Deep(payload)));
            a.await();
            b.await();
        }, Set.of());
        assertTrue(bad != null && bad.contains("processing a held event of process m/1 failed")
                && bad.contains("StackOverflowError"), bad);
    }

    /** An error whose {@code toString()} throws. */
    static final class BadText extends Error {
        @Override
        public String toString() {
            throw new StackOverflowError("toString");
        }
    }

    /** A list whose {@code size()} throws {@link BadText}. */
    static final class BadList extends java.util.AbstractList<Object> {
        @Override
        public Object get(int i) {
            throw new BadText();
        }

        @Override
        public int size() {
            throw new BadText();
        }
    }

    /**
     * A throw whose text cannot be formatted, while a held send is processed (its payload's list throws {@link
     * BadText}): the run fails, the diagnostic naming the class.
     */
    @Test
    void unformattableThrowWhileProcessingAHeldEvent_failsTheRun() throws Exception {
        String bad = verify("held-badtext", () -> {
            MpProcess.Pending pa = MpProcess.create("a");
            Tid ta = pa.tid();
            MpProcess.Handle a = pa.start(() -> Channel.tryRecv(ASYN, m -> false));
            MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(ASYN, ta, new Deep(new BadList())));
            a.await();
            b.await();
        }, Set.of());
        assertTrue(bad != null && bad.contains("BadText (whose toString() threw)"), bad);
    }

    /**
     * A parked receive re-issued on the scheduler thread whose guard throws {@link BadText}: the run fails naming the
     * receiver and the class.
     */
    @Test
    void unformattableGuardThrowOnReissue_failsTheRun() throws Exception {
        String bad = verify("reissue-badtext", () -> {
            MpProcess.Pending pa = MpProcess.create("a");
            Tid ta = pa.tid();
            MpProcess.Handle a = pa.start(() -> Channel.recv(ASYN, m -> {
                throw new BadText();
            }));
            MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(ASYN, ta, new V(7)));
            a.await();
            b.await();
        }, Set.of());
        assertTrue(bad != null && bad.contains("the receive guard of process m/0")
                && bad.contains("BadText (whose toString() threw)"), bad);
    }

    /** An iteration that ends while a process holds an event (main did not await it) fails. */
    @Test
    void iterationEndingWithAHeldEvent_fails() throws Exception {
        String bad = verify("held-at-end", () -> {
            Loc x = new Loc("x", 0);
            MpProcess.spawn("a", () -> x.write(Nondet.chooseIndex(2)));
            MpProcess.Handle b = MpProcess.spawn("b", () -> { });
            b.await();
        }, Set.of());
        assertTrue(bad != null && bad.contains("main returned while process(es) [m/0] had not ended"), bad);
    }

    /** Without the memory switch, the test API's events are not part of the search: one graph, no memory event. */
    @Test
    void memoryOff_noMemoryEvents() throws Exception {
        Recorder s = new Recorder();
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                .strategyConstructor(c -> s).numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L)
                .reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("off", () -> MpProcess.runMain(
                        program(X, new St("x", 1, DONE), new St("x", 0, DONE)))));
        assertEquals(List.of(), s.problems);
        assertTrue(s.exhausted());
        assertEquals(1, s.iterations());
    }
}
