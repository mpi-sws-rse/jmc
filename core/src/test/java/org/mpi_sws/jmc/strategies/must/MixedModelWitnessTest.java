package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.DONE;
import static org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.any;
import static org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.program;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.Code;
import org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.Ld;
import org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.Rb;
import org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.Rn;
import org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.Sd;
import org.mpi_sws.jmc.strategies.must.SharedMemoryWitnessTest.St;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Shared memory with p2p and cd messages (and asyn) under must against the proved search: the witnesses of
 * {@code Mixed/Proof/MixWitness.lean} that need no lock, PW1-PW5 and PW7-PW13 (and PW5R, PW5 with the receiver
 * last, defined in the driver) under each of asyn, p2p and cd, and
 * PW6, PW14, PW15, PW16 and OW1 at their fixed models. For each, must's graphs, in the notation of the Lean oracle
 * ({@link SharedMemoryWitnessTest#leanSignature}), must be exactly the graphs the verified explorer
 * {@code exploreMixEC} (the least tie) reports for the same program, each once, and must's run exhaustive. The
 * explorer's graphs are in the resource {@code lean/mix-witnesses.txt}, written by the driver kept next to it
 * ({@code lean/GenSigsMix.lean.txt}, run as {@code lake env lean --run GenSigsMix.lean witnesses} on the Mazurkiewicz
 * tree at 852440e). Their numbers are also checked against the hand-derived counts of {@code MixWitness.lean}
 * (kernel-checked in {@code MixCount.lean}). LW1 and LW2 need locks and are not here.
 */
class MixedModelWitnessTest {

    private static final CommunicationModel A = CommunicationModel.ASYN;
    private static final CommunicationModel P = CommunicationModel.P2P;
    private static final CommunicationModel C = CommunicationModel.CD;
    private static final List<String> X = List.of("x");

    /** The explorer's graphs by witness name ({@code PW1-a}, ..., {@code OW1}). */
    private static final Map<String, Set<String>> LEAN = new HashMap<>();
    /** The number of reports the explorer printed per witness. */
    private static final Map<String, Integer> LEAN_COUNT = new HashMap<>();

    static {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                MixedModelWitnessTest.class.getResourceAsStream("/lean/mix-witnesses.txt"), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                String[] f = l.split("\t", -1);
                if (f[0].equals("W")) {
                    if (!f[2].equals("false")) {
                        throw new IllegalStateException("the explorer's run of " + f[1] + " was exhausted");
                    }
                    LEAN_COUNT.put(f[1], Integer.parseInt(f[3]));
                    LEAN.put(f[1], new TreeSet<>());
                } else if (f[0].equals("S")) {
                    LEAN.get(f[1]).add(f[2]);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Code recv(CommunicationModel m, Code k) {
        return new Rb(null, any(k), m);
    }

    private static Code send(CommunicationModel m, int t, int v, Code k) {
        return new Sd(t, v, k, m);
    }

    /** The parametric witnesses as programs of their model. */
    private static final Map<String, Function<CommunicationModel, Runnable>> PARAMETRIC = Map.ofEntries(
            Map.entry("PW1", m -> program(X, recv(m, recv(m, DONE)), send(m, 0, 1, send(m, 0, 2, DONE)))),
            Map.entry("PW2", m -> program(X, recv(m, recv(m, DONE)), send(m, 0, 1, DONE), send(m, 0, 2, DONE))),
            Map.entry("PW3", m -> program(X, new Rb(2, any(DONE), m), send(m, 0, 1, send(m, 0, 2, DONE)))),
            Map.entry("PW4", m -> program(X, recv(m, DONE), send(m, 0, 1, send(m, 0, 2, DONE)))),
            Map.entry("PW5", m -> program(X, recv(m, recv(m, DONE)), send(m, 0, 1, new St("x", 1, DONE)),
                    new Ld("x", any(send(m, 0, 2, DONE))))),
            Map.entry("PW7", m -> program(X, new Rn(null, DONE, any(DONE), m), send(m, 0, 1, send(m, 0, 2, DONE)))),
            Map.entry("PW8", m -> program(X, recv(m, recv(m, recv(m, DONE))), send(m, 0, 1, send(m, 0, 2, DONE)),
                    send(m, 0, 3, DONE))),
            Map.entry("PW9", m -> program(X, recv(m, DONE), send(m, 0, 1, send(m, 2, 2, send(m, 0, 3, DONE))),
                    recv(m, DONE))),
            Map.entry("PW10", m -> program(X, new Ld("x", v -> send(m, 1, v, send(m, 1, 1, DONE))),
                    new Rb(1, any(DONE), m), new St("x", 1, DONE))),
            Map.entry("PW11", m -> program(X, recv(m, recv(m, DONE)), send(m, 0, 1, new St("x", 1, DONE)),
                    new St("x", 2, send(m, 0, 2, DONE)))),
            Map.entry("PW12", m -> program(X, recv(m, recv(m, DONE)), send(m, 0, 1, send(m, 2, 9, DONE)),
                    recv(m, send(m, 0, 2, DONE)))),
            Map.entry("PW13", m -> program(X, recv(m, recv(m, DONE)), new Ld("x", any(send(m, 0, 2, DONE))),
                    send(m, 0, 1, new St("x", 1, DONE)))),
            Map.entry("PW5R", m -> program(X, send(m, 2, 1, new St("x", 1, DONE)),
                    new Ld("x", any(send(m, 2, 2, DONE))), recv(m, recv(m, DONE)))));

    /** The witnesses at fixed models. */
    private static final Map<String, Runnable> FIXED = Map.of(
            "PW6", program(X, recv(P, recv(A, DONE)), send(A, 0, 1, send(P, 0, 2, send(A, 0, 3, DONE)))),
            "PW14", program(X, recv(A, recv(A, recv(P, DONE))), send(P, 0, 1, send(A, 0, 2, send(A, 0, 3, DONE)))),
            "PW15", program(X, recv(C, recv(C, recv(P, recv(P, DONE)))),
                    send(C, 0, 1, send(P, 0, 5, send(P, 2, 9, DONE))),
                    recv(P, send(C, 0, 2, send(P, 0, 6, DONE)))),
            "PW16", program(X, recv(C, recv(C, recv(A, recv(A, DONE)))),
                    send(C, 0, 1, send(A, 0, 7, send(A, 2, 9, DONE))),
                    recv(A, send(C, 0, 2, send(A, 0, 8, DONE)))),
            "OW1", program(List.of("x2"), new St("x2", 1, DONE), new St("x2", 2, DONE)));

    /** The hand-derived counts of {@code MixWitness.lean}: asyn / p2p / cd, or the one count of a fixed witness. */
    private static final Map<String, int[]> COUNTS = Map.ofEntries(
            Map.entry("PW1", new int[] {2, 1, 1}), Map.entry("PW2", new int[] {2, 2, 2}),
            Map.entry("PW3", new int[] {1, 1, 1}), Map.entry("PW4", new int[] {2, 1, 1}),
            Map.entry("PW5", new int[] {4, 4, 3}), Map.entry("PW7", new int[] {3, 2, 2}),
            Map.entry("PW8", new int[] {6, 3, 3}), Map.entry("PW9", new int[] {2, 1, 1}),
            Map.entry("PW10", new int[] {3, 2, 2}), Map.entry("PW11", new int[] {4, 4, 4}),
            Map.entry("PW12", new int[] {2, 2, 1}), Map.entry("PW13", new int[] {4, 4, 3}),
            Map.entry("PW5R", new int[] {4, 4, 3}),
            Map.entry("PW6", new int[] {2}), Map.entry("PW14", new int[] {2}), Map.entry("PW15", new int[] {2}),
            Map.entry("PW16", new int[] {2}), Map.entry("OW1", new int[] {2}));

    /** Runs a program under must with shared memory; returns what differs from the explorer, or {@code null}. */
    static String against(String name, Runnable body, int count) throws ReflectiveOperationException {
        Set<String> lean = LEAN.get(name);
        List<String> bad = new ArrayList<>();
        if (lean == null) {
            return "no explorer output for " + name;
        }
        if (lean.size() != count || LEAN_COUNT.get(name) != count) {
            bad.add("explorer " + LEAN_COUNT.get(name) + " reports, " + lean.size() + " distinct, hand-derived "
                    + count);
        }
        String old = System.getProperty("jmc.must.memory");
        System.setProperty("jmc.must.memory", "true");
        SharedMemoryWitnessTest.Recorder s;
        Throwable thrown = null;
        try {
            s = new SharedMemoryWitnessTest.Recorder();
            s.recordLean = true;
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                        .strategyConstructor(c -> s).numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L)
                        .reportPath("build/test-results/mixed-model-witness").build())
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
        Set<String> seen = new TreeSet<>(s.leanSignatures);
        System.out.println("MIXWITNESS " + name + " graphs=" + seen.size() + " iterations=" + s.iterations()
                + " exhausted=" + s.exhausted() + " thrown=" + (thrown == null ? "none" : thrown));
        for (String g : seen) {
            System.out.println("MIXWITNESS " + name + " " + g);
        }
        if (thrown != null) {
            bad.add("threw " + thrown);
        }
        if (!seen.equals(lean)) {
            Set<String> missing = new TreeSet<>(lean);
            missing.removeAll(seen);
            Set<String> extra = new TreeSet<>(seen);
            extra.removeAll(lean);
            bad.add("missing " + missing + " extra " + extra);
        }
        if (s.leanSignatures.size() != seen.size()) {
            bad.add("a graph was reported twice: " + s.leanSignatures.size() + " graphs, " + seen.size() + " distinct");
        }
        if (!s.exhausted()) {
            bad.add("not exhausted");
        }
        if (!s.problems.isEmpty()) {
            bad.add("problems " + s.problems);
        }
        return bad.isEmpty() ? null : String.join("; ", bad);
    }

    private static void parametric(String w) throws ReflectiveOperationException {
        List<String> bad = new ArrayList<>();
        CommunicationModel[] models = {A, P, C};
        String[] tags = {"a", "p", "c"};
        for (int i = 0; i < 3; i++) {
            String name = w + "-" + tags[i];
            String d = against(name, PARAMETRIC.get(w).apply(models[i]), COUNTS.get(w)[i]);
            if (d != null) {
                bad.add(name + ": " + d);
            }
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    private static void fixed(String w) throws ReflectiveOperationException {
        String d = against(w, FIXED.get(w), COUNTS.get(w)[0]);
        assertNull(d, w + ": " + d);
    }

    @Test
    void resourceHoldsEveryWitness() {
        assertEquals(44, LEAN.size());
        assertEquals(107, LEAN.values().stream().mapToInt(Set::size).sum());
    }

    @Test
    void pw1_oneChannel() throws Exception {
        parametric("PW1");
    }

    @Test
    void pw2_twoSendersToOneReceiver() throws Exception {
        parametric("PW2");
    }

    @Test
    void pw3_selectiveReceiveSkipsASend() throws Exception {
        parametric("PW3");
    }

    @Test
    void pw4_revisitRejectedByTheOrder() throws Exception {
        parametric("PW4");
    }

    @Test
    void pw5_twoSendersOrderedThroughMemory() throws Exception {
        parametric("PW5");
    }

    @Test
    void pw7_nonBlockingReceive() throws Exception {
        parametric("PW7");
    }

    @Test
    void pw8_twoSendersInterleaved() throws Exception {
        parametric("PW8");
    }

    @Test
    void pw9_oneSenderTwoDestinations() throws Exception {
        parametric("PW9");
    }

    @Test
    void pw10_writeRevisitChangesTheDeliverableSend() throws Exception {
        parametric("PW10");
    }

    @Test
    void pw11_twoSendersOrderedOnlyByCoherence() throws Exception {
        parametric("PW11");
    }

    @Test
    void pw12_twoSendersOrderedByARelayedMessage() throws Exception {
        parametric("PW12");
    }

    @Test
    void pw13_writeRevisitOrdersTwoSends() throws Exception {
        parametric("PW13");
    }

    /**
     * PW5R, PW5 with the receiver last (defined in the driver, not in MixWitness.lean): {@code send(2,1); x := 1 ‖
     * r := x; send(2,2) ‖ recv; recv}. When the read takes 1, both sends are pending when the receiver runs: p2p
     * must offer both (different senders), cd only the first (porf through mrf). Hand-derived 4 / 4 / 3.
     */
    @Test
    void pw5r_receiverLast() throws Exception {
        parametric("PW5R");
    }

    @Test
    void pw6_asynAndP2pFromOneSender() throws Exception {
        fixed("PW6");
    }

    @Test
    void pw14_asynAndP2pBetweenOnePair() throws Exception {
        fixed("PW14");
    }

    @Test
    void pw15_p2pAndCdToOneReceiver() throws Exception {
        fixed("PW15");
    }

    @Test
    void pw16_asynAndCdToOneReceiver() throws Exception {
        fixed("PW16");
    }

    @Test
    void ow1_twoCoherenceOrders() throws Exception {
        fixed("OW1");
    }
}
