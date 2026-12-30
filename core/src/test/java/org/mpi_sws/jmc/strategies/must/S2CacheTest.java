package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.c;
import static org.mpi_sws.jmc.strategies.must.S2Support.holds;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.n;
import static org.mpi_sws.jmc.strategies.must.S2Support.p2;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Round 3, tests 56 and 57: the table of formulas in a Z3 context. A wrong hit gives the formula of another term. The
 * kept conditions fix x, y and z, so the evaluator decides every question. All terms are built anew at each use.
 */
@ExtendWith(S2Support.Clean.class)
class S2CacheTest {

    /** Constants that agree with one another in their low bits, as doubles, or but for the sign. */
    private static final List<BigInteger> NUMBERS = List.of(big(0), big(1), big(-1), big(2), big(1L << 31),
            big(1L << 32), p2(32).add(big(1)), p2(53), p2(53).add(big(1)), big(Long.MAX_VALUE), big(Long.MIN_VALUE),
            p2(63), p2(64), p2(64).add(big(1)), p2(64).negate(), p2(128), p2(128).add(p2(64)));

    private static final List<String> NAMES = List.of("x", "y", "z");

    /** An operation of the terms or conditions, with the numbers of its operands. */
    private static SymInt term(Random r, int depth) {
        int what = r.nextInt(depth == 0 ? 3 : 8);
        return switch (what) {
            case 0, 1 -> v(NAMES.get(r.nextInt(3)));
            case 2 -> n(new BigInteger(NUMBERS.get(r.nextInt(NUMBERS.size())).toByteArray()));
            case 3 -> term(r, depth - 1).negate();
            case 4 -> term(r, depth - 1).times(NUMBERS.get(r.nextInt(NUMBERS.size())));
            case 5 -> term(r, depth - 1).plus(term(r, depth - 1));
            default -> term(r, depth - 1).minus(term(r, depth - 1));
        };
    }

    private static SymBool condition(Random r, int depth) {
        int what = r.nextInt(depth == 0 ? 7 : 12);
        return switch (what) {
            case 0 -> SymBool.of(r.nextBoolean());
            case 1, 2 -> term(r, 2).eq(term(r, 2));
            case 3, 4 -> term(r, 2).lt(term(r, 2));
            case 5, 6 -> term(r, 2).le(term(r, 2));
            case 7, 8 -> condition(r, depth - 1).not();
            case 9, 10 -> condition(r, depth - 1).and(condition(r, depth - 1));
            default -> condition(r, depth - 1).or(condition(r, depth - 1));
        };
    }

    private static BigInteger number(Random r) {
        return r.nextInt(3) == 0 ? NUMBERS.get(r.nextInt(NUMBERS.size())) : big(r.nextInt(9) - 4);
    }

    /** x, y and z have these values, each fixed in one of several ways. */
    private static List<SymBool> fixed(Random r, Map<String, BigInteger> values) {
        List<SymBool> kept = new ArrayList<>();
        values.forEach((name, value) -> {
            switch (r.nextInt(3)) {
                case 0 -> kept.add(v(name).eq(n(value)));
                case 1 -> kept.add(v(name).le(n(value)).and(n(value).le(v(name))));
                default -> {
                    kept.add(v(name).lt(n(value.add(big(1)))));
                    kept.add(v(name).lt(n(value)).not());
                }
            }
        });
        return kept;
    }

    private static SymInt value(SymInt t, Map<String, BigInteger> values, BigInteger[] result) {
        // t = u with a new variable u has one solution: read by the evaluator from comparisons
        BigInteger low = p2(400).negate();
        BigInteger high = p2(400);
        while (low.compareTo(high) < 0) {
            BigInteger middle = low.add(high).shiftRight(1);
            if (holds(t.le(n(middle)), values)) {
                high = middle;
            } else {
                low = middle.add(big(1));
            }
        }
        result[0] = low;
        return t;
    }

