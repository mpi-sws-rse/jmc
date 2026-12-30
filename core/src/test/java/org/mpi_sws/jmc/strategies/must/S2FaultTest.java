package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.bounded;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;
import org.mpi_sws.jmc.strategies.must.PathSolver.Validity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;

/** Tests 25 to 29: "unknown", time limits, faults. A wrong SAT or UNSAT is excluded everywhere. */
@ExtendWith(S2Support.Clean.class)
class S2FaultTest {

    /** Allowed for the scheduling of threads on a loaded machine. */
    private static final long SLACK = 5_000;

    private final SymInt x = v("x");
    private final SymInt y = v("y");

    /** The kept condition is {@code x > 0} here, on one level below {@code x < 9}. */
    private void usable(PathSolver p) {
        assertEquals(SAT, p.sat(x.lt(x.plus(1))));
        assertEquals(UNSAT, p.sat(x.plus(1).le(x)));
        assertEquals(new Branches(UNSAT, SAT), p.branches(x.lt(1)));
        assertEquals(UNSAT, p.sat(x.eq(9)));
        assertEquals(SAT, p.sat(x.eq(8)));
        p.pop();
        assertEquals(SAT, p.sat(x.eq(9)));
        assertEquals(UNSAT, p.sat(x.eq(0)));
        p.push();
        p.assertBranch(x.lt(9), true);
        assertEquals(UNSAT, p.sat(x.eq(9)));
    }

    /** The number of the reset, for the calls from other threads. */
    private long prepare(PathSolver p) {
        long number = p.reset(x.gt(0), List.of());
        p.push(number);
        p.assertBranch(number, x.lt(9), true);
        return number;
    }

    @Test
    void t25_injectedUnknown() throws Exception {
        try (PathSolver p = new PathSolver()) {
            prepare(p);
            assertNull(p.unknownReason());
            p.injectUnknown(0);
            assertEquals(new Branches(UNKNOWN, SAT), p.branches(x.lt(1)));
            assertTrue(p.unknownReason().contains("injected unknown"), p.unknownReason());
            p.injectUnknown(1);
            assertEquals(new Branches(UNSAT, UNKNOWN), p.branches(x.lt(1)));
            p.injectUnknown(0);
            assertEquals(Validity.UNKNOWN, p.entails(x.gt(0)));
            assertEquals(Validity.VALID, p.entails(x.gt(0)));
            p.injectUnknown(0);
            PathSolver.Solution s = p.model(x.eq(3));
            assertEquals(UNKNOWN, s.answer());
            assertTrue(s.values().isEmpty());
            p.injectUnknown(0);
            assertEquals(UNKNOWN, p.sat());
            usable(p);
        }
    }

    @Test
    void t26_afterUnknownNothingIsLost() throws Exception {
        try (PathSolver p = new PathSolver()) {
            prepare(p);
            PathSolver other = p.newContext(y.eq(5), List.of());
            assertEquals(SAT, other.sat());
            for (int i = 0; i < 20; i++) {
                p.injectUnknown(0);
                assertEquals(UNKNOWN, p.sat(x.eq(1)));
                // before any other question: the levels
                if (i % 2 == 0) {
                    p.pop();
                    p.push();
                    p.assertBranch(x.lt(9), true);
                }
                usable(p);
                assertEquals(UNSAT, other.sat(y.ne(5)));
                assertEquals(SAT, other.sat(x.eq(0)));
                assertNull(other.unknownReason());
            }
        }
    }

    // ---- time limits

    private record Timed(Answer answer, long millis) {}

    private static Timed timed(PathSolver p, long number, SymBool f) throws Exception {
        long begin = System.nanoTime();
        Answer a = bounded(() -> p.sat(number, f));
        return new Timed(a, (System.nanoTime() - begin) / 1_000_000);
    }

    /** H1 of S2-TESTS.md: no solution, and hard. */
    @Test
    void t27a_timeLimitOfAnUnsatisfiableQuestion() throws Exception {
        try (PathSolver p = new PathSolver(200)) {
            long number = prepare(p);
            int unknown = 0;
            for (int pigeons = 9; pigeons <= 14; pigeons++) {
                SymBool hard = S2Support.pigeons(pigeons, pigeons - 1);
                for (int i = 0; i < 3; i++) {
                    Timed t = timed(p, number, hard);
                    System.out.println("PIGEONS " + pigeons + " " + t);
                    assertNotEquals(SAT, t.answer);
                    assertTrue(t.millis < 200 + 5_000 + SLACK, t.toString());
                    unknown += t.answer == UNKNOWN ? 1 : 0;
                    // At once: a late answer must not be taken for this one.
                    assertEquals(SAT, p.sat(x.eq(5)));
                    assertEquals(UNSAT, p.sat(x.eq(-5)));
                }
            }
            assertTrue(unknown > 0, "the limit was never reached");
            usable(p);
        }
    }

