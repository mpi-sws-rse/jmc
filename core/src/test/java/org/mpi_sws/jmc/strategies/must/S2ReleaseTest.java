package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.bounded;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;
import static org.mpi_sws.jmc.strategies.must.S2Support.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;
import org.mpi_sws.jmc.strategies.must.PathSolver.Stale;
import org.mpi_sws.jmc.strategies.must.SolverService.Place;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Round 2: release of Z3 terms under garbage collection, faults at every place, changes beside questions. The oracle is
 * a set of the 64 points with x, y, z in 0..3, one bit each: the bounds are kept, so the points decide every question.
 */
@ExtendWith(S2Support.Clean.class)
class S2ReleaseTest {

    private static final List<Place> PLACES = List.of(Place.values());

    private static SymBool box() {
        SymBool f = SymBool.of(true);
        for (String name : List.of("x", "y", "z")) {
            f = f.and(v(name).ge(0)).and(v(name).le(3));
        }
        return f;
    }

    /** A formula and the points where it is true. Built anew from its number at each call: equal, never the same. */
    record Atom(SymBool formula, long points) {
        static Atom of(int id) {
            Random r = new Random(id * 7919L);
            Atom a = simple(r);
            for (int i = r.nextInt(3); i > 0; i--) {
                Atom b = simple(r);
                a = switch (r.nextInt(3)) {
                    case 0 -> new Atom(a.formula.and(b.formula), a.points & b.points);
                    case 1 -> new Atom(a.formula.or(b.formula), a.points | b.points);
                    default -> a.not();
                };
            }
            return a;
        }

        Atom not() {
            return new Atom(formula.not(), ~points);
        }

        private static Atom simple(Random r) {
            int[] k = {r.nextInt(7) - 3, r.nextInt(7) - 3, r.nextInt(7) - 3, r.nextInt(13) - 6};
            int op = r.nextInt(4);
            // Numbers beyond 64 bits have memory of their own in Z3.
            BigInteger large = r.nextInt(3) == 0 ? S2Support.p2(65 + r.nextInt(60)) : BigInteger.ZERO;
            SymInt sum = v("x").times(k[0]).plus(v("y").times(k[1])).minus(v("z").times(-k[2])).plus(k[3])
                    .plus(S2Support.n(large));
            SymInt zero = S2Support.n(large);
            SymBool f = switch (op) {
                case 0 -> sum.eq(zero);
                case 1 -> sum.ne(zero);
                case 2 -> sum.lt(zero);
                default -> sum.le(zero);
            };
            long points = 0;
            for (int q = 0; q < 64; q++) {
                int s = k[0] * (q & 3) + k[1] * (q >> 2 & 3) + k[2] * (q >> 4) + k[3];
                points |= (op == 0 ? s == 0 : op == 1 ? s != 0 : op == 2 ? s < 0 : s <= 0) ? 1L << q : 0;
            }
            return new Atom(f, points);
        }
    }

    /** A context with the points that its kept conditions leave. All steps are determined by the random numbers. */
    private static final class Mirror {
        private final PathSolver p;
        private final int ids;
        private final List<SymBool> kept = new ArrayList<>();
        private final ArrayDeque<long[]> marks = new ArrayDeque<>();
        private long points = -1;
        private int asked;
        private long number;
        private int unknown;

        Mirror(PathSolver p, int ids) {
            this.p = p;
            this.ids = ids;
            reset(0, null);
        }

        private void reset(int conditions, Random r) {
            points = -1;
            marks.clear();
            kept.clear();
            kept.add(box());
            List<org.mpi_sws.jmc.mp.events.MpLabel.Constraint> pairs = new ArrayList<>();
            for (int i = 0; i < conditions; i++) {
                Atom a = Atom.of(r.nextInt(ids));
                boolean taken = r.nextBoolean();
                pairs.add(S2Support.c(a.formula, taken));
                keep(taken ? a : a.not());
            }
            number = p.reset(box(), pairs);
        }

        private void keep(Atom a) {
            kept.add(a.formula);
            points &= a.points;
        }

        void change(Random r) {
            int what = r.nextInt(10);
            if (what < 4) {
                Atom a = Atom.of(r.nextInt(ids));
                boolean taken = r.nextBoolean();
                p.assertBranch(a.formula, taken);
                keep(taken ? a : a.not());
            } else if (what < 6 || what < 9 && points == 0 && marks.isEmpty()) {
                reset(r.nextInt(4), r);
            } else if (what < 7 || marks.isEmpty()) {
                p.push();
                marks.push(new long[] {points, kept.size()});
            } else {
                p.pop();
                long[] mark = marks.pop();
                points = mark[0];
                kept.subList((int) mark[1], kept.size()).clear();
            }
        }

