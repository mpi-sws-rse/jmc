package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.consistency.MpConsistency;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Causal delivery ({@code CD}) under {@code must}: the receive options are the porf-minimal available sends
 * (Definition 3.6 of the Must paper). Each program has a monitor M, spawned first, that receives notes n1, n2, ...
 * under the note model; a monitor whose first receive is blocking runs first and parks with no option, which
 * exercises the parked re-issue (cases 1-3 and 5-7). The same program with the notes under {@code P2P} is the
 * control. Expected numbers are derived by hand next to each case (digits name the notes in the order M reads them;
 * ⊥ is an empty non-blocking receive). Only case 1 asserts, and its P2P control is also counted without the
 * assertion.
 *
 * <p>Every run must be exhaustive, with {@code iterations == distinct complete graphs}, no blocked graph, every
 * finished graph consistent ({@link MpConsistency#check}), and every pair of nodes agreeing on porf between the
 * graph's clocks ({@code Node.inPrefix}) and {@link ExecutionGraph#porfBefore}. {@link #main} runs the same cases in a
 * JVM started with {@code -Djmc.must.checkPrefixes=true} ({@link #allCases_prefixGuardOn}), because
 * {@code Graph.CHECK} is read when {@link Graph} loads.
 */
class CdMustTest {

    private static final String REPORT = "build/test-results/cd-must";

    private static final CommunicationModel CD = CommunicationModel.CD;

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    /**
     * A note to the monitor.
     *
     * @param k its number
     */
    record N(int k) implements MpMessage {}

    /** A protocol message between two feeders. */
    record X() implements MpMessage {}

    /** A must strategy that checks every finished graph (consistency and the two porfs). */
    static final class Checked extends MustStrategy {

        final List<String> problems = new ArrayList<>();

        private final Field graphField;

        Checked() throws ReflectiveOperationException {
            super(1L, REPORT);
            graphField = MustStrategy.class.getDeclaredField("graph");
            graphField.setAccessible(true);
        }

        @Override
        public void resetIteration(int iteration) {
            try {
                Graph g = (Graph) graphField.get(this);
                if (g != null && g.size() > 0) {
                    ExecutionGraph eg = g.toExecutionGraph();
                    Optional<MpConsistency.Violation> v = MpConsistency.check(eg);
                    v.ifPresent(x -> problems.add(iteration + ": inconsistent: " + x));
                    for (Graph.Node x : g.nodesByStamp()) {
                        for (Graph.Node y : g.nodesByStamp()) {
                            if (y.inPrefix(x.key) != eg.porfBefore(x.key, y.key)) {
                                problems.add(iteration + ": porf disagrees on " + x.key + " " + y.key);
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                problems.add(iteration + ": observer: " + e);
            }
            super.resetIteration(iteration);
        }
    }

    record Run(Checked s, Throwable thrown) {}

    static Run run(String name, Runnable body) throws ReflectiveOperationException {
        Checked s = new Checked();
        Throwable thrown = null;
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                    .strategyConstructor(c -> s).numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L)
                    .reportPath(REPORT).build())
                    .check(new JmcFunctionalTestTarget(name, () -> MpProcess.runMain(body)));
        } catch (Throwable t) {
            thrown = t;
        }
        System.out.println("CDMUST " + name + " complete=" + s.distinctCompleteGraphs() + " blocked="
                + s.distinctBlockedGraphs() + " iterations=" + s.iterations() + " exhausted=" + s.exhausted()
                + " nested=" + s.nestedRevisitsApplied + " problems=" + s.problems
                + " thrown=" + (thrown == null ? "none" : thrown.getMessage()));
        return new Run(s, thrown);
    }

    /**
     * A counting case: the program under a note model (writing the order its monitor read the notes into the given
     * set), the derived set of those orders (one per complete graph), and whether it must explore a nested backward
     * revisit.
     */
    record Case(BiFunction<CommunicationModel, Set<String>, Runnable> program, CommunicationModel model,
            Set<String> outcomes, boolean nested) {

        int complete() {
            return outcomes.size();
        }
    }

    static final Map<String, Case> CASES = new LinkedHashMap<>();

    /**
     * Runs a case; returns {@code null} if every expectation holds, else what failed.
     */
    static String verify(String name) throws ReflectiveOperationException {
        Case c = CASES.get(name);
        Set<String> seen = ConcurrentHashMap.newKeySet();
        Run r = run(name, c.program().apply(c.model(), seen));
        List<String> bad = new ArrayList<>();
        if (!new TreeSet<>(seen).equals(new TreeSet<>(c.outcomes()))) {
            bad.add("outcomes " + new TreeSet<>(seen) + " != " + new TreeSet<>(c.outcomes()));
        }
        if (r.thrown() != null) {
            bad.add("threw " + r.thrown());
        }
        if (r.s().distinctCompleteGraphs() != c.complete()) {
            bad.add("complete " + r.s().distinctCompleteGraphs() + " != " + c.complete());
        }
        if (r.s().distinctBlockedGraphs() != 0) {
            bad.add("blocked " + r.s().distinctBlockedGraphs() + " != 0");
        }
        if (r.s().iterations() != c.complete()) {
            bad.add("iterations " + r.s().iterations() + " != " + c.complete() + " (a duplicate graph)");
        }
        if (!r.s().exhausted()) {
            bad.add("not exhausted");
        }
        if (!r.s().problems.isEmpty()) {
            bad.add("problems " + r.s().problems);
        }
        if (c.nested() && r.s().nestedRevisitsApplied < 1) {
            bad.add("no nested backward revisit explored");
        }
        return bad.isEmpty() ? null : String.join("; ", bad);
    }

    private static void note(CommunicationModel m, Tid mon, int k) {
        Channel.send(m, mon, new N(k));
    }

    private static int recvNote(CommunicationModel m) {
        return ((N) Channel.recv(m, v -> v instanceof N)).k();
    }

    /**
     * Server notes n1, then tells the executor (P2P); the executor, after that message, notes n2. n1 porf n2 through
     * the executor's receive.
     */
    private static void chain(CommunicationModel m, Tid mon) {
        MpProcess.Handle exec = MpProcess.spawn("executor", () -> {
            Channel.recv(P2P, v -> v instanceof X);
            note(m, mon, 2);
        });
        MpProcess.Handle server = MpProcess.spawn("server", () -> {
            note(m, mon, 1);
            Channel.send(P2P, exec.tid(), new X());
        });
        server.await();
        exec.await();
    }

    /** Case 1: the two-feeder monitor; M asserts that n1 comes first. */
    static Runnable twoFeeders(CommunicationModel m, Set<String> seen) {
        return twoFeedersWith(m, seen, true);
    }

    /** Case 1 without the assertion (the P2P control's count). */
    static Runnable twoFeedersUnchecked(CommunicationModel m, Set<String> seen) {
        return twoFeedersWith(m, seen, false);
    }

    private static Runnable twoFeedersWith(CommunicationModel m, Set<String> seen, boolean assertOn) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> {
                int first = recvNote(m);
                int second = recvNote(m);
                seen.add("" + first + second);
                if (assertOn) {
                    JmcAssert.check(first == 1, "monitor: n2 before n1");
                }
            });
            chain(m, mon.tid());
            mon.await();
        };
    }

    /** Case 2: two independent feeders. */
    static Runnable concurrent(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> seen.add("" + recvNote(m) + recvNote(m)));
            Tid t = mon.tid();
            MpProcess.Handle a = MpProcess.spawn("a", () -> note(m, t, 1));
            MpProcess.Handle b = MpProcess.spawn("b", () -> note(m, t, 2));
            a.await();
            b.await();
            mon.await();
        };
    }

    /** Case 3: the chain of case 1 (no assertion) plus an independent feeder c. */
    static Runnable chainPlusOne(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor",
                    () -> seen.add("" + recvNote(m) + recvNote(m) + recvNote(m)));
            Tid t = mon.tid();
            MpProcess.Handle c = MpProcess.spawn("c", () -> note(m, t, 3));
            chain(m, t);
            c.await();
            mon.await();
        };
    }

    /** Case 4: the chain; M's first receive is non-blocking. */
    static Runnable nonBlockingFirst(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> {
                String first = Channel.tryRecv(m, v -> v instanceof N).map(v -> "" + ((N) v).k()).orElse("⊥");
                seen.add(first + recvNote(m));
            });
            chain(m, mon.tid());
            mon.await();
        };
    }

    /** Case 5: the chain; M's first receive accepts n2 only. */
    static Runnable guarded(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> {
                int first = ((N) Channel.recv(m, v -> v instanceof N n && n.k() == 2)).k();
                seen.add("" + first + recvNote(m));
            });
            chain(m, mon.tid());
            mon.await();
        };
    }

    /** Case 6: n1 porf n2 through a join (p awaits a, then notes n2). */
    static Runnable joinEdge(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> seen.add("" + recvNote(m) + recvNote(m)));
            Tid t = mon.tid();
            MpProcess.Handle a = MpProcess.spawn("a", () -> note(m, t, 1));
            MpProcess.Handle p = MpProcess.spawn("p", () -> {
                a.await();
                note(m, t, 2);
            });
            p.await();
            a.await();
            mon.await();
        };
    }

    /** Case 7: n1 porf n2 through a spawn (p notes n1, then spawns q, which notes n2). */
    static Runnable spawnEdge(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> seen.add("" + recvNote(m) + recvNote(m)));
            Tid t = mon.tid();
            MpProcess.Handle p = MpProcess.spawn("p", () -> {
                note(m, t, 1);
                MpProcess.Handle q = MpProcess.spawn("q", () -> note(m, t, 2));
                q.await();
            });
            p.await();
            mon.await();
        };
    }

    /** Case 8: the chain; M makes two non-blocking receives. */
    static Runnable twoNonBlocking(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> {
                String a = Channel.tryRecv(m, v -> v instanceof N).map(v -> "" + ((N) v).k()).orElse("⊥");
                String b = Channel.tryRecv(m, v -> v instanceof N).map(v -> "" + ((N) v).k()).orElse("⊥");
                seen.add(a + b);
            });
            chain(m, mon.tid());
            mon.await();
        };
    }

    /**
     * Case 9: the unordered pool. Feeder a notes n1 then n2, feeder b notes n3 then n4 (n1 porf n2, n3 porf n4, no
     * other edge). M receives four times, accepting {n2, n3}, {n1, n4}, {n1, n4}, {n2, n3}. A receive may take any
     * accepted note with no unread accepted porf-predecessor, so the order 2413 is consistent: n1 does not hold back
     * n2 at the first receive (rejected there), nor n3 n4 at the second. A per-receiver queue in causal order that a
     * receive scans for its first accepted note cannot produce 2413. When the first receive takes n2, n1 is queued
     * ahead of it. If n3 is queued by then, it sits behind n2 (it is accepted there), and n4 behind n3; otherwise n4
     * arrives after the first receive, behind n1. Either way n1 is ahead of n4 at the second receive, which then takes
     * n1.
     */
    static Runnable crossedPairs(CommunicationModel m, Set<String> seen) {
        return () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> {
                StringBuilder order = new StringBuilder();
                order.append(recvOneOf(m, 2, 3)).append(recvOneOf(m, 1, 4)).append(recvOneOf(m, 1, 4))
                        .append(recvOneOf(m, 2, 3));
                seen.add(order.toString());
            });
            Tid t = mon.tid();
            MpProcess.Handle a = MpProcess.spawn("a", () -> {
                note(m, t, 1);
                note(m, t, 2);
            });
            MpProcess.Handle b = MpProcess.spawn("b", () -> {
                note(m, t, 3);
                note(m, t, 4);
            });
            a.await();
            b.await();
            mon.await();
        };
    }

    private static int recvOneOf(CommunicationModel m, int x, int y) {
        return ((N) Channel.recv(m, v -> v instanceof N n && (n.k() == x || n.k() == y))).k();
    }

    static {
        // 1. CD: once both exist, M's first receive has the options {n1} (n1 porf n2): 12.
        CASES.put("case1-cd", new Case(CdMustTest::twoFeeders, CD, Set.of("12"), false));
        // 1, P2P control without the assertion: n1 and n2 have different senders -> 12, 21.
        CASES.put("case1-p2p", new Case(CdMustTest::twoFeedersUnchecked, P2P, Set.of("12", "21"), false));
        // 2. n1, n2 porf-unrelated: 12, 21 under both models.
        CASES.put("case2-cd", new Case(CdMustTest::concurrent, CD, Set.of("12", "21"), false));
        CASES.put("case2-p2p", new Case(CdMustTest::concurrent, P2P, Set.of("12", "21"), false));
        // 3. CD: n1 before n2, n3 anywhere: 123, 132, 312. P2P: three senders, every order.
        CASES.put("case3-cd", new Case(CdMustTest::chainPlusOne, CD, Set.of("123", "132", "312"), false));
        CASES.put("case3-p2p", new Case(CdMustTest::chainPlusOne, P2P,
                Set.of("123", "132", "213", "231", "312", "321"), false));
        // 4. CD: ⊥1, 12 (⊥2 and 21 would read n2 with n1 unread and porf-before it). P2P: ⊥1, ⊥2, 12, 21.
        CASES.put("case4-cd", new Case(CdMustTest::nonBlockingFirst, CD, Set.of("⊥1", "12"), false));
        CASES.put("case4-p2p", new Case(CdMustTest::nonBlockingFirst, P2P, Set.of("⊥1", "⊥2", "12", "21"), false));
        // 5. The first receive's available set is {n2} (its guard rejects n1, which then excludes nothing): 21,
        //    under P2P as well.
        CASES.put("case5-cd", new Case(CdMustTest::guarded, CD, Set.of("21"), false));
        CASES.put("case5-p2p", new Case(CdMustTest::guarded, P2P, Set.of("21"), false));
        // 6. Join edge: CD 12; P2P 12, 21.
        CASES.put("case6-cd", new Case(CdMustTest::joinEdge, CD, Set.of("12"), false));
        CASES.put("case6-p2p", new Case(CdMustTest::joinEdge, P2P, Set.of("12", "21"), false));
        // 7. Spawn edge: CD 12; P2P 12, 21.
        CASES.put("case7-cd", new Case(CdMustTest::spawnEdge, CD, Set.of("12"), false));
        CASES.put("case7-p2p", new Case(CdMustTest::spawnEdge, P2P, Set.of("12", "21"), false));
        // 8. Two non-blocking receives over the chain. CD: ⊥⊥, ⊥1, 1⊥, 12 (any read of n2 while n1 is unread is
        //    excluded) -> 4. P2P: ⊥⊥, ⊥1, ⊥2, 1⊥, 2⊥, 12, 21 -> 7. Both receives first read ⊥; n1 revisits the
        //    first one, the second one reruns after n1 (a later stamp), and n2 then revisits it in a graph whose first
        //    receive already reads the later-stamped n1: a nested backward revisit.
        CASES.put("case8-cd", new Case(CdMustTest::twoNonBlocking, CD, Set.of("⊥⊥", "⊥1", "1⊥", "12"), true));
        CASES.put("case8-p2p", new Case(CdMustTest::twoNonBlocking, P2P,
                Set.of("⊥⊥", "⊥1", "⊥2", "1⊥", "2⊥", "12", "21"), false));
        // 9. Each receive rejects the porf-predecessor of the note it may take, so nothing is excluded: 2143, 2413,
        //    3142, 3412 under both models. 2413 is the order a causally ordered queue cannot produce.
        CASES.put("case9-cd", new Case(CdMustTest::crossedPairs, CD, Set.of("2143", "2413", "3142", "3412"), false));
        CASES.put("case9-p2p", new Case(CdMustTest::crossedPairs, P2P, Set.of("2143", "2413", "3142", "3412"),
                false));
    }

    private static void holds(String name) throws ReflectiveOperationException {
        String bad = verify(name);
        assertNull(bad, name + ": " + bad);
    }

    @Test
    void case1_twoFeeders_cd_soundMonitor() throws Exception {
        holds("case1-cd");
    }

    @Test
    void case1_twoFeeders_p2p_falseViolation() throws Exception {
        // P2P: n1 and n2 have different senders, so 12 and 21 are both consistent (counted in case1-p2p); with the
        // assertion, 21 fails it.
        holds("case1-p2p");
        Set<String> seen = ConcurrentHashMap.newKeySet();
        Run r = run("case1-p2p-asserting", twoFeeders(P2P, seen));
        assertTrue(seen.contains("21"), "the failing order was executed: " + seen);
        assertNotNull(r.thrown(), "P2P: the monitor's assertion fails");
        StringBuilder all = new StringBuilder();
        for (Throwable t = r.thrown(); t != null; t = t.getCause()) {
            all.append(" | ").append(t.getMessage());
        }
        assertTrue(all.toString().contains("monitor: n2 before n1"), all.toString());
    }

    @Test
    void case2_concurrentNotes_stayUnordered() throws Exception {
        holds("case2-cd");
        holds("case2-p2p");
    }

    @Test
    void case3_chainPlusIndependent() throws Exception {
        holds("case3-cd");
        holds("case3-p2p");
    }

    @Test
    void case4_nonBlocking_bottomAndForward() throws Exception {
        holds("case4-cd");
        holds("case4-p2p");
    }

    @Test
    void case5_guardRejectedSend_excludesNothing() throws Exception {
        holds("case5-cd");
        holds("case5-p2p");
    }

    @Test
    void case6_joinEdge_inPorf() throws Exception {
        holds("case6-cd");
        holds("case6-p2p");
    }

    @Test
    void case7_spawnEdge_inPorf() throws Exception {
        holds("case7-cd");
        holds("case7-p2p");
    }

    @Test
    void case8_twoNonBlocking_nestedRevisit() throws Exception {
        holds("case8-cd");
        holds("case8-p2p");
    }

    @Test
    void case9_crossedPairs_unorderedPool() throws Exception {
        holds("case9-cd");
        holds("case9-p2p");
    }

    @Test
    void mbox_stillRefused() throws Exception {
        Run r = run("mbox", () -> {
            MpProcess.Handle mon = MpProcess.spawn("monitor", () -> Channel.recv(CommunicationModel.MBOX));
            MpProcess.Handle a = MpProcess.spawn("a", () -> note(CommunicationModel.MBOX, mon.tid(), 1));
            a.await();
            mon.await();
        });
        assertNotNull(r.thrown());
        StringBuilder all = new StringBuilder();
        for (Throwable t = r.thrown(); t != null; t = t.getCause()) {
            all.append(" | ").append(t.getMessage());
        }
        assertTrue(all.toString().contains("which must does not support (p2p, asyn and cd only)"), all.toString());
    }

    /**
     * Smoke differential against the operational CD rule: {@code mp-random} (2 000 sampled executions per CD case)
     * observes only orders that {@code must} enumerates. Not an exhaustive oracle.
     */
    @Test
    void mpRandom_cdOrders_subsetOfMust() throws Exception {
        for (Map.Entry<String, Case> e : CASES.entrySet()) {
            Case c = e.getValue();
            if (c.model() != CD) {
                continue;
            }
            Set<String> seen = ConcurrentHashMap.newKeySet();
            MpRandomSchedulingStrategy s = new MpRandomSchedulingStrategy(1L, REPORT);
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random")
                    .strategyConstructor(x -> s).numIterations(2000).seed(1L).reportPath(REPORT).build())
                    .check(new JmcFunctionalTestTarget("random-" + e.getKey(),
                            () -> MpProcess.runMain(c.program().apply(CD, seen))));
            System.out.println("CDRANDOM " + e.getKey() + " seen=" + new TreeSet<>(seen) + " must="
                    + new TreeSet<>(c.outcomes()));
            assertTrue(c.outcomes().containsAll(seen), e.getKey() + ": " + seen + " not within " + c.outcomes());
            assertTrue(!seen.isEmpty(), e.getKey() + ": nothing observed");
        }
    }

    /** Every counting case in a fresh JVM with the prefix guard on. */
    @Test
    void allCases_prefixGuardOn() throws Exception {
        // Not REPORT: the checker deletes the plain files of its report directory.
        Path dir = Path.of("build/test-results/cd-must-guard");
        Files.createDirectories(dir);
        Path log = Files.createTempFile(dir, "guard-on-", ".txt");
        List<String> cmd = new ArrayList<>(List.of(
                System.getProperty("java.home") + File.separator + "bin" + File.separator + "java",
                "-Xss4m", "-Djmc.must.checkPrefixes=true", "-cp", System.getProperty("java.class.path"),
                CdMustTest.class.getName()));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean done = p.waitFor(600, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly().waitFor();
        }
        String text = Files.readString(log, StandardCharsets.UTF_8);
        StringBuilder lines = new StringBuilder();
        for (String l : text.split("\n")) {
            if (l.startsWith("PASS ") || l.startsWith("FAIL ") || l.startsWith("GUARD ") || l.startsWith("DONE ")) {
                lines.append(l).append('\n');
            }
        }
        System.out.println("GUARD-ON\n" + lines);
        assertTrue(done, "the guard-on JVM finished");
        assertEquals(0, p.exitValue(), lines.toString());
        assertTrue(lines.toString().contains("GUARD on"), lines.toString());
        assertTrue(lines.toString().contains("DONE " + CASES.size() + " passed"), lines.toString());
    }

    /**
     * Runs every counting case and prints {@code PASS}/{@code FAIL} per case; exits 0 only if all passed. Started by
     * {@link #allCases_prefixGuardOn} with {@code -Djmc.must.checkPrefixes=true}.
     *
     * @param args unused
     * @throws Exception on a harness failure
     */
    public static void main(String[] args) throws Exception {
        System.out.println("GUARD " + (Graph.CHECK ? "on" : "off"));
        int passed = 0;
        for (String name : CASES.keySet()) {
            String bad = verify(name);
            if (bad == null) {
                passed++;
                System.out.println("PASS " + name);
            } else {
                System.out.println("FAIL " + name + " " + bad);
            }
        }
        System.out.println("DONE " + passed + " passed of " + CASES.size());
        System.exit(passed == CASES.size() ? 0 : 1);
    }
}
