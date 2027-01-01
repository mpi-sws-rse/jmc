package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.c;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.model;
import static org.mpi_sws.jmc.strategies.must.S2Support.n;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;

/** Tests 20 to 23: the state. The oracles of the random lists use no solver; their proofs are in S2-TESTS.md. */
@ExtendWith(S2Support.Clean.class)
class S2StateTest {

    private static final int LISTS = 500;

    private final SymInt x = v("x");
    private final SymInt y = v("y");
    private PathSolver p;

    @BeforeEach
    void open() {
        p = new PathSolver();
    }

    @AfterEach
    void close() {
        p.close();
    }

    @Test
    void t20_resetAndStepsByHand() {
        SymBool[] k = {x.ge(0), x.le(5), x.ne(0), x.eq(y.plus(5))};
        for (int i = 0; i < k.length; i++) {
            p.assertBranch(k[i], true);
            Answer atLeastOne = i < 3 ? SAT : UNSAT;
            assertEquals(atLeastOne, p.sat(y.ge(1)), "step " + i);
            assertEquals(SAT, p.sat(y.eq(0)), "step " + i);
            try (PathSolver s = p.newContext(TRUE, list(Arrays.copyOf(k, i + 1)))) {
                assertEquals(atLeastOne, s.sat(y.ge(1)), "reset " + i);
                assertEquals(SAT, s.sat(y.eq(0)), "reset " + i);
            }
        }
        assertEquals(UNSAT, p.sat(y.lt(-4)));
        assertEquals(SAT, p.sat(y.eq(-4)));
    }

    @Test
    void t21_resetReplaces() {
        p.reset(TRUE, list(x.gt(0)));
        assertEquals(SAT, p.sat(x.eq(1)));
        p.reset(TRUE, list(x.lt(0)));
        assertEquals(UNSAT, p.sat(x.eq(1)));
        assertEquals(SAT, p.sat(x.eq(-1)));
        p.reset(TRUE, List.of());
        assertEquals(SAT, p.sat(x.eq(1)));
        assertEquals(SAT, p.sat(x.eq(-1)));

        p.reset(x.gt(0), List.of());
        assertEquals(UNSAT, p.sat(x.lt(0)));
        p.assertBranch(y.gt(x), true);
        assertEquals(UNSAT, p.sat(x.lt(0)));
        assertEquals(UNSAT, p.sat(y.lt(2)));
        assertEquals(SAT, p.sat(y.eq(2)));
        // also levels are replaced
        p.push();
        p.reset(x.gt(0), List.of());
        assertThrows(IllegalStateException.class, p::pop);
        assertEquals(UNSAT, p.sat(x.lt(0)));

        for (int i = 0; i < 100; i++) {
            p.reset(TRUE, List.of(c(x.gt(0), i % 2 == 0)));
            assertEquals(i % 2 == 0 ? SAT : UNSAT, p.sat(x.gt(0)), "reset " + i);
        }
    }

    /** The caller may change its list afterwards. */
    @Test
    void t21b_theListIsCopied() {
        List<MpLabel.Constraint> l = new ArrayList<>(list(x.gt(0)));
        p.reset(TRUE, l);
        l.set(0, c(x.lt(0), true));
        assertEquals(UNSAT, p.sat(x.lt(0)));
        l.clear();
        assertEquals(UNSAT, p.sat(x.lt(0)));
    }

    @Test
    void t22_questionsLeaveNoTrace() {
        p.reset(x.gt(0), List.of());
        for (int i = 0; i < 2; i++) {
            assertEquals(SAT, p.sat(x.eq(1)));
            assertEquals(SAT, p.sat(x.eq(2)));
            assertEquals(UNSAT, p.sat(x.lt(0)));
            assertEquals(big(3), model(p, List.of(x.gt(0)), x.eq(3)).get("x"));
        }
        assertEquals(SAT, p.sat(x.eq(4)));
        p.push();
        p.assertBranch(x.lt(9), true);
        assertEquals(UNSAT, p.sat(x.eq(9)));
        p.push();
        p.assertBranch(x.eq(1), true);
        assertEquals(UNSAT, p.sat(x.eq(2)));
        p.pop();
        assertEquals(SAT, p.sat(x.eq(2)));
        assertEquals(UNSAT, p.sat(x.eq(9)));
        p.pop();
        assertEquals(SAT, p.sat(x.eq(9)));
        // conditions that were never asserted in the solver
        p.push();
        p.assertBranch(x.eq(1), true);
        p.push();
        p.pop();
        p.pop();
        assertEquals(SAT, p.sat(x.eq(2)));
        assertThrows(IllegalStateException.class, p::pop);
        assertEquals(UNSAT, p.sat(x.lt(0)));
        assertEquals(SAT, p.sat(x.eq(1)));
    }

    // ---- random lists

