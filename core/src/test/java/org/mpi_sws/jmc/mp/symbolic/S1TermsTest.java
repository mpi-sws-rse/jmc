package org.mpi_sws.jmc.mp.symbolic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** Symbolic terms (DESIGN-P1, section 6): structural equality, folding of constants only, unbounded integers. */
class S1TermsTest {

    private static final BigInteger TWO = BigInteger.TWO;

    private static SymInt x() {
        return SymInt.variable(new String("x"));
    }

    private static SymInt y() {
        return SymInt.variable(new String("y"));
    }

    private static SymInt c(long n) {
        return SymInt.of(new BigInteger(Long.toString(n)));
    }

    /** One supplier for each way to build a term; each call builds everything anew. */
    private static List<Supplier<Object>> shapes() {
        return List.of(() -> c(0), () -> c(31), () -> SymInt.of(TWO.pow(32)), () -> SymInt.of(TWO.pow(200).negate()),
                () -> x(), () -> y(), () -> SymInt.variable("Aa"), () -> SymInt.variable("BB"),
                // names that look like the text of another term
                () -> SymInt.variable("31"), () -> SymInt.variable("(x + 1)"), () -> SymInt.variable("-(x)"),
                () -> x().plus(1), () -> c(1).plus(x()), () -> x().plus(y()), () -> y().plus(x()), () -> x().plus(0),
                () -> x().minus(1), () -> x().plus(-1), () -> c(1).minus(x()), () -> x().minus(y()),
                () -> y().minus(x()), () -> x().negate(), () -> x().negate().negate(), () -> c(0).minus(x()),
                () -> x().times(1), () -> x().times(0), () -> x().times(-1), () -> x().times(6),
                () -> x().times(3).times(2), () -> x().times(2).times(3), () -> x().plus(x()), () -> x().times(2),
                () -> x().plus(1).plus(y()), () -> x().plus(c(1).plus(y())), () -> x().minus(x()),
                () -> SymBool.of(true), () -> SymBool.of(false), () -> x().lt(y()), () -> y().lt(x()),
                () -> x().le(y()), () -> y().lt(x()).not(), () -> x().eq(y()), () -> y().eq(x()), () -> x().ne(y()),
                () -> x().eq(x()), () -> x().lt(x()), () -> x().lt(x().plus(1)), () -> x().lt(1), () -> x().le(0),
                () -> x().lt(y()).and(x().lt(1)), () -> x().lt(1).and(x().lt(y())), () -> x().lt(y()).or(x().lt(1)),
                () -> x().lt(y()).not().not(), () -> x().lt(1).and(SymBool.of(true)),
                () -> SymBool.of(true).and(x().lt(1)), () -> x().lt(1).or(SymBool.of(true)),
                () -> x().lt(1).and(SymBool.of(false)), () -> x().lt(1).and(x().lt(1)));
    }

    /** A1, A2: equal exactly if built in the same way; the hash and the text follow. */
    @Test
    void equality_isStructural() {
        List<Supplier<Object>> s = shapes();
        for (int i = 0; i < s.size(); i++) {
            for (int j = 0; j < s.size(); j++) {
                Object a = s.get(i).get();
                Object b = s.get(j).get();
                if (i == j) {
                    assertTrue(a.equals(b) && b.equals(a) && a.equals(a), "shape " + i + ": " + a);
                    assertEquals(a.hashCode(), b.hashCode(), "hash of " + a);
                    assertEquals(a.toString(), b.toString());
                } else {
                    assertFalse(a.equals(b), "shapes " + i + " and " + j + ": " + a + " / " + b);
                }
            }
        }
    }

