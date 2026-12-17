package org.mpi_sws.jmc.strategies.must.split;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Disk mode's digest files: the tally tells the kinds apart, a sorter with more runs than one merge opens
 * merges them in rounds, and no scratch file is left behind, after a success or a failure.
 */
class DigestFilesTest {

    /** A SHA-256 value, as an outcome digest is. */
    private static String hex(int i) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(Integer.toString(i).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Path> list(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    @Test
    void tally_flippingKinds_changesIt_evenForManyRecords() {
        for (int n : new int[] {1, 2, 256, 512}) {
            long[] asWritten = new long[DigestFiles.TALLY];
            long[] flipped = new long[DigestFiles.TALLY];
            long[] swapped = new long[DigestFiles.TALLY];
            for (int i = 0; i < n; i++) {
                DigestFiles.tally(DigestFiles.record(i % 2 == 1, hex(i)), asWritten);
                DigestFiles.tally(DigestFiles.record(true, hex(i)), flipped);
                // the kinds of records 0 and 1 exchanged: the per-kind count stays, the values do not
                DigestFiles.tally(DigestFiles.record(i < 2 ? i == 0 : i % 2 == 1, hex(i)), swapped);
            }
            assertFalse(Arrays.equals(asWritten, flipped), "all blocked, n " + n);
            if (n >= 2) {
                assertFalse(Arrays.equals(asWritten, swapped), "kinds swapped, n " + n);
            }
        }
    }

    @Test
    void tally_anyChangedBitOfARecord_changesIt() {
        byte[] r = DigestFiles.record(false, hex(42));
        long[] base = new long[DigestFiles.TALLY];
        DigestFiles.tally(r, base);
        for (int bit = 0; bit < 8 * DigestFiles.RECORD; bit++) {
            if (bit < 8 && bit != 0) {
                continue; // kinds are 0 or 1: only the lowest bit of the kind byte varies
            }
            byte[] x = r.clone();
            x[bit / 8] ^= (byte) (1 << (bit % 8));
            long[] t = new long[DigestFiles.TALLY];
            DigestFiles.tally(x, t);
            assertFalse(Arrays.equals(base, t), "bit " + bit);
        }
    }

    @Test
    void scan_ofAFileWhoseKindsWereFlipped_differsFromTheOutcomesTally() throws IOException {
        Path dir = Files.createTempDirectory(Path.of("build"), "digest-flip");
        long[] outcomes = new long[DigestFiles.TALLY];
        DigestFiles.Sorter good = new DigestFiles.Sorter(dir.resolve("tmp"), "good");
        DigestFiles.Sorter bad = new DigestFiles.Sorter(dir.resolve("tmp"), "bad");
        for (int i = 0; i < 256; i++) {
            byte[] r = DigestFiles.record(false, hex(i));
            DigestFiles.tally(r, outcomes);
            good.add(r);
            bad.add(DigestFiles.record(true, hex(i)));
        }
        good.finish(dir.resolve("good.bin"));
        bad.finish(dir.resolve("bad.bin"));
        assertArrayEquals(outcomes, DigestFiles.scan(dir.resolve("good.bin")));
        long[] flipped = DigestFiles.scan(dir.resolve("bad.bin"));
        assertNotNull(flipped, "still a sorted file");
        assertFalse(Arrays.equals(outcomes, flipped));
    }

    @Test
    void sorter_moreRunsThanOneMergeOpens_mergedInRounds_noScratchLeft() throws IOException {
        Path dir = Files.createTempDirectory(Path.of("build"), "digest-rounds");
        Path tmp = dir.resolve("tmp");
        DigestFiles.Sorter sorter = new DigestFiles.Sorter(tmp, "item", 1);
        Set<String> complete = new HashSet<>();
        Set<String> blocked = new HashSet<>();
        int n = 2 * DigestFiles.FAN_IN + 3;
        for (int i = 0; i < n; i++) {
            boolean b = i % 3 == 0;
            String d = hex(i % (n - 10)); // some digests repeat
            sorter.add(DigestFiles.record(b, d));
            (b ? blocked : complete).add(d);
        }
        Path out = dir.resolve("item.bin");
        long written = sorter.finish(out);
        assertEquals(complete.size() + blocked.size(), written);
        long[] scan = DigestFiles.scan(out);
        assertNotNull(scan, "sorted, without repeats");
        assertEquals(written, scan[0]);
        assertEquals(List.of(), list(tmp), "runs and merge files deleted");

        List<Path> files = new ArrayList<>();
        for (int i = 0; i < DigestFiles.FAN_IN + 2; i++) {
            files.add(out);
        }
        long[] counts = DigestFiles.countDistinct(files, dir.resolve("count"));
        assertEquals(complete.size(), counts[0]);
        assertEquals(blocked.size(), counts[1]);
        assertEquals(List.of(), list(dir.resolve("count")), "intermediate merges deleted");
    }

    @Test
    void sorter_failingFinish_deletesItsRuns() throws IOException {
        Path dir = Files.createTempDirectory(Path.of("build"), "digest-fail");
        Path tmp = dir.resolve("tmp");
        DigestFiles.Sorter sorter = new DigestFiles.Sorter(tmp, "item", 1);
        for (int i = 0; i < 3; i++) {
            sorter.add(DigestFiles.record(false, hex(i)));
        }
        assertEquals(3, list(tmp).size(), "three runs spilled");
        Path notADir = Files.writeString(dir.resolve("plain"), "x");
        assertThrows(UncheckedIOException.class, () -> sorter.finish(notADir.resolve("item.bin")));
        assertEquals(List.of(), list(tmp), "the runs are deleted after the failure");
    }
}
