package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.model;
import static org.mpi_sws.jmc.strategies.must.S2Support.n;
import static org.mpi_sws.jmc.strategies.must.S2Support.only;
import static org.mpi_sws.jmc.strategies.must.S2Support.p2;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Tests 37 to 44: deep, shared, huge and equal terms, names, models. */
@ExtendWith(S2Support.Clean.class)
class S2TermTest {

    private static final int DEEP = 100_000;

    private final SymInt x = v("x");
    private final SymInt y = v("y");

    /** The deep terms, each in a JVM of its own, which an overflow in native code would end. */
    static final class Deep {
        private Deep() {}

        /**
         * Checks one shape.
         *
         * @param args the shape and the size
         */
        public static void main(String[] args) {
            int size = Integer.parseInt(args[1]);
            SymInt x = v("x");
            SymInt t = x;
            try (PathSolver p = new PathSolver(600_000)) {
                long[] asked = new long[1];
                p.beforeQuery(() -> asked[0] = System.nanoTime());
                long begin = System.nanoTime();
                switch (args[0]) {
                    case "left" -> {
                        for (int i = 0; i < size; i++) {
                            t = t.plus(1);
                        }
                        only(p, t.eq(0), "x", -size);
                    }
                    case "right" -> {
                        for (int i = 0; i < size; i++) {
                            t = SymInt.of(1).plus(t);
                        }
                        only(p, t.eq(0), "x", -size);
                    }
                    case "negations" -> {
                        for (int i = 0; i < size; i++) {
                            t = t.negate();
                        }
                        only(p, t.eq(7), "x", size % 2 == 0 ? 7 : -7);
                    }
                    case "differences" -> {
                        for (int i = 0; i < size; i++) {
                            t = t.minus(1);
                        }
                        only(p, t.eq(0), "x", size);
                    }
                    case "not" -> {
                        SymBool f = x.gt(0);
                        for (int i = 0; i < size; i++) {
                            f = f.not();
                        }
                        // an even number of negations
                        assertEquals(size % 2 == 0 ? SAT : UNSAT, p.sat(f.and(x.eq(1))));
                        assertEquals(size % 2 == 0 ? UNSAT : SAT, p.sat(f.and(x.eq(0))));
                        assertEquals(size % 2 == 0 ? UNSAT : SAT, p.sat(f.not().and(x.eq(1))));
                    }
                    default -> {
                        SymBool f = x.ge(1).and(x.le(size + 1L));
                        for (int i = 1; i <= size; i++) {
                            f = args[0].equals("and-left") ? f.and(x.ne(i)) : x.ne(i).and(f);
                        }
                        only(p, f, "x", size + 1);
                    }
                }
                System.out.println("last question at " + (asked[0] - begin) / 1_000_000 + " ms, end at "
                        + (System.nanoTime() - begin) / 1_000_000 + " ms");
                p.beforeQuery(null);
                assertEquals(new Branches(SAT, UNSAT), p.branches(x.lt(x.plus(1))));
            }
            System.out.println("RIGHT");
        }
    }

    private static void deep(String shape, int size) throws Exception {
        S2Support.child(300, List.of(), Deep.class, shape, "" + size).ok("RIGHT");
    }

    @Test
    void t37a_deepSums() throws Exception {
        deep("left", DEEP);
        deep("right", DEEP);
    }

    @Test
    void t37b_deepNegationsAndDifferences() throws Exception {
        deep("negations", DEEP);
        deep("differences", DEEP);
    }

    @Test
    void t38a_deepNegatedConditions() throws Exception {
        deep("not", DEEP);
        deep("not", DEEP + 1);
    }

    @Test
    void t38b_deepConjunctions() throws Exception {
        deep("and-left", 5_000);
        deep("and-right", 5_000);
    }

    // ---- the translation alone

    /** Times translations in the solver thread, without a question, each in a new context: no formula is there yet. */
    static final class Translate {
        private Translate() {}

