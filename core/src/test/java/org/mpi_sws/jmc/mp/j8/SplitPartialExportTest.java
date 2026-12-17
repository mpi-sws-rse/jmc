package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.summary.SummaryExporter;
import org.mpi_sws.jmc.strategies.must.split.SplitCoordinator;

/**
 * A {@code --split} run that reaches its timeout exports the merge of the root and the items committed by then,
 * labelled {@code "enumeration":"aborted"}.
 *
 * <p>Set-up: {@code A3Lock:fifo,3,1} at {@code --split 2 --k 1}, five items ({@code {0=10, 1=10, 2=3, 3=4, 4=2}},
 * J8Round05Test). The fault {@code hang:0:0} keeps the worker that takes item 0 asleep, so the other worker commits
 * items 1 to 4 and the 40 s deadline aborts the run with "timed out with 4 of 5 items committed".
 *
 * <p>Derived expectations:
 * <ul>
 *   <li>the export's lines are the coordinator's merge of the root's lines ({@code run.json}) and of items 4, 3, 2,
 *       1 ({@code item-<j>.json}), deduplicated without {@code n} with the multiplicities summed, then sorted as
 *       an export: rebuilt here from the run directory;</li>
 *   <li>each of its lines, without {@code n}, is a line of the complete run's export, with {@code n} at most the
 *       complete run's (the committed executions are a subset of the complete run's);</li>
 *   <li>the sum of {@code n} is the iterations of the {@code exported:} line: the complete run's 30 (R 1 plus the
 *       items) minus item 0's 10 = 20 under the recorded item sizes, asserted against the line;</li>
 *   <li>the header is the complete run's with {@code "complete"} replaced by {@code "aborted"};</li>
 *   <li>{@code stop_reason: timeout}, {@code summaries_distinct} the export's line count, exit 1.</li>
 * </ul>
 */
class SplitPartialExportTest {

    private static final Pattern N_TAIL = Pattern.compile("^(\\{.*),\"n\":(\\d+)\\}$");

    private static String[] split(String line) {
        Matcher m = N_TAIL.matcher(line);
        assertTrue(m.matches(), "a line without n: " + line);
        return new String[] {m.group(1), m.group(2)};
    }

