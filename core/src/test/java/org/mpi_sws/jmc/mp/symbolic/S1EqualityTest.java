package org.mpi_sws.jmc.mp.symbolic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Equality of terms that share operands, and their short text. Two terms are equal iff the trees they stand for are the
 * same tree. The reference numbers the trees: a node gets the number of its kind, its data and the numbers of its
 * operands, bottom up, so two nodes have the same number iff they stand for the same tree. It uses the accessors only,
 * neither {@code equals} nor {@code hashCode} of a term.
 */
class S1EqualityTest {

    /** Far above the time that the test needs, and far below that of a walk over the trees. */
    private static final Duration LIMIT = Duration.ofSeconds(60);

    // ------------------------------------------------------------------ the reference

    /** The numbers of the trees; one numbering for all terms that are compared. */
    private static final class Numbers {
        private final Map<List<Object>, Integer> numbers = new HashMap<>();
        private final Map<Object, Integer> seen = new java.util.IdentityHashMap<>();

        int of(Object term) {
            Integer known = seen.get(term);
            if (known != null) {
                return known;
            }
            List<Object> key = new ArrayList<>();
            if (term instanceof SymInt t) {
                key.add("int " + t.kind());
                switch (t.kind()) {
                    case CONSTANT -> key.add(t.value());
                    case VARIABLE -> key.add(t.name());
                    case NEGATION -> key.add(of(t.left()));
                    case MULTIPLE -> {
                        key.add(t.value());
                        key.add(of(t.left()));
                    }
                    default -> {
                        key.add(of(t.left()));
                        key.add(of(t.right()));
                    }
                }
            } else {
                SymBool b = (SymBool) term;
                key.add("bool " + b.kind());
                switch (b.kind()) {
                    case CONSTANT -> key.add(b.constantValue());
                    case NOT -> key.add(of(b.left()));
                    case AND, OR -> {
                        key.add(of(b.left()));
                        key.add(of(b.right()));
                    }
                    default -> {
                        key.add(of(b.leftTerm()));
                        key.add(of(b.rightTerm()));
                    }
                }
            }
            Integer n = numbers.computeIfAbsent(key, k -> numbers.size());
            seen.put(term, n);
            return n;
        }
    }

    // ------------------------------------------------------------------ random terms

    /** Names with one hash code, and two numbers with one hash code: a difference in a leaf changes no hash code. */
    private static final List<String> NAMES = List.of("AaAa", "AaBB", "BBAa", "BBBB");
    private static final BigInteger BIG = BigInteger.TWO.pow(32);

    private static SymInt leaf(Random r) {
        int k = r.nextInt(12);
        return k < 10 ? SymInt.variable(new String(NAMES.get(k < 7 ? 0 : 1 + r.nextInt(3))))
                : k == 10 ? SymInt.of(31) : SymInt.of(BIG);
    }

    /** A term over the pool; the operands are any of its terms, so all kinds of sharing come up. */
    private static SymInt term(Random r, List<SymInt> pool) {
        SymInt a = pool.get(r.nextInt(pool.size()));
        SymInt b = pool.get(r.nextInt(pool.size()));
        return switch (r.nextInt(6)) {
            case 0, 1 -> a.plus(b);
            case 2 -> a.minus(b);
            case 3 -> a.negate();
            case 4 -> a.times(r.nextBoolean() ? BigInteger.valueOf(31) : BIG);
            default -> leaf(r);
        };
    }

    private static SymBool condition(Random r, List<SymInt> ints, List<SymBool> bools) {
        SymInt a = ints.get(r.nextInt(ints.size()));
        SymInt b = ints.get(r.nextInt(ints.size()));
        int k = bools.isEmpty() ? r.nextInt(3) : r.nextInt(7);
        SymBool f = bools.isEmpty() ? null : bools.get(r.nextInt(bools.size()));
        SymBool g = bools.isEmpty() ? null : bools.get(r.nextInt(bools.size()));
        return switch (k) {
            case 0 -> a.eq(b);
            case 1 -> a.lt(b);
            case 2 -> a.le(b);
            case 3, 4 -> f.and(g);
            case 5 -> f.or(g);
            default -> f.not();
        };
    }

