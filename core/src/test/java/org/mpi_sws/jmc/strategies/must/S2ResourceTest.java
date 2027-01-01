package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.c;
import static org.mpi_sws.jmc.strategies.must.S2Support.residentMb;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** Tests 52 to 54: threads and memory. The limit of 200 MB is the tester's choice; the values are printed. */
@ExtendWith(S2Support.Clean.class)
class S2ResourceTest {

    private final SymInt x = v("x");

    /** The growth of the resident memory in MB between a fifth of the rounds and the end. */
    private static long growth(String what, int rounds, IntConsumer round) throws Exception {
        long at = 0;
        long begin = System.nanoTime();
        for (int i = 0; i < rounds; i++) {
            if (i == rounds / 5) {
                at = residentMb();
            }
            round.accept(i);
        }
        long end = residentMb();
        System.out.println("MEMORY " + what + ": " + at + " MB at " + rounds / 5 + ", " + end + " MB at " + rounds
                + ", " + (System.nanoTime() - begin) / 1_000_000 + " ms");
        return end - at;
    }

    @Test
    void t52_manySolvers() throws Exception {
        long growth = growth("open and close", 10_000, i -> {
            try (PathSolver p = new PathSolver()) {
                assertEquals(SAT, p.sat(x.gt(0)));
            }
            if (i % 500 == 0) {
                assertTrue(S2Support.solverThreads().size() <= 1);
            }
        });
        S2Support.awaitNoSolverThread();
        assertTrue(growth < 200, growth + " MB");
    }

    @Test
    void t53a_manyQuestions() throws Exception {
        try (PathSolver p = new PathSolver()) {
            p.reset(x.gt(0), List.of());
            long growth = growth("100000 of 20 questions", 100_000,
                    i -> assertEquals(i % 20 > 10 ? SAT : UNSAT, p.sat(x.eq(i % 20 - 10))));
            assertTrue(growth < 200, growth + " MB");
        }
    }

    private static List<MpLabel.Constraint> chain(String name) {
        List<MpLabel.Constraint> k = new ArrayList<>();
        for (int j = 1; j <= 20; j++) {
            k.add(c(v(name + j).gt(v(name + (j - 1))), j % 2 == 0));
        }
        return k;
    }

    @Test
    void t53b_manyResets() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long growth = growth("resets, same names", 10_000, i -> {
                p.reset(v("n0").eq(i % 7), chain("n"));
                assertEquals(SAT, p.sat(v("n1").le(i % 7)));
                assertEquals(UNSAT, p.sat(v("n1").gt(i % 7)));
            });
            assertTrue(growth < 200, growth + " MB");
        }
    }

    /** Measured only: new names and new constants in one context. */
    @Test
    void t53c_newNamesAndConstants() throws Exception {
        try (PathSolver p = new PathSolver()) {
            growth("resets, new names", 10_000, i -> {
                p.reset(TRUE, chain("n" + i + "_"));
                assertEquals(SAT, p.sat());
            });
        }
        try (PathSolver p = new PathSolver()) {
            growth("questions, new constants", 100_000, i -> assertEquals(SAT, p.sat(x.eq(i))));
        }
    }

    @Test
    void t54a_modelsAndFaults() throws Exception {
        try (PathSolver p = new PathSolver()) {
            p.reset(x.gt(0), List.of());
            long growth = growth("models", 1_000, i ->
                    assertEquals(big(i + 1), p.model(x.eq(i + 1)).values().get("x")));
            assertTrue(growth < 200, growth + " MB");
            growth = growth("faults", 1_000, i -> {
                p.injectUnknown(0);
                assertEquals(UNKNOWN, p.sat(x.eq(1)));
                assertEquals(UNSAT, p.sat(x.eq(0)));
            });
            assertTrue(growth < 200, growth + " MB");
        }
    }

    private static WeakReference<SymBool> resetWithNewTerm(PathSolver p) {
        SymBool f = v("w").plus(1).gt(0);
        p.reset(f, List.of());
        assertEquals(SAT, p.model(f).answer());
        return new WeakReference<>(f);
    }

    @Test
    void t54b_oldTermsAreNotKept() throws Exception {
        try (PathSolver p = new PathSolver()) {
            WeakReference<SymBool> old = resetWithNewTerm(p);
            p.reset(TRUE, List.of());
            p.sat();
            p.reset(TRUE, List.of());
            p.sat();
            for (int i = 0; i < 50 && old.get() != null; i++) {
                System.gc();
                Thread.sleep(20);
            }
            assertEquals(null, old.get());
        }
    }
}
