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
 * sets themselves); SB3 has no expected set. Items replay the root's prefix, so every split run also replays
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
}