    /** The answers for the prefixes of a list; {@code null} where the oracle does not decide. */
    private void compare(int seed, List<SymBool> conditions, List<Answer> expected) {
        Random r = new Random(31L * seed);
        List<MpLabel.Constraint> pairs = new ArrayList<>();
        for (SymBool f : conditions) {
            boolean taken = r.nextBoolean();
            pairs.add(c(taken ? f : f.not(), taken));
        }
        Answer last = expected.get(expected.size() - 1);
        String text = "seed " + seed + " " + conditions;
        p.reset(TRUE, pairs);
        assertEquals(last, p.sat(), text);
        if (last == SAT) {
            model(p, conditions, TRUE);
        }
        p.reset(TRUE, List.of());
        int levels = 0;
        for (int i = 0; i < pairs.size(); i++) {
            if (r.nextInt(3) == 0) {
                p.push();
                levels++;
            }
            p.assertBranch(pairs.get(i).formula(), pairs.get(i).taken());
            if (expected.get(i) != null) {
                assertEquals(expected.get(i), p.sat(), "prefix " + i + " of " + text);
            }
        }
        for (; levels > 0; levels--) {
            p.pop();
        }
        // The rest is a prefix again, or empty.
        List<MpLabel.Constraint> shuffled = new ArrayList<>(pairs);
        Collections.shuffle(shuffled, r);
        try (PathSolver s = p.newContext(TRUE, shuffled)) {
            assertEquals(last, s.sat(), "shuffled " + text);
        }
    }

    private static void balanced(String family, int satisfiable) {
        System.out.println("FAMILY " + family + ": " + satisfiable + " of " + LISTS + " satisfiable");
        assertTrue(satisfiable >= LISTS * 15 / 100 && satisfiable <= LISTS * 85 / 100,
                family + " is badly generated: " + satisfiable);
    }

    private static SymBool relation(int op, SymInt a, SymInt b) {
        return switch (op) {
            case 0 -> a.eq(b);
            case 1 -> a.ne(b);
            case 2 -> a.lt(b);
            default -> a.le(b);
        };
    }

    private static boolean related(int op, int a, int b) {
        return switch (op) {
            case 0 -> a == b;
            case 1 -> a != b;
            case 2 -> a < b;
            default -> a <= b;
        };
    }

    private record Atom(SymBool formula, Predicate<int[]> meaning) {
        static Atom random(Random r) {
            int a = r.nextInt(7) - 3;
            int b = r.nextInt(7) - 3;
            int d = r.nextInt(7) - 3;
            int e = r.nextInt(13) - 6;
            int op = r.nextInt(4);
            SymInt sum = v("x").times(a).plus(v("y").times(b)).plus(v("z").times(d)).plus(e);
            return new Atom(relation(op, sum, SymInt.of(0)),
                    q -> related(op, a * q[0] + b * q[1] + d * q[2] + e, 0));
        }

        static Atom combined(Random r) {
            Atom a = random(r);
            Atom b = random(r);
            return switch (r.nextInt(5)) {
                case 0 -> new Atom(a.formula.and(b.formula), a.meaning.and(b.meaning));
                case 1 -> new Atom(a.formula.or(b.formula), a.meaning.or(b.meaning));
                case 2 -> new Atom(a.formula.not(), a.meaning.negate());
                case 3 -> new Atom(a.formula.and(b.formula).not(), a.meaning.and(b.meaning).negate());
                default -> a;
            };
        }
    }

    /** R1: the bounds of the box are members of the list, so the 64 points decide it. */
    @Test
    void t23a_randomListsInABox() {
        int satisfiable = 0;
        for (int seed = 0; seed < LISTS; seed++) {
            Random r = new Random(seed);
            List<SymBool> conditions = new ArrayList<>();
            List<Answer> expected = new ArrayList<>(Collections.nCopies(5, null));
            for (String name : List.of("x", "y", "z")) {
                conditions.add(v(name).ge(0));
                conditions.add(v(name).le(3));
            }
            expected.add(SAT);
            List<Atom> atoms = new ArrayList<>();
            for (int i = 1 + r.nextInt(6); i > 0; i--) {
                Atom a = Atom.combined(r);
                atoms.add(a);
                conditions.add(a.formula);
                boolean some = false;
                for (int q = 0; q < 64; q++) {
                    int[] point = {q & 3, q >> 2 & 3, q >> 4};
                    some |= atoms.stream().allMatch(t -> t.meaning.test(point));
                }
                expected.add(some ? SAT : UNSAT);
            }
            compare(seed, conditions, expected);
            satisfiable += expected.get(expected.size() - 1) == SAT ? 1 : 0;
        }
        balanced("box", satisfiable);
    }

