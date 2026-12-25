package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Atomic operations under must against the proved search: the witnesses of {@code Mixed/Proof/ExclLock.lean} without
 * locks, XW1-XW7, XW10 and XW11. For each, must's graphs in the notation of the Lean oracle ({@link
 * SharedMemoryWitnessTest#leanSignature}) must be exactly the graphs that the verified explorer with exclusive
 * accesses {@code exploreMixEC} (the least tie) reports, each once, their number the hand-derived one, and the run
 * exhaustive; an iteration that ends at a collision is in no graph count. The explorer's graphs are in the resource
 * {@code lean/excl-witnesses.txt}, written by the driver kept next to it ({@code lean/GenSigsExcl.lean.txt}, run as
 * {@code lake env lean --run GenSigsExcl.lean witnesses} on the Mazurkiewicz tree). XW8, XW9, XW12 and XW13 need
 * locks and are not here.
 */
class ExclusiveWitnessTest {

    private static final String RESOURCE = "/lean/excl-witnesses.txt";

    private String old;

    @BeforeEach
    void memoryOn() {
        old = System.setProperty("jmc.must.memory", "true");
    }

    @AfterEach
    void memoryBack() {
        if (old == null) {
            System.clearProperty("jmc.must.memory");
        } else {
            System.setProperty("jmc.must.memory", old);
        }
    }

    /** The explorer's graphs by witness name. */
    private static Map<String, List<String>> lean() throws Exception {
        Map<String, List<String>> m = new HashMap<>();
        for (String l : Files.readAllLines(Path.of(ExclusiveWitnessTest.class.getResource(RESOURCE).toURI()),
                StandardCharsets.UTF_8)) {
            String[] f = l.split("\t", -1);
            if (f[0].equals("W")) {
                assertEquals("false", f[2], "the explorer's run of " + f[1] + " was cut");
                m.put(f[1], new ArrayList<>());
            } else {
                m.get(f[1]).add(f[2]);
            }
        }
        return m;
    }

    /** Runs a witness and checks its graphs; returns the recorder. */
    private static SharedMemoryWitnessTest.Recorder holds(String name, int count) throws Exception {
        return holds(name, count, SharedMemoryWitnessTest.PROGRAMS.get(name));
    }

    private static SharedMemoryWitnessTest.Recorder holds(String name, int count, Runnable body) throws Exception {
        List<String> lean = lean().get(name);
        assertEquals(count, lean.size(), name + ": the explorer's number of graphs");
        SharedMemoryWitnessTest.Recorder s = new SharedMemoryWitnessTest.Recorder();
        s.recordLean = true;
        check(s, name, body);
        System.out.println("EXCLWITNESS " + name + " graphs=" + s.leanSignatures.size() + " iterations="
                + s.iterations() + " collisions=" + s.collisions() + " exhausted=" + s.exhausted());
        assertEquals(new TreeSet<>(lean), new TreeSet<>(s.leanSignatures), name);
        assertEquals(count, s.leanSignatures.size(), name + ": a graph was reported twice");
        assertEquals(count, s.distinctCompleteGraphs() + s.distinctBlockedGraphs(), name);
        assertEquals(count + s.collisions(), s.iterations(), name + ": iterations");
        assertEquals(s.collided, s.collisions(), name + ": collisions");
        assertTrue(s.exhausted(), name + ": not exhausted");
        assertEquals(List.of(), s.problems, name);
        return s;
    }

    private static void check(MustStrategy s, String name, Runnable body) throws Exception {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                .numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L)
                .reportPath("build/test-results/exclusive-witness").build())
                .check(new JmcFunctionalTestTarget(name, () -> MpProcess.runMain(body)));
    }

    /** Main's check in {@code finally} fails only where a collision cut main off: that is no failure. */
    @Test
    void checkOfMainThatFailsOnlyAtACollision_isNoFailure() throws Exception {
        Runnable xw1 = SharedMemoryWitnessTest.PROGRAMS.get("XW1");
        SharedMemoryWitnessTest.Recorder s = holds("XW1", 2, () -> {
            boolean done = false;
            try {
                xw1.run();
                done = true;
            } finally {
                JmcAssert.check(done, "main did not complete");
            }
        });
        assertTrue(s.collisions() > 0, "no iteration ended at a collision");
    }

    /** The checker cannot ask a strategy from the plain constructor about main's failed check, so it refuses. */
    @Test
    void atomicOperationOnAPlainStrategy_isRefused() {
        Exception e = assertThrows(Exception.class, () -> check(new MustStrategy(1L, "build/test-results/exclusive-witness"),
                "plain", SharedMemoryWitnessTest.PROGRAMS.get("XW1")));
        assertTrue(e.getMessage().contains("MustStrategy.create"), e.getMessage());
    }

    @Test
    void xw1_twoIncrements() throws Exception {
        holds("XW1", 2);
    }

    /** The write revisits both reads; some graph has two reads of one source, whose second write has no place. */
    @Test
    void xw2_writeAndTwoIncrements_collision() throws Exception {
        assertTrue(holds("XW2", 6).collisions() > 0, "no iteration ended at a collision");
    }

    @Test
    void xw3_incrementReadIncrement() throws Exception {
        holds("XW3", 6);
    }

    /** Needs the rule that a pending exclusive write goes first: without it graphs are missed. */
    @Test
    void xw4_threeIncrements() throws Exception {
        holds("XW4", 6);
    }

    /** The write revisits the increment's read and deletes the increment's write. */
    @Test
    void xw5_incrementAndWrite() throws Exception {
        holds("XW5", 2);
    }

    /** After a revisit the increment's write goes before a receive that became usable. */
    @Test
    void xw6_pendingWriteBeforeAUsableReceive() throws Exception {
        holds("XW6", 2);
    }

    @Test
    void xw7_failedCompareAndSwapHasNoWrite() throws Exception {
        holds("XW7", 2);
    }

    @Test
    void xw10_sendRevisitDeletesAPair() throws Exception {
        holds("XW10", 2);
    }

    @Test
    void xw11_twoLocations() throws Exception {
        holds("XW11", 1);
    }

    /**
     * A fixed sample of generated programs (resource {@code lean/excl-sample.txt}: a slice of each set of the driver,
     * the indices of the i-th set raised by i million, from 0) gives exactly the explorer's graphs, each once.
     */
    @Test
    void sampleOfGeneratedPrograms_equalsTheExplorer() throws Exception {
        List<LeanProgramComparison.Case> cases = LeanProgramComparison.read(
                Path.of(ExclusiveWitnessTest.class.getResource("/lean/excl-sample.txt").toURI()));
        assertEquals(518, cases.size(), "programs in the sample");
        List<String> bad = new ArrayList<>();
        for (LeanProgramComparison.Case c : cases) {
            assertTrue(!c.exhausted(), c.id());
            String d = LeanProgramComparison.compare(c);
            if (d != null) {
                bad.add(c.id() + " " + c.program() + ": " + d);
            }
        }
        assertEquals(List.of(), bad);
    }
}
