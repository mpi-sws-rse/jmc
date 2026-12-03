package org.mpi_sws.jmc.mp.witness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code --graphs-blocked-only}: the graph store keeps only the graphs of summaries in which a process is blocked.
 * The filtered store is exactly the full store's header and its records whose summary has a blocked process, in the
 * same order with the same iteration numbers, sequentially and under {@code --split}; the export is unchanged. The
 * option needs {@code --graphs}, and is refused with {@code --graphs-limit} under {@code --split}.
 */
class GraphStoreBlockedOnlyTest {

    private static WitnessSupport.Out export(Path dir, String program, String... extra) throws Exception {
        List<String> a = new ArrayList<>(List.of(program, "must", "0", "1", "rep", "export.jsonl",
                WitnessSupport.TIMEOUT));
        a.addAll(List.of(extra));
        return WitnessSupport.launch(dir, a.toArray(new String[0]));
    }

    private static boolean blocked(String storeLine) {
        JsonObject rec = JsonParser.parseString(storeLine).getAsJsonObject();
        JsonObject summary = JsonParser.parseString(rec.get("line").getAsString()).getAsJsonObject();
        for (Map.Entry<String, JsonElement> e : summary.getAsJsonObject("statuses").entrySet()) {
            if (e.getValue().getAsString().equals("blocked")) {
                return true;
            }
        }
        return false;
    }

    @Test
    void blockedOnly_isTheFullStoreFiltered_sequentialAndSplit() throws Exception {
        // 18 complete and 10 blocked executions: summaries of both kinds.
        String program = "org.mpi_sws.jmc.mp.fixtures.apps.A3Lock:never-grant,3,1";
        Path full = WitnessSupport.fresh("graphs-blocked-only-full");
        assertEquals(0, export(full, program, "--graphs", "s.jsonl").exit());
        List<String> all = Files.readAllLines(full.resolve("s.jsonl"));
        List<String> expected = new ArrayList<>(List.of(all.get(0)));
        int kept = 0;
        for (String l : all.subList(1, all.size())) {
            if (blocked(l)) {
                expected.add(l);
                kept++;
            }
        }
        assertTrue(kept > 0 && kept < all.size() - 1, "the program has both blocked and unblocked summaries: " + kept);
        String[][] cases = {
            {"graphs-blocked-only-seq"},
            {"graphs-blocked-only-split", "--split", "2", "--k", "1"},
        };
        for (String[] c : cases) {
            Path d = WitnessSupport.fresh(c[0]);
            List<String> extra = new ArrayList<>(List.of("--graphs", "s.jsonl", "--graphs-blocked-only"));
            extra.addAll(List.of(c).subList(1, c.length));
            WitnessSupport.Out o = export(d, program, extra.toArray(new String[0]));
            assertEquals(0, o.exit(), o.text());
            assertEquals(expected, Files.readAllLines(d.resolve("s.jsonl")), c[0]);
            assertEquals(Files.readString(full.resolve("export.jsonl")), Files.readString(d.resolve("export.jsonl")),
                    c[0] + ": the export is unchanged");
        }
    }

    @Test
    void blockedOnly_refusals() throws Exception {
        String program = WitnessSupport.BANK + ":3";
        Path d = WitnessSupport.fresh("graphs-blocked-only-refused");
        WitnessSupport.Out noStore = export(d, program, "--graphs-blocked-only");
        assertEquals(2, noStore.exit(), noStore.text());
        assertTrue(noStore.text().contains("--graphs-blocked-only needs --graphs"), noStore.text());
        WitnessSupport.Out limit = export(d, program, "--graphs", "s.jsonl", "--graphs-blocked-only", "--graphs-limit",
                "2", "--split", "2");
        assertEquals(2, limit.exit(), limit.text());
        assertTrue(limit.text().contains("not supported under --split"), limit.text());
        assertFalse(Files.exists(d.resolve("s.jsonl")));
    }
}