    /** R2: satisfiable iff the graph of the differences has no negative cycle. No bounds are asserted. */
    @Test
    void t23b_randomDifferences() {
        assertDifference(UNSAT, 1);
        assertDifference(SAT, 2);
        int satisfiable = 0;
        for (int seed = 0; seed < LISTS; seed++) {
            Random r = new Random(1000 + seed);
            long[][] d = new long[6][6];
            for (long[] row : d) {
                Arrays.fill(row, Long.MAX_VALUE / 4);
            }
            List<SymBool> conditions = new ArrayList<>();
            List<Answer> expected = new ArrayList<>();
            for (int i = 3 + r.nextInt(9); i > 0; i--) {
                int a = r.nextInt(6);
                int b = (a + 1 + r.nextInt(5)) % 6;
                int bound = r.nextInt(9) - 4;
                int op = r.nextInt(6);
                // node 0 is the number 0
                SymInt left = b == 0 ? v("x" + a) : a == 0 ? v("x" + b).negate() : v("x" + a).minus(v("x" + b));
                if (op == 0) {
                    conditions.add(left.eq(bound));
                    d[a][b] = Math.min(d[a][b], bound);
                    d[b][a] = Math.min(d[b][a], -bound);
                } else {
                    conditions.add(op == 1 ? left.lt(bound) : left.le(bound));
                    d[a][b] = Math.min(d[a][b], op == 1 ? bound - 1 : bound);
                }
                expected.add(negativeCycle(d) ? UNSAT : SAT);
            }
            compare(seed, conditions, expected);
            satisfiable += expected.get(expected.size() - 1) == SAT ? 1 : 0;
        }
        balanced("differences", satisfiable);
    }

    private void assertDifference(Answer expected, int last) {
        SymInt z = v("z");
        p.reset(TRUE, list(x.minus(y).le(-1), y.minus(z).le(-1), z.minus(x).le(last)));
        assertEquals(expected, p.sat());
    }

    /** Bellman and Ford, from a source with an edge of weight 0 to each node. */
    private static boolean negativeCycle(long[][] d) {
        long[] distance = new long[d.length];
        boolean changed = true;
        for (int round = 0; round <= d.length && changed; round++) {
            changed = false;
            for (int a = 0; a < d.length; a++) {
                for (int b = 0; b < d.length; b++) {
                    if (distance[b] + d[a][b] < distance[a]) {
                        distance[a] = distance[b] + d[a][b];
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    /** R3: one variable, numbers beyond 64 bits; the solutions are an interval. */
    @Test
    void t23c_randomIntervalsWithLargeNumbers() {
        int[] shifts = {0, 31, 32, 63, 64, 100};
        int satisfiable = 0;
        for (int seed = 0; seed < LISTS; seed++) {
            Random r = new Random(2000 + seed);
            // The bounds lie near one point, so that both answers occur.
            BigInteger near = new BigInteger(20 + r.nextInt(8), r);
            BigInteger low = null;
            BigInteger high = null;
            boolean empty = false;
            List<SymBool> conditions = new ArrayList<>();
            List<Answer> expected = new ArrayList<>();
            for (int i = 1 + r.nextInt(4); i > 0; i--) {
                BigInteger a = big(1 + r.nextInt(9)).shiftLeft(shifts[r.nextInt(shifts.length)]);
                a = r.nextBoolean() ? a : a.negate();
                BigInteger b = a.multiply(near.add(big(r.nextInt(7) - 3)));
                b = r.nextInt(3) == 0 ? b.add(big(r.nextInt(3) - 1)) : b;
                int op = r.nextInt(4);
                SymInt term = x.times(a);
                BigInteger[] q = b.divideAndRemainder(a);
                boolean exact = q[1].signum() == 0;
                if (op == 0) {
                    conditions.add(term.eq(n(b)));
                    empty |= !exact;
                    low = low == null ? q[0] : low.max(q[0]);
                    high = high == null ? q[0] : high.min(q[0]);
                } else {
                    // a*x <= bound
                    BigInteger bound = op == 1 ? b.subtract(BigInteger.ONE) : b;
                    conditions.add(op == 1 ? term.lt(n(b)) : term.le(n(b)));
                    if (a.signum() > 0) {
                        BigInteger most = floor(bound, a);
                        high = high == null ? most : high.min(most);
                    } else {
                        BigInteger least = floor(bound, a.negate()).negate();
                        low = low == null ? least : low.max(least);
                    }
                }
                empty |= low != null && high != null && low.compareTo(high) > 0;
                expected.add(empty ? UNSAT : SAT);
            }
            compare(seed, conditions, expected);
            if (!empty) {
                Map<String, BigInteger> m = model(p, List.of(), S2Support.all(conditions));
                assertTrue(low == null || m.get("x").compareTo(low) >= 0);
                assertTrue(high == null || m.get("x").compareTo(high) <= 0);
                satisfiable++;
            }
        }
        balanced("intervals", satisfiable);
    }

    /** For a positive divisor. */
    private static BigInteger floor(BigInteger a, BigInteger b) {
        BigInteger[] q = a.divideAndRemainder(b);
        return q[1].signum() < 0 ? q[0].subtract(BigInteger.ONE) : q[0];
    }
}
