package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.bounded;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.start;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;
import static org.mpi_sws.jmc.strategies.must.S2Support.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/** Tests 30 to 36: many callers, the solver thread, close, interrupts. Every wait has a bound. */
@ExtendWith(S2Support.Clean.class)
class S2ThreadTest {

    private final SymInt x = v("x");

    /** The answer and the value are a function of the question, so an answer given to the wrong caller shows. */
    private void ask(PathSolver p, long number, Random r) {
        int k = r.nextInt(2301) - 100;
        SymBool f = x.times(2).eq(k);
        boolean some = k % 2 == 0 && k >= 0 && k <= 1998;
        switch (r.nextInt(4)) {
            case 0 -> assertEquals(some ? SAT : UNSAT, p.sat(number, f), f.toString());
            case 1 -> assertEquals(new Branches(some ? SAT : UNSAT, SAT), p.branches(number, f), f.toString());
            case 2 -> assertEquals(some ? PathSolver.Validity.INVALID : PathSolver.Validity.VALID,
                    p.entails(number, f.not()), f.toString());
            default -> {
                PathSolver.Solution s = p.model(number, f);
                assertEquals(some ? SAT : UNSAT, s.answer(), f.toString());
                if (some) {
                    assertEquals(big(k / 2), s.values().get("x"), f.toString());
                }
            }
        }
    }