    /** The forms that S1-API.md defines by another one, and the overloads. */
    @Test
    void definedForms_andOverloads() {
        assertEquals(y().lt(x()), x().gt(y()));
        assertEquals(y().le(x()), x().ge(y()));
        assertEquals(x().eq(y()).not(), x().ne(y()));
        assertEquals(x().times(3), c(3).times(x()));
        assertEquals(x().times(3), x().times(BigInteger.valueOf(3)));
        for (long n : new long[] {0, 1, -7, Long.MAX_VALUE, Long.MIN_VALUE}) {
            assertEquals(x().plus(c(n)), x().plus(n));
            assertEquals(x().minus(c(n)), x().minus(n));
            assertEquals(x().times(c(n)), x().times(n));
            assertEquals(x().eq(c(n)), x().eq(n));
            assertEquals(x().ne(c(n)), x().ne(n));
            assertEquals(x().lt(c(n)), x().lt(n));
            assertEquals(x().le(c(n)), x().le(n));
            assertEquals(x().gt(c(n)), x().gt(n));
            assertEquals(x().ge(c(n)), x().ge(n));
            assertEquals(c(n), SymInt.of(n));
        }
    }

    /** A3, A5: constants, also beyond 64 bits. */
    @Test
    void constants_areFoldedExactly() {
        assertEquals(c(5), c(2).plus(3));
        assertEquals(c(-1), c(2).minus(3));
        assertEquals(c(-2), c(2).negate());
        assertEquals(c(6), c(3).times(2));
        assertEquals(SymInt.of(TWO.pow(63)), c(Long.MAX_VALUE).plus(1));
        assertEquals(SymInt.of(TWO.pow(63).negate().subtract(BigInteger.ONE)), c(Long.MIN_VALUE).minus(1));
        assertEquals(SymInt.of(TWO.pow(63)), c(Long.MIN_VALUE).negate());
        assertEquals(SymInt.of(TWO.pow(80)), c(1L << 40).times(1L << 40));
        assertNotEquals(c(Long.MIN_VALUE), c(Long.MAX_VALUE).plus(1));
        assertEquals(TWO.pow(200), SymInt.of(TWO.pow(200)).value());
        assertEquals(SymBool.of(true), c(Long.MAX_VALUE).lt(SymInt.of(TWO.pow(64))));
        for (boolean a : new boolean[] {false, true}) {
            assertEquals(SymBool.of(!a), SymBool.of(a).not());
            for (boolean b : new boolean[] {false, true}) {
                assertEquals(SymBool.of(a && b), SymBool.of(a).and(SymBool.of(b)));
                assertEquals(SymBool.of(a || b), SymBool.of(a).or(SymBool.of(b)));
            }
        }
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                List<SymBool> got = List.of(c(a).eq(b), c(a).ne(b), c(a).lt(b), c(a).le(b), c(a).gt(b), c(a).ge(b));
                boolean[] want = {a == b, a != b, a < b, a <= b, a > b, a >= b};
                for (int i = 0; i < want.length; i++) {
                    assertEquals(SymBool.of(want[i]), got.get(i), a + " " + b + " comparison " + i);
                }
            }
        }
    }

    /** A4: a term with a variable never becomes a constant, whatever its value. */
    @Test
    void termsWithAVariable_areNotConstants() {
        for (SymInt t : List.of(x(), x().plus(0), x().times(0), x().minus(x()), x().negate())) {
            assertFalse(t.isConstant(), t.toString());
        }
        for (SymBool f : List.of(x().lt(x().plus(1)), x().eq(x()), x().lt(1).and(SymBool.of(false)),
                SymBool.of(true).or(x().lt(1)), x().lt(1).not())) {
            assertFalse(f.isConstant(), f.toString());
        }
    }

    // ------------------------------------------------------------------ against an evaluator

    /** A term with the value that the test computed beside it, under a fixed assignment. */
    private record IntPair(SymInt term, BigInteger value, boolean ground) {}

    private record BoolPair(SymBool term, boolean value, boolean ground) {}

    private static final Map<String, BigInteger> ASSIGNMENT =
            Map.of("x", BigInteger.valueOf(-3), "y", TWO.pow(70), "z", BigInteger.ZERO);

    private static IntPair randomInt(Random r, int depth, boolean ground) {
        if (depth == 0 || r.nextInt(5) == 0) {
            if (!ground && r.nextInt(2) == 0) {
                String v = List.of("x", "y", "z").get(r.nextInt(3));
                return new IntPair(SymInt.variable(v), ASSIGNMENT.get(v), false);
            }
            BigInteger n = r.nextInt(3) == 0 ? new BigInteger(100, r).subtract(TWO.pow(99))
                    : BigInteger.valueOf(r.nextInt(7) - 3);
            return new IntPair(SymInt.of(n), n, true);
        }
        IntPair a = randomInt(r, depth - 1, ground);
        IntPair b = randomInt(r, depth - 1, ground);
        boolean g = a.ground && b.ground;
        return switch (r.nextInt(4)) {
            case 0 -> new IntPair(a.term.plus(b.term), a.value.add(b.value), g);
            case 1 -> new IntPair(a.term.minus(b.term), a.value.subtract(b.value), g);
            case 2 -> new IntPair(a.term.negate(), a.value.negate(), a.ground);
            default -> a.ground || b.ground ? new IntPair(a.term.times(b.term), a.value.multiply(b.value), g) : a;
        };
    }

    private static BoolPair randomBool(Random r, int depth, boolean ground) {
        if (depth == 0 || r.nextInt(3) == 0) {
            IntPair a = randomInt(r, 3, ground);
            IntPair b = r.nextInt(4) == 0 ? a : randomInt(r, 3, ground);
            int cmp = a.value.compareTo(b.value);
            boolean g = a.ground && b.ground;
            return switch (r.nextInt(6)) {
                case 0 -> new BoolPair(a.term.eq(b.term), cmp == 0, g);
                case 1 -> new BoolPair(a.term.ne(b.term), cmp != 0, g);
                case 2 -> new BoolPair(a.term.lt(b.term), cmp < 0, g);
                case 3 -> new BoolPair(a.term.le(b.term), cmp <= 0, g);
                case 4 -> new BoolPair(a.term.gt(b.term), cmp > 0, g);
                default -> new BoolPair(a.term.ge(b.term), cmp >= 0, g);
            };
        }
        BoolPair a = randomBool(r, depth - 1, ground);
        BoolPair b = randomBool(r, depth - 1, ground);
        return switch (r.nextInt(3)) {
            case 0 -> new BoolPair(a.term.not(), !a.value, a.ground);
            case 1 -> new BoolPair(a.term.and(b.term), a.value && b.value, a.ground && b.ground);
            default -> new BoolPair(a.term.or(b.term), a.value || b.value, a.ground && b.ground);
        };
    }

    private static BigInteger eval(SymInt t) {
        return switch (t.kind()) {
            case CONSTANT -> t.value();
            case VARIABLE -> ASSIGNMENT.get(t.name());
            case SUM -> eval(t.left()).add(eval(t.right()));
            case DIFFERENCE -> eval(t.left()).subtract(eval(t.right()));
            case NEGATION -> eval(t.left()).negate();
            case MULTIPLE -> t.value().multiply(eval(t.left()));
        };
    }

    private static boolean eval(SymBool f) {
        return switch (f.kind()) {
            case CONSTANT -> f.constantValue();
            case EQUAL -> eval(f.leftTerm()).equals(eval(f.rightTerm()));
            case LESS -> eval(f.leftTerm()).compareTo(eval(f.rightTerm())) < 0;
            case LESS_EQUAL -> eval(f.leftTerm()).compareTo(eval(f.rightTerm())) <= 0;
            case NOT -> !eval(f.left());
            case AND -> eval(f.left()) && eval(f.right());
            case OR -> eval(f.left()) || eval(f.right());
        };
    }

    /** A8: a term is a constant exactly if it has no variable, and its value and structure are right. */
    @Test
    void randomTerms_againstAnEvaluator() {
        Random r = new Random(20261226L);
        int constants = 0;
        int trues = 0;
        int n = 40_000;
        for (int i = 0; i < n; i++) {
            boolean ground = i % 2 == 0;
            IntPair t = randomInt(r, 5, ground);
            assertEquals(t.value, eval(t.term), t.term.toString());
            assertEquals(t.ground, t.term.isConstant(), t.term.toString());
            BoolPair f = randomBool(r, 3, ground);
            assertEquals(f.value, eval(f.term), f.term.toString());
            assertEquals(f.ground, f.term.isConstant(), f.term.toString());
            if (f.ground) {
                assertEquals(SymBool.of(f.value), f.term);
                constants++;
            }
            trues += f.value ? 1 : 0;
        }
        System.out.println("S1 random formulas " + n + ", constants " + constants + ", true " + trues);
        assertTrue(constants >= n / 2 && constants < n && trues > n / 10 && trues < 9 * n / 10, "not vacuous");
    }

    // ------------------------------------------------------------------ refusals

    /** A6: no product of two terms with variables, no division, no remainder. */
    @Test
    void nonLinearOperations_areRefused() {
        List<SymInt> nonConstant = List.of(x(), y(), x().plus(1), x().times(0));
        for (SymInt a : nonConstant) {
            for (SymInt b : nonConstant) {
                IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> a.times(b));
                assertTrue(e.getMessage().contains("not linear") && e.getMessage().contains(a.toString()),
                        e.getMessage());
            }
        }
        for (Class<?> t : List.of(SymInt.class, SymBool.class)) {
            for (Method m : t.getMethods()) {
                assertFalse(m.getName().toLowerCase().matches(".*(div|rem|mod|quot|pow|shift|sqrt).*"), m.toString());
            }
        }
    }

    /** A11. */
    @Test
    void nullsAndEmptyNames_areRefused() {
        assertThrows(NullPointerException.class, () -> SymInt.of(null));
        assertThrows(NullPointerException.class, () -> SymInt.variable(null));
        assertThrows(IllegalArgumentException.class, () -> SymInt.variable(""));
        for (SymInt t : List.of(x(), c(1))) {
            assertThrows(NullPointerException.class, () -> t.plus(null));
            assertThrows(NullPointerException.class, () -> t.minus(null));
            assertThrows(NullPointerException.class, () -> t.times((SymInt) null));
            assertThrows(NullPointerException.class, () -> t.times((BigInteger) null));
            assertThrows(NullPointerException.class, () -> t.eq(null));
            assertThrows(NullPointerException.class, () -> t.ne(null));
            assertThrows(NullPointerException.class, () -> t.lt(null));
            assertThrows(NullPointerException.class, () -> t.le(null));
            assertThrows(NullPointerException.class, () -> t.gt(null));
            assertThrows(NullPointerException.class, () -> t.ge(null));
        }
        for (SymBool f : List.of(SymBool.of(true), SymBool.of(false), x().lt(1))) {
            assertThrows(NullPointerException.class, () -> f.and(null), f + " and null");
            assertThrows(NullPointerException.class, () -> f.or(null), f + " or null");
        }
    }

    /** An accessor that does not fit the kind says so instead of returning {@code null}. */
    @Test
    void accessorsOfAnotherKind_areRefused() {
        assertThrows(IllegalStateException.class, () -> x().value());
        assertThrows(IllegalStateException.class, () -> x().left());
        assertThrows(IllegalStateException.class, () -> c(1).name());
        assertThrows(IllegalStateException.class, () -> x().plus(1).name());
        assertThrows(IllegalStateException.class, () -> x().negate().right());
        assertThrows(IllegalStateException.class, () -> x().lt(1).constantValue());
        assertThrows(IllegalStateException.class, () -> x().lt(1).left());
        assertThrows(IllegalStateException.class, () -> SymBool.of(true).leftTerm());
        assertThrows(IllegalStateException.class, () -> x().lt(1).not().right());
        assertThrows(IllegalStateException.class, () -> x().lt(1).not().leftTerm());
    }

    // ------------------------------------------------------------------ equals and hash

    /** A9. */
    @Test
    @SuppressWarnings("unlikely-arg-type")
    void equals_againstOtherTypes() {
        for (Object t : List.of(c(1), x(), x().plus(1), SymBool.of(true), x().lt(1))) {
            for (Object o : new Object[] {null, "x", "1", 1, 1L, BigInteger.ONE, true, new Object(), List.of(t)}) {
                assertFalse(t.equals(o), t + " / " + o);
            }
        }
        assertFalse(c(1).equals(SymBool.of(true)) || SymBool.of(true).equals(c(1)));
    }

    /** A10: equal hashes of the leaves do not make terms equal, at any depth, nor as keys of a map. */
    @Test
    void hashCollisions_areNotEqualities() {
        BigInteger big = TWO.pow(32);
        assertEquals(big.hashCode(), BigInteger.valueOf(31).hashCode(), "the collision that the test needs");
        assertEquals("Aa".hashCode(), "BB".hashCode());
        List<IntFunction<SymInt>> collide = List.of(i -> i == 0 ? SymInt.of(big) : c(31),
                i -> SymInt.variable(i == 0 ? "Aa" : "BB"));
        for (IntFunction<SymInt> leaf : collide) {
            List<Object> first = new ArrayList<>();
            List<Object> second = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                List<Object> to = i == 0 ? first : second;
                SymInt a = leaf.apply(i);
                to.add(a);
                to.add(x().plus(a));
                to.add(x().plus(1).minus(a));
                to.add(a.lt(x()));
                to.add(x().lt(1).and(x().eq(a)).not());
            }
            Map<Object, Integer> map = new HashMap<>();
            int same = 0;
            for (int k = 0; k < first.size(); k++) {
                Object a = first.get(k);
                Object b = second.get(k);
                assertNotEquals(a, b);
                same += a.hashCode() == b.hashCode() ? 1 : 0;
                map.put(a, 2 * k);
                map.put(b, 2 * k + 1);
            }
            System.out.println("S1 pairs with equal hashes: " + same + " of " + first.size());
            assertEquals(2 * first.size(), map.size());
        }
    }

    // ------------------------------------------------------------------ immutability

    /** A7. */
    @Test
    void classes_areImmutable() {
        for (Class<?> t : List.of(SymInt.class, SymBool.class)) {
            assertTrue(Modifier.isFinal(t.getModifiers()), t + " is final");
            assertFalse(t.isRecord(), t + " is not a record (mapTids would walk it)");
            for (Constructor<?> k : t.getDeclaredConstructors()) {
                assertTrue(Modifier.isPrivate(k.getModifiers()) || !Modifier.isPublic(k.getModifiers()), k.toString());
            }
            for (Field f : t.getDeclaredFields()) {
                if (!f.isSynthetic()) {
                    assertTrue(Modifier.isFinal(f.getModifiers()), f + " is final");
                    assertFalse(f.getType().isArray(), f.toString());
                }
            }
        }
        SymInt a = x().plus(1);
        String text = a.toString();
        int hash = a.hashCode();
        a.plus(2).times(3).negate().minus(a).lt(a).not();
        assertEquals(text, a.toString());
        assertEquals(hash, a.hashCode());
        assertEquals(x().plus(1), a);
    }

    // ------------------------------------------------------------------ size

    private static SymInt chain(int n) {
        SymInt t = x();
        for (int i = 0; i < n; i++) {
            t = t.plus(1);
        }
        return t;
    }

    /** What happens with a chain of {@code n} additions on a small stack: "ok" or the exception. */
    private static String onASmallStack(int n) throws InterruptedException {
        AtomicReference<String> result = new AtomicReference<>("no result");
        Thread t = new Thread(null, () -> {
            String step = "build";
            try {
                SymInt a = chain(n);
                SymInt b = chain(n);
                step = "hashCode";
                boolean ok = a.hashCode() == b.hashCode();
                step = "equals";
                ok &= a.equals(b) && !a.equals(b.plus(1)) && a.lt(b).equals(b.lt(a));
                step = "toString";
                ok &= a.toString().length() == 208 && a.toString().equals(a.brief());
                step = "text";
                ok &= a.text().length() > n;
                result.set(ok ? "ok" : "wrong answer");
            } catch (Throwable e) {
                result.set(step + " " + e.getClass().getSimpleName());
            }
        }, "small-stack", 512 * 1024);
        t.setDaemon(true);
        t.start();
        t.join(60_000);
        return result.get();
    }

    /** A12. */
    @Test
    void longChains() throws InterruptedException {
        for (int n : new int[] {10_000, 100_000}) {
            System.out.println("S1 OBSERVED chain of " + n + " on 512 KB: " + onASmallStack(n));
        }
        assertEquals("ok", onASmallStack(1_000));
    }

    private static SymInt doubled(int depth) {
        SymInt t = x();
        for (int i = 0; i < depth; i++) {
            t = t.plus(t);
        }
        return t;
    }

    /** A13: a term with shared parts, built twice. */
    /** An operand used twice: the same object, or two equal ones, is no difference; two unequal ones are. */
    @Test
    void operandUsedTwice() {
        SymInt one = SymInt.variable("Aa").plus(1);
        SymInt two = SymInt.variable("Aa").plus(1);
        SymInt other = SymInt.variable("BB").plus(1);
        assertTrue(one != two && one.equals(two));
        assertEquals(one.hashCode(), other.hashCode(), "the collision that the test needs");
        assertNotEquals(one, other);
        SymBool f = one.lt(0);
        SymBool g = two.lt(0);
        SymBool h = other.lt(0);
        List<List<Object>> same = List.of(
                List.of(one.plus(one), one.plus(two), two.plus(one), two.plus(two)),
                List.of(one.minus(one), one.minus(two), two.minus(one), two.minus(two)),
                List.of(one.eq(one), one.eq(two), two.eq(one)),
                List.of(one.lt(one), one.lt(two), two.lt(one)),
                List.of(one.le(one), one.le(two), two.le(one)),
                List.of(f.and(f), f.and(g), g.and(f), g.and(g)),
                List.of(f.or(f), f.or(g), g.or(f), g.or(g)));
        List<List<Object>> different = List.of(
                List.of(one.plus(other), other.plus(one), other.plus(other)),
                List.of(one.minus(other), other.minus(one), other.minus(other)),
                List.of(one.eq(other), other.eq(one), other.eq(other)),
                List.of(one.lt(other), other.lt(one), other.lt(other)),
                List.of(one.le(other), other.le(one), other.le(other)),
                List.of(f.and(h), h.and(f), h.and(h)),
                List.of(f.or(h), h.or(f), h.or(h)));
        for (int k = 0; k < same.size(); k++) {
            for (Object a : same.get(k)) {
                for (Object b : same.get(k)) {
                    assertEquals(a, b);
                    assertEquals(a.hashCode(), b.hashCode());
                }
                for (Object d : different.get(k)) {
                    assertEquals(a.hashCode(), d.hashCode(), "the collision that the test needs");
                    assertNotEquals(a, d);
                    assertNotEquals(d, a);
                }
            }
            List<Object> ds = different.get(k);
            for (int i = 0; i < ds.size(); i++) {
                for (int j = 0; j < ds.size(); j++) {
                    assertEquals(i == j, ds.get(i).equals(ds.get(j)), ds.get(i) + " / " + ds.get(j));
                }
            }
        }
    }

    @Test
    void sharedParts() {
        for (int depth : new int[] {16, 20, 24}) {
            SymInt a = doubled(depth);
            SymInt b = doubled(depth);
            long start = System.nanoTime();
            assertEquals(a.hashCode(), b.hashCode());
            assertTrue(a.equals(b));
            System.out.println("S1 OBSERVED equals of t=t+t, depth " + depth + ": "
                    + (System.nanoTime() - start) / 1_000_000 + " ms");
        }
    }

    // ------------------------------------------------------------------ threads

    /** A14. */
    @Test
    void manyThreads_buildAndCompareEqualTerms() throws Exception {
        int threads = 16;
        for (int round = 0; round < 200; round++) {
            SymInt shared = x().plus(round).times(3);
            SymBool expected = x().plus(round).times(3).minus(y()).lt(round).and(y().ge(0));
            CyclicBarrier start = new CyclicBarrier(threads);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                List<Future<SymBool>> built = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    int n = round;
                    built.add(pool.submit(() -> {
                        start.await();
                        SymBool f = shared.minus(y()).lt(n).and(y().ge(0));
                        assertEquals(expected.hashCode(), f.hashCode());
                        assertEquals(expected, f);
                        return f;
                    }));
                }
                for (Future<SymBool> f : built) {
                    assertEquals(expected, f.get());
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
