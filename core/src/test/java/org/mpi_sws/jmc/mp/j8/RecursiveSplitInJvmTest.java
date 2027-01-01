package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Recursive splitting inside one JVM ({@code ItemDriver}). The re-split rule: an item p splits again at its first
 * iteration boundary at which age(p) ≥ τ·s, s ≥ 2 and |p| &lt; D, where age(p) is the iterations p has run, s its
 * exploration stack's size and |p| the length of its address. For every program row of the split test suite's
 * expectation table ({@code /j8/step0-expected.tsv}), the sequential run against split runs with root threshold K =
 * 1 and (τ, D, order) in {(0, 2, SEQUENTIAL), (1, 3, SEQUENTIAL), (0, 3, REVERSED), (10⁶, 3, SEQUENTIAL)}. At every
 * re-split, the item's prefix ran at least τ times its children and has at least two (the rule's first two
 * conditions); with τ = 10⁶ nothing re-splits.
 *
 * <p>Per run: no failure; every segment's address has length at most D and is unique; every non-root address's
 * parent was explored before it; in SEQUENTIAL order the segments ran in the sequential pre-order (higher index
 * first, a prefix before its children); the outcome digests of the segments taken in that pre-order (for REVERSED:
 * sorted into it) equal the sequential sequence, blocked flags included; distinct complete and blocked, ran and
 * blocked iterations equal; the merged export (for the rows that export) byte-identical to the sequential export.
 * Non-vacuity: for each combination some row has a segment at depth D. Each run is a fresh JVM ({@link
 * J8Step0Probe}); evidence in {@code build/test-results/j8-tester/evidence-recursive-split-in-jvm-<i>.txt},
 * i the combination.
 */
class RecursiveSplitInJvmTest {

    /** τ, D, and the order (0 SEQUENTIAL, 1 REVERSED). */
    private static final int[][] COMBOS = {{0, 2, 0}, {1, 3, 0}, {0, 3, 1}, {1_000_000, 3, 0}};

    /** The sequential run of each row: the same for every combination, so it is run once. */
    private static final Map<String, J8Step0Test.Run> SEQUENTIAL = new ConcurrentHashMap<>();

    private static J8Step0Test.Run sequential(String row, String mode) throws Exception {
        J8Step0Test.Run run = SEQUENTIAL.get(row);
        if (run == null) {
            run = J8Step0Test.probe("seq", row, mode);
            SEQUENTIAL.put(row, run);
        }
        return run;
    }

    /** A segment of a split run with its address. */
    record ASeg(List<Integer> address, int iterations, List<String> outcomes) {}

