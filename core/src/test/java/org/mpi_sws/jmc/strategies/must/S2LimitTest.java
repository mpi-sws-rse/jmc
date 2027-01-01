package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2StaleTest.field;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.c;
import static org.mpi_sws.jmc.strategies.must.S2Support.holds;
import static org.mpi_sws.jmc.strategies.must.S2Support.n;
import static org.mpi_sws.jmc.strategies.must.S2Support.pigeons;
import static org.mpi_sws.jmc.strategies.must.S2Support.start;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;
import static org.mpi_sws.jmc.strategies.must.S2Support.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;
import org.mpi_sws.jmc.strategies.must.SolverService.Place;
import org.sosy_lab.common.ShutdownManager;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Constructor;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/** Round 5, tests 64 to 68: the end of a time limit, the queue, and what they leave for the next question. */
@ExtendWith(S2Support.Clean.class)
class S2LimitTest {

    private static final SymInt X = v("x");

    /** Interrupts Z3 through JavaSMT, as the caller does, at a given time. */
    private static final class Striker implements AutoCloseable {
        private volatile long at;
        private volatile PathSolver target;
        private volatile boolean end;
        private final CompletableFuture<Integer> done = start(() -> {
            while (!end) {
                long when = at;
                if (when == 0) {
                    Thread.onSpinWait();
                    continue;
                }
                Object service = field(target, "service");
                ShutdownManager m = (ShutdownManager) field(service, "shutdown");
                ReentrantLock lock = (ReentrantLock) field(service, "contextLock");
                while (System.nanoTime() < when) {
                    Thread.onSpinWait();
                }
                at = 0;
                // As the service does: without the lock, Z3 would be interrupted in a context that is being freed.
                if (lock.tryLock()) {
                    try {
                        if (m != null && m == field(service, "shutdown")) {
                            m.requestShutdown("s2");
                        }
                    } catch (RuntimeException e) {
                        // An error state of the solver thread, read by Z3's Java part after the interrupt was sent.
                    } finally {
                        lock.unlock();
                    }
                }
            }
            return 0;
        });

        /** After {@code nanos}; called in the solver thread, which keeps the context. */
        void in(PathSolver p, long nanos) {
            target = p;
            at = System.nanoTime() + nanos;
        }

        @Override
        public void close() throws Exception {
            end = true;
            within(5, done);
        }
    }

    // ---- 64

    /** Tells how many first interrupts were forgotten; fails if one question does not end in time. */
    static String forced(long seed, int questions, int most) throws Exception {
        long limit = 300;
        long grace = 2_000;
        Random r = new Random(seed);
        SymBool hard = pigeons(12, 11);
        int forgotten = 0;
        long slowest = 0;
        try (PathSolver p = new PathSolver(limit, grace); Striker s = new Striker()) {
            p.reset(X.gt(0), List.of());
            for (int i = 0; i < questions; i++) {
                long d = r.nextInt(most);
                p.beforeQuery(() -> s.in(p, d));
                long begin = System.nanoTime();
                assertEquals(UNKNOWN, p.sat(hard));
                long millis = (System.nanoTime() - begin) / 1_000_000;
                p.beforeQuery(null);
                slowest = Math.max(slowest, millis);
                forgotten += millis > limit ? 1 : 0;
                assertTrue(millis < limit + grace / 2, "question " + i + ": " + millis + " ms " + p.unknownReason());
                if (millis > limit || i % 10 == 0) {
                    assertEquals(UNSAT, p.sat(X.eq(0)), p.unknownReason());
                    assertEquals(SAT, p.sat(X.eq(1)), p.unknownReason());
                }
            }
        }
        return "FORCED questions " + questions + ", first interrupt forgotten " + forgotten + ", slowest " + slowest
                + " ms";
    }

    @Test
    void t64a_anInterruptAtTheBeginOfAQuery() throws Exception {
        System.out.println(forced(1, 200, 20_000));
    }