    /**
     * Random terms against the evaluator, over resets, levels, two contexts and replacements of the Z3 context.
     *
     * @return the numbers of questions, of replacements and of answers SAT
     */
    static int[] compare(PathSolver first, long seed, int questions) {
        Random r = new Random(seed);
        PathSolver[] p = {first, first.newContext(TRUE, List.of())};
        List<Map<String, BigInteger>> values = new ArrayList<>(List.of(Map.of(), Map.of()));
        List<ArrayDeque<Object>> levels = List.of(new ArrayDeque<>(), new ArrayDeque<>());
        int[] count = new int[3];
        // Terms are taken from a pool of seeds, so most of them come again.
        while (count[0] < questions) {
            int k = r.nextInt(2);
            if (values.get(k).isEmpty() || r.nextInt(20) == 0) {
                Map<String, BigInteger> next = new TreeMap<>();
                NAMES.forEach(name -> next.put(name, number(r)));
                values.set(k, next);
                p[k].reset(TRUE, list(fixed(r, next).toArray(new SymBool[0])));
                levels.get(k).clear();
            }
            if (r.nextInt(8) == 0) {
                if (levels.get(k).isEmpty() || r.nextBoolean()) {
                    p[k].push();
                    levels.get(k).push(k);
                    SymBool f = condition(new Random(r.nextInt(4_000)), 2);
                    p[k].assertBranch(f, holds(f, values.get(k)));
                } else {
                    p[k].pop();
                    levels.get(k).pop();
                }
            }
            if (r.nextInt(400) == 0) {
                p[k].injectUnknown(0);
                assertEquals(UNKNOWN, p[k].sat());
                count[1]++;
            }
            if (r.nextInt(6) == 0) {
                BigInteger[] result = new BigInteger[1];
                SymInt t = value(term(new Random(r.nextInt(4_000)), 3), values.get(k), result);
                PathSolver.Solution s = p[k].model(v("u").eq(t));
                assertEquals(SAT, s.answer(), () -> t + " " + p[k].unknownReason());
                assertEquals(result[0], s.values().get("u"), () -> "WRONG value of " + t + " in " + values.get(k));
                count[2]++;
            } else {
                SymBool f = condition(new Random(r.nextInt(20_000)), 2);
                PathSolver.Answer expected = holds(f, values.get(k)) ? SAT : UNSAT;
                assertEquals(expected, p[k].sat(f), () -> "WRONG for " + f + " in " + values.get(k) + " "
                        + p[k].unknownReason());
                count[2] += expected == SAT ? 1 : 0;
            }
            count[0]++;
        }
        p[1].close();
        return count;
    }

    /** 200,000 questions in four solvers. */
    @Test
    void t56a_theTableAgainstTheEvaluator() {
        int[] sum = new int[3];
        for (int seed = 0; seed < 4; seed++) {
            try (PathSolver p = new PathSolver()) {
                int[] count = compare(p, seed, 50_000);
                for (int i = 0; i < 3; i++) {
                    sum[i] += count[i];
                }
            }
        }
        System.out.println("TABLE questions " + sum[0] + ", replacements " + sum[1] + ", SAT " + sum[2]);
        assertTrue(sum[0] >= 200_000 && sum[1] > 200 && sum[2] > 50_000 && sum[2] < 150_000 + sum[0] / 6);
    }

    /** All pairs of look-alikes, in both orders of first use, each after the other is in the table. */
    @Test
    void t56b_lookAlikes() {
        List<List<SymInt>> groups = new ArrayList<>();
        for (int order = 0; order < 2; order++) {
            SymInt x = v("x");
            SymInt y = v("y");
            SymInt z = v("z");
            List<SymInt> t = new ArrayList<>(List.of(x.minus(y), y.minus(x), x.plus(y), x.minus(y.negate()),
                    x.negate().minus(y), y.negate().minus(x), x.minus(y).minus(z), x.minus(y.minus(z)),
                    x.plus(y).minus(z), x.plus(y.minus(z)), x.minus(y.plus(z)), x.minus(y).plus(z), x.negate(),
                    x.times(-1), x.times(1), x.times(0), x.times(2), x.plus(2), x.plus(x), x.minus(x), x.minus(2),
                    n(big(2)).minus(x), x.negate().negate(), n(big(0)).minus(x), x.plus(0), x.times(2).times(2),
                    x.times(4), x.plus(y).times(2), x.plus(y.times(2)), x.times(2).plus(y), x, y));
            for (BigInteger k : NUMBERS) {
                t.addAll(List.of(n(k).plus(x), x.times(k), x.minus(n(k)), n(k).minus(x)));
            }
            if (order == 1) {
                java.util.Collections.reverse(t);
            }
            groups.add(t);
        }
        Map<String, BigInteger> at = Map.of("x", big(3), "y", big(5), "z", big(11));
        int questions = 0;
        for (List<SymInt> t : groups) {
            try (PathSolver p = new PathSolver()) {
                p.reset(v("x").eq(3), list(v("y").eq(5), v("z").eq(11)));
                for (SymInt a : t) {
                    for (SymInt b : t) {
                        for (SymBool f : List.of(a.eq(b), a.lt(b), a.le(b))) {
                            assertEquals(holds(f, at) ? SAT : UNSAT, p.sat(f), f.toString());
                            questions++;
                        }
                    }
                }
            }
        }
        System.out.println("LOOK-ALIKES " + questions);
    }

