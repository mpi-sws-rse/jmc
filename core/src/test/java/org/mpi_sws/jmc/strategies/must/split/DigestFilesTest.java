package org.mpi_sws.jmc.strategies.must.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Disk mode's digest files: the check value tells the kinds apart, a sorter with more runs than one merge opens
 * merges them in rounds, and no scratch file is left behind, after a success or a failure.
 */
class DigestFilesTest {

    private static String hex(int i) {
        return String.format("%064x", i * 7919L);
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
    void check_aBlockedAndACompleteRecordOfOneDigest_differ() {
        for (String d : List.of("a".repeat(64), "0".repeat(64), "f".repeat(64), hex(12345))) {
            assertNotEquals(DigestFiles.check(DigestFiles.record(false, d)),
                    DigestFiles.check(DigestFiles.record(true, d)), d);
        }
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