    @Test
    void t64b_anInterruptWhileAModelIsRead() throws Exception {
        List<SymBool> all = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            all.add(v("m" + i).times(3).eq(3 * i + 3));
        }
        int[] seen = new int[2];
        try (PathSolver p = new PathSolver(5_000, 1_000); Striker s = new Striker()) {
            Random r = new Random(2);
            p.reset(TRUE, S2Support.list(all.toArray(new SymBool[0])));
            for (int i = 0; i < 1_000; i++) {
                long d = r.nextInt(2_000_000);
                p.before(Place.MODEL, () -> s.in(p, d));
                PathSolver.Solution m = p.model(TRUE);
                p.before(Place.MODEL, null);
                if (m.answer() == UNKNOWN) {
                    seen[0]++;
                    assertTrue(m.values().isEmpty());
                    continue;
                }
                seen[1]++;
                assertEquals(SAT, m.answer());
                assertEquals(150, m.values().size());
                for (int j = 0; j < 150; j++) {
                    assertEquals(big(j + 1), m.values().get("m" + j), "WRONG model " + i);
                }
            }
        }
        System.out.println("MODEL interrupted: unknown " + seen[0] + ", right " + seen[1]);
        assertTrue(seen[0] > 20 && seen[1] > 20);
    }

    /** Ends queries of a few ms at a random time: from outside, and by Z3's own limit, which comes first here. */
    static String ended(long seed, int questions) throws Exception {
        Random r = new Random(seed);
        SymBool[] none = {pigeons(6, 5), pigeons(7, 6), pigeons(8, 7)};
        Map<String, Integer> how = new TreeMap<>();
        for (boolean outside : new boolean[] {true, false}) {
            // A quarter of 3 ms is 0, and the limit of Z3 is rounded down.
            try (PathSolver p = outside ? new PathSolver(10_000, 2_000) : new PathSolver(10_000, 3);
                    Striker s = new Striker()) {
                p.reset(X.gt(0), List.of());
                for (int i = 0; i < questions; i++) {
                    SymBool f = none[r.nextInt(3)];
                    boolean some = r.nextInt(4) == 0;
                    if (some) {
                        f = f.or(X.times(3).eq(3 * (1 + r.nextInt(50))));
                    }
                    if (outside) {
                        long d = r.nextInt(r.nextBoolean() ? 1_000_000 : 20_000_000);
                        p.beforeQuery(() -> s.in(p, d));
                    } else {
                        p.setDeadline(System.nanoTime() + 5_000_000 + r.nextInt(25_000_000));
                    }
                    String what;
                    try {
                        Answer a = p.sat(f);
                        assertTrue(a == UNKNOWN || a == (some ? SAT : UNSAT), "WRONG " + a + " for a question that has "
                                + (some ? "a" : "no") + " solution, ended from outside: " + outside + ", question "
                                + i);
                        what = a == UNKNOWN ? "unknown " + p.unknownReason().replaceAll("\\d+", "N") : a.toString();
                    } catch (Failure e) {
                        what = "failure";
                        Thread.sleep(1);
                    }
                    how.merge((outside ? "outside: " : "own limit: ") + what, 1, Integer::sum);
                }
            }
        }
        return "ENDED " + how;
    }

    @Test
    void t64c_anEndedQueryIsNoAnswer() throws Exception {
        System.out.println(ended(3, 1_000));
    }

    /** An interrupt just before or after the begin of a query whose answer is known. Counts the answers. */
    static String window(long seed, int questions, int most) throws Exception {
        Random r = new Random(seed);
        SymBool none = pigeons(6, 5);
        Map<String, Integer> how = new TreeMap<>();
        try (PathSolver p = new PathSolver(10_000, 2_000); Striker s = new Striker()) {
            p.reset(X.gt(0), List.of());
            for (int i = 0; i < questions; i++) {
                boolean some = r.nextInt(4) == 0;
                long d = r.nextInt(most);
                p.beforeQuery(() -> s.in(p, d));
                Answer a = p.sat(some ? none.or(X.eq(5)) : none);
                boolean wrong = a != UNKNOWN && a != (some ? SAT : UNSAT);
                how.merge((wrong ? "WRONG " : "") + a + " of " + (some ? "SAT" : "UNSAT"), 1, Integer::sum);
            }
        }
        return "WINDOW " + how;
    }

    @Test
    void t64d_anInterruptJustBeforeTheQuery() throws Exception {
        String s = window(4, 3_000, 20_000);
        System.out.println(s);
        assertTrue(!s.contains("WRONG"), s);
    }

    // ---- 65

    @Test
    void t65a_noLimitReachesALaterQuery() throws Exception {
        SymBool slow = null;
        long needs = 0;
        for (int i = 6; needs < 400; i++) {
            slow = pigeons(i, i - 1);
            try (PathSolver p = new PathSolver()) {
                p.sat(X.eq(1));
                long begin = System.nanoTime();
                assertEquals(UNSAT, p.sat(slow));
                needs = (System.nanoTime() - begin) / 1_000_000;
            }
        }
        System.out.println("SLOW question: " + needs + " ms");
        for (int kind = 0; kind < 3; kind++) {
            try (PathSolver p = new PathSolver(60_000, 40)) {
                p.reset(X.gt(0), List.of());
                PathSolver other = p.newContext(X.gt(1), List.of());
                // Nothing is asked before: the first limit in this context is the short one.
                PathSolver first = kind == 1 ? other : p;
                Answer a = UNKNOWN;
                while (a == UNKNOWN) {
                    p.setDeadline(System.nanoTime() + 60_000_000);
                    a = first.sat(X.eq(2));
                }
                assertEquals(SAT, a);
                p.clearDeadline();
                int generation = (int) field(field(p, "service"), "generation");
                if (kind < 2) {
                    assertEquals(UNSAT, p.sat(slow), p.unknownReason());
                } else {
                    assertEquals(new Branches(UNSAT, SAT), p.branches(slow), p.unknownReason());
                }
                assertEquals(generation, (int) field(field(p, "service"), "generation"));
                // And after a question that was ended.
                p.setDeadline(System.nanoTime() + 30_000_000);
                try {
                    first.sat(pigeons(12, 11));
                } finally {
                    p.clearDeadline();
                }
                Thread.sleep(200);
                assertEquals(UNSAT, p.sat(slow), p.unknownReason());
            }
        }
    }

    /**
     * Asks, and ends the call with an Error while it waits for the answer, 0.1 s after {@code begun} is set:
     * the caller is in a pool that calls {@code saturate} when it begins to wait. Without the 0.1 s the solver thread
     * can see before the query that nobody waits any more, and leaves it out.
     */
    private static void dieWaiting(AtomicLong begun, Runnable question) throws Exception {
        Error death = new Error("the caller dies");
        ForkJoinPool pool = new ForkJoinPool(1, ForkJoinPool.defaultForkJoinWorkerThreadFactory, null, false, 1, 1, 1,
                p -> {
                    long end = System.nanoTime() + 5_000_000_000L;
                    while (begun.get() == 0 && System.nanoTime() < end) {
                        Thread.onSpinWait();
                    }
                    // parkNanos may return early.
                    while (begun.get() != 0 && System.nanoTime() - begun.get() < 100_000_000L) {
                        LockSupport.parkNanos(begun.get() + 100_000_000L - System.nanoTime());
                    }
                    throw death;
                }, 60, TimeUnit.SECONDS);
        try {
            Throwable got = pool.submit(() -> {
                try {
                    question.run();
                    return null;
                } catch (Throwable e) {
                    return e;
                }
            }).get(10, TimeUnit.SECONDS);
            assertSame(death, got);
            assertTrue(begun.get() != 0, "the query has not begun");
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void t65b_theCallerDiesWhileItWaits() throws Exception {
        SymBool hard = pigeons(13, 12);
        for (int round = 0; round < 6; round++) {
            try (PathSolver p = new PathSolver(600, 800)) {
                long number = p.reset(X.gt(0), List.of());
                assertEquals(SAT, p.sat());
                AtomicLong begun = new AtomicLong();
                p.beforeQuery(() -> begun.compareAndSet(0, System.nanoTime()));
                dieWaiting(begun, () -> p.sat(number, hard));
                // Changes do not need the solver thread. They are of the state, not of the question that goes on.
                p.push();
                p.assertBranch(X.lt(5), true);
                p.push();
                p.assertBranch(X.eq(7), true);
                p.pop();
                if (round % 2 == 0) {
                    // Nobody calls. Own limit of the query: 600 + 800 / 4.
                    Object service = field(p, "service");
                    while (field(service, "current") != null) {
                        long millis = (System.nanoTime() - begun.get()) / 1_000_000;
                        assertTrue(millis < 800 + 300, "still there after " + millis + " ms");
                        Thread.sleep(2);
                    }
                    long millis = (System.nanoTime() - begun.get()) / 1_000_000;
                    System.out.println("ORPHAN ended after " + millis + " ms");
                    assertTrue(millis > 300, millis + " ms");
                    assertEquals(UNSAT, p.sat(X.eq(5)), p.unknownReason());
                } else {
                    // By its own limit it may be UNKNOWN; not wrong.
                    assertTrue(p.sat(X.eq(5)) != SAT);
                    assertEquals(UNSAT, p.sat(X.eq(5)), p.unknownReason());
                }
                assertEquals(SAT, p.sat(X.eq(4)));
                p.pop();
                assertEquals(SAT, p.sat(X.eq(5)));
                assertEquals(SAT, p.sat(X.eq(7)));
                assertEquals(UNSAT, p.sat(X.eq(0)));
            }
        }
    }

    // ---- 66, 67

    @Test
    void t66_noRequestIsLostOrServedTwice() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long number = p.reset(X.ge(0), S2Support.list(X.le(999)));
            AtomicInteger queries = new AtomicInteger();
            p.beforeQuery(queries::incrementAndGet);
            List<CompletableFuture<Integer>> callers = new ArrayList<>();
            for (int i = 0; i < 32; i++) {
                int own = i;
                callers.add(start(() -> {
                    for (int q = 0; q < 1_000; q++) {
                        int k = (own * 31 + q * 7) % 2_000;
                        assertEquals(k <= 999 ? SAT : UNSAT, p.sat(number, X.eq(k)));
                    }
                    return 0;
                }));
            }
            for (CompletableFuture<Integer> c : callers) {
                within(120, c);
            }
            assertEquals(32_000, queries.get());
            long begin = System.nanoTime();
            for (int q = 0; q < 200; q++) {
                p.sat(X.eq(q));
                Thread.sleep(1);
            }
            long millis = (System.nanoTime() - begin) / 1_000_000;
            System.out.println("HAND-OVER 200 questions " + millis + " ms");
            assertTrue(millis < 5_000, millis + " ms");
        }
    }

    /** The CPU time of an idle solver thread, in µs. */
    static long idle(long millis) throws Exception {
        try (PathSolver p = new PathSolver()) {
            p.sat(X.eq(1));
            long id = S2Support.solverThreads().get(0).getId();
            var threads = ManagementFactory.getThreadMXBean();
            Thread.sleep(200);
            long before = threads.getThreadCpuTime(id);
            Thread.sleep(millis);
            return (threads.getThreadCpuTime(id) - before) / 1_000;
        }
    }

    @Test
    void t67_anIdleSolverCostsNothing() throws Exception {
        long micros = idle(5_000);
        System.out.println("IDLE 5 s: " + micros + " us of CPU");
        assertTrue(micros < 50_000, micros + " us");
    }

    // ---- 68

    /** Conditions that fix all variables, so the evaluator knows every answer. */
    private static final class Known {
        private final PathSolver p;
        private final Map<String, BigInteger> values = new HashMap<>();
        private final ArrayDeque<String> levels = new ArrayDeque<>();
        private long number;

        Known(PathSolver p) {
            this.p = p;
        }

        void reset(Random r) {
            values.clear();
            levels.clear();
            List<MpLabel.Constraint> kept = new ArrayList<>();
            for (String name : List.of("x", "y", "z")) {
                values.put(name, new BigInteger(70, r).subtract(S2Support.p2(69)));
                kept.add(c(v(name).eq(n(values.get(name))), true));
            }
            number = p.reset(TRUE, kept);
        }

        void change(Random r) {
            if (levels.isEmpty() || levels.size() < 5 && r.nextBoolean()) {
                String name = "l" + levels.size();
                BigInteger value = big(r.nextInt(1_000));
                p.push(number);
                levels.push(name);
                p.assertBranch(number, v(name).ne(n(value)), false);
                values.put(name, value);
            } else {
                p.pop(number);
                values.remove(levels.pop());
            }
        }

        SymBool question(Random r) {
            SymInt sum = SymInt.of(0);
            BigInteger at = BigInteger.ZERO;
            for (Map.Entry<String, BigInteger> e : values.entrySet()) {
                int k = r.nextInt(7) - 3;
                sum = sum.plus(v(e.getKey()).times(k));
                at = at.add(e.getValue().multiply(big(k)));
            }
            SymInt bound = n(at.add(big(r.nextInt(3) - 1)));
            return switch (r.nextInt(3)) {
                case 0 -> sum.eq(bound);
                case 1 -> sum.lt(bound);
                default -> bound.le(sum);
            };
        }

        /** Asks; whether there was an answer. */
        boolean ask(Random r, SymBool f, boolean some) {
            Answer right = some ? SAT : UNSAT;
            switch (r.nextInt(4)) {
                case 0 -> {
                    Branches b = p.branches(number, f);
                    Answer other = some ? UNSAT : SAT;
                    assertTrue(b.whenTrue() == right || b.whenTrue() == UNKNOWN, "WRONG " + b + " " + f);
                    assertTrue(b.whenFalse() == other || b.whenFalse() == UNKNOWN, "WRONG " + b + " " + f);
                    return b.whenTrue() != UNKNOWN && b.whenFalse() != UNKNOWN;
                }
                case 1 -> {
                    PathSolver.Solution s = p.model(number, f);
                    if (s.answer() != UNKNOWN) {
                        assertEquals(right, s.answer(), "WRONG " + f);
                    }
                    if (s.answer() == SAT) {
                        values.forEach((name, value) -> assertEquals(value, s.values().get(name), "WRONG " + name));
                    }
                    return s.answer() != UNKNOWN;
                }
                default -> {
                    Answer a = p.sat(number, f);
                    assertTrue(a == right || a == UNKNOWN, "WRONG " + a + " " + f);
                    return a != UNKNOWN;
                }
            }
        }
    }

    /**
     * Until so many answers are given: callers with a context each, hard questions, and deadlines that end at random.
     */
    static String mixed(long seed, int answers, int callers, int hardOneIn, long limit, long grace) throws Exception {
        AtomicInteger right = new AtomicInteger();
        AtomicInteger unknown = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        AtomicInteger hards = new AtomicInteger();
        AtomicInteger directly = new AtomicInteger();
        // Whether the last question of any caller was ended.
        AtomicInteger last = new AtomicInteger();
        long begin = System.nanoTime();
        try (PathSolver first = new PathSolver(limit, grace)) {
            List<CompletableFuture<Integer>> all = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                Random r = new Random(seed * 100 + i);
                all.add(start(() -> {
                    Known k = null;
                    SymBool hard = pigeons(12, 11);
                    while (right.get() < answers) {
                        try {
                            if (k == null) {
                                Known made = new Known(first.newContext(TRUE, List.of()));
                                made.reset(r);
                                k = made;
                            }
                            if (r.nextInt(200) == 0) {
                                k.reset(r);
                            } else if (r.nextInt(6) == 0) {
                                k.change(r);
                            }
                            if (r.nextInt(100) == 0) {
                                first.setDeadline(System.nanoTime() + r.nextInt(40_000_000));
                            } else if (r.nextInt(20) == 0) {
                                first.clearDeadline();
                            }
                            SymBool f = k.question(r);
                            boolean some = holds(f, k.values);
                            if (r.nextInt(hardOneIn) == 0) {
                                hards.incrementAndGet();
                                f = hard.or(f);
                            }
                            boolean after = last.get() == 1;
                            if (k.ask(r, f, some)) {
                                right.incrementAndGet();
                                directly.addAndGet(after ? 1 : 0);
                                last.set(0);
                            } else {
                                unknown.incrementAndGet();
                                last.set(1);
                            }
                        } catch (Failure e) {
                            // Refused without effect: the state is not known only if a reset or change was refused.
                            assertTrue(e.getMessage().contains("no reaction in a query"), e.toString());
                            failures.incrementAndGet();
                            if (k != null) {
                                k.p.close();
                                k = null;
                            }
                            Thread.sleep(1);
                        }
                    }
                    return 0;
                }));
            }
            for (CompletableFuture<Integer> c : all) {
                within(20_000, c);
            }
        }
        return "MIXED seed " + seed + ": right " + right + ", unknown " + unknown + ", failures " + failures + ", hard "
                + hards + ", right after an unknown " + directly + ", " + (System.nanoTime() - begin) / 1_000_000_000
                + " s";
    }

    @Test
    void t68_shortQuestionsAfterTimeOuts() throws Exception {
        String s = mixed(1, 15_000, 6, 60, 25, 400);
        System.out.println(s);
        assertTrue(!s.contains(" unknown 0,") && !s.contains("after an unknown 0,"), s);
    }

    /** For long runs by hand. */
    static final class Mixed {
        private Mixed() {}

        /**
         * Prints OK if no answer was wrong.
         *
         * @param a seed, answers, callers, one hard question in so many, limit, grace
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            System.out.println(mixed(Long.parseLong(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2]),
                    Integer.parseInt(a[3]), Long.parseLong(a[4]), Long.parseLong(a[5])) + S2Support.natives() + "\nOK");
            System.exit(0);
        }
    }

    /** For long runs by hand: forced interrupts, ended queries, and the idle cost. */
    static final class Forced {
        private Forced() {}

        /**
         * Prints OK if each question ended in time and no answer was wrong.
         *
         * @param a nothing; or a seed; or seed and questions; or seed, questions and the longest delay in ns
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            String s = switch (a.length) {
                case 0 -> "IDLE 60 s: " + idle(60_000) + " us of CPU";
                case 1 -> window(Long.parseLong(a[0]), 40_000, 20_000);
                case 2 -> ended(Long.parseLong(a[0]), Integer.parseInt(a[1]));
                default -> forced(Long.parseLong(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2]));
            };
            System.out.println(s + S2Support.natives() + "\nOK");
            System.exit(0);
        }
    }

    /** What F9 left behind: a request in the queue whose caller could not wake the thread. */
    @Test
    @SuppressWarnings("unchecked")
    void t63e_aRequestWithoutAWakeUp() throws Exception {
        try (PathSolver p = new PathSolver()) {
            assertEquals(SAT, p.sat(X.eq(1)));
            Object service = field(p, "service");
            Constructor<?> made = Class.forName(SolverService.class.getName() + "$Request")
                    .getDeclaredConstructor(Callable.class, long.class);
            made.setAccessible(true);
            for (int i = 0; i < 5; i++) {
                Thread.sleep(150);
                Object request = made.newInstance((Callable<Integer>) () -> 7, 1_000L);
                ((Queue<Object>) field(service, "requests")).add(request);
                assertEquals(7, within(2, (CompletableFuture<Integer>) field(request, "done")));
            }
        }
    }

    /** Many overflows, until the methods are compiled; one caller at a time, and nobody else waits (F11). */
    @Test
    void t63d_theLockAfterStackOverflows() throws Exception {
        S2Support.child(300, List.of(), Overflow.class, "1", "2000", "1", "1", "stop").ok("\nOK");
    }

    /** For long runs by hand: the stacks of some callers end, others go on. */
    static final class Overflow {
        private Overflow() {}

        /**
         * Prints OK if no answer was wrong, and how often callers fell asleep.
         *
         * @param a seed, the number of overflows, callers, how many of them with overflows, and perhaps "stop"
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            int most = Integer.parseInt(a[1]);
            int callers = Integer.parseInt(a[2]);
            int bad = Integer.parseInt(a[3]);
            int[] sum = new int[6];
            // Loads the classes of a contended lock: an error while a class is loaded would be another subject.
            ReentrantLock some = new ReentrantLock(true);
            some.lock();
            CompletableFuture<Integer> second = start(() -> {
                some.lock();
                some.unlock();
                return 0;
            });
            Thread.sleep(100);
            some.unlock();
            within(5, second);
            for (int round = 0; sum[0] < most && round < 60; round++) {
                PathSolver p = new PathSolver(2_000, 1_000);
                AtomicInteger errors = new AtomicInteger();
                AtomicInteger right = new AtomicInteger();
                AtomicInteger unknown = new AtomicInteger();
                AtomicLong moved = new AtomicLong(System.nanoTime());
                List<CompletableFuture<Integer>> all = new ArrayList<>();
                for (int i = 0; i < callers; i++) {
                    boolean overflows = i < bad;
                    Random r = new Random(Long.parseLong(a[0]) * 100_000 + round * 100L + i);
                    all.add(start(() -> {
                        Known k = new Known(p.newContext(TRUE, List.of()));
                        k.reset(r);
                        while (errors.get() < 1_000) {
                            if (overflows) {
                                overflow(k, r, errors);
                            }
                            k.change(r);
                            SymBool f = k.question(r);
                            (k.ask(r, f, holds(f, k.values)) ? right : unknown).incrementAndGet();
                            moved.set(System.nanoTime());
                        }
                        return 0;
                    }));
                }
                ReentrantLock turn = (ReentrantLock) field(field(p, "service"), "turn");
                boolean asleep = false;
                while (!asleep && !all.stream().allMatch(CompletableFuture::isDone)) {
                    for (CompletableFuture<Integer> c : all) {
                        if (c.isCompletedExceptionally()) {
                            c.join();
                        }
                    }
                    asleep = System.nanoTime() - moved.get() > 6_000_000_000L;
                    Thread.sleep(20);
                }
                sum[0] += errors.get();
                sum[1] += right.get();
                sum[2] += unknown.get();
                if (asleep) {
                    sum[3]++;
                    boolean alive = Thread.getAllStackTraces().keySet().stream()
                            .anyMatch(t -> t.getName().equals("s2-deep"));
                    System.out.println("ASLEEP after " + errors + " errors: " + turn + ", a thread s2-deep alive "
                            + alive + ", waiting " + turn.getQueueLength());
                    CompletableFuture<Integer> close = start(() -> {
                        p.close();
                        return 0;
                    });
                    Thread.sleep(3_000);
                    long left = all.stream().filter(c -> !c.isDone()).count();
                    System.out.println("  3 s after close: returned " + close.isDone() + ", callers asleep " + left);
                    sum[4] += left > 0 ? 1 : 0;
                    if (a.length > 4) {
                        System.exit(1);
                    }
                } else {
                    for (CompletableFuture<Integer> c : all) {
                        c.join();
                    }
                    p.close();
                    Thread.sleep(200);
                }
                sum[5] += p.terminated() ? 0 : 1;
            }
            System.out.println("OVERFLOW callers " + callers + ", of them with errors " + bad + ": errors " + sum[0]
                    + ", right " + sum[1] + ", unknown " + sum[2] + ", solvers asleep " + sum[3]
                    + ", still after close " + sum[4] + ", solver threads left " + sum[5]
                    + S2Support.natives() + "\nOK");
            System.exit(0);
        }

        private static void overflow(Known k, Random r, AtomicInteger errors) throws Exception {
            int[] left = {r.nextInt(110)};
            SymBool f = k.question(r);
            Answer right = holds(f, k.values) ? SAT : UNSAT;
            Answer[] got = {UNKNOWN};
            StackOverflowError[] where = new StackOverflowError[1];
            Thread t = new Thread(null, () -> {
                try {
                    S2BoundTest.deep(() -> got[0] = k.p.sat(k.number, f), left);
                } catch (StackOverflowError e) {
                    errors.incrementAndGet();
                    where[0] = e;
                }
            }, "s2-deep", 300_000);
            t.start();
            t.join();
            if (where[0] != null && field(field(k.p, "service"), "turn").toString().contains("by thread s2-deep")) {
                System.out.println("LOCK LOST, the error was in " + List.of(where[0].getStackTrace()).subList(0, 7));
            }
            assertTrue(got[0] == UNKNOWN || got[0] == right, "WRONG " + got[0]);
        }
    }
}
