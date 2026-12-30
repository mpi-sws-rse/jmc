package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.bounded;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.start;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;
import static org.mpi_sws.jmc.strategies.must.S2Support.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;
import org.mpi_sws.jmc.strategies.must.PathSolver.Stale;
import org.mpi_sws.jmc.strategies.must.SolverService.Place;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/** Round 4, tests 59 to 61: outdated calls, the deadline, and the release of all callers. */
@ExtendWith(S2Support.Clean.class)
class S2StaleTest {

    private static final long SLACK = 3_000;

    private final SymInt x = v("x");

    /** Every operation that takes the number of a reset; the first four change the conditions. */
    private Map<String, BiConsumer<PathSolver, Long>> numbered() {
        return Map.of("assert", (p, n) -> p.assertBranch(n, x.eq(77), true), "assert false",
                (p, n) -> p.assertBranch(n, x.eq(77), false), "push", (p, n) -> p.push(n), "pop", (p, n) -> p.pop(n),
                "sat()", (p, n) -> p.sat(n), "sat", (p, n) -> p.sat(n, x.eq(1)), "branches",
                (p, n) -> p.branches(n, x.eq(1)), "entails", (p, n) -> p.entails(n, x.eq(1)), "model",
                (p, n) -> p.model(n, x.eq(1)));
    }

    private Map<String, java.util.function.Consumer<PathSolver>> plain() {
        return Map.of("assert", p -> p.assertBranch(x.eq(77), true), "assert false",
                p -> p.assertBranch(x.eq(77), false), "push", PathSolver::push, "pop", PathSolver::pop, "sat()",
                PathSolver::sat, "sat", p -> p.sat(x.eq(1)), "branches", p -> p.branches(x.eq(1)), "entails",
                p -> p.entails(x.eq(1)), "model", p -> p.model(x.eq(1)));
    }

    /** The conditions are x = value on one level, which is open. */
    private void assertState(PathSolver p, long number, int value) {
        assertEquals(UNSAT, p.sat(number, x.ne(value)));
        assertEquals(SAT, p.sat(number, x.eq(value)));
        p.pop(number);
        assertEquals(SAT, p.sat(number, x.ne(value)));
        assertThrows(IllegalStateException.class, () -> p.pop(number));
        p.push(number);
        p.assertBranch(number, x.eq(value), true);
    }

    private long state(PathSolver p, int value) {
        long number = p.reset(TRUE, List.of());
        p.push();
        p.assertBranch(x.eq(value), true);
        return number;
    }

    /** With the outdated number, and without one from another thread: refused, and nothing changes. */
    @Test
    void t59a_everyOutdatedCallIsRefused() throws Exception {
        try (PathSolver p = new PathSolver()) {
            // Before the first reset: every thread, without a number.
            bounded(() -> {
                p.push();
                p.assertBranch(x.gt(5), true);
                assertEquals(UNSAT, p.sat(x.eq(5)));
                p.pop();
                return 0;
            });
            assertEquals(SAT, p.sat(x.eq(5)));
            long old = state(p, 1);
            assertTrue(old > 0);
            assertState(p, old, 1);
            long now = state(p, 2);
            PathSolver other = p.newContext(TRUE, List.of());
            long foreign = state(other, 3);
            assertEquals(3, Set.of(old, now, foreign).size());
            for (var op : numbered().entrySet()) {
                for (long wrong : new long[] {old, foreign, 0, -1, now + 1_000_000}) {
                    assertThrows(Stale.class, () -> op.getValue().accept(p, wrong), op.getKey() + " " + wrong);
                    assertThrows(Stale.class, () -> bounded(() -> {
                        op.getValue().accept(p, wrong);
                        return 0;
                    }), op.getKey() + " " + wrong);
                }
                assertThrows(Stale.class, () -> op.getValue().accept(other, now), op.getKey());
                assertState(p, now, 2);
                assertState(other, foreign, 3);
            }
            for (var op : plain().entrySet()) {
                for (PathSolver s : List.of(p, other)) {
                    assertThrows(Stale.class, () -> bounded(() -> {
                        op.getValue().accept(s);
                        return 0;
                    }), op.getKey());
                }
                assertState(p, now, 2);
                assertState(other, foreign, 3);
            }
            // The right number from any thread; without one from the thread of the reset, also of a new context.
            bounded(() -> {
                assertState(p, now, 2);
                return 0;
            });
            assertEquals(UNSAT, p.sat(x.ne(2)));
            assertEquals(UNSAT, other.sat(x.ne(3)));
            // A reset in another thread moves the right to it.
            long moved = bounded(() -> p.reset(x.eq(4), List.of()));
            for (var op : plain().entrySet()) {
                assertThrows(Stale.class, () -> op.getValue().accept(p), op.getKey());
            }
            assertEquals(UNSAT, p.sat(moved, x.ne(4)));
        }
    }

