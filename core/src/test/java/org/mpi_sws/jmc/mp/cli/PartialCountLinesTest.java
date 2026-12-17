package org.mpi_sws.jmc.mp.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.strategies.must.split.SplitCoordinator;
import org.mpi_sws.jmc.strategies.mp.MpOutcome;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The two lines a timed-out counting split run prints. {@code partial:} carries the result's totals over the root and
 * the committed items and the items not committed; {@code in flight:} counts the lines of the workers' unfinished
 * outcome parts ({@code outcomes-w<id>.part}) that are not empty, and nothing else: not a committed item's outcome
 * file, not a graph part.
 */
class PartialCountLinesTest {

    @Test
    void partialAndInFlight_countExactlyTheWorkersUnfinishedParts() throws Exception {
        Path run = Path.of("build/test-results/partial-count-lines").resolve("run-" + System.nanoTime());
        Files.createDirectories(run);
        Files.write(run.resolve("outcomes-w0.part"), List.of("{\"blocked\":false,\"digest\":\"a\"}",
                "{\"blocked\":false,\"digest\":\"b\"}", "{\"blocked\":true,\"digest\":\"c\"}"));
        Files.write(run.resolve("outcomes-w1.part"), List.of());
        Files.write(run.resolve("outcomes-w2.part"), List.of("{\"blocked\":false,\"digest\":\"d\"}",
                "{\"blocked\":false,\"digest\":\"e\"}"));
        Files.write(run.resolve("outcomes-1.0.jsonl"), List.of("1", "2", "3", "4", "5"));
        Files.write(run.resolve("graphs-w0.part"), List.of("g1", "g2", "g3", "g4"));
        Map<Integer, Integer> items = new TreeMap<>(Map.of(1, 5, 2, 3));
        SplitCoordinator.Result r = new SplitCoordinator.Result(true, 1, 3, 7, 1, 9, 2, null, items, 0, "timed out",
                0L, -1L, Map.of(), null, MpOutcome.INCOMPLETE, true);
        PrintStream old = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
        try {
            MpLauncher.printPartialCount(r, run);
        } finally {
            System.setOut(old);
        }
        assertEquals("partial:    2 of 3 items committed: 9 iterations (2 blocked), 7 distinct complete and 1 distinct"
                + " blocked over the root and the committed items; items not committed: [0]\n"
                + "in flight:  5 iterations in 2 unfinished item(s), counted by the workers so far; not committed,"
                + " not deduplicated\n", buf.toString(StandardCharsets.UTF_8));
    }

    /**
     * A re-split run whose top-level items are all committed but whose children are not: the line counts every
     * created address, as the exported line does, and names the uncommitted children.
     */
    @Test
    void partial_reSplitRun_countsAddresses_namesUncommittedChildren() throws Exception {
        Path run = Path.of("build/test-results/partial-count-lines").resolve("deep-" + System.nanoTime());
        Files.createDirectories(run);
        Map<Integer, Integer> items = new TreeMap<>(Map.of(0, 1, 1, 5, 2, 3));
        SplitCoordinator.Result r = new SplitCoordinator.Result(true, 1, 3, 7, 1, 10, 2, null, items, 0, "timed out",
                0L, -1L, Map.of(), null, MpOutcome.INCOMPLETE, true, List.of("2", "1", "0"), List.of("0.1", "0.0"));
        PrintStream old = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
        try {
            MpLauncher.printPartialCount(r, run);
        } finally {
            System.setOut(old);
        }
        assertEquals("partial:    3 of 5 addresses committed: 10 iterations (2 blocked), 7 distinct complete and 1"
                + " distinct blocked over the root and the committed addresses; addresses not committed: [0.1, 0.0]\n"
                + "in flight:  0 iterations in 0 unfinished item(s), counted by the workers so far; not committed,"
                + " not deduplicated\n", buf.toString(StandardCharsets.UTF_8));
    }
}
