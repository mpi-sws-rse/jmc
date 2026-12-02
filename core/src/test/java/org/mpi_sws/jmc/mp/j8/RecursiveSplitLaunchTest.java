package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Recursive splitting across worker processes, through the launcher: a split run with {@code --depth}
 * and {@code --tau} equals the sequential run (graphs line, ran, blocked iterations, export md5), with re-split items
 * served by other workers that rebuild their ancestors' prefixes; also under worker death before and after a leaf's
 * or a split result's publication (retried once). Non-vacuity: the runs reach depth 2 or more.
 */
class RecursiveSplitLaunchTest {

    /** Row, export?, the sequential graphs line (as J8Step1Test t2). */
    private static final String[][] ROWS = {
        {J8Step1Test.A3FIFO, "true", "30 distinct complete, 0 distinct blocked; stack exhausted"},
        {J8Launch.J4 + "A3Lock:double-grant,3,1", "true", "90 distinct complete, 0 distinct blocked; stack exhausted"},
        {J8Launch.J4 + "A3Lock:never-grant,3,1", "true", "18 distinct complete, 10 distinct blocked; stack exhausted"},
        {J8Launch.J4 + "A2Store:pb,3,1", "true", "6 distinct complete, 0 distinct blocked; stack exhausted"},
        {J8Launch.H1 + "RuPaxos:1", "false", "1299 distinct complete, 201 distinct blocked; stack exhausted"},
        {J8Launch.H1 + "JobQueue:pull,4", "false", "256 distinct complete, 0 distinct blocked; stack exhausted"},
    };

    /** The deepest address among the run directory's results ({@code item-<address>.json}). */
    static int deepest(Path runDir) throws Exception {
        int d = 0;
        try (Stream<Path> files = Files.list(runDir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                String f = p.getFileName().toString();
                if (f.startsWith("item-") && f.endsWith(".json")) {
                    d = Math.max(d, f.substring(5, f.length() - 5).split("\\.").length);
                }
            }
        }
        return d;
    }

