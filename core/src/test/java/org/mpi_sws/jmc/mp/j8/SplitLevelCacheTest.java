package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The workers' level cache under recursive splitting: a run with the cache equals the same run without it ({@code
 * --cache 0}) and the sequential run, segment by segment (outcome files, the deterministic fields of every result) and
 * as a whole (graphs line, ran, blocked, export md5, online fields), while the cache is used (hits, fewer replayed
 * iterations). A held level that no longer agrees with its record or its contents is not used, and a run with it
 * still equals the uncached run. With one worker every child of a held level is handed out from the same JVM, so a
 * held level's entries are handed out repeatedly.
 */
class SplitLevelCacheTest {

    /** Row, export?, the sequential graphs line. */
    private static final String[][] ROWS = {
        {J8Launch.J4 + "A3Lock:double-grant,3,1", "true", "90 distinct complete, 0 distinct blocked; stack exhausted"},
        {J8Launch.J4 + "A3Lock:never-grant,3,1", "true", "18 distinct complete, 10 distinct blocked; stack exhausted"},
        {J8Launch.H1 + "JobQueue:pull,4", "false", "256 distinct complete, 0 distinct blocked; stack exhausted"},
    };

    private static final Pattern HIT = Pattern.compile("worker \\d+: (\\S+) starts below held (\\S+)");
    private static final Pattern COUNTS = Pattern.compile(
            "worker \\d+: level cache (\\d+), (\\d+) hits, (\\d+) levels and (\\d+) prefix iterations not replayed, "
                    + "(\\d+) evictions");
    private static final Pattern COVERING = Pattern.compile("Model checking completed covering: (\\d+) iterations");

    /** The workers' logs of a run, concatenated. */
    static String workerLogs(Path runDir) throws Exception {
        StringBuilder b = new StringBuilder();
        try (Stream<Path> files = Files.list(runDir)) {
            for (Path p : (Iterable<Path>) files.sorted()::iterator) {
                String f = p.getFileName().toString();
                if (f.startsWith("worker-") && f.endsWith(".log")) {
                    b.append(Files.readString(p, StandardCharsets.UTF_8));
                }
            }
        }
        return b.toString();
    }

    /** The held levels the run's assignments started below, by assignment address. */
    static Map<String, String> hits(Path runDir) throws Exception {
        Map<String, String> out = new TreeMap<>();
        Matcher m = HIT.matcher(workerLogs(runDir));
        while (m.find()) {
            out.put(m.group(1), m.group(2));
        }
        return out;
    }

    /** The workers' summed cache counts: hits, levels, iterations not replayed, evictions. */
    static long[] counts(Path runDir) throws Exception {
        long[] c = new long[4];
        Matcher m = COUNTS.matcher(workerLogs(runDir));
        while (m.find()) {
            for (int i = 0; i < 4; i++) {
                c[i] += Long.parseLong(m.group(i + 2));
            }
        }
        return c;
    }

    /** The iterations the workers ran, replays included. */
    static long workerIterations(Path runDir) throws Exception {
        long sum = 0;
        Matcher m = COVERING.matcher(workerLogs(runDir));
        while (m.find()) {
            sum += Long.parseLong(m.group(1));
        }
        return sum;
    }