    /** The same tree without any sharing, with new leaves; or with random sharing of equal parts, by {@code reuse}. */
    private static Object rebuild(Object term, Random r, int reuse, Map<Integer, List<Object>> made, Numbers numbers) {
        List<Object> known = made.computeIfAbsent(numbers.of(term), k -> new ArrayList<>());
        if (!known.isEmpty() && r.nextInt(100) < reuse) {
            return known.get(r.nextInt(known.size()));
        }
        Object out;
        if (term instanceof SymInt t) {
            out = switch (t.kind()) {
                case CONSTANT -> SymInt.of(new BigInteger(t.value().toString()));
                case VARIABLE -> SymInt.variable(new String(t.name()));
                case SUM -> part(t.left(), r, reuse, made, numbers).plus(part(t.right(), r, reuse, made, numbers));
                case DIFFERENCE ->
                        part(t.left(), r, reuse, made, numbers).minus(part(t.right(), r, reuse, made, numbers));
                case NEGATION -> part(t.left(), r, reuse, made, numbers).negate();
                case MULTIPLE -> part(t.left(), r, reuse, made, numbers).times(t.value());
            };
        } else {
            SymBool b = (SymBool) term;
            out = switch (b.kind()) {
                case CONSTANT -> SymBool.of(b.constantValue());
                case EQUAL -> part(b.leftTerm(), r, reuse, made, numbers)
                        .eq(part(b.rightTerm(), r, reuse, made, numbers));
                case LESS -> part(b.leftTerm(), r, reuse, made, numbers)
                        .lt(part(b.rightTerm(), r, reuse, made, numbers));
                case LESS_EQUAL -> part(b.leftTerm(), r, reuse, made, numbers)
                        .le(part(b.rightTerm(), r, reuse, made, numbers));
                case NOT -> ((SymBool) rebuild(b.left(), r, reuse, made, numbers)).not();
                case AND -> ((SymBool) rebuild(b.left(), r, reuse, made, numbers))
                        .and((SymBool) rebuild(b.right(), r, reuse, made, numbers));
                case OR -> ((SymBool) rebuild(b.left(), r, reuse, made, numbers))
                        .or((SymBool) rebuild(b.right(), r, reuse, made, numbers));
            };
        }
        known.add(out);
        return out;
    }

    private static SymInt part(SymInt t, Random r, int reuse, Map<Integer, List<Object>> made, Numbers numbers) {
        return (SymInt) rebuild(t, r, reuse, made, numbers);
    }

    /** The number of nodes of the tree. */
    private static long size(Object term) {
        if (term instanceof SymInt t) {
            return switch (t.kind()) {
                case CONSTANT, VARIABLE -> 1;
                case NEGATION, MULTIPLE -> 1 + size(t.left());
                default -> 1 + size(t.left()) + size(t.right());
            };
        }
        SymBool b = (SymBool) term;
        return switch (b.kind()) {
            case CONSTANT -> 1;
            case NOT -> 1 + size(b.left());
            case AND, OR -> 1 + size(b.left()) + size(b.right());
            default -> 1 + size(b.leftTerm()) + size(b.rightTerm());
        };
    }

    private static void agree(Object a, Object b, Numbers numbers, int[] counts) {
        boolean expected = numbers.of(a) == numbers.of(b);
        boolean same = a.equals(b);
        // the text is made only if it is needed
        if (same != expected || b.equals(a) != expected) {
            assertEquals(expected, same, a + "\n" + b);
            assertEquals(expected, b.equals(a), b + "\n" + a);
        }
        if (expected) {
            if (a.hashCode() != b.hashCode()) {
                throw new AssertionError("equal terms with different hash codes: " + a);
            }
            counts[0] += a != b ? 1 : 0;
        } else if (a.hashCode() == b.hashCode()) {
            counts[1]++;
        }
    }

