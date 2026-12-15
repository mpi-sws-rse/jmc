package org.mpi_sws.jmc.strategies.must.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.h1.ActorChannels;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;

/**
 * The split-against-sequential comparison (as J8Step0Test makes it: the root's outcomes followed by the items',
 * N − 1 … 0, equal the sequential run's, and each segment holds one outcome per iteration) detects a repeated
 * outcome, while the distinct counts do not; and the disk-mode merge counts a digest repeated across files once, as
 * the in-memory union does.
 */
class DuplicateControlTest {

    private static final String SPEC = "org.mpi_sws.jmc.mp.h1.ActorChannels:bounded_channel,1";

    @AfterEach
    void seamOff() {
        ItemDriver.injectDuplicate = false;
    }

    private static ItemDriver.Result run(int k) {
        return ItemDriver.run(new ItemDriver.Config(SPEC + " count", new ActorChannels("bounded_channel", "1"), null,
                null, k, ItemDriver.Order.SEQUENTIAL, OptionalInt.empty(), 600));
    }

    private static List<String> sequence(ItemDriver.Result r) {
        List<String> out = new ArrayList<>();
        List<ItemResult> segs = new ArrayList<>();
        segs.add(r.root());
        segs.addAll(r.items());
        for (ItemResult s : segs) {
            for (ItemResult.Outcome o : s.outcomes()) {
                out.add(o.blocked() + " " + o.digest());
            }
        }
        return out;
    }

    private static boolean onePerIteration(ItemDriver.Result r) {
        List<ItemResult> segs = new ArrayList<>();
        segs.add(r.root());
        segs.addAll(r.items());
        for (ItemResult s : segs) {
            if (s.outcomes().size() != s.iterations()) {
                return false;
            }
        }
        return true;
    }

    @Test
    void injectedDuplicate_isDetected_byTheSequenceComparison_notByTheCounts() {
        ItemDriver.Result seq = run(1_000_000);
        assertNull(seq.failure());
        assertTrue(!seq.split(), "the sequential run does not split");

        ItemDriver.Result clean = run(1);
        assertNull(clean.failure());
        assertTrue(clean.split(), "K = 1 splits");
        assertEquals(sequence(seq), sequence(clean), "positive control: the split sequence is the sequential one");
        assertTrue(onePerIteration(clean), "positive control: one outcome per iteration");

        ItemDriver.injectDuplicate = true;
        ItemDriver.Result dup = run(1);
        assertNull(dup.failure());
        assertNotEquals(sequence(seq), sequence(dup), "negative control: the repeated outcome changes the sequence");
        assertTrue(!onePerIteration(dup), "negative control: a segment holds more outcomes than iterations");
        assertEquals(seq.distinctComplete(), dup.distinctComplete(), "the distinct count alone does not see it");
        assertEquals(seq.ran(), dup.ran(), "nor does the iteration count");
    }

    @Test
    void diskMerge_countsRepeatsAcrossFilesOnce_asTheUnion() throws IOException {
        Path dir = Files.createTempDirectory(Path.of("build"), "digest-merge");
        String a = "a".repeat(64);
        String b = "b".repeat(64);
        String c = "0123456789abcdef".repeat(4);
        List<Path> files = new ArrayList<>();
        Set<String> complete = new HashSet<>();
        Set<String> blocked = new HashSet<>();
        String[][] items = {{"c" + a, "c" + b, "c" + a}, {"b" + a, "c" + c}, {"c" + b, "b" + a}};
        for (int i = 0; i < items.length; i++) {
            DigestFiles.Sorter sorter = new DigestFiles.Sorter(dir, "s" + i, 2);
            for (String x : items[i]) {
                boolean bl = x.charAt(0) == 'b';
                sorter.add(DigestFiles.record(bl, x.substring(1)));
                (bl ? blocked : complete).add(x.substring(1));
            }
            Path f = dir.resolve("out-" + i).resolve("f.bin"); // a directory that does not exist yet
            sorter.finish(f);
            assertTrue(DigestFiles.scan(f) != null, "a sorted file without repeats");
            files.add(f);
        }
        long[] counts = DigestFiles.countDistinct(files, dir.resolve("tmp"));
        assertEquals(complete.size(), counts[0], "complete");
        assertEquals(blocked.size(), counts[1], "blocked");
    }
}
