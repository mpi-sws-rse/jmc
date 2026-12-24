package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared memory under Must in split mode: the witness programs of {@code SharedMemoryWitnessTest} through the
 * launcher (fixture {@code SharedMemoryProgram}, JVM option {@code -Djmc.must.memory=true}, passed by the coordinator
 * to its workers), sequentially and split (W = 2, K = 1; W = 4, K = 2; and re-split, D = 3, tau = 0). Each split run
 * must equal the sequential run: the graphs line, the iterations ran, the blocked iterations and the exit code. The
 * sequential graphs line of each witness with a known set must give that set's size (the witness test checks the
 * sets themselves); SB3 and XSB have no expected set. Items replay the root's prefix, so every split run also replays
 * memory choices; at least one run must re-split.
 */
class SharedMemorySplitTest {

    static final String FIX = "org.mpi_sws.jmc.strategies.must.SharedMemoryProgram:";

    static final List<String> MEMORY = List.of("-Djmc.must.memory=true");

    /** Name, and the sequential graphs line (null: not known in advance). */
    static final String[][] ROWS = {
        {"K1", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K2", "4 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K3", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K4", "4 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K5", "1 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K6", "3 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K7", "1 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K8", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K9", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K10", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"K11", "0 distinct complete, 1 distinct blocked; stack exhausted"},
        {"K12", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"W1", "4 distinct complete, 0 distinct blocked; stack exhausted"},
        {"W2", "30 distinct complete, 0 distinct blocked; stack exhausted"},
        {"W3", "3 distinct complete, 0 distinct blocked; stack exhausted"},
        {"W4", "6 distinct complete, 0 distinct blocked; stack exhausted"},
        {"W5", "5 distinct complete, 0 distinct blocked; stack exhausted"},
        {"PW5", "4 distinct complete, 0 distinct blocked; stack exhausted"},
        {"PW10", "3 distinct complete, 0 distinct blocked; stack exhausted"},
        {"PW11", "4 distinct complete, 0 distinct blocked; stack exhausted"},
        {"PW13", "4 distinct complete, 0 distinct blocked; stack exhausted"},
        {"OW1", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW1", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW2", "6 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW3", "6 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW4", "6 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW5", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW6", "0 distinct complete, 2 distinct blocked; stack exhausted"},
        {"XW7", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW10", "2 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XW11", "1 distinct complete, 0 distinct blocked; stack exhausted"},
        {"XSB", null},
        {"SB3", null},
    };

    static final String[][] SPLITS = {
        {"--split", "2", "--k", "1"},
        {"--split", "4", "--k", "2"},
        {"--split", "2", "--k", "1", "--depth", "3", "--tau", "0"},
    };

    @Test
    void splitEqualsSequential() throws Exception {
        int resplit = 0;
        List<String> evidence = new ArrayList<>();
        for (String[] r : ROWS) {
            J8Launch.Out seq = J8Launch.launch(MEMORY, FIX + r[0], false, "--assertions-as-err");
            String graphs = seq.field("graphs");
            if (r[1] != null) {
                assertEquals(r[1], graphs, r[0] + " sequential\n" + seq.text());
            } else {
                assertTrue(graphs != null && graphs.endsWith("stack exhausted"), r[0] + "\n" + seq.text());
            }
            evidence.add(r[0] + " sequential: exit " + seq.exit() + ", " + graphs + ", ran " + seq.field("ran"));
            for (String[] s : SPLITS) {
                List<String> extra = new ArrayList<>(List.of(s));
                extra.add("--assertions-as-err");
                J8Launch.Out o = J8Launch.launch(MEMORY, FIX + r[0], false, extra.toArray(new String[0]));
                String what = r[0] + " " + String.join(" ", s);
                assertEquals(seq.exit(), o.exit(), what + ": exit\n" + o.text());
                assertEquals(graphs, o.field("graphs"), what + ": graphs\n" + o.text());
                assertEquals(seq.field("ran"), o.field("ran"), what + ": ran\n" + o.text());
                assertEquals(seq.field("blocked"), o.field("blocked"), what + ": blocked\n" + o.text());
                if (o.runDir() != null && RecursiveSplitLaunchTest.deepest(o.runDir()) >= 2) {
                    resplit++;
                }
                evidence.add(what + ": " + o.field("graphs") + ", ran " + o.field("ran") + ", split "
                        + o.field("split"));
            }
        }
        evidence.forEach(e -> System.out.println("SMSPLIT " + e));
        assertTrue(resplit > 0, "no run re-split");
    }
    /**
     * The outcomes themselves, not only their number: for each witness (K8 aside, whose failed check fails the probe's
     * sequential run) and SB3, the multiset of outcome digests ({@code TypedGraphEncoding.outcome}, with the blocked
     * flag) of the sequential run equals that of the split run taken over all its segments, at K = 1 with (tau, D) in
     * {(0, 1), (0, 3), (1, 3)} and the reversed order at (0, 3). The probe ({@code J8Step0Probe}) runs each in its own
     * JVM with {@code -Djmc.must.memory=true}; each sequential digest is distinct (no graph twice).
     */
    @Test
    void outcomeDigestsEqualSequential() throws Exception {
        String[][] combos = {{"SEQUENTIAL", "0", "1"}, {"SEQUENTIAL", "0", "3"}, {"SEQUENTIAL", "1", "3"},
            {"REVERSED", "0", "3"}};
        int split = 0;
        List<String> bad = new ArrayList<>();
        for (String[] r : ROWS) {
            if (r[0].equals("K8")) {
                continue;
            }
            String spec = FIX + r[0];
            J8Step0Test.Run seq = J8Step0Test.probeWith(MEMORY, "seq", spec, "count");
            List<String> s = new ArrayList<>(seq.outs());
            s.sort(null);
            if (new java.util.TreeSet<>(s).size() != s.size()) {
                bad.add(r[0] + ": a sequential graph twice");
            }
            for (String[] c : combos) {
                J8Step0Test.Run d = J8Step0Test.probeWith(MEMORY, "split", spec, "count", "1", c[0], "-", c[1], c[2]);
                List<String> o = new ArrayList<>();
                for (J8Step0Test.Seg g : d.segs()) {
                    o.addAll(g.outcomes());
                }
                o.sort(null);
                if (d.segs().size() > 1) {
                    split++;
                }
                if (!o.equals(s)) {
                    bad.add(r[0] + " " + String.join(",", c) + ": " + o.size() + " outcomes, sequential " + s.size());
                }
            }
            System.out.println("SMDIGESTS " + r[0] + " " + s.size() + " outcomes");
        }
        assertEquals(List.of(), bad);
        assertTrue(split > 0, "no run split");
    }
}