    /**
     * Random graphs of terms, each with rebuilt copies: a tree, one with much sharing, one with some; and every pair of
     * all these terms, equal or not, conditions among them.
     */
    @Test
    void randomSharing_againstTheReference() {
        Random r = new Random(20261226L);
        int[] counts = new int[2];
        for (int k = 0; k < 20_000; k++) {
            List<SymInt> ints = new ArrayList<>(List.of(leaf(r), leaf(r)));
            List<SymBool> bools = new ArrayList<>();
            int size = 2 + r.nextInt(8);
            for (int i = 0; i < size; i++) {
                ints.add(term(r, ints));
                if (r.nextBoolean()) {
                    bools.add(condition(r, ints, bools));
                }
            }
            List<Object> all = new ArrayList<>(ints);
            all.addAll(bools);
            Numbers numbers = new Numbers();
            for (int reuse : new int[] {0, 50, 100}) {
                Object top = k % 2 == 0 && !bools.isEmpty() ? bools.get(bools.size() - 1) : ints.get(ints.size() - 1);
                if (size(top) < 2_000) {
                    Object copy = rebuild(top, r, reuse, new HashMap<>(), numbers);
                    assertEquals(numbers.of(top), numbers.of(copy), "the copy is the same tree");
                    all.add(copy);
                }
            }
            for (Object a : all) {
                for (Object b : all) {
                    agree(a, b, numbers, counts);
                }
            }
        }
        System.out.println("S1 equality: equal pairs of different objects " + counts[0]
                + ", unequal pairs with one hash code " + counts[1]);
        assertTrue(counts[0] > 50_000 && counts[1] > 50_000, counts[0] + " " + counts[1]);
    }

    /**
     * Sums of up to eight leaves, with one object for equal leaves and with one for each. A union of two nodes that are
     * not equal could hide a difference that the walk meets later; the terms differ in one leaf at each place in turn.
     */
    @Test
    void oneDifferentLeaf_atEveryPlace_isFound() {
        Random r = new Random(3);
        int[] counts = new int[2];
        for (int leaves = 2; leaves <= 8; leaves++) {
            for (int round = 0; round < 60; round++) {
                List<SymInt> made = new ArrayList<>();
                int shape = r.nextInt();
                boolean share = round % 2 == 0;
                made.add(comb(new Random(shape), leaves, -1, share));
                for (int at = 0; at < leaves; at++) {
                    made.add(comb(new Random(shape), leaves, at, share));
                    made.add(comb(new Random(shape), leaves, at, !share));
                }
                Numbers numbers = new Numbers();
                for (SymInt a : made) {
                    for (SymInt b : made) {
                        assertEquals(made.get(0).hashCode(), b.hashCode(), "the collision that the test needs");
                        agree(a, b, numbers, counts);
                    }
                }
            }
        }
        assertTrue(counts[0] > 1000 && counts[1] > 10_000, counts[0] + " " + counts[1]);
    }

    /** Sums over {@code leaves} leaves in a random order of combination; the leaf {@code at} has the other name. */
    private static SymInt comb(Random shape, int leaves, int at, boolean share) {
        SymInt one = SymInt.variable("Aa");
        SymInt other = SymInt.variable("BB");
        List<SymInt> parts = new ArrayList<>();
        for (int i = 0; i < leaves; i++) {
            parts.add(i == at ? other : share ? one : SymInt.variable(new String("Aa")));
        }
        while (parts.size() > 1) {
            int i = shape.nextInt(parts.size() - 1);
            SymInt b = parts.remove(i + 1);
            parts.set(i, parts.get(i).plus(b));
        }
        return parts.get(0);
    }