    /** As t56b for the connectives: order of the operands, nesting, constants. */
    @Test
    void t56c_conditionsThatLookAlike() {
        SymInt x = v("x");
        SymInt y = v("y");
        SymBool a = x.gt(0);
        SymBool b = y.gt(0);
        SymBool c = v("z").gt(0);
        List<SymBool> all = new ArrayList<>(List.of(a.not().or(b), b.not().or(a), a.and(b).or(c), a.and(b.or(c)),
                a.or(b).and(c), a.or(b.and(c)), a.and(b.not()), a.not().and(b), a.and(b).not(), a.not().and(b.not()),
                a.not().or(b.not()), a.or(b).not(), a, a.not(), a.not().not(), a.and(a), a.or(a), a.and(TRUE),
                a.or(TRUE), a.and(SymBool.of(false)), a.or(SymBool.of(false)), TRUE.and(a), TRUE, SymBool.of(false),
                x.lt(y), y.lt(x), x.le(y), y.le(x), x.eq(y), x.lt(x), x.le(x), x.eq(1), x.eq(0), x.lt(1),
                x.le(1), n(big(1)).lt(x), n(big(1)).le(x)));
        try (PathSolver p = new PathSolver()) {
            for (int round = 0; round < 2; round++) {
                for (int q = 0; q < 27; q++) {
                    Map<String, BigInteger> at = Map.of("x", big(q % 3 - 1), "y", big(q / 3 % 3 - 1), "z",
                            big(q / 9 - 1));
                    p.reset(TRUE, list(fixed(new Random(q), at).toArray(new SymBool[0])));
                    for (SymBool f : all) {
                        assertEquals(holds(f, at) ? SAT : UNSAT, p.sat(f), f + " in " + at);
                        assertEquals(holds(f, at) ? UNSAT : SAT, p.sat(f.not()), f + " in " + at);
                    }
                }
                java.util.Collections.reverse(all);
                p.injectUnknown(0);
                assertEquals(UNKNOWN, p.sat());
            }
        }
    }

    /** Names are compared by equals. No name is taken for a number, for the made-up name v0, or for a truth value. */
    @Test
    void t56d_names() {
        List<String> names = List.of("1", "0", "-1", "v0", "v1", "v2", "x", "X", "x ", " x", "true", "false",
                "CONSTANT", "null", "9223372036854775808", "(x + 1)");
        for (boolean reversed : new boolean[] {false, true}) {
            List<String> order = new ArrayList<>(names);
            if (reversed) {
                java.util.Collections.reverse(order);
            }
            try (PathSolver p = new PathSolver()) {
                PathSolver other = p.newContext(TRUE, List.of());
                for (String a : order) {
                    // the same name, made twice, also with another String object
                    assertEquals(UNSAT, p.sat(v(a).ne(v(new String(a.toCharArray())))), a);
                    assertEquals(UNSAT, p.sat(v(a).minus(v(a)).ne(0)), a);
                    for (String b : order) {
                        if (!a.equals(b)) {
                            assertEquals(SAT, p.sat(v(a).eq(3).and(v(b).eq(4))), a + "|" + b);
                        }
                    }
                    for (BigInteger k : List.of(big(1), big(0), big(-1), p2(63))) {
                        assertEquals(SAT, p.sat(v(a).ne(n(k))), a);
                        assertEquals(SAT, p.sat(v(a).eq(n(k))), a);
                    }
                }
                // One Z3 variable serves both contexts, but not what is kept of it.
                p.reset(v("x").eq(1), List.of());
                other.reset(v("x").eq(2), List.of());
                assertEquals(UNSAT, p.sat(v("x").eq(2)));
                assertEquals(SAT, other.sat(v("x").eq(2)));
                assertEquals(UNSAT, other.sat(v("x").eq(1)));
            }
        }
    }

    /** One term object, used across push, pop, reset and replacements, with others between. */
    @Test
    void t56e_oneTermForALongTime() {
        SymInt t = v("x").minus(v("y").times(p2(64)));
        SymBool f = t.eq(7);
        try (PathSolver p = new PathSolver()) {
            for (int i = 0; i < 300; i++) {
                p.reset(v("y" + (i % 7 == 0 ? "" : "y")).eq(i), i % 2 == 0 ? List.of() : List.of(c(f, true)));
                p.push();
                p.assertBranch(v("a" + i).eq(t), true);
                p.assertBranch(f, i % 3 != 0);
                boolean possible = i % 2 == 0 || i % 3 != 0;
                assertEquals(possible ? SAT : UNSAT, p.sat(), "" + i);
                assertEquals(possible && i % 3 != 0 ? SAT : UNSAT, p.sat(v("a" + i).eq(7)), "" + i);
                if (i % 5 == 0) {
                    p.injectUnknown(0);
                    assertEquals(UNKNOWN, p.sat(f));
                    assertEquals(possible && i % 3 != 0 ? SAT : UNSAT, p.sat(f), "" + i);
                }
                p.pop();
                assertEquals(SAT, p.sat(f), "" + i);
                assertEquals(i % 2 == 0 ? SAT : UNSAT, p.sat(f.not()), "" + i);
            }
        }
    }