    /** H2 of S2-TESTS.md: a solution is planted. */
    @Test
    void t27b_timeLimitOfASatisfiableQuestion() throws Exception {
        try (PathSolver p = new PathSolver(200)) {
            long number = prepare(p);
            int unknown = 0;
            for (int seed = 0; seed < 8; seed++) {
                Timed t = timed(p, number, planted(seed));
                System.out.println("PLANTED " + seed + " " + t);
                assertNotEquals(UNSAT, t.answer);
                assertTrue(t.millis < 200 + 5_000 + SLACK, t.toString());
                unknown += t.answer == UNKNOWN ? 1 : 0;
                assertEquals(UNSAT, p.sat(x.eq(-5)));
                assertEquals(SAT, p.sat(x.eq(5)));
            }
            assertTrue(unknown > 0, "the limit was never reached");
            usable(p);
        }
    }

    static SymBool planted(int seed) {
        Random r = new Random(seed);
        boolean[] in = new boolean[40];
        SymBool f = TRUE;
        for (int j = 0; j < in.length; j++) {
            in[j] = r.nextBoolean();
            f = f.and(v("b" + j).ge(0)).and(v("b" + j).le(1));
        }
        for (int i = 0; i < 4; i++) {
            SymInt sum = SymInt.of(0);
            long total = 0;
            for (int j = 0; j < in.length; j++) {
                int a = r.nextInt(100);
                sum = sum.plus(v("b" + j).times(a));
                total += in[j] ? a : 0;
            }
            f = f.and(sum.eq(total));
        }
        return f;
    }

    /**
     * Limits from very short to ample, so that the interrupt meets every phase: translation, assertion, query, model.
     * The condition fixes x_1500 = 1500.
     */
    @Test
    void t27c_theInterruptMeetsEveryPhase() throws Exception {
        List<MpLabel.Constraint> chain = new ArrayList<>();
        for (int i = 1; i <= 1500; i++) {
            chain.addAll(list(v("x" + i).eq(v("x" + (i - 1)).plus(1))));
        }
        int[] count = new int[3];
        for (long limit : new long[] {1, 2, 3, 5, 8, 12, 20, 30, 50, 80, 120, 200, 400, 1000}) {
            try (PathSolver p = new PathSolver(limit)) {
                long number = 0;
                for (int i = 0; i < 12; i++) {
                    if (i % 4 == 0) {
                        number = p.reset(v("x0").eq(0), chain);
                    }
                    boolean right = i % 2 == 0;
                    SymBool f = v("x1500").eq(right ? 1500 : 1499);
                    long last = number;
                    PathSolver.Solution s = bounded(() -> p.model(last, f));
                    count[s.answer().ordinal()]++;
                    if (s.answer() == UNKNOWN) {
                        assertTrue(s.values().isEmpty());
                        assertNotNull(p.unknownReason());
                    } else {
                        assertEquals(right ? SAT : UNSAT, s.answer(), "limit " + limit);
                        if (right) {
                            assertEquals(1501, s.values().size());
                            for (int k = 0; k <= 1500; k++) {
                                assertEquals(k, s.values().get("x" + k).intValueExact(), "limit " + limit);
                            }
                        }
                    }
                }
            }
        }
        System.out.println("PHASES sat, unsat, unknown " + Arrays.toString(count));
        assertTrue(count[0] > 0 && count[1] > 0 && count[2] > 0, Arrays.toString(count));
    }

    /** The solver thread itself is late but comes back within the grace time. */
    @Test
    void t27d_aLateAnswerIsNoAnswer() throws Exception {
        try (PathSolver p = new PathSolver(100, 20_000)) {
            long number = prepare(p);
            for (int i = 0; i < 5; i++) {
                p.beforeQuery(() -> Thread.sleep(600));
                assertEquals(UNKNOWN, bounded(() -> p.sat(number, x.eq(5))));
                p.beforeQuery(null);
                assertEquals(UNSAT, p.sat(x.eq(-5)));
                assertEquals(SAT, p.sat(x.eq(5)));
            }
            usable(p);
        }
    }