    /** The probe's segments in the order they ran, each SEG line paired with the ADDR line after it. */
    static List<ASeg> segments(J8Step0Test.Run run) {
        List<ASeg> out = new ArrayList<>();
        List<String> lines = run.raw().lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            if (!l.startsWith("SEG ")) {
                continue;
            }
            String[] f = l.split(" ");
            List<String> outcomes = f[4].equals("-") ? List.of() : List.of(f[4].split(","));
            String a = lines.get(i + 1);
            if (!a.startsWith("ADDR [")) {
                throw new IllegalStateException("SEG without ADDR: " + l);
            }
            String inner = a.substring("ADDR [".length(), a.length() - 1).trim();
            List<Integer> address = new ArrayList<>();
            if (!inner.isEmpty()) {
                for (String x : inner.split(",")) {
                    address.add(Integer.parseInt(x.trim()));
                }
            }
            out.add(new ASeg(List.copyOf(address), Integer.parseInt(f[2]), outcomes));
        }
        return out;
    }

    /** The sequential pre-order: index by index, higher first; a prefix before every address below it. */
    static int preOrder(List<Integer> x, List<Integer> y) {
        for (int i = 0; i < Math.min(x.size(), y.size()); i++) {
            int c = Integer.compare(y.get(i), x.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(x.size(), y.size());
    }

    @Test
    void p2_resplitEqualsSequential_tau0_depth2() throws Exception {
        resplitEqualsSequential(0);
    }

    @Test
    void p2_resplitEqualsSequential_tau1_depth3() throws Exception {
        resplitEqualsSequential(1);
    }

    @Test
    void p2_resplitEqualsSequential_tau0_depth3_reversed() throws Exception {
        resplitEqualsSequential(2);
    }

    @Test
    void p2_nothingResplitsWithALargeTau() throws Exception {
        resplitEqualsSequential(3);
    }

    @Test
    void p2_everyCombinationHasATest() {
        assertEquals(4, COMBOS.length);
    }

    /**
     * One combination against the sequential run, for every row. A test of its own each: all in one take 15
     * minutes.
     */
    private static void resplitEqualsSequential(int combination) throws Exception {
        int[] c = COMBOS[combination];
        long tau = c[0];
        int depth = c[1];
        boolean sequential = c[2] == 0;
        Map<String, String> modes = new LinkedHashMap<>();
        for (J8Step0Test.Exp e : J8Step0Test.expectations()) {
            modes.putIfAbsent(e.row(), e.mode());
        }
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<String> bad = new ArrayList<>();
        int atDepth = 0;
        StringBuilder evidence = new StringBuilder();
        try {
            Map<String, Future<J8Step0Test.Run>> seq = new LinkedHashMap<>();
            Map<String, Future<J8Step0Test.Run>> splits = new LinkedHashMap<>();
            for (Map.Entry<String, String> r : modes.entrySet()) {
                seq.put(r.getKey(), pool.submit(() -> sequential(r.getKey(), r.getValue())));
                splits.put(r.getKey(), pool.submit(() -> J8Step0Test.probe("split", r.getKey(), r.getValue(), "1",
                        sequential ? "SEQUENTIAL" : "REVERSED", "-", Long.toString(tau), Integer.toString(depth))));
            }
            for (Map.Entry<String, String> r : modes.entrySet()) {
                String row = r.getKey();
                J8Step0Test.Run s = seq.get(row).get();
                String p = row + " tau=" + tau + " depth=" + depth
                        + (sequential ? " SEQUENTIAL" : " REVERSED") + ": ";
                J8Step0Test.Run d = splits.get(row).get();
                if (!d.result().get("failure").equals("-")) {
                    bad.add(p + "failed: " + d.result().get("failure"));
                    continue;
                }
                List<ASeg> segs = segments(d);
                Set<List<Integer>> seen = new HashSet<>();
                int deepest = 0;
                for (ASeg g : segs) {
                    if (g.address().size() > depth) {
                        bad.add(p + "address deeper than D: " + g.address());
                    }
                    if (!seen.add(g.address())) {
                        bad.add(p + "address twice: " + g.address());
                    }
                    if (g.address().size() > 1
                            && !seen.contains(g.address().subList(0, g.address().size() - 1))) {
                        bad.add(p + "parent not explored before " + g.address());
                    }
                    deepest = Math.max(deepest, g.address().size());
                }
                if (deepest == depth) {
                    atDepth++;
                }
                // At each re-split: the prefix (the item's own age, not counting ancestors or siblings) is at
                // least tau times its children, and it has at least two children.
                for (ASeg g : segs) {
                    if (g.address().isEmpty()) {
                        continue;
                    }
                    long children = segs.stream().filter(x -> x.address().size() == g.address().size() + 1
                            && x.address().subList(0, g.address().size()).equals(g.address())).count();
                    if (children > 0 && (children < 2 || g.iterations() < tau * children)) {
                        bad.add(p + "re-split of " + g.address() + " with age " + g.iterations() + " and "
                                + children + " children breaks the re-split rule");
                    }
                }
                if (tau >= 1_000_000 && deepest > 1) {
                    bad.add(p + "re-split although tau is " + tau);
                }
                List<ASeg> ordered = new ArrayList<>(segs);
                ordered.sort((a, b) -> preOrder(a.address(), b.address()));
                if (sequential && !ordered.equals(segs)) {
                    bad.add(p + "segments did not run in the sequential pre-order");
                }
                List<String> outs = new ArrayList<>();
                for (ASeg g : ordered) {
                    outs.addAll(g.outcomes());
                }
                if (!outs.equals(s.outs())) {
                    bad.add(p + "outcome sequence differs (" + outs.size() + " vs " + s.outs().size() + ")");
                }
                if (!d.counts().equals(s.counts())) {
                    bad.add(p + "counts " + d.counts() + " vs " + s.counts());
                }
                if (r.getValue().equals("export") && !d.export().equals(s.export())) {
                    bad.add(p + "export differs");
                }
                evidence.append(p).append("segments=").append(segs.size()).append(" deepest=").append(deepest)
                        .append('\n');
            }
        } finally {
            pool.shutdownNow();
        }
        evidence.append("combo tau=").append(tau).append(" D=").append(depth)
                .append(sequential ? " SEQUENTIAL" : " REVERSED").append(": rows reaching depth D ")
                .append(atDepth).append(" of ").append(modes.size()).append('\n');
        bad.forEach(b -> evidence.append("PROBLEM ").append(b).append('\n'));
        Path dir = Path.of("build/test-results/j8-tester");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("evidence-recursive-split-in-jvm-" + combination + ".txt"), evidence.toString(),
                StandardCharsets.UTF_8);
        if (tau < 1_000_000) {
            assertTrue(atDepth > 0, "no row reached depth D for combination " + combination);
        }
        assertEquals(List.of(), bad);
    }
}