        void ask(Random r) {
            Atom a = Atom.of(r.nextInt(ids));
            switch (r.nextInt(5)) {
                case 0 -> {
                    PathSolver.Branches b = p.branches(a.formula);
                    check(b.whenTrue(), points & a.points, a);
                    check(b.whenFalse(), points & ~a.points, a);
                }
                case 1 -> {
                    PathSolver.Validity e = p.entails(a.formula);
                    check(e == PathSolver.Validity.VALID ? UNSAT : e == PathSolver.Validity.INVALID ? SAT : UNKNOWN,
                            points & ~a.points, a);
                }
                case 2 -> {
                    PathSolver.Solution s = p.model(a.formula);
                    check(s.answer(), points & a.points, a);
                    if (s.answer() == SAT) {
                        Map<String, BigInteger> m = s.values();
                        int q = m.get("x").intValueExact() + 4 * m.get("y").intValueExact()
                                + 16 * m.get("z").intValueExact();
                        assertTrue(q >= 0 && q < 64 && (points & a.points & 1L << q) != 0, m + " " + a + kept);
                    }
                }
                default -> check(p.sat(a.formula), points & a.points, a);
            }
        }

        private void check(Answer answer, long solutions, Atom a) {
            asked++;
            if (answer == UNKNOWN) {
                unknown++;
            } else if (answer != (solutions != 0 ? SAT : UNSAT)) {
                throw new AssertionError("WRONG " + answer + " for " + a.formula + " under " + kept);
            }
        }
    }

    // ---- release of terms

    /** Many callers, a small heap, collections between and during questions. */
    static final class Attack {
        private Attack() {}

        /**
         * Prints OK if no answer was wrong.
         *
         * @param args seed, questions, callers, number of formulas, one fault in so many hook calls (0: none)
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            int seed = Integer.parseInt(args[0]);
            int questions = Integer.parseInt(args[1]);
            int callers = Integer.parseInt(args[2]);
            int ids = Integer.parseInt(args[3]);
            int fault = Integer.parseInt(args[4]);
            AtomicInteger thrown = new AtomicInteger();
            AtomicInteger inside = new AtomicInteger();
            AtomicInteger asked = new AtomicInteger();
            AtomicInteger unknown = new AtomicInteger();
            AtomicLong garbage = new AtomicLong();
            long begin = System.nanoTime();
            PathSolver p = new PathSolver();
            for (Place place : PLACES) {
                p.before(place, () -> {
                    int n = ThreadLocalRandom.current().nextInt(1 << 20);
                    if (n % 2_000 == 1) {
                        System.gc();
                        inside.incrementAndGet();
                    }
                    if (fault > 0 && ThreadLocalRandom.current().nextInt(fault) == 0) {
                        thrown.incrementAndGet();
                        throw new java.io.IOException("s2 fault");
                    }
                });
            }
            List<CompletableFuture<Integer>> all = new ArrayList<>();
            for (int k = 0; k < callers; k++) {
                Random r = new Random(1000L * seed + k);
                all.add(S2Support.start(() -> {
                    Mirror m = new Mirror(p.newContext(SymBool.of(true), List.of()), ids);
                    while (asked.get() < questions) {
                        for (int i = r.nextInt(3); i > 0; i--) {
                            m.change(r);
                        }
                        m.ask(r);
                        byte[][] pressure = new byte[r.nextInt(8)][16_384];
                        garbage.addAndGet(pressure.length);
                        asked.addAndGet(m.asked);
                        unknown.addAndGet(m.unknown);
                        m.asked = 0;
                        m.unknown = 0;
                        if (r.nextInt(500) == 0) {
                            m.p.close();
                            m = new Mirror(p.newContext(SymBool.of(true), List.of()), ids);
                        }
                    }
                    m.p.close();
                    return 0;
                }));
            }
            CompletableFuture<Void> done = CompletableFuture.allOf(all.toArray(new CompletableFuture<?>[0]));
            while (!done.isDone()) {
                System.gc();
                Thread.sleep(20);
            }
            done.join();
            p.close();
            long collections = ManagementFactory.getGarbageCollectorMXBeans().stream()
                    .mapToLong(GarbageCollectorMXBean::getCollectionCount).sum();
            System.out.println("ATTACK " + String.join(" ", args) + ": questions " + asked + ", unknown " + unknown
                    + ", faults " + thrown + ", collections " + collections + ", in the solver thread " + inside
                    + ", " + (System.nanoTime() - begin) / 1_000_000_000 + " s, ended " + p.terminated());
            assertEquals(thrown.get(), unknown.get());
            System.out.println("OK" + S2Support.natives());
        }
    }

    private static void attack(String... args) throws Exception {
        S2Support.child(600, List.of("-Xmx160m", "-XX:+UseSerialGC", "-XX:ErrorFile=/dev/stdout"), Attack.class, args)
                .ok("\nOK");
    }

    /** Few formulas, so that a term is built again while the last one of its kind is released. */
    @Test
    void t55a_releaseWithoutFaults() throws Exception {
        attack("1", "8000", "6", "40", "0");
    }