    /** The interrupt can come when the work is just done. It must not make the next question unknown. */
    @Test
    void t27h_anInterruptThatCameTooLate() throws Exception {
        SolverService service = new SolverService(500, 20_000);
        var constructor = PathSolver.class.getDeclaredConstructor(SolverService.class, boolean.class);
        constructor.setAccessible(true);
        try (PathSolver p = constructor.newInstance(service, true)) {
            prepare(p);
            for (int i = 0; i < 5; i++) {
                assertEquals(SAT, p.sat(x.eq(5)));
                assertEquals(7, bounded(() -> service.call(() -> {
                    Thread.sleep(900);
                    return 7;
                }, null)));
                assertEquals(i % 2 == 0 ? SAT : UNSAT, p.sat(x.eq(i % 2 == 0 ? 5 : 9)));
            }
            assertNull(p.unknownReason());
            usable(p);
        }
    }

    /** The solver thread does not come back within the grace time. */
    @Test
    void t27e_noReactionWithinTheGraceTime() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        PathSolver p = new PathSolver(100, 700);
        long number = prepare(p);
        p.beforeQuery(release::await);
        long begin = System.nanoTime();
        assertEquals(UNKNOWN, bounded(() -> p.sat(number, x.eq(5))));
        long millis = (System.nanoTime() - begin) / 1_000_000;
        assertTrue(millis >= 790 && millis < 800 + SLACK, millis + " ms");
        assertTrue(p.unknownReason().contains("no reaction"), p.unknownReason());
        for (int i = 0; i < 3; i++) {
            begin = System.nanoTime();
            assertThrows(Failure.class, () -> bounded(() -> p.sat(number, x.eq(5))));
            assertThrows(Failure.class, () -> bounded(() -> p.newContext(TRUE, List.of())));
            for (Runnable change : List.<Runnable>of(() -> p.reset(TRUE, List.of()), p::push, p::pop,
                    () -> p.assertBranch(x.eq(1), true))) {
                assertThrows(Failure.class, change::run);
            }
            // Six calls; if only one waited, that would take 800 ms.
            assertTrue((System.nanoTime() - begin) / 1_000_000 < 700, "not at once");
        }
        // The query returns: usable again, and the refused changes have changed nothing.
        p.beforeQuery(null);
        release.countDown();
        assertEquals(SAT, bounded(() -> {
            while (true) {
                try {
                    return p.sat(number, x.eq(5));
                } catch (Failure e) {
                    Thread.sleep(5);
                }
            }
        }));
        usable(p);
        // Again, and closed while the thread is stuck.
        CountDownLatch second = new CountDownLatch(1);
        p.beforeQuery(second::await);
        assertEquals(UNKNOWN, bounded(() -> p.sat(number, x.eq(5))));
        assertThrows(Failure.class, () -> bounded(() -> p.sat(number, x.eq(5))));
        begin = System.nanoTime();
        bounded(() -> {
            p.close();
            return 0;
        });
        assertTrue((System.nanoTime() - begin) / 1_000_000 < 700 + SLACK);
        assertEquals(false, p.terminated());
        second.countDown();
        S2Support.awaitNoSolverThread();
        assertTrue(p.terminated());
    }

    /** A time-out while a chain of additions is kept, in a JVM of its own, since the thread outlives the close. */
    static final class DeepTimeOut {
        private DeepTimeOut() {}

        /**
         * Reports the time of the answer, what the next question gets, and the time of the close.
         *
         * @param args the length of the chain
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            SymInt t = v("x");
            for (int i = 0; i < Integer.parseInt(args[0]); i++) {
                t = t.plus(1);
            }
            PathSolver p = new PathSolver(1_000);
            long number = p.reset(t.gt(0), List.of());
            assertEquals(SAT, p.sat());
            Timed hard = timed(p, number, S2Support.pigeons(13, 12));
            String next;
            try {
                next = "" + p.sat(t.lt(0));
            } catch (Failure e) {
                next = "FAILURE";
            }
            long begin = System.nanoTime();
            p.close();
            System.out.println("DEEP " + args[0] + " " + hard.answer + " " + hard.millis + " ms, next " + next
                    + ", close " + (System.nanoTime() - begin) / 1_000_000 + " ms, ended " + p.terminated());
            System.out.println(hard.answer + "/" + next);
            assertTrue(hard.millis < 6_000 + SLACK && (System.nanoTime() - begin) / 1_000_000 < 3_000);
        }
    }

    /** Contract of 2026-12-26, second version: the next question is answered, and the close is quick. */
    @Test
    void t27g_timeOutWithADeepTerm() throws Exception {
        for (String size : List.of("1000", "20000")) {
            S2Support.Child c = S2Support.child(120, List.of(), DeepTimeOut.class, size);
            c.ok("\nUNKNOWN/UNSAT");
            c.ok("ended true");
        }
    }

    /** As documented for the constructor. */
    @Test
    void t27f_limits() {
        assertThrows(IllegalArgumentException.class, () -> new PathSolver(0));
        assertThrows(IllegalArgumentException.class, () -> new PathSolver(-1));
        assertEquals(60_000, PathSolver.DEFAULT_LIMIT_MILLIS);
        try (PathSolver p = new PathSolver(Long.MAX_VALUE)) {
            assertEquals(SAT, p.sat(x.eq(5)));
            assertEquals(UNSAT, p.sat(x.eq(x.plus(1))));
        }
    }

    // ---- faults

    @Test
    void t28a_exceptions() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long number = prepare(p);
            List<SolverService.Hook> hooks = List.of(
                    () -> {
                        throw new java.io.IOException("s2 fault");
                    },
                    () -> {
                        throw new IllegalStateException("s2 fault");
                    },
                    () -> {
                        throw new InterruptedException("s2 fault");
                    });
            for (SolverService.Hook hook : hooks) {
                p.beforeQuery(hook);
                assertEquals(UNKNOWN, bounded(() -> p.sat(number, x.eq(1))));
                assertTrue(p.unknownReason().contains("s2 fault"), p.unknownReason());
                assertTrue(bounded(() -> p.model(number, x.eq(1))).values().isEmpty());
                // A condition kept while every question fails is not lost.
                p.push();
                p.assertBranch(x.eq(4), true);
                assertEquals(UNKNOWN, bounded(() -> p.sat(number, x.eq(1))));
                p.beforeQuery(null);
                assertEquals(UNSAT, p.sat(x.eq(1)));
                assertEquals(SAT, p.sat(x.eq(4)));
                p.pop();
                usable(p);
            }
        }
    }

    @Test
    void t28b_errors() throws Exception {
        for (Error error : List.of(new StackOverflowError("s2"), new OutOfMemoryError("s2"), new AssertionError("s2"),
                new NoClassDefFoundError("s2"))) {
            PathSolver p = new PathSolver();
            long number = prepare(p);
            PathSolver other = p.newContext(TRUE, List.of());
            long otherNumber = other.reset(TRUE, List.of());
            p.beforeQuery(() -> {
                throw error;
            });
            Failure f = assertThrows(Failure.class, () -> bounded(() -> p.sat(number, x.eq(1))));
            assertSame(error, f.getCause());
            p.beforeQuery(null);
            // All later calls, of every kind and context.
            assertSame(error, assertThrows(Failure.class, () -> bounded(() -> p.sat(number, x.eq(1)))).getCause());
            assertThrows(Failure.class, () -> bounded(() -> other.sat(otherNumber)));
            assertThrows(Failure.class, () -> bounded(() -> p.branches(number, x.eq(1))));
            assertThrows(Failure.class, () -> bounded(() -> p.newContext(TRUE, List.of())));
            assertThrows(Failure.class, () -> bounded(() -> {
                p.push(number);
                return 0;
            }));
            bounded(() -> {
                other.close();
                p.close();
                p.close();
                return 0;
            });
            S2Support.awaitNoSolverThread();
            assertTrue(p.terminated());
            assertThrows(Failure.class, p::sat);
        }
    }

    @Test
    void t29_nullArguments() {
        try (PathSolver p = new PathSolver()) {
            prepare(p);
            assertThrows(NullPointerException.class, () -> p.sat(null));
            assertThrows(NullPointerException.class, () -> p.branches(null));
            assertThrows(NullPointerException.class, () -> p.entails(null));
            assertThrows(NullPointerException.class, () -> p.model(null));
            assertThrows(NullPointerException.class, () -> p.assertBranch(null, true));
            assertThrows(NullPointerException.class, () -> p.assertBranch(null, false));
            assertThrows(NullPointerException.class, () -> p.reset(null, List.of()));
            assertThrows(NullPointerException.class, () -> p.reset(TRUE, null));
            assertThrows(NullPointerException.class, () -> p.reset(TRUE, Collections.singletonList(null)));
            assertThrows(NullPointerException.class, () -> p.newContext(null, List.of()));
            assertThrows(NullPointerException.class, () -> p.newContext(TRUE, null));
            usable(p);
            PathSolver.Solution s = p.model(x.eq(-1));
            assertEquals(UNSAT, s.answer());
            assertTrue(s.values().isEmpty());
        }
    }
}