    /**
     * Every committed segment of a run: its result's deterministic fields (without the worker, attempt, run id, RSS,
     * maxima) and its outcome file's md5, by address.
     */
    static Map<String, String> segments(Path runDir) throws Exception {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> files = Files.list(runDir)) {
            for (Path p : (Iterable<Path>) files.sorted()::iterator) {
                String f = p.getFileName().toString();
                if (!f.startsWith("item-") || !f.endsWith(".json")) {
                    continue;
                }
                String addr = f.substring(5, f.length() - 5);
                JsonObject env = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
                int attempt = env.get("attempt").getAsInt();
                for (String k : List.of("run", "fingerprint", "worker", "attempt", "peak_rss_kb", "maxima")) {
                    env.remove(k);
                }
                if (env.has("online")) {
                    env.getAsJsonObject("online").remove("first_at_ms");
                }
                Path outcomes = runDir.resolve("outcomes-" + addr + "." + attempt + ".jsonl");
                out.put(addr, env + " outcomes " + J8Launch.md5(Files.readAllBytes(outcomes)));
            }
        }
        return out;
    }

    private static String[] args(String d, String tau, String w, String... more) {
        List<String> a = new ArrayList<>(List.of("--split", w, "--k", "1", "--depth", d, "--tau", tau));
        a.addAll(List.of(more));
        return a.toArray(new String[0]);
    }

    @Test
    void t1_cachedEqualsUncachedAndSequential_andIsUsed() throws Exception {
        List<String> evidence = new ArrayList<>();
        long hitsSeen = 0;
        for (String[] r : ROWS) {
            boolean export = Boolean.parseBoolean(r[1]);
            J8Launch.Out seq = J8Launch.launch(r[0], export);
            J8Step1Test.complete(seq, r[2]);
            for (String[] c : new String[][] {{"3", "0", "1"}, {"3", "0", "2"}, {"4", "0", "1"}}) {
                String what = r[0] + " D=" + c[0] + " tau=" + c[1] + " W=" + c[2];
                J8Launch.Out off = J8Launch.launch(r[0], export, args(c[0], c[1], c[2], "--cache", "0"));
                J8Launch.Out on = J8Launch.launch(r[0], export, args(c[0], c[1], c[2]));
                // The default cache size is not written to run.json.
                assertFalse(Files.readString(on.runDir().resolve("run.json")).contains("\"cache\""), what);
                RecursiveSplitLaunchTest.equalSequential(seq, off, r, what + " uncached");
                RecursiveSplitLaunchTest.equalSequential(seq, on, r, what + " cached");
                assertEquals(off.field("split").replaceAll("run directory .*", ""),
                        on.field("split").replaceAll("run directory .*", ""), what + ": split line");
                assertEquals(segments(off.runDir()), segments(on.runDir()), what + ": segments");
                long[] offCounts = counts(off.runDir());
                long[] onCounts = counts(on.runDir());
                assertEquals(0, offCounts[0], what + ": the uncached run used no held level");
                assertTrue(hits(off.runDir()).isEmpty(), what);
                long offIt = workerIterations(off.runDir());
                long onIt = workerIterations(on.runDir());
                // Every prefix iteration not replayed is one the workers did not run.
                assertEquals(offIt - onIt, onCounts[2], what + ": worker iterations " + offIt + " vs " + onIt);
                hitsSeen += onCounts[0];
                evidence.add(what + " hits " + onCounts[0] + " levels " + onCounts[1] + " iterations " + onCounts[2]
                        + " worker iterations " + offIt + " -> " + onIt);
            }
        }
        evidence.forEach(e -> System.out.println("level cache t1 " + e));
        assertTrue(hitsSeen > 0, "no assignment started from a held level");
    }

    /** A cache of one level evicts and replays the evicted levels; the run is unchanged. */
    @Test
    void t2_cacheOfOne_evicts_unchanged() throws Exception {
        String[] r = ROWS[0];
        J8Launch.Out off = J8Launch.launch(r[0], true, args("4", "0", "1", "--cache", "0"));
        J8Launch.Out one = J8Launch.launch(r[0], true, args("4", "0", "1", "--cache", "1"));
        RecursiveSplitLaunchTest.equalSequential(off, one, r, "cache 1");
        assertEquals(segments(off.runDir()), segments(one.runDir()));
        long[] c = counts(one.runDir());
        System.out.println("level cache t2 hits " + c[0] + " evictions " + c[3]);
        assertTrue(c[3] > 0, "no eviction with a cache of one level");
        assertTrue(Files.readString(one.runDir().resolve("run.json")).contains("\"cache\":1"));
        assertTrue(Files.readString(off.runDir().resolve("run.json")).contains("\"cache\":0"));
    }

    /**
     * A held level whose entries were changed after it was checked (one entry fewer), or whose snapshot record reads
     * as changed, is never started from, nor is any level below it; the run equals the uncached run.
     */
    @Test
    void t3_changedLevelOrRecord_notUsed_unchanged() throws Exception {
        String[] r = ROWS[0];
        J8Launch.Out off = J8Launch.launch(r[0], true, args("3", "0", "1", "--cache", "0"));
        J8Launch.Out on = J8Launch.launch(r[0], true, args("3", "0", "1"));
        Map<String, String> used = hits(on.runDir());
        assertFalse(used.isEmpty(), "no held level used");
        // The shallowest level some assignment started below or through.
        String level = used.values().stream().map(v -> v.split("\\.")[0]).sorted().findFirst().orElseThrow();
        for (String seam : List.of("cache-alter", "cache-snap")) {
            J8Launch.Out o = J8Launch.launch(List.of("-Djmc.split.fault=" + seam + ":" + level + ":-1"), r[0], true,
                    args("3", "0", "1"));
            String what = seam + " at " + level;
            RecursiveSplitLaunchTest.equalSequential(off, o, r, what);
            assertEquals(segments(off.runDir()), segments(o.runDir()), what);
            for (Map.Entry<String, String> h : hits(o.runDir()).entrySet()) {
                String v = h.getValue();
                assertFalse(v.equals(level) || v.startsWith(level + "."), what + ": " + h.getKey() + " below " + v);
            }
            System.out.println("level cache t3 " + what + ": hits " + hits(o.runDir()));
        }
    }

    /** A worker death before or after a publication, with the cache: the run equals the uncached run. */
    @Test
    void t4_deathAndRetry_withCache_unchanged() throws Exception {
        String[] r = ROWS[0];
        J8Launch.Out off = J8Launch.launch(r[0], true, args("3", "0", "2", "--cache", "0"));
        List<String> leaves = RecursiveSplitLaunchTest.addresses(off.runDir(), "leaf").stream()
                .filter(a -> a.split("\\.").length >= 3).toList();
        assertFalse(leaves.isEmpty(), "no leaf at depth 3");
        String leaf = leaves.get(leaves.size() / 2);
        for (String f : List.of("die-before:" + leaf + ":0", "die-after:" + leaf + ":0")) {
            J8Launch.Out o = J8Launch.launch(List.of("-Djmc.split.fault=" + f), r[0], true, args("3", "0", "2"));
            System.out.println("level cache t4 " + f + ": hits " + counts(o.runDir())[0]);
            RecursiveSplitLaunchTest.equalSequential(off, o, r, f);
        }
    }

    /** A chain that does not match (an ancestor's R shifted) is not served from the cache: the rebuild refuses it. */
    @Test
    void t5_mismatchingChain_refusedAsWithoutCache() throws Exception {
        String[] r = ROWS[0];
        J8Launch.Out on = J8Launch.launch(r[0], true, args("3", "0", "1"));
        String child = hits(on.runDir()).keySet().stream().findFirst().orElseThrow();
        for (String[] c : new String[][] {{"chain-r-plus", "fires at"}, {"chain-r-minus", "does not fire at R"}}) {
            J8Launch.Out o = J8Launch.launch(List.of("-Djmc.split.fault=" + c[0] + ":" + child + ":0"), r[0], true,
                    args("3", "0", "1"));
            System.out.println("level cache t5 " + c[0] + " at " + child + ": " + o.field("FAILED"));
            J8Step1Test.aborted(o, c[1]);
        }
    }

    /** The online check at depth > 1 with the cache equals the uncached run's. */
    @Test
    void t6_online_withCache_unchanged() throws Exception {
        J8Launch.Out spec = J8Launch.launch(J8Launch.J4 + "A3Lock:spec,3,1", true);
        assertEquals(0, spec.exit(), spec.text());
        String file = spec.exportFile().toString();
        for (String p : List.of(J8Launch.J4 + "A3Lock:fifo,3,1", J8Launch.J4 + "A3Lock:wrong-round,3,1")) {
            J8Launch.Out off = J8Launch.launch(p, false, args("4", "0", "1", "--spec", file, "--cache", "0"));
            J8Launch.Out on = J8Launch.launch(p, false, args("4", "0", "1", "--spec", file));
            for (String f : List.of("verdict", "uncovered", "witness", "lookups")) {
                assertEquals(off.field(f), on.field(f), p + ": " + f);
            }
            assertEquals(RecursiveSplitLaunchTest.firstMiss(off), RecursiveSplitLaunchTest.firstMiss(on), p);
            assertEquals(off.exit(), on.exit(), p + ": exit");
            assertEquals(segments(off.runDir()), segments(on.runDir()), p + ": segments");
            System.out.println("level cache t6 " + p + ": hits " + counts(on.runDir())[0]);
            assertTrue(counts(on.runDir())[0] > 0, p + ": no assignment started from a held level");
        }
    }

    /** One assignment start from a worker's log, in the worker's order. */
    record Start(int worker, String address, String held, String entries, int child) {}

    private static final Pattern START = Pattern.compile(
            "worker (\\d+): (\\S+) starts (?:from the root snapshot"
                    + "|below held (\\S+) \\(entries ([FNB]+), child (\\d+)\\))");

    /** Every assignment start of a run, worker by worker in log order. */
    static List<Start> starts(Path runDir) throws Exception {
        List<Start> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(runDir)) {
            for (Path p : (Iterable<Path>) files.sorted()::iterator) {
                String f = p.getFileName().toString();
                if (f.startsWith("worker-") && f.endsWith(".log")) {
                    Matcher m = START.matcher(Files.readString(p, StandardCharsets.UTF_8));
                    while (m.find()) {
                        out.add(new Start(Integer.parseInt(m.group(1)), m.group(2), m.group(3), m.group(4),
                                m.group(5) == null ? -1 : Integer.parseInt(m.group(5))));
                    }
                }
            }
        }
        return out;
    }

    private static int depthOf(String address) {
        return address.split("\\.").length;
    }

    private static boolean under(String address, String level) {
        return address.startsWith(level + ".");
    }

    /**
     * The cache's paths, each shown by a worker's own log in runs equal to the uncached runs: a start below a held
     * level that is not the target's parent (the levels between are rebuilt; two workers, so that one holds a level
     * the other split below); a start below a level after an assignment of the same worker not below it (the level
     * outlived an unrelated assignment); and a level containing a revisited graph whose such child was handed out and
     * explored, then started from again by the same worker (its held entries, recomputed at that later start, still
     * matched its record).
     */
    @Test
    void t8_directedPaths_shownAndUnchanged() throws Exception {
        boolean partial = false;
        boolean afterUnrelated = false;
        boolean backwardReused = false;
        List<String> evidence = new ArrayList<>();
        for (String[] r : ROWS) {
            for (String w : List.of("1", "2")) {
                boolean export = Boolean.parseBoolean(r[1]);
                J8Launch.Out off = J8Launch.launch(r[0], export, args("4", "0", w, "--cache", "0"));
                J8Launch.Out on = J8Launch.launch(r[0], export, args("4", "0", w));
                String what = r[0] + " D=4 W=" + w;
                RecursiveSplitLaunchTest.equalSequential(off, on, r, what);
                assertEquals(segments(off.runDir()), segments(on.runDir()), what);
                List<Start> st = starts(on.runDir());
                for (int i = 0; i < st.size(); i++) {
                    Start a = st.get(i);
                    if (a.held() == null) {
                        continue;
                    }
                    if (depthOf(a.held()) + 1 < depthOf(a.address())) {
                        partial = true;
                        evidence.add(what + ": " + a.address() + " below " + a.held());
                    }
                    List<Start> later = new ArrayList<>();
                    for (int j = i + 1; j < st.size() && st.get(j).worker() == a.worker(); j++) {
                        later.add(st.get(j));
                    }
                    int unrelated = -1;
                    for (int j = 0; j < later.size() && unrelated < 0; j++) {
                        if (!under(later.get(j).address(), a.held())) {
                            unrelated = j;
                        }
                    }
                    for (int k = unrelated + 1; unrelated >= 0 && k < later.size(); k++) {
                        Start c = later.get(k);
                        if (c.held() != null && (c.held().equals(a.held()) || under(c.held(), a.held()))) {
                            afterUnrelated = true;
                            evidence.add(what + ": " + a.address() + ", then " + later.get(unrelated).address()
                                    + ", then " + c.address() + " below " + c.held());
                            break;
                        }
                    }
                    if (a.entries().charAt(a.child()) == 'B') {
                        for (Start c : later) {
                            if (a.held().equals(c.held())) {
                                backwardReused = true;
                                evidence.add(what + ": " + a.held() + " (" + a.entries() + ") gave revisited child "
                                        + a.child() + " to " + a.address() + ", then " + c.address());
                                break;
                            }
                        }
                    }
                }
            }
        }
        evidence.stream().limit(20).forEach(e -> System.out.println("level cache t8 " + e));
        assertTrue(partial, "no start below a level that is not the target's parent");
        assertTrue(afterUnrelated, "no start below a level after an assignment not below it");
        assertTrue(backwardReused, "no level started from again after handing out a revisited graph");
    }

    /**
     * A first ancestor given with another address, N or fingerprint than the held level's, or a held level with
     * another parent fingerprint: no start below it. N and fingerprint then fail the rebuild's own checks, as without
     * the cache; an address alone does not, and the run equals the uncached run.
     */
    @Test
    void t9_eachChainFieldMismatch_noHeldStart() throws Exception {
        String[] r = ROWS[0];
        J8Launch.Out off = J8Launch.launch(r[0], true, args("3", "0", "1", "--cache", "0"));
        J8Launch.Out on = J8Launch.launch(r[0], true, args("3", "0", "1"));
        Start s = starts(on.runDir()).stream().filter(x -> x.held() != null && depthOf(x.held()) == 1).findFirst()
                .orElseThrow();
        for (String[] c : new String[][] {{"chain-n", "N "}, {"chain-fp", "fingerprint "}}) {
            J8Launch.Out o = J8Launch.launch(List.of("-Djmc.split.fault=" + c[0] + ":" + s.address() + ":0"), r[0],
                    true, args("3", "0", "1"));
            System.out.println("level cache t9 " + c[0] + " at " + s.address() + ": " + o.field("FAILED"));
            J8Step1Test.aborted(o, "rebuild of " + s.held() + ": " + c[1]);
        }
        J8Launch.Out addr = J8Launch.launch(List.of("-Djmc.split.fault=chain-address:" + s.address() + ":0"), r[0],
                true, args("3", "0", "1"));
        RecursiveSplitLaunchTest.equalSequential(off, addr, r, "chain-address");
        assertTrue(starts(addr.runDir()).stream().anyMatch(x -> x.address().equals(s.address()) && x.held() == null),
                "chain-address: " + s.address() + " did not start from the root snapshot");
        J8Launch.Out parent = J8Launch.launch(List.of("-Djmc.split.fault=cache-parent:" + s.held() + ":-1"), r[0],
                true, args("3", "0", "1"));
        RecursiveSplitLaunchTest.equalSequential(off, parent, r, "cache-parent");
        assertEquals(segments(off.runDir()), segments(parent.runDir()), "cache-parent");
        for (Start x : starts(parent.runDir())) {
            assertTrue(x.held() == null || !(x.held().equals(s.held()) || under(x.held(), s.held())),
                    "cache-parent: " + x.address() + " below " + x.held());
        }
    }

    /** The graph store, with and without a limit, is the uncached run's byte for byte, with starts from held levels. */
    @Test
    void t10_graphStore_cachedEqualsUncached() throws Exception {
        String[] r = ROWS[1];
        for (List<String> limit : List.of(List.<String>of(), List.of("--graphs-limit", "2"))) {
            List<byte[]> stores = new ArrayList<>();
            long hits = 0;
            for (String cache : List.of("0", "64")) {
                Path store = J8Launch.DIR.resolve("store-" + System.nanoTime() + ".jsonl").toAbsolutePath();
                List<String> a = new ArrayList<>(List.of(args("3", "0", "1", "--cache", cache, "--graphs",
                        store.toString())));
                a.addAll(limit);
                J8Launch.Out o = J8Launch.launch(r[0], true, a.toArray(new String[0]));
                assertEquals(0, o.exit(), o.text());
                stores.add(Files.readAllBytes(store));
                if (cache.equals("64")) {
                    hits = counts(o.runDir())[0];
                }
            }
            System.out.println("level cache t10 limit " + limit + ": hits " + hits + ", store " + stores.get(0).length
                    + " bytes");
            assertTrue(hits > 0, "no start from a held level");
            assertTrue(stores.get(0).length > 0);
            assertEquals(J8Launch.md5(stores.get(0)), J8Launch.md5(stores.get(1)), "store, limit " + limit);
        }
    }

    /** {@code --cache} needs {@code --split} and a count of at least 0; at depth 1 it is inert and not in run.json. */
    @Test
    void t7_option_refusedWithoutSplit_inertAtDepthOne() throws Exception {
        String row = J8Step1Test.A3FIFO;
        J8Launch.Out noSplit = J8Launch.launch(row, true, "--cache", "4");
        assertEquals(2, noSplit.exit(), noSplit.text());
        assertTrue(noSplit.text().contains("--cache need --split"), noSplit.text());
        J8Launch.Out negative = J8Launch.launch(row, true, "--split", "2", "--k", "1", "--depth", "2", "--cache", "-1");
        assertEquals(2, negative.exit(), negative.text());
        assertTrue(negative.text().contains("--cache must be at least 0"), negative.text());
        J8Launch.Out d1 = J8Launch.launch(row, true, "--split", "2", "--k", "1");
        J8Launch.Out c1 = J8Launch.launch(row, true, "--split", "2", "--k", "1", "--cache", "3");
        assertEquals(d1.exportMd5(), c1.exportMd5());
        assertEquals(J8Step1Test.runJsonFingerprint(d1), J8Step1Test.runJsonFingerprint(c1));
        assertFalse(Files.readString(c1.runDir().resolve("run.json")).contains("\"cache\""), "no cache in run.json");
    }
}