    /** Each fault replaces the context, also under the prover of the other callers. */
    @Test
    void t55b_releaseWithFaults() throws Exception {
        attack("2", "20000", "6", "300", "3000");
    }

    // ---- faults at each place and occurrence

    /** The same steps each time, in two contexts; the number of questions without an answer. */
    private static int steps(Mirror a, Mirror b, long seed) {
        Random r = new Random(seed);
        a.unknown = 0;
        b.unknown = 0;
        a.reset(2, r);
        b.reset(1, r);
        for (int i = 0; i < 14; i++) {
            Mirror m = r.nextInt(3) == 0 ? b : a;
            m.change(r);
            m.ask(r);
        }
        PathSolver.Solution s = a.p.model(SymBool.of(true));
        a.check(s.answer(), a.points, new Atom(SymBool.of(true), -1));
        return a.unknown + b.unknown;
    }

    @Test
    void t28c_anExceptionAtEachPlaceAndOccurrence() throws Exception {
        for (Place place : PLACES) {
            int total = 0;
            for (long seed = 0; seed < (place == Place.TRANSLATION ? 2 : 12); seed++) {
                try (PathSolver p = new PathSolver()) {
                    Mirror a = new Mirror(p, 200);
                    Mirror b = new Mirror(p.newContext(SymBool.of(true), List.of()), 200);
                    boolean fired = true;
                    for (int at = 0; fired; at++) {
                        int[] left = {at};
                        p.before(place, () -> {
                            if (left[0]-- == 0) {
                                throw new java.io.IOException("s2 fault");
                            }
                        });
                        int unknown = steps(a, b, seed);
                        fired = left[0] < 0;
                        assertEquals(fired ? 1 : 0, unknown, place + " " + at);
                        total += unknown;
                    }
                    p.before(place, null);
                }
            }
            System.out.println("OCCURRENCES " + place + " " + total);
            assertTrue(total > 15, place + " " + total);
        }
    }

    @Test
    void t28d_anErrorAtEachPlace() throws Exception {
        for (Place place : PLACES) {
            for (int at : new int[] {0, 1, 3}) {
                PathSolver p = new PathSolver();
                Mirror a = new Mirror(p, 200);
                Mirror b = new Mirror(p.newContext(SymBool.of(true), List.of()), 200);
                Error error = new OutOfMemoryError("s2");
                int[] left = {at};
                p.before(place, () -> {
                    if (left[0]-- == 0) {
                        throw error;
                    }
                });
                // The answers before the error are compared in steps.
                Failure f = assertThrows(Failure.class, () -> bounded(() -> {
                    for (long seed = 0; seed < 20; seed++) {
                        assertEquals(0, steps(a, b, seed));
                    }
                    return 0;
                }), place + " " + at);
                assertSame(error, f.getCause());
                p.before(place, null);
                assertSame(error, assertThrows(Failure.class, () -> bounded(() -> p.sat(a.number))).getCause());
                assertThrows(Failure.class, () -> bounded(() -> b.p.sat(b.number)));
                assertThrows(Failure.class, () -> p.reset(SymBool.of(true), List.of()));
                p.close();
                S2Support.awaitNoSolverThread();
            }
        }
    }

    // ---- no reaction outside a query