    private static Map<String, Integer> byKey(List<String> lines) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String l : lines) {
            String[] kn = split(l);
            assertEquals(null, out.put(kn[0], Integer.parseInt(kn[1])), "duplicate line " + kn[0]);
        }
        return out;
    }

    private static List<String> body(J8Launch.Out o) throws Exception {
        List<String> lines = Files.readAllLines(o.exportFile(), StandardCharsets.UTF_8);
        return new ArrayList<>(lines.subList(1, lines.size()));
    }

    private static String header(J8Launch.Out o) throws Exception {
        return Files.readAllLines(o.exportFile(), StandardCharsets.UTF_8).get(0);
    }

    private static String block(J8Launch.Out o, String key) {
        for (String[] kv : o.block()) {
            if (kv[0].equals(key)) {
                return kv[1];
            }
        }
        return null;
    }

    @Test
    void timedOutSplitRun_exportsTheCommittedItems_labelledAborted() throws Exception {
        J8Launch.Out full = J8Launch.launch(J8Step1Test.A3FIFO, true, "--split", "2", "--k", "1");
        assertEquals(0, full.exit(), full.text());
        assertEquals("exhausted", block(full, "stop_reason"), full.text());
        assertTrue(header(full).contains("\"enumeration\":\"complete\""), header(full));

        J8Launch.Out part = J8Launch.launch(List.of("-Djmc.split.fault=hang:0:0"), J8Step1Test.A3FIFO, true, 40,
                "--split", "2", "--k", "1");
        String t = part.text();
        assertEquals(1, part.exit(), t);
        assertTrue(t.contains("FAILED:     incomplete: timed out with 4 of 5 items committed"), t);
        // The partial distinct counts are printed in export mode too.
        assertTrue(t.contains("partial:    4 of 5 items committed: "), t);
        assertTrue(t.contains(" distinct complete and ") && t.contains("items not committed: [0]"), t);
        assertEquals("timeout", block(part, "stop_reason"), t);
        String exported = part.field("exported");
        assertNotNull(exported, t);
        assertTrue(exported.contains("(aborted, 4 of 5 items committed, items not committed: [0])"), exported);

        // The header: the complete run's, enumeration aborted, no online fields.
        assertEquals(header(full).replace("\"enumeration\":\"complete\"", "\"enumeration\":\"aborted\""),
                header(part));
        assertFalse(header(part).contains("first_miss"), header(part));

        // The body: the merge rebuilt from the run directory.
        Path dir = part.runDir();
        assertNotNull(dir, t);
        assertFalse(Files.exists(dir.resolve("item-0.json")), "item 0 never ran");
        Map<String, Integer> merged = new LinkedHashMap<>();
        JsonObject run = SplitCoordinator.readJson(dir.resolve("run.json"));
        for (JsonElement e : run.getAsJsonArray("summaries")) {
            String[] kn = split(e.getAsString());
            merged.merge(kn[0], Integer.parseInt(kn[1]), Integer::sum);
        }
        for (int j = 4; j >= 1; j--) {
            JsonObject env = SplitCoordinator.readJson(dir.resolve("item-" + j + ".json"));
            for (JsonElement e : env.getAsJsonArray("summaries")) {
                String[] kn = split(e.getAsString());
                merged.merge(kn[0], Integer.parseInt(kn[1]), Integer::sum);
            }
        }
        List<String> expected = new ArrayList<>();
        merged.forEach((k, n) -> expected.add(k + ",\"n\":" + n + "}"));
        SummaryExporter.sortLines(expected);
        List<String> got = body(part);
        assertEquals(expected, got);
        assertEquals(Integer.toString(got.size()), block(part, "summaries_distinct"), t);

        // A subset of the complete run's lines, each multiplicity at most the complete run's.
        Map<String, Integer> all = byKey(body(full));
        Map<String, Integer> some = byKey(got);
        long sum = 0;
        for (Map.Entry<String, Integer> e : some.entrySet()) {
            Integer n = all.get(e.getKey());
            assertNotNull(n, "a partial line not in the complete export: " + e.getKey());
            assertTrue(e.getValue() <= n, e.getKey() + ": " + e.getValue() + " > " + n);
            sum += e.getValue();
        }
        assertTrue(some.size() < all.size() || sum < all.values().stream().mapToLong(Integer::longValue).sum(),
                "the partial export is not smaller than the complete one");
        assertTrue(exported.startsWith(sum + " iterations as " + got.size() + " distinct summaries"), exported);
    }

    /**
     * A partial export that cannot be written refuses the output: the named form exits 2 ({@code EXIT_REFUSED}), as
     * for a complete export that cannot be written, and the measurements say {@code stop_reason: error}. Same run as
     * above, as {@code export ... --out plain/o.jsonl} where {@code plain} is a regular file.
     */
    @Test
    void timedOutSplitRun_unwritablePartialExport_namedFormExits2() throws Exception {
        Path d = Files.createTempDirectory("split-partial-unwritable");
        Files.writeString(d.resolve("plain"), "x");
        List<String> cmd = new ArrayList<>(List.of(
                System.getProperty("java.home") + File.separator + "bin" + File.separator + "java", "-Xss4m",
                "-Djmc.split.fault=hang:0:0", "-cp", System.getProperty("java.class.path"), J8Launch.LAUNCHER,
                "export", "--program", J8Step1Test.A3FIFO, "--seed", "1", "--report-dir", "rep", "--timeout", "40",
                "--split", "2", "--k", "1", "--out", "plain/o.jsonl"));
        Path log = d.resolve("out.txt");
        Process p = new ProcessBuilder(cmd).directory(d.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")))
                .start();
        if (!p.waitFor(340, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new AssertionError("launcher did not finish in 340 s");
        }
        String t = Files.readString(log, StandardCharsets.UTF_8);
        assertEquals(2, p.exitValue(), t);
        assertTrue(t.contains("FAILED:     cannot write plain/o.jsonl: "), t);
        assertTrue(t.contains("FAILED:     incomplete: timed out with 4 of 5 items committed"), t);
        assertTrue(t.contains("stop_reason: error"), t);
        assertFalse(Files.exists(d.resolve("plain/o.jsonl")), "an export was written");
    }
}