    @Test
    void t30_answersAreNotMixed() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long number = p.reset(x.ge(0), list(x.le(999)));
            List<CompletableFuture<Integer>> callers = new ArrayList<>();
            for (int i = 0; i < 32; i++) {
                Random r = new Random(i);
                callers.add(start(() -> {
                    for (int q = 0; q < 200; q++) {
                        ask(p, number, r);
                    }
                    return 0;
                }));
            }
            for (CompletableFuture<Integer> c : callers) {
                within(120, c);
            }
        }
    }

    /** The same with a time limit that is often reached: still no answer of another question. */
    @Test
    void t30b_answersAreNotMixedByTimeOuts() throws Exception {
        try (PathSolver p = new PathSolver(40)) {
            long number = p.reset(x.ge(0), list(x.le(999)));
            SymBool hard = S2Support.pigeons(12, 11);
            int[] unknown = new int[1];
            List<CompletableFuture<Integer>> callers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Random r = new Random(i);
                callers.add(start(() -> {
                    for (int q = 0; q < 40; q++) {
                        int k = r.nextInt(2301) - 100;
                        boolean some = k % 2 == 0 && k >= 0 && k <= 1998;
                        SymBool f = x.times(2).eq(k);
                        if (r.nextInt(5) == 0) {
                            assertFalse(p.sat(number, hard) == SAT);
                        } else {
                            Answer a = p.sat(number, f);
                            assertTrue(a == UNKNOWN || a == (some ? SAT : UNSAT), f + " " + a);
                            synchronized (unknown) {
                                unknown[0] += a == UNKNOWN ? 1 : 0;
                            }
                        }
                    }
                    return 0;
                }));
            }
            for (CompletableFuture<Integer> c : callers) {
                within(120, c);
            }
            System.out.println("EASY QUESTIONS UNKNOWN AT 40 ms: " + unknown[0]);
        }
    }

    @Test
    void t31_theStateIsSharedByTheCallers() throws Exception {
        try (PathSolver p = new PathSolver()) {
            bounded(() -> {
                p.assertBranch(x.gt(0), true);
                return 0;
            });
            bounded(() -> {
                p.assertBranch(x.lt(3), true);
                return 0;
            });
            assertEquals(UNSAT, bounded(() -> p.sat(x.eq(3))));
            assertEquals(SAT, bounded(() -> p.sat(x.eq(2))));
        }
    }

    /** As documented: no other call is served between the two questions of {@code branches}. */
    @Test
    void t31b_bothOutcomesAreAboutTheSameConditions() throws Exception {
        try (PathSolver p = new PathSolver()) {
            AtomicBoolean end = new AtomicBoolean();
            AtomicLong number = new AtomicLong(p.reset(x.gt(0), List.of()));
            // By other resets: the question gets an answer about one list, or none.
            CompletableFuture<Integer> resetter = start(() -> {
                int changes = 0;
                for (; !end.get(); changes++) {
                    number.set(p.reset(changes % 2 == 0 ? x.le(0) : x.gt(0), List.of()));
                    // The lock is fair: without a pause every number is outdated when its question is served.
                    Thread.sleep(0, 100_000);
                }
                return changes;
            });
            int outdated = 0;
            for (int i = 0; i < 2000;) {
                try {
                    Branches b = p.branches(number.get(), x.gt(0));
                    assertTrue(b.equals(new Branches(SAT, UNSAT)) || b.equals(new Branches(UNSAT, SAT)), b.toString());
                    i++;
                } catch (PathSolver.Stale e) {
                    outdated++;
                }
            }
            end.set(true);
            assertTrue(within(30, resetter) > 100);
            System.out.println("BRANCHES outdated: " + outdated);
            // By changes under the same number: both outcomes are possible, or none.
            end.set(false);
            long last = p.reset(x.gt(0), List.of());
            CompletableFuture<Integer> changer = start(() -> {
                int changes = 0;
                for (; !end.get(); changes++) {
                    p.push(last);
                    p.assertBranch(last, x.lt(0), true);
                    p.pop(last);
                }
                return changes;
            });
            int none = 0;
            for (int i = 0; i < 2000; i++) {
                Branches b = p.branches(last, x.gt(5));
                assertEquals(b.whenTrue(), b.whenFalse());
                none += b.whenTrue() == UNSAT ? 1 : 0;
            }
            end.set(true);
            assertTrue(none > 100 && none < 1900, "both lists are to be met: " + none);
            assertTrue(within(30, changer) > 100);
        }
    }

    /** Solvers share nothing; they are also created and closed at the same time. */
    @Test
    void t32_severalSolvers() throws Exception {
        List<CompletableFuture<Integer>> callers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            int own = i;
            callers.add(start(() -> {
                for (int round = 0; round < 10; round++) {
                    try (PathSolver p = new PathSolver()) {
                        p.reset(x.eq(own), List.of());
                        for (int q = 0; q < 20; q++) {
                            int j = (own + q) % 8;
                            assertEquals(j == own ? SAT : UNSAT, p.sat(x.eq(j)));
                        }
                    }
                }
                return 0;
            }));
        }
        for (CompletableFuture<Integer> c : callers) {
            within(120, c);
        }
    }

    @Test
    void t33a_oneDaemonThread() throws Exception {
        List<Thread> before = List.copyOf(Thread.getAllStackTraces().keySet());
        try (PathSolver p = new PathSolver(); PathSolver q = new PathSolver()) {
            AtomicReference<Thread> seen = new AtomicReference<>();
            p.beforeQuery(() -> seen.set(Thread.currentThread()));
            assertEquals(SAT, p.sat(x.eq(1)));
            assertEquals(S2Support.THREAD, seen.get().getName());
            assertTrue(seen.get().isDaemon());
            assertFalse(seen.get() instanceof JmcThread);
            Thread first = seen.get();
            for (int i = 0; i < 5; i++) {
                assertEquals(UNSAT, bounded(() -> p.sat(x.eq(1).and(x.eq(2)))));
                assertEquals(first, seen.get());
            }
            assertEquals(SAT, q.sat(x.eq(1)));
            List<Thread> added = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> !before.contains(t) && !t.getName().equals("s2-caller")).toList();
            assertEquals(2, S2Support.solverThreads().size());
            assertEquals(2, added.size(), added.toString());
        }
    }

    /** A child that leaves its solver open. */
    static final class Open {
        private Open() {}

        /**
         * Asks, and returns without a close.
         *
         * @param args "busy" to return while Z3 works
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            PathSolver p = new PathSolver();
            System.out.println("ANSWER " + p.sat(v("x").eq(1)));
            if (args[0].equals("busy")) {
                CountDownLatch busy = new CountDownLatch(1);
                p.beforeQuery(busy::countDown);
                start(() -> p.sat(S2Support.pigeons(15, 14)));
                busy.await();
                Thread.sleep(Integer.parseInt(args[1]));
            }
            System.out.println("END");
        }
    }

    @Test
    void t33b_theJvmEndsWithAnOpenSolver() throws Exception {
        S2Support.child(60, List.of(), Open.class, "idle").ok("ANSWER SAT\nEND");
    }

    /** Added in phase 2: the JVM ends while Z3 is working. */
    @Test
    void t33c_theJvmEndsWithABusySolver() throws Exception {
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            S2Support.Child c = S2Support.child(60, List.of(), Open.class, "busy", "" + 50 * i);
            if (c.exit() != 0 || !c.out().contains("ANSWER SAT\nEND")) {
                bad.add("run " + i + " exit " + c.exit());
            }
        }
        assertEquals(List.of(), bad);
    }

    private static void closed(PathSolver p) {
        for (org.junit.jupiter.api.function.Executable e : List.<org.junit.jupiter.api.function.Executable>of(
                p::sat, () -> p.sat(TRUE), () -> p.branches(v("x").eq(1)), () -> p.entails(TRUE), () -> p.model(TRUE),
                () -> p.reset(TRUE, List.of()), () -> p.assertBranch(TRUE, true), p::push, p::pop,
                () -> p.newContext(TRUE, List.of()))) {
            assertEquals("the path solver is closed", assertThrows(Failure.class, e).getMessage());
        }
    }

    @Test
    void t34a_requestAfterCloseAndRepeatedClose() throws Exception {
        PathSolver p = new PathSolver();
        assertEquals(SAT, p.sat(x.eq(1)));
        p.close();
        S2Support.awaitNoSolverThread();
        assertTrue(p.terminated());
        bounded(() -> {
            closed(p);
            p.close();
            closed(p);
            return 0;
        });
        PathSolver q = new PathSolver();
        List<CompletableFuture<Integer>> closers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            closers.add(start(() -> {
                q.close();
                return 0;
            }));
        }
        for (CompletableFuture<Integer> c : closers) {
            within(30, c);
        }
        S2Support.awaitNoSolverThread();
        new PathSolver().close();
        S2Support.awaitNoSolverThread();
    }

    private static String outcome(java.util.concurrent.Callable<Answer> question) throws Exception {
        try {
            return question.call().toString();
        } catch (Failure e) {
            return e.getMessage();
        }
    }

    /** 16 callers wait behind a question that Z3 works on; close interrupts Z3. */
    @Test
    void t34b_closeWhileZ3IsBusy() throws Exception {
        for (int round = 0; round < 5; round++) {
            PathSolver p = new PathSolver();
            PathSolver other = p.newContext(x.eq(3), List.of());
            long[] numbers = {p.reset(TRUE, List.of()), other.reset(x.eq(3), List.of())};
            CountDownLatch busy = new CountDownLatch(1);
            p.beforeQuery(busy::countDown);
            List<CompletableFuture<String>> callers = new ArrayList<>();
            callers.add(start(() -> outcome(() -> p.sat(numbers[0], S2Support.pigeons(15, 14)))));
            busy.await();
            for (int i = 0; i < 16; i++) {
                PathSolver s = i % 2 == 0 ? p : other;
                long number = numbers[i % 2];
                callers.add(start(() -> outcome(() -> s.sat(number, x.eq(1)))));
            }
            Thread.sleep(100 * round);
            long begin = System.nanoTime();
            p.close();
            long millis = (System.nanoTime() - begin) / 1_000_000;
            List<String> results = new ArrayList<>();
            for (CompletableFuture<String> c : callers) {
                results.add(within(30, c));
            }
            System.out.println("CLOSE while busy: " + millis + " ms " + results.stream().distinct().toList());
            assertTrue(millis < 10_000, millis + " ms");
            assertTrue(results.stream().allMatch("the path solver is closed"::equals), results.toString());
            S2Support.awaitNoSolverThread();
        }
    }

    /** The thread does not react at all: close and the callers still return. */
    @Test
    void t34c_closeWhileTheThreadIsStuck() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch busy = new CountDownLatch(1);
        PathSolver p = new PathSolver(60_000, 500);
        p.beforeQuery(() -> {
            busy.countDown();
            release.await();
        });
        List<CompletableFuture<String>> callers = new ArrayList<>();
        callers.add(start(() -> outcome(() -> p.sat(x.eq(1)))));
        busy.await();
        for (int i = 0; i < 16; i++) {
            callers.add(start(() -> outcome(() -> p.sat(x.eq(1)))));
        }
        Thread.sleep(200);
        long begin = System.nanoTime();
        bounded(() -> {
            p.close();
            return 0;
        });
        assertTrue((System.nanoTime() - begin) / 1_000_000 < 5_500);
        for (CompletableFuture<String> c : callers) {
            assertEquals("the path solver is closed", within(30, c));
        }
        release.countDown();
        S2Support.awaitNoSolverThread();
        assertTrue(p.terminated());
    }

    @Test
    void t34f_questionsRaceWithClose() throws Exception {
        int[] answered = new int[1];
        for (int i = 0; i < 1000; i++) {
            PathSolver p = new PathSolver();
            CountDownLatch go = new CountDownLatch(1);
            CompletableFuture<String> a = start(() -> {
                go.countDown();
                String s = "";
                for (int q = 0; q < 50 && !s.startsWith("the"); q++) {
                    s = outcome(() -> p.sat(x.gt(0)));
                    assertTrue(s.equals("SAT") || s.equals("the path solver is closed"), s);
                }
                return s;
            });
            go.await();
            if (i % 4 != 0) {
                Thread.sleep(0, 200_000 * (i % 4));
            }
            p.close();
            answered[0] += within(30, a).equals("SAT") ? 1 : 0;
            assertEquals("the path solver is closed", outcome(() -> p.sat(x.gt(0))));
        }
        System.out.println("RACES that ended before the close: " + answered[0]);
    }

    @Test
    void t34g_closeByAnInterruptedCaller() throws Exception {
        PathSolver p = new PathSolver();
        assertEquals(SAT, p.sat(x.eq(1)));
        assertTrue(bounded(() -> {
            Thread.currentThread().interrupt();
            p.close();
            return Thread.currentThread().isInterrupted();
        }));
        S2Support.awaitNoSolverThread();
    }

    @Test
    void t35_interruptedCallers() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long number = p.reset(x.ge(0), list(x.le(999)));
            // set before the call
            assertTrue(bounded(() -> {
                for (int i = 0; i < 50; i++) {
                    Thread.currentThread().interrupt();
                    ask(p, number, new Random(i));
                    assertTrue(Thread.interrupted(), "the interrupt is lost");
                }
                return true;
            }));
            // during the call
            AtomicBoolean end = new AtomicBoolean();
            AtomicReference<Thread> victim = new AtomicReference<>();
            CompletableFuture<Integer> caller = start(() -> {
                victim.set(Thread.currentThread());
                int seen = 0;
                for (int i = 0; i < 1000; i++) {
                    ask(p, number, new Random(i));
                    seen += Thread.interrupted() ? 1 : 0;
                }
                return seen;
            });
            CompletableFuture<Integer> witness = start(() -> {
                for (int i = 0; i < 500; i++) {
                    ask(p, number, new Random(7000 + i));
                    assertFalse(Thread.currentThread().isInterrupted());
                }
                return 0;
            });
            CompletableFuture<Integer> interrupter = start(() -> {
                int sent = 0;
                while (!end.get()) {
                    if (victim.get() != null) {
                        victim.get().interrupt();
                        sent++;
                    }
                    Thread.sleep(0, 100_000);
                }
                return sent;
            });
            int seen = within(120, caller);
            within(120, witness);
            end.set(true);
            System.out.println("INTERRUPTS sent " + within(30, interrupter) + ", seen after a call " + seen);
            assertTrue(seen > 100, seen + " interrupts seen");
            // one interrupt during a long call
            CountDownLatch busy = new CountDownLatch(1);
            p.beforeQuery(() -> {
                busy.countDown();
                Thread.sleep(500);
            });
            AtomicReference<Thread> t = new AtomicReference<>();
            CompletableFuture<Boolean> slow = start(() -> {
                t.set(Thread.currentThread());
                assertEquals(SAT, p.sat(number, x.eq(1)));
                return Thread.currentThread().isInterrupted();
            });
            busy.await();
            t.get().interrupt();
            assertTrue(within(30, slow), "the interrupt is lost");
            p.beforeQuery(null);
            // the levels are as before
            p.push();
            p.assertBranch(x.eq(1), true);
            p.pop();
            assertThrows(IllegalStateException.class, p::pop);
            assertEquals(UNSAT, p.sat(x.eq(1000)));
            assertEquals(SAT, p.sat(x.eq(999)));
        }
    }

    /** A call from the solver thread itself would wait for ever. */
    @Test
    void t35b_aCallFromTheSolverThreadIsRefused() throws Exception {
        try (PathSolver p = new PathSolver()) {
            AtomicReference<Throwable> seen = new AtomicReference<>();
            p.beforeQuery(() -> {
                try {
                    p.sat(x.eq(1));
                } catch (Throwable e) {
                    seen.set(e);
                }
            });
            assertEquals(SAT, bounded(() -> p.sat(x.eq(1))));
            assertTrue(seen.get() instanceof IllegalStateException, "" + seen.get());
        }
    }

    /** Creates a solver where that is not possible. */
    static final class NoZ3 {
        private NoZ3() {}

        /**
         * Prints what the constructor does.
         *
         * @param args none
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            try {
                bounded(PathSolver::new);
                System.out.println("CREATED");
            } catch (Failure e) {
                System.out.println("FAILURE " + e.getMessage() + " / cause " + e.getCause());
            }
            S2Support.awaitNoSolverThread();
            System.out.println("NO THREAD");
        }
    }

    @Test
    void t36_noHalfBuiltSolver() throws Exception {
        String without = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .filter(e -> !e.contains("javasmt-solver-z3")).collect(Collectors.joining(File.pathSeparator));
        S2Support.Child c = S2Support.child(60, without, List.of(), NoZ3.class);
        c.ok("NO THREAD");
        assertTrue(c.out().contains("FAILURE the path solver cannot be started: ") && !c.out().contains("cause null"),
                c.out());
    }
}