    /**
     * The walk meets a pair, takes the two as equal, and goes on. Here the same nodes come together again crosswise
     * before the difference below them is reached, through both kinds of operands.
     */
    @Test
    void differencesBehindRepeatedPairs() {
        SymInt a = SymInt.variable("Aa").plus(1);
        SymInt a2 = SymInt.variable("Aa").plus(1);
        SymInt b = SymInt.variable("BB").plus(1);
        List<Object> all = new ArrayList<>();
        List<SymInt> leaves = List.of(a, a2, b);
        for (SymInt p : leaves) {
            for (SymInt q : leaves) {
                for (SymInt s : leaves) {
                    for (SymInt t : leaves) {
                        all.add(p.plus(q).plus(s.plus(t)));
                        SymInt pq = p.plus(q);
                        all.add(pq.plus(pq).minus(s.plus(t)));
                        all.add(p.lt(q).and(s.lt(t)));
                        SymBool f = p.lt(q);
                        all.add(f.and(f).or(s.lt(t).not()));
                    }
                }
            }
        }
        Numbers numbers = new Numbers();
        int[] counts = new int[2];
        for (Object x : all) {
            for (Object y : all) {
                agree(x, y, numbers, counts);
            }
        }
        assertTrue(counts[0] > 2_000 && counts[1] > 20_000, counts[0] + " " + counts[1]);
    }

    /**
     * A term has no cycle: its operands exist before it, and its fields are final. So the walk ends, and the reference
     * is defined.
     */
    @Test
    void everyFieldIsFinal() {
        for (Class<?> c : List.of(SymInt.class, SymBool.class)) {
            for (Field f : c.getDeclaredFields()) {
                assertTrue(Modifier.isFinal(f.getModifiers()), f.toString());
            }
            assertEquals(0, c.getConstructors().length, "terms are made by methods, from existing terms");
        }
    }

    // ------------------------------------------------------------------ cost

    /** {@code t = t + x + t}: a tree of more than two to the depth nodes, a graph of two nodes for each level. */
    private static SymInt tower(int depth, String bottom) {
        SymInt x = SymInt.variable(new String("x"));
        SymInt t = SymInt.variable(bottom);
        for (int i = 0; i < depth; i++) {
            t = t.plus(x).plus(t);
        }
        return t;
    }

    /** As the tower, with two separate but equal copies at each level where {@code copies} says so. */
    private static SymInt split(int depth, String bottom, boolean copies) {
        SymInt x = SymInt.variable("x");
        SymInt s = SymInt.variable(bottom);
        SymInt t = copies ? SymInt.variable(new String(bottom)) : s;
        for (int i = 0; i < depth; i++) {
            SymInt n = s.plus(x).plus(t);
            t = copies ? t.plus(x).plus(s) : n;
            s = n;
        }
        return s.minus(t);
    }

    @Test
    void sharedTerms_areComparedInTime() {
        assertTimeoutPreemptively(LIMIT, () -> {
            for (int depth : new int[] {100, 20_000}) {
                SymInt a = tower(depth, "Aa");
                assertTrue(a.equals(tower(depth, "Aa")));
                assertEquals(a.hashCode(), tower(depth, "BB").hashCode(), "the collision that the test needs");
                assertFalse(a.equals(tower(depth, "BB")), "the difference is at the bottom");
                assertTrue(split(depth, "Aa", true).equals(split(depth, "Aa", false)));
                assertTrue(split(depth, "Aa", false).equals(split(depth, "Aa", true)));
                assertTrue(split(depth, "Aa", true).equals(split(depth, "Aa", true)));
                assertFalse(split(depth, "Aa", true).equals(split(depth, "BB", false)));
                SymBool f = a.lt(0);
                SymBool g = tower(depth, "Aa").lt(0);
                SymBool h = tower(depth, "BB").lt(0);
                for (int i = 0; i < depth; i++) {
                    f = f.and(f.not());
                    g = g.and(g.not());
                    h = h.and(h.not());
                }
                assertTrue(f.equals(g));
                assertFalse(f.equals(h));
                assertEquals(new MpLabel.Constraint(f, true), new MpLabel.Constraint(g, true));
                Map<Object, Integer> map = new HashMap<>(Map.of(f, 1));
                map.put(g, 2);
                map.put(h, 3);
                assertEquals(2, map.size());
            }
        });
    }