        private static Object shape(String shape, int size) {
            SymInt x = v("x");
            SymInt t = x;
            SymBool f = x.gt(0);
            for (int i = 0; i < size; i++) {
                switch (shape) {
                    case "chain" -> t = t.plus(1);
                    case "shared" -> t = t.plus(t);
                    case "conjunction" -> f = f.and(x.ne(i));
                    default -> f = i % 2 == 0 ? f.and(f) : f.or(f);
                }
            }
            return shape.equals("chain") || shape.equals("shared") ? t.eq(t) : f;
        }

        /** Milliseconds, the least of five. */
        private static double time(SolverService s, SymBool f) {
            double least = Double.MAX_VALUE;
            for (int i = 0; i < 5; i++) {
                s.call(() -> {
                    s.renew();
                    return 0;
                }, null);
                long begin = System.nanoTime();
                assertEquals(true, s.call(() -> s.newTranslation().of(f) != null, null));
                least = Math.min(least, (System.nanoTime() - begin) / 1e6);
            }
            return least;
        }

        /**
         * Compares two sizes.
         *
         * @param args the shape
         */
        public static void main(String[] args) {
            SolverService s = new SolverService(600_000, 5_000);
            SymBool f = (SymBool) shape(args[0], 20_000);
            time(s, f);
            double small = time(s, f);
            double large = time(s, (SymBool) shape(args[0], 160_000));
            System.out.printf("TRANSLATION %s: 20000 in %.1f ms, 160000 in %.1f ms, ratio %.1f%n", args[0], small,
                    large, large / small);
            // 8 for a linear translation, 64 for a quadratic one
            System.out.println(large < 24 * Math.max(small, 1) ? "LINEAR" : "NOT LINEAR");
        }
    }

    /** Each node once, for a chain, a conjunction and shared terms. Z3 is not asked. */
    @Test
    void t39b_theTranslationIsLinear() throws Exception {
        for (String shape : List.of("chain", "conjunction", "shared", "shared conditions")) {
            S2Support.child(120, List.of(), Translate.class, shape).ok("\nLINEAR");
        }
    }

    @Test
    void t39a_sharedTerms() {
        try (PathSolver p = new PathSolver()) {
            SymInt t = x;
            SymBool f = x.gt(0);
            SymBool g = x.gt(0);
            for (int i = 0; i < 40; i++) {
                t = t.plus(t);
                f = f.and(f);
                g = g.or(g);
            }
            only(p, t.eq(3298534883328L), "x", 3);
            assertEquals(UNSAT, p.sat(t.eq(p2(40).longValueExact() + 1)));
            assertEquals(new Branches(SAT, SAT), p.branches(f));
            assertEquals(new Branches(SAT, SAT), p.branches(g));
            p.reset(TRUE, list(x.gt(0), t.gt(0)));
            assertEquals(new Branches(SAT, UNSAT), p.branches(f));
            assertEquals(new Branches(SAT, UNSAT), p.branches(g));
            assertEquals(new Branches(UNSAT, SAT), p.branches(t.lt(t)));
            assertEquals(new Branches(SAT, UNSAT), p.branches(t.ge(p2(40).longValueExact())));
        }
    }

    /** As t39a with the coefficient 2^1000 and 2^4000; the times of the whole question are printed. */
    @Test
    void t39c_deepSharedTerms() {
        try (PathSolver p = new PathSolver()) {
            for (int depth : new int[] {1000, 4000}) {
                SymInt t = x;
                for (int i = 0; i < depth; i++) {
                    t = t.plus(t);
                }
                long begin = System.nanoTime();
                only(p, t.eq(n(p2(depth).multiply(big(3)))), "x", 3);
                System.out.println("SHARED " + depth + ": " + (System.nanoTime() - begin) / 1_000_000 + " ms");
                assertEquals(UNSAT, p.sat(t.eq(n(p2(depth).add(BigInteger.ONE)))));
            }
        }
    }

