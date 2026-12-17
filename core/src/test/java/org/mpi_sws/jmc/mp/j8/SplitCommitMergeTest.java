package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.strategies.must.split.SplitCoordinator;

/**
 * The coordinator merges each result's summary lines when it commits the result and keeps only a compact record of
 * it.
 *
 * <ul>
 *   <li>The merged lines equal the end-of-run merge the coordinator did before: the root's lines ({@code run.json}),
 *       then items 4 … 0 ({@code item-<j>.json}), deduplicated without {@code n}, first occurrence kept, the
 *       multiplicities summed; rebuilt here from the run directory and compared line by line, in order. Fixture
 *       A3Lock:fifo,3,1 at K = 1 (R 1, N 5), whose items repeat identities (asserted). Run in the sequential and the
 *       reversed assignment, with 1 and 4 workers, so results commit in different orders.</li>
 *   <li>The export of a disk-mode run is byte-identical to the export of the same run without disk mode, at depth 1
 *       and with recursive splitting.</li>
 *   <li>A result file that changes after its commit (here: worker 0's wrapper appends a space to
 *       {@code item-0.json} after the worker exits, before the final sweep) refuses the run at the final sweep,
 *       and no summary lines are returned, although that file's lines were merged at its commit.</li>
 * </ul>
 */
class SplitCommitMergeTest {

    private static final Pattern N_TAIL = Pattern.compile("^(\\{.*),\"n\":(\\d+)\\}$");

    /** The previous end-of-run merge over the run directory, depth 1: the root, then items N − 1 … 0. */
    private static List<String> oldMerge(Path dir, int n, int[] linesSeen) {
        Map<String, Integer> merged = new LinkedHashMap<>();
        List<JsonObject> parts = new ArrayList<>();
        parts.add(SplitCoordinator.readJson(dir.resolve("run.json")));
        for (int j = n - 1; j >= 0; j--) {
            parts.add(SplitCoordinator.readJson(dir.resolve("item-" + j + ".json")));
        }
        for (JsonObject o : parts) {
            for (JsonElement e : o.getAsJsonArray("summaries")) {
                Matcher m = N_TAIL.matcher(e.getAsString());
                assertTrue(m.matches(), e.getAsString());
                merged.merge(m.group(1), Integer.parseInt(m.group(2)), Integer::sum);
                linesSeen[0]++;
            }
        }
        List<String> out = new ArrayList<>();
        merged.forEach((k, v) -> out.add(k + ",\"n\":" + v + "}"));
        return out;
    }

    @Test
    void mergeAtCommit_sameLinesAndMultiplicities_asTheEndOfRunMerge() throws Exception {
        for (boolean reversed : new boolean[] {false, true}) {
            for (int w : new int[] {1, 4}) {
                String label = (reversed ? "reversed" : "sequential") + " W=" + w;
                Path d = J8Round06Test.dir("commit-merge-" + (reversed ? "rev" : "seq") + "-W" + w);
                SplitCoordinator.Result r = J8Round06Test.run(d, J8Round06Test.A3, J8Round06Test.a3(), w, reversed,
                        (x, id) -> J8Round06Test.realWorker(x, id, J8Round06Test.A3, "commit-merge"));
                assertNull(r.failure(), label);
                assertEquals(5, r.n(), label);
                int[] seen = {0};
                List<String> expected = oldMerge(d, 5, seen);
                assertTrue(seen[0] > expected.size(), label + ": identities repeat (" + seen[0] + " lines, "
                        + expected.size() + " distinct)");
                assertEquals(expected, r.summaryLines(), label);
                System.out.println("SplitCommitMerge " + label + ": " + seen[0] + " lines, " + expected.size()
                        + " distinct, md5 " + J8Round06Test.exportMd5(J8Round06Test.a3(), r));
            }
        }
    }

    @Test
    void diskModeExport_byteIdenticalToInMemoryExport() throws Exception {
        String[][] shapes = {{"--split", "2", "--k", "1"}, {"--split", "2", "--k", "1", "--tau", "1", "--depth", "2"}};
        for (String[] shape : shapes) {
            J8Launch.Out mem = J8Launch.launch(List.of(), J8Step1Test.A3FIFO, true, shape);
            J8Launch.Out disk = J8Launch.launch(List.of("-Djmc.split.digests=disk"), J8Step1Test.A3FIFO, true,
                    shape);
            String label = String.join(" ", shape);
            assertEquals(0, mem.exit(), label + "\n" + mem.text());
            assertEquals(0, disk.exit(), label + "\n" + disk.text());
            byte[] a = Files.readAllBytes(mem.exportFile());
            byte[] b = Files.readAllBytes(disk.exportFile());
            assertTrue(a.length > 0, label);
            assertArrayEquals(a, b, label);
            System.out.println("SplitCommitMerge disk " + label + ": " + a.length + " bytes, identical");
        }
    }

    @Test
    void resultChangedAfterCommit_refusedAtTheFinalSweep() throws Exception {
        String tag = UUID.randomUUID().toString();
        Path d = J8Round06Test.dir("commit-merge-changed");
        SplitCoordinator.Result r = J8Round06Test.run(d, J8Round06Test.A3, J8Round06Test.a3(), 1, false, (x, id) -> {
            List<String> cmd = new ArrayList<>(List.of("sh", "-c",
                    "\"$@\"; s=$?; printf ' ' >> '" + x.resolve("item-0.json") + "'; exit $s", "sh"));
            cmd.addAll(J8Round06Test.realWorker(x, id, J8Round06Test.A3, tag));
            return cmd;
        });
        assertNotNull(r.failure());
        assertEquals("final sweep: item-0.json changed after it was committed", r.failure());
        assertNull(r.summaryLines());
        assertEquals(List.of(), J8Round06Test.leftovers(tag), "no worker left running");
    }
}