    /** Copies that are paired in every combination: one side is one chain, the other has many equal chains. */
    @Test
    void manyCopies_areComparedInTime() {
        assertTimeoutPreemptively(LIMIT, () -> {
            int depth = 2_000;
            int width = 40;
            SymInt[] left = new SymInt[width];
            SymInt[] right = new SymInt[width + 1];
            java.util.Arrays.setAll(left, i -> SymInt.variable(new String("x")));
            java.util.Arrays.setAll(right, i -> SymInt.variable(new String("x")));
            Random r = new Random(1);
            for (int d = 0; d < depth; d++) {
                left = level(left, r);
                right = level(right, r);
            }
            SymInt a = left[0];
            SymInt b = right[0];
            for (int i = 1; i < width; i++) {
                a = a.plus(left[i]);
                b = b.plus(right[i]);
            }
            assertTrue(a.equals(b) && b.equals(a));
        });
    }

    private static SymInt[] level(SymInt[] below, Random r) {
        SymInt[] out = new SymInt[below.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = below[r.nextInt(below.length)].plus(below[r.nextInt(below.length)]);
        }
        return out;
    }

    /** Many threads compare the same shared terms; the comparisons do not disturb one another. */
    @Test
    void manyThreads_compareTheSameTerms() throws Exception {
        SymInt a = tower(300, "Aa");
        SymInt b = tower(300, "Aa");
        SymInt c = tower(300, "BB");
        int hash = a.hashCode();
        int threads = 16;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                boolean turned = i % 2 == 0;
                done.add(pool.submit(() -> {
                    start.await();
                    for (int k = 0; k < 1_000; k++) {
                        assertTrue(turned ? a.equals(b) : b.equals(a));
                        assertFalse(turned ? a.equals(c) : c.equals(b));
                        assertEquals(hash, b.hashCode());
                    }
                    return null;
                }));
            }
            for (Future<?> f : done) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** The hash code is that of the tree: it does not change, and does not depend on the sharing. */
    @Test
    void hashCode_isThatOfTheTree() {
        Set<Integer> hashes = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            hashes.add(tower(40, "Aa").hashCode());
            hashes.add(tower(40, "Aa").hashCode());
        }
        assertEquals(1, hashes.size());
        assertEquals(split(40, "x", true).hashCode(), split(40, "x", false).hashCode());
    }

    // ------------------------------------------------------------------ the short text

    /** The rule of S1-API: the text of toString, cut after 200 characters with the mark. */
    private static String cut(String s) {
        return s.length() <= 200 ? s : s.substring(0, 200) + "...[cut]";
    }

    @Test
    void brief_isTheCutText() {
        Random r = new Random(9);
        int cut = 0;
        for (int k = 0; k < 20_000; k++) {
            List<SymInt> ints = new ArrayList<>(List.of(leaf(r), leaf(r)));
            List<SymBool> bools = new ArrayList<>();
            for (int i = r.nextInt(16); i >= 0; i--) {
                ints.add(term(r, ints));
                bools.add(condition(r, ints, bools));
            }
            SymInt t = ints.get(ints.size() - 1);
            SymBool f = bools.get(bools.size() - 1);
            if (size(t) > 5_000 || size(f) > 5_000) {
                continue;
            }
            assertEquals(cut(t.text()), t.toString());
            assertEquals(cut(f.text()), f.toString());
            assertEquals(t.toString(), t.brief());
            assertEquals(f.toString(), f.brief());
            cut += f.text().length() > 200 ? 1 : 0;
        }
        assertTrue(cut > 300, "long texts: " + cut);
        // the boundary: 199, 200, 201 and 202 characters, for a name, a term and a condition
        for (int n = 199; n <= 202; n++) {
            SymInt name = SymInt.variable("a".repeat(n));
            SymInt sum = SymInt.variable("a".repeat(n - 6)).plus(1);
            SymBool less = SymInt.variable("a".repeat(n - 6)).lt(1);
            for (Object t : List.of(name, sum, less)) {
                String text = t instanceof SymInt i ? i.text() : ((SymBool) t).text();
                String brief = t.toString();
                assertEquals(n, text.length());
                assertEquals(cut(text), brief);
                assertEquals(n > 200, brief.endsWith("...[cut]"), "length " + n);
            }
        }
    }

    /** Terms whose whole text could never be written, or is too deep for recursion, in every place of the text. */
    @Test
    void brief_ofHugeTerms_isImmediate() {
        assertTimeoutPreemptively(LIMIT, () -> {
            SymInt negations = SymInt.variable("x");
            SymInt leftDeep = SymInt.variable("x");
            SymInt rightDeep = SymInt.variable("x");
            SymInt multiples = SymInt.variable("x");
            SymBool nots = SymInt.variable("x").lt(1);
            for (int i = 0; i < 200_000; i++) {
                negations = negations.negate();
                leftDeep = leftDeep.plus(1);
                rightDeep = SymInt.variable("x").minus(rightDeep);
                multiples = multiples.times(2);
                nots = nots.not();
            }
            SymInt shared = tower(200_000, "x");
            SymBool conjunction = shared.lt(0);
            for (int i = 0; i < 100_000; i++) {
                conjunction = conjunction.and(conjunction);
            }
            List<SymInt> terms = List.of(negations, leftDeep, rightDeep, multiples, shared);
            List<SymBool> conditions = new ArrayList<>(List.of(nots, conjunction));
            for (SymInt t : terms) {
                short200(t.toString());
                conditions.add(t.eq(1));
                conditions.add(SymInt.variable("x").le(t));
                try {
                    t.times(t);
                    throw new IllegalStateException("accepted");
                } catch (IllegalArgumentException e) {
                    assertTrue(e.getMessage().contains("not linear") && e.getMessage().contains("...[cut] * ")
                            && e.getMessage().endsWith("...[cut]") && e.getMessage().length() < 520, e.getMessage());
                }
            }
            for (SymBool f : conditions) {
                short200(f.toString());
                String label = new MpLabel.Constraint(f, true).toString();
                assertEquals("Constraint[formula=" + f.toString() + ", taken=true]", label);
                String event = new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT)
                        .taskId(2L).param("formula", f).build().toString();
                assertTrue(event.contains(f.toString()) && event.length() < 400, event);
            }
        });
    }

    /** Numbers of up to 4096 bits are written; of a longer one only the sign and the length. */
    @Test
    void brief_ofLongNumbers() {
        BigInteger power = BigInteger.TWO.pow(4096);
        SymInt x = SymInt.variable("x");
        for (BigInteger n : List.of(power.subtract(BigInteger.ONE), power.negate(), power,
                power.negate().subtract(BigInteger.ONE), power.pow(3), power.pow(3).negate())) {
            boolean written = n.equals(power.subtract(BigInteger.ONE)) || n.equals(power.negate());
            assertEquals(written, n.bitLength() <= 4096);
            String digits = n.toString();
            String text = written ? digits
                    : (n.signum() < 0 ? "-" : "") + "<" + (n.bitLength()) + "-bit integer>";
            SymInt c = SymInt.of(n);
            assertEquals(digits, c.text());
            assertEquals(cut(text), c.toString());
            assertEquals(digits + "*(x)", x.times(n).text());
            assertEquals(cut(text + "*(x)"), x.times(n).toString());
            assertEquals("(x + " + digits + ")", x.plus(c).text());
            assertEquals(cut("(x + " + text + ")"), x.plus(c).toString());
            assertEquals("(" + digits + " < x)", c.lt(x).text());
            assertEquals(cut("(" + text + " < x)"), c.lt(x).toString());
        }
        assertEquals("<4097-bit integer>", SymInt.of(power).brief());
        assertEquals("-<4097-bit integer>", SymInt.of(power.negate().subtract(BigInteger.ONE)).brief());
    }

    /** A number of a class of the program that behaves differently once it was given to a term. */
    private static final class OwnNumber extends BigInteger {
        private static final long serialVersionUID = 1;
        private transient int calls;
        private transient boolean given;

        OwnNumber(String digits) {
            super(digits);
        }

        private void called() {
            if (given) {
                calls++;
            }
        }

        @Override
        public int bitLength() {
            called();
            return super.bitLength();
        }

        @Override
        public int signum() {
            called();
            return super.signum();
        }

        @Override
        public byte[] toByteArray() {
            called();
            return super.toByteArray();
        }

        @Override
        public int hashCode() {
            called();
            return super.hashCode();
        }

        @Override
        public boolean equals(Object other) {
            called();
            return super.equals(other);
        }

        @Override
        public String toString() {
            called();
            return given ? "9".repeat(10_000) : super.toString();
        }
    }

    /** A term copies a number of a class of the program, and calls no method of that class later. */
    @Test
    void numberOfAnotherClass_isCopied() {
        for (String digits : List.of("7", "-7", "0", "-340282366920938463463374607431768211456")) {
            OwnNumber number = new OwnNumber(digits);
            SymInt x = SymInt.variable("x");
            List<SymInt> terms = List.of(SymInt.of(number), x.times(number), SymInt.of(3).times(number));
            number.given = true;
            BigInteger plain = new BigInteger(digits);
            List<SymInt> expected = List.of(SymInt.of(plain), x.times(plain), SymInt.of(3).times(plain));
            for (int i = 0; i < terms.size(); i++) {
                assertEquals(expected.get(i), terms.get(i));
                assertEquals(terms.get(i), expected.get(i));
                assertEquals(expected.get(i).hashCode(), terms.get(i).hashCode());
                assertEquals(expected.get(i).toString(), terms.get(i).toString());
                assertEquals(expected.get(i).text(), terms.get(i).text());
                assertEquals(BigInteger.class, terms.get(i).value().getClass());
            }
            assertEquals(0, number.calls, digits);
        }
    }

    /** To write one of these numbers takes about half a minute. */
    @Test
    void brief_ofHugeNumbers_isImmediate() {
        BigInteger huge = BigInteger.ONE.shiftLeft(40_000_000).subtract(BigInteger.ONE);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            SymInt x = SymInt.variable("x");
            SymInt sum = x.times(huge).plus(SymInt.of(huge.negate()));
            String text = "(<40000000-bit integer>*(x) + -<40000000-bit integer>)";
            assertEquals(text, sum.toString());
            SymBool f = sum.lt(x);
            assertEquals("(" + text + " < x)", f.toString());
            assertEquals("Constraint[formula=(" + text + " < x), taken=true]",
                    new MpLabel.Constraint(f, true).toString());
            assertTrue(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT).taskId(2L)
                    .param("formula", f).build().toString().contains("(" + text + " < x)"));
            try {
                sum.times(sum);
                throw new IllegalStateException("accepted");
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage().contains(text + " * " + text), e.getMessage());
            }
            String name = SymInt.variable("n".repeat(50_000_000)).toString();
            short200(name);
        });
    }

    private static void short200(String s) {
        assertTrue(s.length() == 208 && s.endsWith("...[cut]"), s);
    }
}
