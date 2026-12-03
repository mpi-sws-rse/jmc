package org.mpi_sws.jmc.mp.witness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Under {@code --split} with recursive splitting ({@code --depth}, {@code --tau}), the coordinator merges
 * the root's, the re-split items' prefixes' and the leaves' graph parts in the sequential pre-order, so the store and
 * the export are the sequential run's byte for byte, with and without a limit. Non-vacuity: some run has a result
 * below depth 1.
 */
class RecursiveSplitGraphStoreTest {

    private static WitnessSupport.Out export(Path dir, String program, String... extra) throws Exception {
        List<String> a = new ArrayList<>(List.of(program, "must", "0", "1", "rep", "export.jsonl",
                WitnessSupport.TIMEOUT));
        a.addAll(List.of(extra));
        return WitnessSupport.launch(dir, a.toArray(new String[0]));
    }

    private static boolean deeper(Path dir) throws Exception {
        try (Stream<Path> files = Files.walk(dir.resolve("rep"))) {
            return files.anyMatch(p -> p.getFileName().toString().matches("item-\\d+\\.\\d+(\\.\\d+)*\\.json"));
        }
    }

    @Test
    void depth_storeEqualsTheSequentialStore() throws Exception {
        String bank = WitnessSupport.BANK + ":3";
        Path seq = WitnessSupport.fresh("j8r-graphs-seq");
        assertEquals(0, export(seq, bank, "--graphs", "s.jsonl").exit());
        Path seq2 = WitnessSupport.fresh("j8r-graphs-seq2");
        assertEquals(0, export(seq2, bank, "--graphs", "s.jsonl", "--graphs-limit", "2").exit());
        String[][] cases = {
            {"j8r-graphs-d2", "--split", "2", "--k", "1", "--depth", "2", "--tau", "0"},
            {"j8r-graphs-d3", "--split", "3", "--k", "1", "--depth", "3", "--tau", "0"},
            {"j8r-graphs-d3-limit", "--split", "2", "--k", "1", "--depth", "3", "--tau", "0", "--graphs-limit", "2"},
        };
        boolean any = false;
        for (String[] c : cases) {
            Path d = WitnessSupport.fresh(c[0]);
            List<String> extra = new ArrayList<>(List.of("--graphs", "s.jsonl"));
            extra.addAll(List.of(c).subList(1, c.length));
            WitnessSupport.Out o = export(d, bank, extra.toArray(new String[0]));
            assertEquals(0, o.exit(), o.text());
            Path ref = c[0].endsWith("-limit") ? seq2 : seq;
            assertEquals(Files.readString(ref.resolve("export.jsonl")), Files.readString(d.resolve("export.jsonl")),
                    c[0]);
            assertEquals(Files.readString(ref.resolve("s.jsonl")), Files.readString(d.resolve("s.jsonl")), c[0]);
            any |= deeper(d);
        }
        assertTrue(any, "no run re-split below depth 1");
    }
}