    /** Threads of an ended execution wait for their turn, the reset comes before them. None is applied. */
    @Test
    void t59b_waitingCallsOfAnEndedExecution() throws Exception {
        for (var op : numbered().entrySet()) {
            try (PathSolver p = new PathSolver()) {
                long old = state(p, 1);
                CountDownLatch busy = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                p.beforeQuery(() -> {
                    busy.countDown();
                    release.await();
                });
                CompletableFuture<Answer> first = start(() -> p.sat(old, x.eq(1)));
                busy.await();
                CompletableFuture<Long> reset = start(() -> p.reset(x.ge(0), list(x.le(3))));
                waiting(p, 1);
                List<CompletableFuture<String>> late = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    late.add(start(() -> {
                        try {
                            op.getValue().accept(p, old);
                            return "applied";
                        } catch (Stale e) {
                            return "stale";
                        }
                    }));
                }
                waiting(p, 5);
                p.beforeQuery(null);
                release.countDown();
                assertEquals(SAT, within(30, first));
                long now = within(30, reset);
                for (CompletableFuture<String> c : late) {
                    assertEquals("stale", within(30, c), op.getKey());
                }
                for (int i = 0; i <= 3; i++) {
                    assertEquals(SAT, p.sat(now, x.eq(i)), op.getKey());
                }
                assertEquals(UNSAT, p.sat(now, x.eq(4)));
                assertThrows(IllegalStateException.class, () -> p.pop(now));
            }
        }
    }

    static Object field(Object of, String name) throws Exception {
        var f = of.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(of);
    }

    /** Until so many callers wait for their turn. */
    private static void waiting(PathSolver p, int callers) throws Exception {
        var turn = (java.util.concurrent.locks.ReentrantLock) field(field(p, "service"), "turn");
        long end = System.nanoTime() + 20_000_000_000L;
        while (turn.getQueueLength() < callers) {
            assertTrue(System.nanoTime() < end, "only " + turn.getQueueLength() + " wait");
            Thread.sleep(1);
        }
    }

    private record Execution(long number, int value) {}

    /**
     * 100,000 executions; tasks go on with the numbers of old ones. Everything a task keeps names its own execution, so
     * a call applied to another one makes the conditions contradict each other.
     */
    @Test
    void t59c_racesWithResets() throws Exception {
        int rounds = 100_000;
        SymInt y = v("y");
        try (PathSolver p = new PathSolver()) {
            Execution[] now = {new Execution(p.reset(x.eq(0), List.of()), 0)};
            var shared = new java.util.concurrent.atomic.AtomicReference<>(now[0]);
            AtomicInteger refused = new AtomicInteger();
            AtomicInteger served = new AtomicInteger();
            AtomicInteger open = new AtomicInteger(1);
            List<CompletableFuture<Integer>> tasks = new ArrayList<>();
            for (int k = 0; k < 4; k++) {
                int kind = k;
                tasks.add(start(() -> {
                    for (int i = 0; open.get() > 0; i++) {
                        Execution e = shared.get();
                        try {
                            switch ((i + kind) % 5) {
                                case 0 -> p.assertBranch(e.number, y.eq(e.value), true);
                                case 1 -> p.assertBranch(e.number, y.ne(e.value), false);
                                case 2 -> assertEquals(SAT, p.sat(e.number, x.eq(e.value)));
                                case 3 -> assertEquals(new Branches(UNSAT, SAT), p.branches(e.number, x.ne(e.value)));
                                default -> {
                                    p.push(e.number);
                                    p.assertBranch(e.number, y.eq(e.value), true);
                                }
                            }
                            served.incrementAndGet();
                        } catch (Stale s) {
                            refused.incrementAndGet();
                        }
                    }
                    return 0;
                }));
            }
            for (int i = 1; i <= rounds; i++) {
                long number = p.reset(x.eq(i), List.of());
                shared.set(new Execution(number, i));
                if (i % 4 == 0) {
                    assertEquals(SAT, p.sat(y.eq(i)), "round " + i);
                    assertEquals(UNSAT, p.sat(x.ne(i)), "round " + i);
                }
            }
            open.set(0);
            for (CompletableFuture<Integer> t : tasks) {
                within(30, t);
            }
            System.out.println("RACES " + rounds + " resets, served " + served + ", refused " + refused);
            assertTrue(refused.get() > 1_000 && served.get() > 1_000);
        }
    }

    // ---- the deadline

    private static long in(long millis) {
        return System.nanoTime() + millis * 1_000_000;
    }

    private record Timed<T>(T result, long millis) {}

    private static <T> Timed<T> timed(java.util.concurrent.Callable<T> body) throws Exception {
        long begin = System.nanoTime();
        T result = bounded(body);
        return new Timed<>(result, (System.nanoTime() - begin) / 1_000_000);
    }

    @Test
    void t60a_afterTheDeadline() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long n = p.reset(x.gt(0), List.of());
            PathSolver other = p.newContext(x.gt(1), List.of());
            assertEquals(SAT, p.sat());
            // Set through one context, for all of them.
            other.setDeadline(in(-1));
            AtomicInteger queries = new AtomicInteger();
            p.beforeQuery(queries::incrementAndGet);
            Timed<Branches> b = timed(() -> p.branches(n, x.eq(1)));
            assertEquals(new Branches(UNKNOWN, UNKNOWN), b.result);
            assertTrue(b.millis < 500, b.toString());
            assertTrue(p.unknownReason().contains("deadline"), p.unknownReason());
            assertEquals(UNKNOWN, other.sat());
            assertEquals(PathSolver.Validity.UNKNOWN, p.entails(TRUE));
            assertEquals(UNKNOWN, p.model(TRUE).answer());
            assertTrue(p.model(TRUE).values().isEmpty());
            assertEquals(0, queries.get());
            // The conditions can be changed, and count afterwards.
            p.push();
            p.assertBranch(x.lt(3), true);
            p.clearDeadline();
            assertEquals(UNSAT, p.sat(x.eq(3)));
            assertEquals(SAT, p.sat(x.eq(2)));
            assertEquals(UNSAT, other.sat(x.eq(1)));
            p.pop();
            assertEquals(SAT, p.sat(x.eq(3)));
            long later = p.reset(x.eq(9), List.of());
            p.setDeadline(in(60_000));
            assertEquals(UNSAT, p.sat(later, x.eq(3)));
        }
    }

    /** The limit is 60 s, the deadline ends the question; after clearing, the limit of the constructor counts again. */
    @Test
    void t60b_theDeadlineEndsAQuestion() throws Exception {
        var hard = S2Support.pigeons(14, 13);
        try (PathSolver p = new PathSolver()) {
            long n = p.reset(x.gt(0), List.of());
            for (int wait : new int[] {30, 200, 700}) {
                p.setDeadline(in(wait));
                Timed<Branches> b = timed(() -> p.branches(n, hard));
                assertEquals(new Branches(UNKNOWN, UNKNOWN), b.result);
                assertTrue(b.millis >= wait - 20 && b.millis < wait + SLACK, wait + " " + b);
                p.clearDeadline();
                assertEquals(UNSAT, p.sat(x.eq(0)));
                assertEquals(SAT, p.sat(x.eq(1)));
            }
        }
        try (PathSolver p = new PathSolver(300)) {
            long n = p.reset(x.gt(0), List.of());
            p.setDeadline(in(60_000));
            Timed<Answer> t = timed(() -> p.sat(n, hard));
            assertTrue(t.result == UNKNOWN && t.millis >= 290 && t.millis < 300 + SLACK, t.toString());
            p.setDeadline(in(20));
            t = timed(() -> p.sat(n, hard));
            assertTrue(t.result == UNKNOWN && t.millis < 290, t.toString());
            p.clearDeadline();
            t = timed(() -> p.sat(n, hard));
            assertTrue(t.result == UNKNOWN && t.millis >= 290 && t.millis < 300 + SLACK, t.toString());
        }
    }

    /** It counts for later questions, so for one that waits for its turn, and not for the one being served. */
    @Test
    void t60c_setWhileAQuestionIsServed() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long n = p.reset(x.gt(0), List.of());
            CountDownLatch busy = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            p.beforeQuery(() -> {
                busy.countDown();
                release.await();
            });
            CompletableFuture<Answer> served = start(() -> p.sat(n, x.eq(1)));
            busy.await();
            CompletableFuture<Answer> second = start(() -> p.sat(n, x.eq(1)));
            waiting(p, 1);
            // Does not wait for the question.
            assertTrue(timed(() -> {
                p.setDeadline(in(0));
                return 0;
            }).millis < 500);
            release.countDown();
            assertEquals(SAT, within(30, served));
            assertEquals(UNKNOWN, within(5, second));
        }
    }

    /** The thread does not react: one grace time of overrun, for several questions together. */
    @Test
    void t60d_theOverrunIsOneGraceTime() throws Exception {
        for (Place place : List.of(Place.TRANSLATION, Place.ASSERTION, Place.QUERY)) {
            PathSolver p = new PathSolver(60_000, 1_000);
            long n = p.reset(x.gt(0), List.of());
            CountDownLatch release = new CountDownLatch(1);
            p.before(place, release::await);
            p.setDeadline(in(200));
            Timed<Integer> t = timed(() -> {
                assertEquals(UNKNOWN, p.sat(n, x.eq(1)));
                for (int i = 0; i < 10; i++) {
                    if (place == Place.QUERY) {
                        assertThrows(Failure.class, () -> p.branches(n, x.eq(1)));
                    } else {
                        assertEquals(new Branches(UNKNOWN, UNKNOWN), p.branches(n, x.eq(1)));
                    }
                }
                return 0;
            });
            assertTrue(t.millis >= 1_150 && t.millis < 1_200 + 900, place + " " + t);
            p.before(place, null);
            release.countDown();
            p.clearDeadline();
            assertEquals(UNSAT, answered(p, n, 0));
            assertEquals(SAT, answered(p, n, 1));
            p.close();
        }
    }

    private Answer answered(PathSolver p, long n, int value) throws Exception {
        return bounded(() -> {
            while (true) {
                try {
                    return p.sat(n, x.eq(value));
                } catch (Failure e) {
                    Thread.sleep(5);
                }
            }
        });
    }

    // ---- close and errors

    /** One request holds the thread and was given up; the next is in the queue, others wait for their turn. */
    @Test
    void t61a_closeReleasesTheQueue() throws Exception {
        for (Place place : List.of(Place.TRANSLATION, Place.ASSERTION)) {
            PathSolver p = new PathSolver(60_000, 1_000);
            long n = p.reset(x.gt(0), List.of());
            CountDownLatch release = new CountDownLatch(1);
            p.before(place, release::await);
            p.setDeadline(in(50));
            assertEquals(UNKNOWN, bounded(() -> p.sat(n, x.eq(1))));
            p.clearDeadline();
            AtomicLong last = new AtomicLong();
            List<CompletableFuture<String>> callers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                callers.add(start(() -> {
                    try {
                        return "" + p.sat(n, x.eq(1));
                    } catch (Failure e) {
                        last.accumulateAndGet(System.nanoTime(), Math::max);
                        return e.getMessage();
                    }
                }));
            }
            waiting(p, 7);
            long begin = System.nanoTime();
            p.close();
            long closed = (System.nanoTime() - begin) / 1_000_000;
            for (CompletableFuture<String> c : callers) {
                assertEquals("the path solver is closed", within(5, c));
            }
            long released = (last.get() - begin) / 1_000_000;
            System.out.println("QUEUE " + place + ": all released after " + released + " ms, close " + closed + " ms");
            // None of them had begun: at once, not after the grace time.
            assertTrue(released < 700 && closed >= 900 && closed < 1_000 + SLACK, released + " " + closed);
            release.countDown();
            S2Support.awaitNoSolverThread();
        }
    }

    /** The other case: the caller of the stuck request still waits, so the others wait for the lock. */
    @Test
    void t61f_closeWhileARequestIsServed() throws Exception {
        for (Place place : List.of(Place.TRANSLATION, Place.QUERY)) {
            PathSolver p = new PathSolver(60_000, 1_000);
            long n = p.reset(x.gt(0), List.of());
            CountDownLatch busy = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            p.before(place, () -> {
                busy.countDown();
                release.await();
            });
            List<CompletableFuture<Long>> callers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                callers.add(start(() -> {
                    assertThrows(Failure.class, () -> p.sat(n, x.eq(1)));
                    return System.nanoTime();
                }));
                busy.await();
            }
            waiting(p, 7);
            long begin = System.nanoTime();
            p.close();
            long closed = (System.nanoTime() - begin) / 1_000_000;
            List<Long> times = new ArrayList<>();
            for (CompletableFuture<Long> c : callers) {
                times.add((within(5, c) - begin) / 1_000_000);
            }
            System.out.println("SERVED " + place + ": the callers failed after " + times + " ms, close " + closed);
            assertTrue(times.stream().allMatch(t -> t < 1_000 + SLACK));
            release.countDown();
            S2Support.awaitNoSolverThread();
        }
    }

    /** An Error in the thread while others wait: all get it at once. */
    @Test
    void t61b_anErrorReleasesTheQueue() throws Exception {
        PathSolver p = new PathSolver();
        long n = p.reset(x.gt(0), List.of());
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Error error = new OutOfMemoryError("s2");
        p.beforeQuery(() -> {
            busy.countDown();
            release.await();
            throw error;
        });
        List<CompletableFuture<Throwable>> callers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            callers.add(start(() -> assertThrows(Failure.class, () -> p.sat(n, x.eq(1))).getCause()));
            busy.await();
        }
        waiting(p, 7);
        long begin = System.nanoTime();
        release.countDown();
        for (CompletableFuture<Throwable> c : callers) {
            assertEquals(error, within(5, c));
        }
        assertTrue((System.nanoTime() - begin) / 1_000_000 < SLACK);
        S2Support.awaitNoSolverThread();
        p.close();
    }

    /** The same if the request that meets the error was given up before, and the next one is in the queue. */
    @Test
    void t61d_anErrorOfARequestThatWasGivenUp() throws Exception {
        PathSolver p = new PathSolver(60_000, 1_000);
        long n = p.reset(x.gt(0), List.of());
        CountDownLatch release = new CountDownLatch(1);
        Error error = new OutOfMemoryError("s2");
        p.before(Place.TRANSLATION, () -> {
            release.await();
            throw error;
        });
        p.setDeadline(in(50));
        assertEquals(UNKNOWN, bounded(() -> p.sat(n, x.eq(1))));
        p.clearDeadline();
        List<CompletableFuture<Throwable>> callers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            callers.add(start(() -> assertThrows(Failure.class, () -> p.sat(n, x.eq(1))).getCause()));
        }
        waiting(p, 7);
        release.countDown();
        for (CompletableFuture<Throwable> c : callers) {
            assertEquals(error, within(5, c));
        }
        S2Support.awaitNoSolverThread();
        p.close();
    }

    /** Closing races with a question of the same context: a prover made after the close would stay for ever. */
    @Test
    void t61e_closeRacesWithAQuestion() throws Exception {
        try (PathSolver p = new PathSolver()) {
            p.reset(x.gt(0), List.of());
            assertEquals(SAT, p.sat());
            int failed = 0;
            for (int i = 0; i < 3_000; i++) {
                PathSolver other = p.newContext(TRUE, List.of());
                long n = other.reset(x.eq(6), List.of());
                CountDownLatch go = new CountDownLatch(1);
                CompletableFuture<Integer> asker = start(() -> {
                    go.countDown();
                    try {
                        while (true) {
                            assertEquals(SAT, other.sat(n));
                        }
                    } catch (Failure e) {
                        return 1;
                    }
                });
                go.await();
                for (long end = System.nanoTime() + i % 50 * 10_000L; System.nanoTime() < end;) {
                    Thread.onSpinWait();
                }
                other.close();
                failed += within(30, asker);
            }
            assertEquals(3_000, failed);
            assertEquals(UNSAT, p.sat(x.eq(0)));
            assertEquals(1, ((Map<?, ?>) field(field(p, "service"), "provers")).size());
        }
    }

    /** A closed secondary context: its calls fail, also the one being served; no prover is left; the first goes on. */
    @Test
    void t61c_closeOfASecondaryContext() throws Exception {
        try (PathSolver p = new PathSolver()) {
            p.reset(x.gt(0), List.of());
            assertEquals(SAT, p.sat());
            Set<Integer> provers = new HashSet<>();
            for (int i = 0; i < 20; i++) {
                PathSolver other = p.newContext(x.eq(5), List.of());
                long n = other.reset(x.eq(6), List.of());
                if (i % 2 == 0) {
                    assertEquals(SAT, other.sat());
                }
                CountDownLatch busy = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                p.beforeQuery(() -> {
                    busy.countDown();
                    release.await();
                });
                CompletableFuture<Answer> served = start(() -> other.sat(n, x.eq(6)));
                busy.await();
                CompletableFuture<Answer> second = start(() -> other.sat(n, x.eq(6)));
                waiting(p, 1);
                bounded(() -> {
                    other.close();
                    other.close();
                    return 0;
                });
                p.beforeQuery(null);
                release.countDown();
                assertThrows(Failure.class, () -> within(30, served));
                assertThrows(Failure.class, () -> within(30, second));
                assertThrows(Failure.class, other::sat);
                assertThrows(Failure.class, () -> other.push(n));
                assertThrows(Failure.class, () -> other.reset(TRUE, List.of()));
                assertThrows(Failure.class, () -> other.newContext(TRUE, List.of()));
                assertEquals(UNSAT, p.sat(x.eq(0)));
                assertEquals(SAT, p.sat(x.eq(6)));
                provers.add(((Map<?, ?>) field(field(p, "service"), "provers")).size());
            }
            assertEquals(Set.of(1), provers);
            assertFalse(p.terminated());
            assertNotEquals(null, p.sat());
        }
    }
}