    /** Names of a condition, by the text of the evaluator's own walk: the variables that it needs. */
    private static void names(SymInt t, TreeSet<String> out) {
        switch (t.kind()) {
            case CONSTANT -> {}
            case VARIABLE -> out.add(t.name());
            case NEGATION, MULTIPLE -> names(t.left(), out);
            default -> {
                names(t.left(), out);
                names(t.right(), out);
            }
        }
    }

    private static void names(SymBool f, TreeSet<String> out) {
        switch (f.kind()) {
            case CONSTANT -> {}
            case NOT -> names(f.left(), out);
            case AND, OR -> {
                names(f.left(), out);
                names(f.right(), out);
            }
            default -> {
                names(f.leftTerm(), out);
                names(f.rightTerm(), out);
            }
        }
    }

    /** A condition over m0 to m9 that holds for m_i = i, so that every list has a solution. */
    private static SymBool planted(Random r) {
        int a = r.nextInt(10);
        int b = r.nextInt(10);
        int k = r.nextInt(5) - 2;
        SymInt t = v("m" + a).plus(v("m" + b).times(k));
        int at = a + b * k;
        return switch (r.nextInt(4)) {
            case 0 -> t.eq(at);
            case 1 -> t.lt(at + r.nextInt(3) + 1);
            case 2 -> t.ge(at - r.nextInt(3));
            default -> t.eq(at + 1).not().and(v("m" + a).le(a).or(v("m" + b).le(b)));
        };
    }

    /** After every step a model gives exactly the variables that occur now, and satisfies the full list. */
    @Test
    void t57_modelsOfTheCurrentList() {
        int models = 0;
        try (PathSolver p = new PathSolver()) {
            for (int seed = 0; seed < 60; seed++) {
                Random r = new Random(seed);
                List<SymBool> kept = new ArrayList<>();
                ArrayDeque<Integer> marks = new ArrayDeque<>();
                p.reset(TRUE, List.of());
                for (int i = 0; i < 40; i++) {
                    int what = r.nextInt(10);
                    if (what < 5) {
                        SymBool f = planted(r);
                        boolean taken = r.nextBoolean();
                        p.assertBranch(taken ? f : f.not(), taken);
                        kept.add(f);
                    } else if (what < 7) {
                        p.push();
                        marks.push(kept.size());
                    } else if (what < 9 && !marks.isEmpty()) {
                        p.pop();
                        kept.subList(marks.pop(), kept.size()).clear();
                    } else if (what == 9) {
                        List<MpLabel.Constraint> next = new ArrayList<>();
                        kept.clear();
                        marks.clear();
                        for (int j = r.nextInt(4); j > 0; j--) {
                            SymBool f = planted(r);
                            next.add(c(f, true));
                            kept.add(f);
                        }
                        p.reset(TRUE, next);
                    }
                    if (r.nextInt(30) == 0) {
                        p.injectUnknown(0);
                        assertEquals(UNKNOWN, p.sat());
                    }
                    SymBool f = r.nextBoolean() ? TRUE : planted(r);
                    TreeSet<String> names = new TreeSet<>();
                    kept.forEach(k -> names(k, names));
                    names(f, names);
                    assertEquals(names, S2Support.model(p, kept, f).keySet(), "seed " + seed + " step " + i);
                    models++;
                }
            }
        }
        System.out.println("MODELS " + models);
    }

    /** In a JVM of its own, since a wrong hit can also end the JVM. */
    static final class Differential {
        private Differential() {}

        /**
         * Prints OK if no answer was wrong.
         *
         * @param args first seed, number of seeds, questions of each
         */
        public static void main(String[] args) {
            int[] sum = new int[3];
            for (int s = 0; s < Integer.parseInt(args[1]); s++) {
                try (PathSolver p = new PathSolver()) {
                    int[] count = compare(p, Integer.parseInt(args[0]) + s, Integer.parseInt(args[2]));
                    for (int i = 0; i < 3; i++) {
                        sum[i] += count[i];
                    }
                }
            }
            System.out.println("TABLE questions " + sum[0] + ", replacements " + sum[1] + ", SAT " + sum[2]
                    + S2Support.natives() + "\nOK");
        }
    }
}