    @Test
    void t27i_noReactionOutsideAQuery() throws Exception {
        SymInt x = v("x");
        for (Place place : List.of(Place.TRANSLATION, Place.ASSERTION, Place.MODEL)) {
            try (PathSolver p = new PathSolver(2_000, 300)) {
                long number = p.reset(x.gt(0), List.of());
                p.push();
                CountDownLatch release = new CountDownLatch(1);
                p.before(place, release::await);
                assertEquals(UNKNOWN, bounded(() -> p.model(number, x.eq(5))).answer(), place.toString());
                assertTrue(p.unknownReason().contains("no reaction"), p.unknownReason());
                // The thread is still there. Changes are accepted, a question waits its time, no Failure.
                p.assertBranch(x.lt(9), true);
                assertEquals(UNKNOWN, bounded(() -> p.sat(number, x.eq(5))), place.toString());
                p.push();
                p.assertBranch(x.eq(7), true);
                // Hard, and given up before it began: it must not take the time of the next question.
                assertEquals(UNKNOWN, bounded(() -> p.sat(number, S2Support.pigeons(13, 12))), place.toString());
                p.before(place, null);
                CompletableFuture<Answer> waiting = S2Support.start(() -> p.sat(number, x.eq(5)));
                Thread.sleep(50);
                long begin = System.nanoTime();
                release.countDown();
                assertEquals(UNSAT, within(30, waiting), place + " " + p.unknownReason());
                long millis = (System.nanoTime() - begin) / 1_000_000;
                assertTrue(millis < 1_500, place + ": waited for a question that was given up, " + millis + " ms");
                assertEquals(SAT, p.sat(x.eq(7)));
                p.pop();
                assertEquals(SAT, p.sat(x.eq(5)));
                assertEquals(UNSAT, p.sat(x.eq(9)));
                p.pop();
                assertEquals(SAT, p.sat(x.eq(9)));
                assertEquals(UNSAT, p.sat(x.eq(0)));
            }
        }
    }

    // ---- changes in one thread, questions in others

    /** Each list makes n0 = n60; a part of a list, or none, does not. */
    @Test
    void t31c_noQuestionSeesAHalfList() throws Exception {
        int last = 60;
        List<SymBool> links = new ArrayList<>();
        for (int i = 1; i <= last; i++) {
            links.add(v("n" + i).eq(v("n" + (i - 1))));
        }
        SymBool[] chain = links.toArray(new SymBool[0]);
        SymInt first = v("n0");
        SymInt end = v("n" + last);
        try (PathSolver p = new PathSolver()) {
            AtomicLong number = new AtomicLong(p.reset(first.eq(0), list(chain)));
            AtomicInteger outdated = new AtomicInteger();
            AtomicInteger open = new AtomicInteger(3);
            AtomicInteger resets = new AtomicInteger();
            CompletableFuture<Integer> changes = S2Support.start(() -> {
                int i = 0;
                while (open.get() > 0) {
                    i++;
                    long next = p.reset(first.eq(i % 5), list(chain));
                    number.set(next);
                    p.push();
                    p.assertBranch(end.gt(i % 5), false);
                    p.pop();
                    resets.incrementAndGet();
                }
                return i;
            });
            List<CompletableFuture<Integer>> askers = new ArrayList<>();
            for (int k = 0; k < 3; k++) {
                askers.add(S2Support.start(() -> {
                    try {
                        for (int i = 0; i < 400;) {
                            Map<String, BigInteger> m;
                            try {
                                assertEquals(UNSAT, p.sat(number.get(), first.ne(end)));
                                assertEquals(UNSAT, p.sat(number.get(), end.gt(4)));
                                m = p.model(number.get(), SymBool.of(true)).values();
                            } catch (Stale e) {
                                outdated.incrementAndGet();
                                continue;
                            }
                            i++;
                            assertEquals(last + 1, m.size());
                            assertEquals(m.get("n0"), m.get("n" + last));
                        }
                    } finally {
                        open.decrementAndGet();
                    }
                    return 0;
                }));
            }
            for (CompletableFuture<Integer> a : askers) {
                within(120, a);
            }
            within(30, changes);
            System.out.println("CHANGES beside 3600 questions: " + resets + " resets, outdated " + outdated);
            assertTrue(resets.get() > 100);
        }
    }

