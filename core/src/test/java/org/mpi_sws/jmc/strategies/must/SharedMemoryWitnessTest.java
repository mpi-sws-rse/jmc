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
import java.util.TreeSet;
import java.util.function.IntFunction;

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
    sealed interface Code permits Done, Blk, Err, St, Sd, Ld, Rb, Rn, Ch {}

    /** The thread ends. */
    record Done() implements Code {}

    /** The thread blocks ({@code assume(false)}). */
    record Blk() implements Code {}

    /** The thread fails a check (summarised as an error of the thread). */
    record Err() implements Code {}

    /** {@code loc := v; k}. */
    record St(String loc, int v, Code k) implements Code {}

    /** {@code send(t, v); k}, asyn. */
    record Sd(int t, int v, Code k) implements Code {}

    /** {@code a := loc; k(a)}. */
    record Ld(String loc, IntFunction<Code> k) implements Code {}

    /** A blocking asyn receive accepting {@code only} (or any value if {@code null}); continues with the value. */
    record Rb(Integer only, IntFunction<Code> k) implements Code {}

    /** A non-blocking asyn receive: {@code kb} after {@code ⊥}, else continues with the value. */
    record Rn(Integer only, Code kb, IntFunction<Code> k) implements Code {}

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
                Channel.send(ASYN, tids[s.t()], new V(s.v()));
                c = s.k();
            } else if (c instanceof Ld l) {
                c = l.k().apply(locs.get(l.loc()).read());
            } else if (c instanceof Rb r) {
                Integer only = r.only();
                MpMessage m = Channel.recv(ASYN, x -> x instanceof V v && (only == null || v.v() == only));
                c = r.k().apply(((V) m).v());
            } else if (c instanceof Rn r) {
                Integer only = r.only();
                Optional<MpMessage> m = Channel.tryRecv(ASYN, x -> x instanceof V v && (only == null || v.v() == only));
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

    /** The signature of a finished graph, with the processes whose check failed. */
    static String signature(Graph g, Set<Long> failed) {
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
                    out.add(bl(t, i));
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

    // ---------------------------------------------------------------- the checked run

    /** A must strategy that records each finished graph's signature and checks it. */
    static final class Recorder extends MustStrategy {
        final List<String> signatures = new ArrayList<>();
        final List<String> problems = new ArrayList<>();
        private final Field graphField;
        private final Field assertedField;
        private final Field activeField;

        Recorder() throws ReflectiveOperationException {
            super(1L, REPORT);
            graphField = MustStrategy.class.getDeclaredField("graph");
            graphField.setAccessible(true);
            assertedField = MustStrategy.class.getDeclaredField("asserted");
            assertedField.setAccessible(true);
            activeField = MustStrategy.class.getDeclaredField("active");
            activeField.setAccessible(true);
            setAssertionsAsErr(true);
        }

        @Override
        public void resetIteration(int iteration) {
            try {
                Graph g = (Graph) graphField.get(this);
                @SuppressWarnings("unchecked")
                Map<Long, String> asserted = (Map<Long, String>) assertedField.get(this);
                // The checker's reset after the run's end finds no iteration running (and the last graph still set).
                if (g != null && g.size() > 0 && activeField.getBoolean(this)) {
                    ExecutionGraph eg = g.toExecutionGraph();
                    MpConsistency.check(eg).ifPresent(v -> problems.add(iteration + ": inconsistent: " + v));
                    for (Graph.Node x : g.nodesByStamp()) {
                        for (Graph.Node y : g.nodesByStamp()) {
                            if (y.inPrefix(x.key) != eg.porfBefore(x.key, y.key)) {
                                problems.add(iteration + ": porf disagrees on " + x.key + " " + y.key);
                            }
                        }
                    }
                    signatures.add(signature(g, new TreeSet<>(asserted.keySet())));
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                problems.add(iteration + ": observer: " + e);
            }
            super.resetIteration(iteration);
        }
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

    // ---------------------------------------------------------------- K1-K12 (Mixed/Witness.lean)

    @Test
    void k1_storeRevisitsLoadBehindASend() throws Exception {
        Code t0 = new Ld("x", by(new Sd(1, 0, DONE), new Sd(1, 0, DONE)));
        Code t1 = new Rb(null, by(DONE, DONE));
        Code t2 = new St("x", 1, DONE);
        Set<String> x1 = Set.of(
                sig(ld(0, 0, ini()), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), st(2, 0, 1, ini())),
                sig(ld(0, 0, e(2, 0)), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), st(2, 0, 1, ini())));
        holds("K1", program(X, t0, t1, t2), x1);
    }

    @Test
    void k2_nonBlockingReceiveThenStore() throws Exception {
        Code w = new St("x", 1, DONE);
        Code t0 = new Rn(null, w, by(w, w));
        Code t1 = new Ld("x", by(DONE, DONE));
        Code t2 = new Sd(0, 0, DONE);
        Set<String> x2 = new java.util.HashSet<>();
        for (String r : List.of(bot(), e(2, 0))) {
            for (String l : List.of(ini(), e(0, 1))) {
                x2.add(sig(rn(0, 0, r), st(0, 1, 1, ini()), ld(1, 0, l), sd(2, 0, 0, 0)));
            }
        }
        holds("K2", program(X, t0, t1, t2), x2);
    }

    @Test
    void k3_receiveWaitsForStoreThenSend() throws Exception {
        Code t0 = new Rb(null, by(new Ld("x", by(DONE, DONE)), new Ld("x", by(DONE, DONE))));
        Code t1 = new Ld("x", by(DONE, DONE));
        Code t2 = new St("x", 1, new Sd(0, 0, DONE));
        Set<String> x3 = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(2, 0))) {
            x3.add(sig(rb(0, 0, e(2, 1)), ld(0, 1, e(2, 0)), ld(1, 0, l), st(2, 0, 1, ini()), sd(2, 1, 0, 0)));
        }
        holds("K3", program(X, t0, t1, t2), x3);
    }

    @Test
    void k4_twoRevisitsOfOneLoad() throws Exception {
        Code w = new St("x", 1, DONE);
        Code t0 = new Ld("x", by(DONE, DONE));
        Code t1 = new Rn(null, w, by(w, w));
        Code t2 = new Sd(1, 0, DONE);
        Set<String> x4 = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(1, 1))) {
            for (String r : List.of(bot(), e(2, 0))) {
                x4.add(sig(ld(0, 0, l), rn(1, 0, r), st(1, 1, 1, ini()), sd(2, 0, 1, 0)));
            }
        }
        holds("K4", program(X, t0, t1, t2), x4);
    }

    @Test
    void k5_loadAfterAReceiveReadsTheStore() throws Exception {
        Code t0 = new St("x", 1, new Sd(1, 0, DONE));
        Code t1 = new Rb(null, by(new Ld("x", by(DONE, DONE)), new Ld("x", by(DONE, DONE))));
        holds("K5", program(X, t0, t1),
                Set.of(sig(st(0, 0, 1, ini()), sd(0, 1, 1, 0), rb(1, 0, e(0, 1)), ld(1, 1, e(0, 0)))));
    }

    @Test
    void k6_threeSendsToOneReceive() throws Exception {
        Code t0 = new Sd(1, 0, new Sd(1, 1, DONE));
        Code t1 = new Rb(null, by(DONE, DONE));
        Code t2 = new Sd(1, 0, DONE);
        Set<String> x6 = new java.util.HashSet<>();
        for (String r : List.of(e(0, 0), e(0, 1), e(2, 0))) {
            x6.add(sig(sd(0, 0, 1, 0), sd(0, 1, 1, 1), rb(1, 0, r), sd(2, 0, 1, 0)));
        }
        holds("K6", program(X, t0, t1, t2), x6);
    }

    @Test
    void k7_receiveOfALowerThreadFirst() throws Exception {
        Code t0 = new Rb(null, by(DONE, DONE));
        Code t1 = new Sd(0, 0, new St("x", 1, DONE));
        holds("K7", program(X, t0, t1), Set.of(sig(rb(0, 0, e(1, 0)), sd(1, 0, 0, 0), st(1, 1, 1, ini()))));
    }

    @Test
    void k8_errorAfterLoadingTheStore() throws Exception {
        Code t0 = new Ld("x", by(DONE, new Err()));
        Code t1 = new St("x", 1, DONE);
        holds("K8", program(X, t0, t1), Set.of(
                sig(ld(0, 0, ini()), st(1, 0, 1, ini())),
                sig(ld(0, 0, e(1, 0)), er(0, 1), st(1, 0, 1, ini()))));
    }

    @Test
    void k9_choice() throws Exception {
        Code t0 = new Ch(by(new St("x", 1, DONE), DONE));
        holds("K9", program(X, t0), Set.of(sig(ch(0, 0, 0), st(0, 1, 1, ini())), sig(ch(0, 0, 1))));
    }

    @Test
    void k10_nonBlockingReceiveRevisited() throws Exception {
        Code t0 = new Rn(null, DONE, by(DONE, DONE));
        Code t1 = new Sd(0, 1, DONE);
        holds("K10", program(X, t0, t1),
                Set.of(sig(rn(0, 0, bot()), sd(1, 0, 0, 1)), sig(rn(0, 0, e(1, 0)), sd(1, 0, 0, 1))));
    }

    @Test
    void k11_blockAndStore() throws Exception {
        holds("K11", program(X, new Blk(), new St("x", 1, DONE)), Set.of(sig(bl(0, 0), st(1, 0, 1, ini()))));
    }

    @Test
    void k12_twoCoherenceOrders() throws Exception {
        holds("K12", program(X, new St("x", 1, DONE), new St("x", 0, DONE)), Set.of(
                sig(st(0, 0, 1, ini()), st(1, 0, 0, e(0, 0))),
                sig(st(0, 0, 1, e(1, 0)), st(1, 0, 0, ini()))));
    }

    // ---------------------------------------------------------------- PW5, PW10, PW11, PW13, OW1 under asyn

    /**
     * PW5: {@code recv; recv ‖ send(0,1); x := 1 ‖ r := x; send(0,2)}. Hand-derived: the read takes init or 1.1,
     * and the two receives take the two sends in either order (asyn): 2 x 2 = 4 (proved count 4).
     */
    @Test
    void pw5_asyn() throws Exception {
        Code t0 = new Rb(null, any(new Rb(null, any(DONE))));
        Code t1 = new Sd(0, 1, new St("x", 1, DONE));
        Code t2 = new Ld("x", any(new Sd(0, 2, DONE)));
        Set<String> exp = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(1, 1))) {
            for (String[] r : List.of(new String[] {e(1, 0), e(2, 1)}, new String[] {e(2, 1), e(1, 0)})) {
                exp.add(sig(rb(0, 0, r[0]), rb(0, 1, r[1]), sd(1, 0, 0, 1), st(1, 1, 1, ini()), ld(2, 0, l),
                        sd(2, 1, 0, 2)));
            }
        }
        holds("PW5", program(X, t0, t1, t2), exp);
    }

    /**
     * PW10: {@code a := x; send(1,a); send(1,1) ‖ recv{1} ‖ x := 1}. Hand-derived: reading init, only 0.2 sends 1;
     * reading 2.0, both 0.1 and 0.2 send 1: 1 + 2 = 3 (proved count 3).
     */
    @Test
    void pw10_asyn() throws Exception {
        Code t0 = new Ld("x", v -> new Sd(1, v, new Sd(1, 1, DONE)));
        Code t1 = new Rb(1, any(DONE));
        Code t2 = new St("x", 1, DONE);
        Set<String> exp = Set.of(
                sig(ld(0, 0, ini()), sd(0, 1, 1, 0), sd(0, 2, 1, 1), rb(1, 0, e(0, 2)), st(2, 0, 1, ini())),
                sig(ld(0, 0, e(2, 0)), sd(0, 1, 1, 1), sd(0, 2, 1, 1), rb(1, 0, e(0, 1)), st(2, 0, 1, ini())),
                sig(ld(0, 0, e(2, 0)), sd(0, 1, 1, 1), sd(0, 2, 1, 1), rb(1, 0, e(0, 2)), st(2, 0, 1, ini())));
        holds("PW10", program(X, t0, t1, t2), exp);
    }

    /**
     * PW11: {@code recv; recv ‖ send(0,1); x := 1 ‖ x := 2; send(0,2)}. Hand-derived: two coherence orders times
     * two receive orders = 4 (proved count 4).
     */
    @Test
    void pw11_asyn() throws Exception {
        Code t0 = new Rb(null, any(new Rb(null, any(DONE))));
        Code t1 = new Sd(0, 1, new St("x", 1, DONE));
        Code t2 = new St("x", 2, new Sd(0, 2, DONE));
        Set<String> exp = new java.util.HashSet<>();
        for (boolean oneFirst : new boolean[] {true, false}) {
            for (String[] r : List.of(new String[] {e(1, 0), e(2, 1)}, new String[] {e(2, 1), e(1, 0)})) {
                exp.add(sig(rb(0, 0, r[0]), rb(0, 1, r[1]), sd(1, 0, 0, 1),
                        st(1, 1, 1, oneFirst ? ini() : e(2, 0)), st(2, 0, 2, oneFirst ? e(1, 1) : ini()),
                        sd(2, 1, 0, 2)));
            }
        }
        holds("PW11", program(X, t0, t1, t2), exp);
    }

    /**
     * PW13: {@code recv; recv ‖ r := x; send(0,2) ‖ send(0,1); x := 1}. Hand-derived: the read takes init or 2.1,
     * times two receive orders = 4 (proved count 4).
     */
    @Test
    void pw13_asyn() throws Exception {
        Code t0 = new Rb(null, any(new Rb(null, any(DONE))));
        Code t1 = new Ld("x", any(new Sd(0, 2, DONE)));
        Code t2 = new Sd(0, 1, new St("x", 1, DONE));
        Set<String> exp = new java.util.HashSet<>();
        for (String l : List.of(ini(), e(2, 1))) {
            for (String[] r : List.of(new String[] {e(1, 1), e(2, 0)}, new String[] {e(2, 0), e(1, 1)})) {
                exp.add(sig(rb(0, 0, r[0]), rb(0, 1, r[1]), ld(1, 0, l), sd(1, 1, 0, 2), sd(2, 0, 0, 1),
                        st(2, 1, 1, ini())));
            }
        }
        holds("PW13", program(X, t0, t1, t2), exp);
    }

    /** OW1: {@code x2 := 1 ‖ x2 := 2}. Two coherence orders (proved count 2). */
    @Test
    void ow1_twoCoherenceOrders() throws Exception {
        holds("OW1", program(List.of("x2"), new St("x2", 1, DONE), new St("x2", 2, DONE)), Set.of(
                sig(st(0, 0, 1, ini()), st(1, 0, 2, e(0, 0))),
                sig(st(0, 0, 1, e(1, 0)), st(1, 0, 2, ini()))));
    }

    // ---------------------------------------------------------------- refusals

    /** A p2p message in an execution with shared memory is refused (p2p and cd with memory are a later stage). */
    @Test
    void p2pWithMemory_refused() throws Exception {
        String bad = verify("p2p-memory", () -> {
            Loc x = new Loc("x", 0);
            MpProcess.Pending a = MpProcess.create("a");
            Tid ta = a.tid();
            MpProcess.Handle ha = a.start(() -> Channel.recv(CommunicationModel.P2P, m -> true));
            MpProcess.Handle hb = MpProcess.spawn("b", () -> {
                x.write(1);
                Channel.send(CommunicationModel.P2P, ta, new V(1));
            });
            ha.await();
            hb.await();
        }, Set.of());
        assertTrue(bad != null && bad.contains("must supports shared memory with asyn messages only"), bad);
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