    /** The addresses of results of the given kind in a run directory. */
    static List<String> addresses(Path runDir, String kind) throws Exception {
        List<String> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(runDir)) {
            for (Path p : (Iterable<Path>) files.sorted()::iterator) {
                String f = p.getFileName().toString();
                if (f.startsWith("item-") && f.endsWith(".json")
                        && Files.readString(p).contains("\"kind\":\"" + kind + "\"")) {
                    out.add(f.substring(5, f.length() - 5));
                }
            }
        }
        return out;
    }

    static void equalSequential(J8Launch.Out seq, J8Launch.Out o, String[] r, String what) throws Exception {
        J8Step1Test.complete(o, r[2]);
        assertEquals(seq.field("ran"), o.field("ran"), what + ": ran");
        assertEquals(seq.field("blocked"), o.field("blocked"), what + ": blocked");
        if (Boolean.parseBoolean(r[1])) {
            assertEquals(seq.exportMd5(), o.exportMd5(), what + ": export byte-identical");
        }
    }

    @Test
    void t1_depthEqualsSequential() throws Exception {
        int reached = 0;
        List<String> evidence = new ArrayList<>();
        for (String[] r : ROWS) {
            boolean export = Boolean.parseBoolean(r[1]);
            J8Launch.Out seq = J8Launch.launch(r[0], export);
            J8Step1Test.complete(seq, r[2]);
            // W = 1: every rebuild runs in the JVM that explored the item before (the copy-on-apply regression).
            for (String[] c : new String[][] {{"2", "0", "2"}, {"3", "0", "16"}, {"3", "1", "2"}, {"3", "0", "1"}}) {
                J8Launch.Out o = J8Launch.launch(r[0], export, "--split", c[2], "--k", "1", "--depth", c[0], "--tau",
                        c[1]);
                String what = r[0] + " D=" + c[0] + " tau=" + c[1] + " W=" + c[2];
                equalSequential(seq, o, r, what);
                assertTrue(o.field("split").contains(", tau " + c[1] + ", D " + c[0] + ", committed segments "),
                        o.field("split"));
                int d = deepest(o.runDir());
                assertTrue(d <= Integer.parseInt(c[0]), what + ": deeper than D: " + d);
                if (d >= 2) {
                    reached++;
                }
                evidence.add(what + " deepest " + d + " split " + o.field("split"));
            }
        }
        evidence.forEach(e -> System.out.println("recursive split t1 " + e));
        assertTrue(reached > 0, "no run re-split");
    }

    @Test
    void t2_deathAtDepth_retriedOnce_equalSequential() throws Exception {
        String[] r = ROWS[1];
        J8Launch.Out seq = J8Launch.launch(r[0], true);
        J8Launch.Out plain = J8Launch.launch(r[0], true, "--split", "2", "--k", "1", "--depth", "3", "--tau", "0");
        equalSequential(seq, plain, r, "plain");
        List<String> leaves = addresses(plain.runDir(), "leaf").stream().filter(a -> a.contains(".")).toList();
        List<String> splits = addresses(plain.runDir(), "split");
        assertTrue(!leaves.isEmpty() && !splits.isEmpty(), "leaves below depth 1 " + leaves + ", splits " + splits);
        String split = splits.get(splits.size() - 1);
        String[][] faults = {
            {"die-before:" + leaves.get(0) + ":0", leaves.get(0), "retried"},
            {"die-after:" + leaves.get(0) + ":0", leaves.get(0), "published"},
            {"die-before:" + split + ":0", split, "retried"},
            {"die-after:" + split + ":0", split, "published"},
        };
        for (String[] f : faults) {
            J8Launch.Out o = J8Launch.launch(List.of("-Djmc.split.fault=" + f[0]), r[0], true, "--split", "2", "--k",
                    "1", "--depth", "3", "--tau", "0");
            System.out.println("recursive split t2 " + f[0] + "\n" + o.text());
            equalSequential(seq, o, r, f[0]);
            // Before publication the address is retried once; after it, it is committed and not retried.
            boolean retried = Files.exists(o.runDir().resolve("assigned").resolve(f[1] + ".1.json"));
            assertEquals(f[2].equals("retried"), retried, f[0] + ": attempt 1 assigned");
        }
    }

    /**
     * A split result published altered is refused before it is committed (no child is created from it): its R, its N,
     * its F(p), its snapshot record's text, or a transcript shorter than R.
     */
    @Test
    void t4_alteredSplitResult_refused() throws Exception {
        String[] r = ROWS[1];
        J8Launch.Out plain = J8Launch.launch(r[0], true, "--split", "2", "--k", "1", "--depth", "3", "--tau", "0");
        List<String> splits = addresses(plain.runDir(), "split");
        assertTrue(!splits.isEmpty(), "no split result");
        String a = splits.get(0);
        // Each alteration is caught by its own check, named by its diagnostic.
        String[][] kinds = {
            {"split-r", "differs from the iterations"},
            {"split-n", "does not match the split result"},
            {"split-node", "does not match the split result"},
            {"snap-text", "does not match the split result"},
            {"split-count", "outcomes, not R"},
        };
        for (String[] k : kinds) {
            J8Launch.Out o = J8Launch.launch(List.of("-Djmc.split.fault=" + k[0] + ":" + a + ":0"), r[0], true,
                    "--split", "2", "--k", "1", "--depth", "3", "--tau", "0");
            System.out.println("recursive split t4 " + k[0] + ": " + o.field("FAILED"));
            J8Step1Test.aborted(o, "item " + a + ": ");
            assertTrue(o.field("FAILED").contains(k[1]), k[0] + ": " + o.field("FAILED"));
        }
    }

    /**
     * A rebuild checks that the re-split rule fires exactly at the ancestor's R: given an R one too high, the rule
     * fires before it; one too low, it does not fire at it. Either is a semantic failure of the child's attempt.
     */
    @Test
    void t6_rebuildRuleFiresEarlyOrLate_refused() throws Exception {
        String[] r = ROWS[1];
        J8Launch.Out plain = J8Launch.launch(r[0], true, "--split", "2", "--k", "1", "--depth", "3", "--tau", "0");
        String child = addresses(plain.runDir(), "leaf").stream().filter(a -> a.contains(".")).findFirst()
                .orElseThrow();
        for (String[] c : new String[][] {{"chain-r-plus", "fires at"}, {"chain-r-minus", "does not fire at R"}}) {
            J8Launch.Out o = J8Launch.launch(List.of("-Djmc.split.fault=" + c[0] + ":" + child + ":0"), r[0], true,
                    "--split", "2", "--k", "1", "--depth", "3", "--tau", "0");
            System.out.println("recursive split t6 " + c[0] + ": " + o.field("FAILED"));
            J8Step1Test.aborted(o, c[1]);
        }
    }

    /** --depth 1 with any --tau is the depth-1 run: the same split line, export and root fingerprint. */
    @Test
    void t5_depthOne_unchangedByTau() throws Exception {
        String[] r = ROWS[0];
        J8Launch.Out d1 = J8Launch.launch(r[0], true, "--split", "2", "--k", "1");
        J8Launch.Out t = J8Launch.launch(r[0], true, "--split", "2", "--k", "1", "--depth", "1", "--tau", "7");
        assertEquals(d1.exportMd5(), t.exportMd5());
        assertEquals(d1.field("split").replaceAll("run directory .*", ""),
                t.field("split").replaceAll("run directory .*", ""));
        assertEquals(J8Step1Test.runJsonFingerprint(d1), J8Step1Test.runJsonFingerprint(t));
        assertTrue(!Files.readString(t.runDir().resolve("run.json")).contains("\"depth\""), "no depth in run.json");
    }

    /** The first-miss iteration, without the wall-clock part. */
    static String firstMiss(J8Launch.Out o) {
        String f = o.field("first miss");
        return f == null ? null : f.replaceAll(", earliest.*$", "");
    }

    /**
     * The online check at depth > 1 (full mode) equals the depth-1 split run's and the sequential run's: verdict,
     * uncovered counts, witness, lookups, and the first miss's iteration in the sequential order.
     */
    @Test
    void t3_onlineAtDepth_equalsDepthOneAndSequential() throws Exception {
        J8Launch.Out spec = J8Launch.launch(J8Launch.J4 + "A3Lock:spec,2,1", true);
        assertEquals(0, spec.exit(), spec.text());
        String file = spec.exportFile().toString();
        int reached = 0;
        for (String p : List.of(J8Launch.J4 + "A3Lock:fifo,2,1", J8Launch.J4 + "A3Lock:double-grant,2,1",
                J8Launch.J4 + "A3Lock:wrong-round,2,1")) {
            J8Launch.Out seq = J8Launch.launch(p, false, "--spec", file);
            J8Launch.Out d1 = J8Launch.launch(p, false, "--spec", file, "--split", "2", "--k", "1");
            J8Launch.Out d3 = J8Launch.launch(p, false, "--spec", file, "--split", "2", "--k", "1", "--depth", "3",
                    "--tau", "0");
            System.out.println("recursive split t3 " + p + " seq verdict " + seq.field("verdict") + " uncovered "
                    + seq.field("uncovered") + " first " + firstMiss(seq) + "; d3 " + d3.field("split") + "\n"
                    + d3.text());
            for (String f : List.of("verdict", "uncovered", "witness", "lookups")) {
                assertEquals(d1.field(f), d3.field(f), p + ": " + f);
            }
            assertEquals(firstMiss(d1), firstMiss(d3), p + ": first miss");
            assertEquals(seq.field("verdict"), d3.field("verdict"), p + ": verdict against sequential");
            assertEquals(seq.exit(), d3.exit(), p + ": exit against sequential");
            if (deepest(d3.runDir()) >= 2) {
                reached++;
            }
        }
        assertTrue(reached > 0, "no online run re-split");
    }
}