    /** What was kept before a question began counts for it, whoever kept it. */
    @Test
    void t31d_aChangeCountsForEveryLaterQuestion() throws Exception {
        SymInt x = v("x");
        try (PathSolver p = new PathSolver()) {
            AtomicInteger kept = new AtomicInteger();
            CompletableFuture<Integer> changes = S2Support.start(() -> {
                for (int i = 1; i <= 400; i++) {
                    p.assertBranch(x.lt(i), false);
                    kept.set(i);
                    Thread.sleep(1);
                }
                return 0;
            });
            int differing = 0;
            while (!changes.isDone()) {
                int before = kept.get();
                assertEquals(before == 0 ? SAT : UNSAT, p.sat(x.eq(before == 0 ? 1_000 : before - 1)));
                differing += kept.get() != before ? 1 : 0;
            }
            within(30, changes);
            assertEquals(UNSAT, p.sat(x.eq(399)));
            assertEquals(SAT, p.sat(x.eq(400)));
            System.out.println("CHANGES during a question: " + differing);
        }
    }

    /** A change waits for the question of another caller. That question is about the older list. */
    @Test
    void t31e_aChangeDuringAQuestion() throws Exception {
        SymInt x = v("x");
        try (PathSolver p = new PathSolver()) {
            long number = p.reset(x.gt(0), List.of());
            CountDownLatch in = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            p.beforeQuery(() -> {
                in.countDown();
                release.await();
            });
            CompletableFuture<Answer> question = S2Support.start(() -> p.sat(number, x.eq(5)));
            within(30, S2Support.start(() -> {
                in.await();
                return 0;
            }));
            CompletableFuture<Integer> change = S2Support.start(() -> {
                p.assertBranch(number, x.eq(6), true);
                return 0;
            });
            Thread.sleep(500);
            assertEquals(false, change.isDone(), "a change during a question of another caller");
            p.beforeQuery(null);
            release.countDown();
            assertEquals(SAT, within(30, question));
            within(30, change);
            assertEquals(UNSAT, p.sat(x.eq(5)));
            assertEquals(SAT, p.sat(x.eq(6)));
        }
    }

    /** F6: the same terms again must not cost heap. The code of round 2 ended both within 5,000 questions. */
    @Test
    void t53d_repeatedQuestionsKeepTheHeap() throws Exception {
        for (String kind : List.of("model", "reset")) {
            S2Support.Child c = S2Support.child(300, List.of("-Xmx64m"), Grow.class, kind, "2", "4000");
            c.ok("\nDONE");
            List<Integer> heap = java.util.regex.Pattern.compile("Java heap (\\d+) MB").matcher(c.out()).results()
                    .map(m -> Integer.parseInt(m.group(1))).toList();
            assertEquals(3, heap.size());
            assertTrue(heap.get(2) - heap.get(1) < 10, heap + " MB");
        }
    }

    // ---- memory

    /** Prints the memory after each 100,000 questions of one context. */
    static final class Grow {
        private Grow() {}

        /**
         * Prints one line for each step.
         *
         * @param args the kind of the questions, the number of steps, the questions of one step
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            SymInt x = v("x");
            int step = Integer.parseInt(args[2]);
            int kept = 100;
            List<SymBool> conditions = new ArrayList<>();
            for (int i = 0; i < kept; i++) {
                conditions.add(v("k" + i).ge(i));
            }
            SymBool[] all = conditions.toArray(new SymBool[0]);
            PathSolver p = new PathSolver();
            if (args[0].equals("model")) {
                p.reset(x.gt(0), list(all));
            }
            for (int s = 0; s <= Integer.parseInt(args[1]); s++) {
                long begin = System.nanoTime();
                for (int i = 0; s > 0 && i < step; i++) {
                    if (args[0].equals("reset")) {
                        p.reset(x.gt(0), list(all));
                    }
                    int c = args[0].equals("different") ? (s - 1) * step + i + 1 : 1 + i % 20;
                    Answer answer = args[0].equals("model") ? p.model(x.eq(c)).answer() : p.sat(x.eq(c));
                    if (answer != SAT) {
                        System.out.println("ANSWER " + answer + " " + p.unknownReason());
                        return;
                    }
                }
                long millis = (System.nanoTime() - begin) / 1_000_000;
                long resident = S2Support.residentMb();
                Runtime r = Runtime.getRuntime();
                System.out.println("GROW " + args[0] + " " + (long) s * step + " questions: resident " + resident
                        + " MB, Java heap " + (r.totalMemory() - r.freeMemory() >> 20) + " MB, step " + millis + " ms");
            }
            p.close();
            System.out.println("DONE" + S2Support.natives());
        }
    }
}
