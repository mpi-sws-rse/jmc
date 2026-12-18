package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared memory under must against the proved search's executable explorer on a fixed sample of generated programs:
 * resource {@code lean/smoke-every-1000th.txt}, every 1000th program (by generation index) of the smoke bound (at most
 * three threads, depth 2, two actions per thread, three in all; 87,811 programs), with the graphs {@code exploreXC}
 * reports for it under thread order 0, 1, 2 and the least tie. The resource was written by the Lean driver kept next
 * to it ({@code lean/GenSigs.lean.txt}, run as {@code lake env lean --run GenSigs.lean smoke k 8} on the Mazurkiewicz
 * tree with the mixed explorers built). Each program must give exactly the explorer's graphs, each once
 * ({@link LeanProgramComparison#compare}).
 */
class LeanSampleTest {

    @Test
    void sampleOfGeneratedPrograms_equalsTheExplorer() throws Exception {
        String old = System.getProperty("jmc.must.memory");
        System.setProperty("jmc.must.memory", "true");
        try {
            Path in = Path.of(LeanSampleTest.class.getResource("/lean/smoke-every-1000th.txt").toURI());
            assertTrue(Files.exists(in));
            List<LeanProgramComparison.Case> cases = LeanProgramComparison.read(in);
            assertEquals(88, cases.size());
            List<String> bad = new ArrayList<>();
            int graphs = 0;
            for (LeanProgramComparison.Case c : cases) {
                graphs += c.graphs().size();
                String d = LeanProgramComparison.compare(c);
                if (d != null) {
                    bad.add(c.index() + " " + c.program() + ": " + d);
                }
            }
            System.out.println("LEANSAMPLE programs " + cases.size() + " graphs " + graphs + " differences " + bad.size());
            assertEquals(List.of(), bad);
        } finally {
            if (old == null) {
                System.clearProperty("jmc.must.memory");
            } else {
                System.setProperty("jmc.must.memory", old);
            }
        }
    }
}