    @Test
    void t40_hugeConstants() {
        try (PathSolver p = new PathSolver()) {
            BigInteger huge = p2(100_000);
            only(p, x.eq(n(huge)), "x", huge);
            only(p, x.eq(n(huge.negate())), "x", huge.negate());
            only(p, x.times(huge).eq(n(huge)), "x", 1);
            assertEquals(UNSAT, p.sat(x.times(huge).eq(n(huge.add(BigInteger.ONE)))));
            only(p, x.times(huge.negate()).eq(n(huge)), "x", -1);
        }
    }

    @Test
    void t41_equalTermsBuiltTwice() {
        try (PathSolver p = new PathSolver()) {
            SymBool f = v(new String("x")).plus(1).lt(v(new String("y")));
            SymBool g = v(new String("x")).plus(1).lt(v(new String("y")));
            assertNotSame(f, g);
            assertEquals(f, g);
            p.assertBranch(f, true);
            assertEquals(new Branches(SAT, UNSAT), p.branches(g));
            p.reset(TRUE, List.of());
            assertEquals(new Branches(SAT, UNSAT), p.branches(x.plus(1).eq(SymInt.of(1).plus(x))));
            p.reset(g, List.of());
            assertEquals(new Branches(SAT, UNSAT), p.branches(f));
            assertEquals(SAT, p.sat(v("X").ne(x).and(v("x1").ne(x)).and(v("x1").ne(v("X")))));
        }
    }

    @Test
    void t42_unusualNames() {
        List<String> names = List.of("a b", "x|y", "\\", "true", "and", "+", "0", "x!0", "\u03c0", "k".repeat(10_000),
                "v0", "v1", "v2", " ", "\n", "\0", "x", "|x|", "\ud83d");
        try (PathSolver p = new PathSolver()) {
            SymBool f = TRUE;
            for (int i = 0; i < names.size(); i++) {
                assertEquals(big(5), model(p, List.of(), v(names.get(i)).eq(5)).get(names.get(i)));
                f = f.and(v(names.get(i)).eq(i));
                for (int j = 0; j < i; j++) {
                    assertEquals(SAT, p.sat(v(names.get(i)).ne(v(names.get(j)))), i + " " + j);
                }
            }
            Map<String, BigInteger> m = model(p, List.of(), f);
            assertEquals(names.size(), m.size());
            for (int i = 0; i < names.size(); i++) {
                assertEquals(big(i), m.get(names.get(i)));
            }
        }
    }

    @Test
    void t43_manyVariables() {
        List<MpLabel.Constraint> k = new ArrayList<>(list(v("x0").eq(0)));
        for (int i = 1; i <= 2000; i++) {
            k.addAll(list(v("x" + i).eq(v("x" + (i - 1)).plus(1))));
        }
        try (PathSolver p = new PathSolver()) {
            p.reset(TRUE, k);
            assertEquals(new Branches(SAT, UNSAT), p.branches(v("x2000").eq(2000)));
            assertEquals(big(2000), model(p, List.of(), TRUE).get("x2000"));
        }
    }

    @Test
    void t44_theFormOfAModel() {
        try (PathSolver p = new PathSolver()) {
            p.reset(v("old").eq(1), List.of());
            assertEquals(SAT, p.sat());
            p.reset(v("z").gt(0), List.of());
            PathSolver.Solution s = p.model(x.minus(x).eq(0).and(y.eq(1)));
            // as built: a value for every variable that occurs
            assertEquals(java.util.Set.of("x", "y", "z"), s.values().keySet());
            assertEquals(big(1), s.values().get("y"));
            assertTrue(s.values().get("z").signum() > 0);
            assertEquals(big(0), s.values().get("x"));
            org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                    () -> s.values().put("x", BigInteger.ONE));
            assertEquals(java.util.Set.of("z"), p.model(TRUE).values().keySet());
        }
    }
}
