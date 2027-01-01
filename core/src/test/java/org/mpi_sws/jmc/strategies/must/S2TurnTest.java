package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2StaleTest.field;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.start;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;
import static org.mpi_sws.jmc.strategies.must.S2Support.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;
import org.mpi_sws.jmc.strategies.must.PathSolver.Stale;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/** Rounds 6 to 10, tests 70 to 73: the turn of a caller, its loss, and the stack that is made sure of before it. */
@ExtendWith(S2Support.Clean.class)
class S2TurnTest {

    private static final SymInt X = v("x");
    /** For scheduling. */
    private static final long SLACK = 1_500;

    private static ReentrantLock lock(PathSolver p, String name) throws Exception {
        return (ReentrantLock) field(field(p, "service"), name);
    }

    /** What a stack overflow in the lock operation left behind before round R7. */
    private static void loseLock(PathSolver p, String name) throws Exception {
        ReentrantLock lock = lock(p, name);
        Thread t = new Thread(lock::lock, "s2-dead");
        t.start();
        t.join();
        assertTrue(lock.isLocked() && !lock.isHeldByCurrentThread());
    }

    private static long since(long begin) {
        return (System.nanoTime() - begin) / 1_000_000;
    }

    /** The time until {@code body} fails, in ms. */
    private static CompletableFuture<Long> failing(Runnable body) {
        return start(() -> {
            long begin = System.nanoTime();
            assertThrows(Failure.class, body::run);
            return since(begin);
        });
    }

    // ---- 70

    @Test
    void t70a_aDeadThreadHoldsTheTurn() throws Exception {
        PathSolver p = new PathSolver(200, 300);
        long n = p.reset(X.gt(0), List.of());
        assertEquals(SAT, p.sat());
        loseLock(p, "turn");
        List<CompletableFuture<Long>> all = List.of(failing(() -> p.sat(n, X.eq(1))), failing(() -> p.push(n)),
                failing(() -> p.branches(n, X.eq(1))), failing(() -> p.reset(TRUE, List.of())));
        List<Long> times = new ArrayList<>();
        for (CompletableFuture<Long> f : all) {
            times.add(within(40, f));
        }
        long later = within(5, failing(() -> p.sat(n, X.eq(1))));
        long begin = System.nanoTime();
        p.close();
        System.out.println("TURN LOST: Failure after " + times + " ms, a later call " + later + ", close "
                + since(begin));
        long bound = 3 * (200 + 300 + 3_000);
        assertTrue(times.stream().allMatch(t -> t > bound - 1_100 && t < bound + 1_000 + SLACK), times.toString());
        assertTrue(later < 1_000 + SLACK);
        S2Support.awaitNoSolverThread();
    }

    @Test
    void t70b_aDeadThreadHoldsTheTurnAndClose() throws Exception {
        PathSolver p = new PathSolver();
        long n = p.reset(X.gt(0), List.of());
        assertEquals(SAT, p.sat());
        loseLock(p, "turn");
        List<CompletableFuture<Long>> all = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            all.add(failing(() -> p.sat(n, X.eq(1))));
        }
        Thread.sleep(300);
        long begin = System.nanoTime();
        p.close();
        long close = since(begin);
        for (CompletableFuture<Long> f : all) {
            within(5, f);
        }
        System.out.println("TURN LOST, closed: close " + close + " ms, the callers ended " + since(begin)
                + " ms after it");
        assertTrue(close < SLACK && since(begin) < 1_000 + SLACK);
        S2Support.awaitNoSolverThread();
    }

    @Test
    void t70c_aDeadThreadHoldsTheContext() throws Exception {
        for (boolean closeOnly : new boolean[] {false, true}) {
            PathSolver p = new PathSolver(20_000, 6_000);
            long n = p.reset(X.gt(0), List.of());
            p.injectUnknown(0);
            assertEquals(UNKNOWN, p.sat());
            loseLock(p, "contextLock");
            long first = 0;
            long later = 0;
            if (!closeOnly) {
                // Needs a new context.
                first = within(30, failing(() -> p.sat(n, X.eq(1))));
                later = within(5, failing(() -> p.sat(n, X.eq(1))));
            }
            long begin = System.nanoTime();
            p.close();
            long close = since(begin);
            System.out.println("CONTEXT LOST: Failure after " + first + " ms, later " + later + ", close " + close);
            assertTrue(first < 5_000 + SLACK && later < SLACK && close < 5_000 + SLACK);
            S2Support.awaitNoSolverThread();
        }
    }

    /**
     * The first thread in the queue of a free lock, which does not come when the lock wakes it. It waits for a
     * condition of the lock, in a pool that calls {@code saturate} for such a wait, and stays in that call. A signal
     * puts it into the queue meanwhile. No deprecated method of {@link Thread} is needed.
     */
    private static final class Absent implements AutoCloseable {
        private final ReentrantLock lock;
        private final CountDownLatch end = new CountDownLatch(1);
        private final ForkJoinPool pool;
        private final Future<?> waiter;

        /** Returns when the thread is the first in the queue and the lock is free. */
        Absent(ReentrantLock lock) throws Exception {
            this.lock = lock;
            CountDownLatch waits = new CountDownLatch(1);
            pool = new ForkJoinPool(1, ForkJoinPool.defaultForkJoinWorkerThreadFactory, null, false, 1, 1, 1, p -> {
                waits.countDown();
                boolean done = false;
                while (!done) {
                    try {
                        end.await();
                        done = true;
                    } catch (InterruptedException e) {
                        // Nobody interrupts it, and it has to stay here.
                    }
                }
                return true;
            }, 60, TimeUnit.SECONDS);
            Condition condition = lock.newCondition();
            waiter = pool.submit(() -> {
                lock.lock();
                try {
                    condition.await();
                } finally {
                    lock.unlock();
                }
                return null;
            });
            assertTrue(waits.await(10, TimeUnit.SECONDS), "the pool was not asked");
            lock.lock();
            try {
                condition.signal();
                assertEquals(1, lock.getQueueLength());
            } finally {
                lock.unlock();
            }
            assertStillFirst();
        }

        void assertStillFirst() {
            assertTrue(lock.hasQueuedThreads() && !waiter.isDone(), "the first of the queue has come");
        }

        /** The thread goes on, gets the lock and ends. */
        @Override
        public void close() throws Exception {
            end.countDown();
            pool.shutdown();
            waiter.get(10, TimeUnit.SECONDS);
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void t70d_theFirstInTheQueueNeverRunsAgain() throws Exception {
        try (PathSolver p = new PathSolver()) {
            long n = p.reset(X.gt(0), List.of());
            assertEquals(SAT, p.sat());
            // Like a waiter that nobody wakes.
            try (Absent first = new Absent(lock(p, "turn"))) {
                long begin = System.nanoTime();
                List<CompletableFuture<Answer>> all = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    int k = i;
                    all.add(start(() -> p.sat(n, X.eq(k))));
                }
                for (int i = 0; i < 4; i++) {
                    assertEquals(i == 0 ? UNSAT : SAT, within(10, all.get(i)));
                }
                System.out.println("FIRST ASLEEP: 4 callers served after " + since(begin) + " ms");
                first.assertStillFirst();
            }
        }
    }

    /**
     * The time until the call ends, or -1 if it does not within {@code most} ms, for a caller that is interrupted every
     * {@code pause} ms.
     */
    private static long interrupted(boolean close, long most, long pause) throws Exception {
        PathSolver p = new PathSolver(200, 300);
        long n = p.reset(X.gt(0), List.of());
        assertEquals(SAT, p.sat());
        loseLock(p, "turn");
        Throwable[] got = new Throwable[1];
        Thread t = new Thread(() -> {
            try {
                p.sat(n, X.eq(1));
            } catch (Throwable e) {
                got[0] = e;
            }
        }, "s2-caller");
        t.setDaemon(true);
        t.start();
        long begin = System.nanoTime();
        while (t.isAlive() && since(begin) < most) {
            if (pause > 0) {
                t.join(pause);
            }
            t.interrupt();
            if (close && since(begin) > 1_000) {
                p.close();
            }
        }
        long time = t.isAlive() ? -1 : since(begin);
        p.close();
        // Without interrupts it ends in any case.
        t.join(10_000);
        assertTrue(!t.isAlive() && got[0] instanceof Failure, "" + got[0]);
        return time;
    }

    @Test
    void t70e_theCallerIsInterruptedAgainAndAgain() throws Exception {
        long closed = interrupted(true, 6_000, 300);
        long lost = interrupted(false, 20_000, 300);
        System.out.println("INTERRUPTED every 300 ms, lock lost: ends after " + lost + " ms, with close after 1 s: "
                + closed + " ms (-1: not at all)");
        assertTrue(closed > 0 && closed < 2_000 + SLACK, "closed: " + closed);
        assertTrue(lost > 0 && lost < 11_500 + SLACK, "lost: " + lost);
    }

    @Test
    void t70f_theCallerIsInterruptedMoreOften() throws Exception {
        for (long pause : new long[] {10, 1, 0}) {
            long closed = interrupted(true, 6_000, pause);
            long lost = interrupted(false, 40_000, pause);
            System.out.println("INTERRUPTED every " + pause + " ms, lock lost: ends after " + lost
                    + " ms, with close after 1 s: " + closed + " ms (-1: not at all)");
            assertTrue(closed > 0 && closed < 2_000 + SLACK, "closed: " + closed);
            assertTrue(lost > 9_400 && lost < (pause == 0 ? 40_000 : 11_500 + SLACK), "lost: " + lost);
        }
    }

    @Test
    void t70g_aSleeperIsFirstAndTheCallerIsInterrupted() throws Exception {
        try (PathSolver p = new PathSolver(200, 300)) {
            long n = p.reset(X.gt(0), List.of());
            assertEquals(SAT, p.sat());
            try (Absent first = new Absent(lock(p, "turn"))) {
                Object[] got = new Object[1];
                Thread t = new Thread(() -> {
                    try {
                        got[0] = p.sat(n, X.eq(0)) + " " + Thread.currentThread().isInterrupted();
                    } catch (Throwable e) {
                        got[0] = e;
                    }
                }, "s2-caller");
                t.setDaemon(true);
                t.start();
                long begin = System.nanoTime();
                while (t.isAlive() && since(begin) < 20_000) {
                    t.join(100);
                    t.interrupt();
                }
                long time = since(begin);
                System.out.println("FIRST ASLEEP, caller interrupted every 100 ms: " + got[0] + " after " + time
                        + " ms");
                assertEquals("UNSAT true", "" + got[0]);
                assertTrue(time < 1_000 + SLACK, "" + time);
                first.assertStillFirst();
            }
        }
    }

    // ---- 71

    @Test
    void t71a_longQuestionsAreNoFault() throws Exception {
        // One turn: twice about 1,950 ms. The bound: 3 (300 + 1,900 + 3,000) = 15.6 s; 7 turns take 27 s.
        try (PathSolver p = new PathSolver(300, 1_900)) {
            long n = p.reset(X.gt(0), list(X.lt(9)));
            p.beforeQuery(() -> Thread.sleep(1_950));
            long begin = System.nanoTime();
            List<CompletableFuture<Long>> all = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                all.add(start(() -> {
                    assertEquals(new PathSolver.Branches(UNKNOWN, UNKNOWN), p.branches(n, X.eq(1)));
                    return since(begin);
                }));
            }
            List<Long> times = new ArrayList<>();
            for (CompletableFuture<Long> f : all) {
                times.add(within(60, f));
            }
            System.out.println("LONG QUESTIONS: served after " + times);
            assertTrue(Collections.max(times) > 16_000);
            p.beforeQuery(null);
            assertEquals(SAT, p.sat(n, X.eq(8)));
            assertEquals(UNSAT, p.sat(n, X.eq(9)));
        }
    }

    @Test
    void t71b_aCallerThatIsSlowWithItsTurn() throws Exception {
        try (PathSolver p = new PathSolver(200, 200)) {
            long n = p.reset(X.gt(0), List.of());
            ReentrantLock turn = lock(p, "turn");
            CountDownLatch held = new CountDownLatch(1);
            CompletableFuture<Integer> slow = start(() -> {
                turn.lock();
                held.countDown();
                Thread.sleep(8_000);
                turn.unlock();
                return 0;
            });
            held.await();
            List<CompletableFuture<Answer>> all = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                all.add(start(() -> p.sat(n, X.eq(0))));
            }
            for (CompletableFuture<Answer> f : all) {
                assertEquals(UNSAT, within(20, f));
            }
            within(5, slow);
        }
    }

    @Test
    void t71c_interruptedCallersBehindASlowOne() throws Exception {
        // The bound is 10.2 s.
        try (PathSolver p = new PathSolver(200, 200)) {
            long n = p.reset(X.gt(0), List.of());
            ReentrantLock turn = lock(p, "turn");
            CountDownLatch held = new CountDownLatch(1);
            CompletableFuture<Integer> slow = start(() -> {
                turn.lock();
                held.countDown();
                Thread.sleep(8_000);
                turn.unlock();
                return 0;
            });
            held.await();
            List<Thread> threads = new ArrayList<>();
            Object[] got = new Object[6];
            for (int i = 0; i < 6; i++) {
                int k = i;
                Thread t = new Thread(() -> {
                    try {
                        got[k] = p.sat(n, X.eq(0)) + " " + Thread.currentThread().isInterrupted();
                    } catch (Throwable e) {
                        got[k] = e;
                    }
                }, "s2-caller");
                t.setDaemon(true);
                t.start();
                threads.add(t);
            }
            long begin = System.nanoTime();
            while (threads.stream().anyMatch(Thread::isAlive) && since(begin) < 20_000) {
                Thread.sleep(10);
                threads.forEach(Thread::interrupt);
            }
            System.out.println("INTERRUPTED behind a slow caller: " + List.of(got) + " after " + since(begin) + " ms");
            for (Object g : got) {
                assertEquals("UNSAT true", g);
            }
            within(5, slow);
        }
    }

    @Test
    void t71d_theJvmIsStopped() throws Exception {
        S2Support.Child c = S2Support.child(120, List.of(), Frozen.class);
        c.ok("\nOK");
    }

    /** Each close of a context wakes the solver thread. That must not shorten its wait for the lock of the context. */
    @Test
    void t71e_contextsAreClosedWhileTheContextIsLocked() throws Exception {
        try (PathSolver p = new PathSolver(20_000, 2_000)) {
            long n = p.reset(X.gt(0), List.of());
            List<PathSolver> contexts = new ArrayList<>();
            for (int i = 0; i < 100_000; i++) {
                contexts.add(p.newContext(TRUE, List.of()));
            }
            p.injectUnknown(0);
            assertEquals(UNKNOWN, p.sat());
            ReentrantLock lock = lock(p, "contextLock");
            CompletableFuture<Answer> question;
            int closed = 0;
            lock.lock();
            try {
                // Needs a new context.
                question = start(() -> p.sat(n, X.eq(0)));
                Thread.sleep(20);
                long begin = System.nanoTime();
                while (since(begin) < 300) {
                    if (closed < contexts.size()) {
                        contexts.get(closed++).close();
                    }
                    long next = System.nanoTime() + 2_500;
                    while (System.nanoTime() < next) {
                        Thread.onSpinWait();
                    }
                }
            } finally {
                lock.unlock();
            }
            System.out.println("CLOSED " + closed + " contexts while the context was locked");
            assertEquals(UNSAT, within(30, question));
        }
    }

    /** The body of 71d: this JVM has itself stopped by a shell, for longer than the solver waits for a lock. */
    static final class Frozen {
        private Frozen() {}

        private static CountDownLatch hold(ReentrantLock lock, int tenths) {
            CountDownLatch held = new CountDownLatch(1);
            start(() -> {
                lock.lock();
                held.countDown();
                // Many short sleeps: the time in which the JVM is stopped counts for one of them only.
                for (int i = 0; i < tenths; i++) {
                    Thread.sleep(100);
                }
                lock.unlock();
                return 0;
            });
            return held;
        }

        private static long freeze(int seconds) throws Exception {
            long begin = System.nanoTime();
            new ProcessBuilder("sh", "-c", "kill -STOP $1; sleep $2; kill -CONT $1", "sh",
                    "" + ProcessHandle.current().pid(), "" + seconds).inheritIO().start().waitFor();
            return since(begin);
        }

        /**
         * Prints OK if nobody failed.
         *
         * @param a nothing
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            PathSolver p = new PathSolver(200, 200);
            long n = p.reset(X.gt(0), List.of());
            hold(lock(p, "turn"), 30).await();
            List<CompletableFuture<Answer>> all = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                all.add(start(() -> p.sat(n, X.eq(0))));
            }
            Thread.sleep(500);
            System.out.println("FROZEN for " + freeze(14) + " ms, a caller has the turn, bound 10.2 s");
            for (CompletableFuture<Answer> f : all) {
                assertEquals(UNSAT, within(20, f));
            }
            p.close();

            PathSolver q = new PathSolver(20_000, 2_000);
            long m = q.reset(X.gt(0), List.of());
            q.injectUnknown(0);
            assertEquals(UNKNOWN, q.sat());
            hold(lock(q, "contextLock"), 10).await();
            // Needs a new context.
            CompletableFuture<Answer> question = start(() -> q.sat(m, X.eq(0)));
            Thread.sleep(300);
            System.out.println("FROZEN for " + freeze(5) + " ms, a caller holds the lock of the context, bound 2 s");
            assertEquals(UNSAT, within(30, question));
            q.close();
            S2Support.awaitNoSolverThread();
            System.out.println(S2Support.natives() + "\nOK");
            System.exit(0);
        }
    }

    // ---- 72

    private record Epoch(long number, int value, Set<SymBool> kept) {}

    private static Set<SymBool> identities() {
        return Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    /**
     * A driver resets; tasks ask, keep and ask again with the number they saw. Each question takes so long that waiting
     * callers lose their places.
     */
    static String barge(long seed, int resets, int tasks, int sleep) throws Exception {
        AtomicInteger right = new AtomicInteger();
        AtomicInteger stale = new AtomicInteger();
        int found = 0;
        AtomicLong longest = new AtomicLong();
        try (PathSolver p = new PathSolver()) {
            Random hook = new Random(seed);
            p.beforeQuery(() -> Thread.sleep(hook.nextInt(sleep)));
            Random r0 = new Random(-seed);
            Epoch[] now = {new Epoch(p.reset(TRUE, list(X.eq(0))), 0, identities())};
            AtomicInteger end = new AtomicInteger();
            List<CompletableFuture<Integer>> all = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                Random r = new Random(seed * 1_000 + i);
                String name = "t" + i;
                all.add(start(() -> {
                    while (end.get() == 0) {
                        Epoch e;
                        synchronized (now) {
                            e = now[0];
                        }
                        Thread.sleep(r.nextInt(5));
                        long begin = System.nanoTime();
                        try {
                            int k = e.value + r.nextInt(3) - 1;
                            boolean some = k == e.value;
                            switch (r.nextInt(5)) {
                                case 0 -> {
                                    SymBool f = v(name).eq(X);
                                    e.kept.add(f);
                                    p.assertBranch(e.number, f, true);
                                }
                                case 1 -> assertEquals(new PathSolver.Branches(some ? SAT : UNSAT, some ? UNSAT : SAT),
                                        p.branches(e.number, X.eq(k)), "WRONG");
                                case 2 -> {
                                    PathSolver.Solution s = p.model(e.number, X.ge(e.value));
                                    assertEquals(SAT, s.answer(), "WRONG");
                                    assertEquals(S2Support.big(e.value), s.values().get("x"), "WRONG");
                                }
                                default -> assertEquals(some ? SAT : UNSAT, p.sat(e.number, X.eq(k)), "WRONG");
                            }
                            right.incrementAndGet();
                        } catch (Stale s) {
                            stale.incrementAndGet();
                        }
                        longest.accumulateAndGet(since(begin), Math::max);
                    }
                    return 0;
                }));
            }
            for (int i = 1; i <= resets; i++) {
                Thread.sleep(r0.nextInt(4 * sleep));
                // Whatever is kept now was added with the last number.
                List<?> kept = (List<?>) field(field(p, "state"), "kept");
                found += kept.size() - 2;
                for (Object f : kept.subList(2, kept.size())) {
                    assertTrue(now[0].kept.contains(f), "WRONG: kept with another number: " + f);
                }
                synchronized (now) {
                    now[0] = new Epoch(p.reset(TRUE, list(X.eq(10 * i))), 10 * i, identities());
                }
                for (CompletableFuture<Integer> f : all) {
                    if (f.isCompletedExceptionally()) {
                        f.join();
                    }
                }
            }
            end.set(1);
            for (CompletableFuture<Integer> f : all) {
                within(120, f);
            }
        }
        return "BARGE seed " + seed + ": right " + right + ", stale " + stale + ", kept seen " + found
                + ", longest call " + longest + " ms";
    }

    @Test
    void t72_callersThatLoseTheirPlace() throws Exception {
        String s = barge(1, 30, 24, 120);
        System.out.println(s);
        assertTrue(!s.contains("stale 0,"), s);
    }

    // ---- 73

    /** The stack ends at the edge: some frames more after a success, some fewer after an error, at random. */
    static String edge(long seed, int errors, int others) throws Exception {
        Map<String, Integer> where = new TreeMap<>();
        int ended = 0;
        int inside = 0;
        int right = 0;
        Random r = new Random(seed);
        AtomicInteger stop = new AtomicInteger();
        AtomicInteger beside = new AtomicInteger();
        PathSolver p = new PathSolver(3_000, 1_000);
        List<CompletableFuture<Integer>> all = new ArrayList<>();
        long n = p.reset(TRUE, list(X.eq(1)));
        for (int i = 0; i < others; i++) {
            all.add(start(() -> {
                PathSolver q = p.newContext(TRUE, list(X.eq(5)));
                while (stop.get() == 0) {
                    assertEquals(SAT, q.sat(X.eq(5)), "WRONG");
                    assertEquals(UNSAT, q.sat(X.eq(4)), "WRONG");
                    beside.addAndGet(2);
                }
                return 0;
            }));
        }
        int k = 600;
        for (int i = 0; ended < errors && size(p) < 40; i++) {
            // Without the room the operations end so seldom with an error that this never comes to an end.
            assertTrue(i < 2_000, "only " + ended + " errors in 2,000 calls, depth " + k);
            int kind = r.nextInt(6);
            long before = turns(p);
            int size = size(p);
            StackOverflowError[] error = new StackOverflowError[1];
            Throwable[] other = new Throwable[1];
            Object[] got = new Object[1];
            int[] left = {k};
            Thread t = new Thread(null, () -> {
                try {
                    S2BoundTest.deep(() -> {
                        switch (kind) {
                            case 0 -> p.assertBranch(n, v("y").eq(2), true);
                            case 1 -> p.push(n);
                            case 2 -> got[0] = p.branches(n, X.eq(1));
                            case 3 -> got[0] = p.model(n, X.eq(1)).values().get("x");
                            default -> got[0] = p.sat(n, X.eq(1));
                        }
                    }, left);
                } catch (StackOverflowError e) {
                    error[0] = e;
                } catch (Throwable e) {
                    other[0] = e;
                }
            }, "s2-deep", 400_000);
            t.setDaemon(true);
            t.start();
            t.join(60_000);
            assertTrue(!t.isAlive(), "hangs");
            if (other[0] != null) {
                throw new AssertionError("neither a result nor an overflow: " + other[0], other[0]);
            }
            if (error[0] == null) {
                right++;
                Object want = switch (kind) {
                    case 0, 1 -> null;
                    case 2 -> new PathSolver.Branches(SAT, UNSAT);
                    case 3 -> S2Support.big(1);
                    default -> SAT;
                };
                assertEquals(want, got[0], "WRONG");
                k -= r.nextInt(6);
            } else {
                ended++;
                if (others == 0 && turns(p) != before) {
                    inside++;
                    where.merge(error[0].getStackTrace()[0].getMethodName(), 1, Integer::sum);
                }
                k += r.nextInt(6);
            }
            k = Math.max(0, k);
            if (others == 0) {
                assertTrue(!lock(p, "turn").isLocked(), "the lock is lost, error in " + (error[0] == null ? null
                        : List.of(error[0].getStackTrace()).subList(0, 6)));
            }
            int grown = size(p) - size;
            assertTrue(grown == 0 || grown == 1 && kind == 0, "size " + grown);
            if (ended % 7 == 0) {
                long begin = System.nanoTime();
                assertEquals(UNSAT, p.sat(n, X.eq(2)), "WRONG " + p.unknownReason());
                assertTrue(since(begin) < 3_000, "waited " + since(begin));
            }
        }
        stop.set(1);
        for (CompletableFuture<Integer> f : all) {
            within(60, f);
        }
        p.close();
        S2Support.awaitNoSolverThread();
        return ended + " " + right + " " + inside + " " + beside + " " + k + " " + where;
    }

    private static long turns(PathSolver p) throws Exception {
        return (long) field(field(p, "service"), "turns");
    }

    private static int size(PathSolver p) throws Exception {
        return ((List<?>) field(field(p, "state"), "kept")).size();
    }

    /** Until so many errors, in solvers one after the other. */
    static String edges(long seed, int errors, int others) throws Exception {
        long[] sum = new long[4];
        Map<String, Integer> where = new TreeMap<>();
        String last = "";
        for (int i = 0; sum[0] < errors; i++) {
            long before = sum[2];
            String[] s = edge(seed * 10_000 + i, 200, others).split(" ", 6);
            for (int j = 0; j < 4; j++) {
                sum[j] += Long.parseLong(s[j]);
            }
            last = s[4];
            // The room is taken before the turn. Only the first uses of an operation in a JVM need more than it gives.
            assertTrue(others > 0 || i == 0 || sum[2] == before, "errors after the turn was given: " + s[2]
                    + " " + s[5]);
            where.merge(s[5], 1, Integer::sum);
        }
        return "EDGE others " + others + ": errors " + sum[0] + ", right at the edge " + sum[1]
                + ", errors after the turn was given " + sum[2] + ", right beside " + sum[3] + ", last depth " + last
                + " " + where;
    }

    @Test
    void t73_theStackEndsAtTheEdge() throws Exception {
        S2Support.Child c = S2Support.child(300, List.of(), Edge.class, "1", "3000", "0");
        c.out().lines().filter(l -> l.startsWith("EDGE")).forEach(System.out::println);
        c.ok("\nOK");
    }

    /** For 73 and for long runs. */
    static final class Edge {
        private Edge() {}

        /**
         * Prints OK if nothing was lost.
         *
         * @param a seed, errors, callers beside
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            System.out.println(edges(Long.parseLong(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2])));
            System.out.println(System.getProperty("java.version") + " " + S2Support.natives() + "\nOK");
            System.exit(0);
        }
    }

    /** For long runs by hand: a shared context, callers that lose their places, resets. */
    static final class Barge {
        private Barge() {}

        /**
         * Prints OK if no answer was wrong and nothing was kept with another number.
         *
         * @param a seed, resets, tasks, the longest question in ms
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            System.out.println(barge(Long.parseLong(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2]),
                    Integer.parseInt(a[3])) + S2Support.natives() + "\nOK");
            System.exit(0);
        }
    }

    /** By hand: the first use of an operation in this JVM is at the end of the stack. */
    static final class Cold {
        private Cold() {}

        /** The topmost method of the solver. */
        private static String top(Throwable e) {
            for (StackTraceElement f : e.getStackTrace()) {
                if (f.getClassName().contains("SolverService") || f.getClassName().contains("PathSolver")) {
                    return f.getMethodName() + ":" + f.getLineNumber();
                }
            }
            return e.toString();
        }

        private static void use(PathSolver p, long n, String what) {
            switch (what) {
                case "sat" -> assertEquals(UNSAT, p.sat(n, X.eq(2)), "WRONG");
                case "branches" -> assertEquals(new PathSolver.Branches(SAT, UNSAT), p.branches(n, X.eq(1)), "WRONG");
                case "model" -> assertEquals(S2Support.big(1), p.model(n, X.eq(1)).values().get("x"), "WRONG");
                case "late" -> {
                    p.beforeQuery(() -> Thread.sleep(1_200));
                    assertEquals(UNKNOWN, p.sat(n, X.eq(1)));
                }
                case "close" -> p.close();
                default -> p.assertBranch(n, X.lt(5), true);
            }
        }

        /**
         * Prints COLD and what came out.
         *
         * @param a the operation, the depth, whether another caller has the turn at first, warm-up calls of push
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            PathSolver p = new PathSolver(1_000, 500);
            long n = p.reset(TRUE, list(X.eq(1)));
            for (int i = 0; i < Integer.parseInt(a[3]); i++) {
                p.push(n);
                p.pop(n);
            }
            ReentrantLock turn = lock(p, "turn");
            CompletableFuture<Integer> other = CompletableFuture.completedFuture(0);
            if (a[2].equals("1")) {
                CountDownLatch held = new CountDownLatch(1);
                other = start(() -> {
                    turn.lock();
                    held.countDown();
                    Thread.sleep(300);
                    turn.unlock();
                    return 0;
                });
                held.await();
            }
            long before = turns(p);
            int[] left = {Integer.parseInt(a[1])};
            Throwable[] error = new Throwable[1];
            Thread t = new Thread(null, () -> {
                try {
                    S2BoundTest.deep(() -> use(p, n, a[0]), left);
                } catch (Throwable e) {
                    error[0] = e;
                }
            }, "s2-deep", 400_000);
            t.setDaemon(true);
            t.start();
            t.join(30_000);
            String what = error[0] == null ? "right" : error[0].getClass().getSimpleName()
                    + (error[0].getStackTrace()[0].getMethodName().equals("room") ? " in room"
                            : " INSIDE" + (turns(p) > before ? " with the turn" : "") + " at " + top(error[0]));
            within(5, other);
            p.beforeQuery(null);
            String after;
            long begin = System.nanoTime();
            try {
                if (a[0].equals("close")) {
                    p.close();
                    S2Support.awaitNoSolverThread();
                    after = "closed";
                } else {
                    after = "" + S2Support.bounded(() -> p.sat(n, X.eq(1))) + S2Support.bounded(
                            () -> p.sat(n, X.eq(2)));
                }
            } catch (Throwable e) {
                after = "" + e;
            }
            System.out.println("COLD " + String.join(" ", a) + ": " + what + "; after: " + after + ", locked "
                    + (turn.isLocked() || lock(p, "contextLock").isLocked())
                    + (since(begin) > 3_000 ? ", SLOW " : "") + (t.isAlive() ? ", HANGS" : ""));
            System.exit(0);
        }
    }

    /** By hand: callers with the turn in use while the whole JVM is stopped from outside. */
    static final class Stopped {
        private Stopped() {}

        /**
         * Prints how many calls failed.
         *
         * @param a milliseconds to run, milliseconds of a question
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            PathSolver p = new PathSolver(200, 300);
            long n = p.reset(TRUE, list(X.eq(1)));
            long millis = Long.parseLong(a[1]);
            p.beforeQuery(() -> Thread.sleep(millis));
            Map<String, Integer> how = Collections.synchronizedMap(new TreeMap<>());
            long end = System.nanoTime() + Long.parseLong(a[0]) * 1_000_000;
            List<CompletableFuture<Integer>> all = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                all.add(start(() -> {
                    while (System.nanoTime() < end) {
                        try {
                            how.merge("" + p.sat(n, X.eq(1)), 1, Integer::sum);
                        } catch (Failure e) {
                            how.merge(e.getMessage(), 1, Integer::sum);
                            Thread.sleep(200);
                        }
                    }
                    return 0;
                }));
            }
            for (CompletableFuture<Integer> f : all) {
                within(600, f);
            }
            System.out.println("STOPPED " + how);
            System.exit(0);
        }
    }

    /** By hand: busy callers that are all interrupted again and again. */
    static final class Shaken {
        private Shaken() {}

        /**
         * Prints how many calls failed.
         *
         * @param a callers, ms between interrupts (0: no pause), ms of a question, seconds
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            PathSolver p = new PathSolver(1_000, 300);
            long n = p.reset(TRUE, list(X.eq(1)));
            long millis = Long.parseLong(a[2]);
            if (millis > 0) {
                p.beforeQuery(() -> Thread.sleep(millis));
            }
            Map<String, Integer> how = Collections.synchronizedMap(new TreeMap<>());
            AtomicLong longest = new AtomicLong();
            long end = System.nanoTime() + Long.parseLong(a[3]) * 1_000_000_000;
            List<Thread> all = new ArrayList<>();
            for (int i = 0; i < Integer.parseInt(a[0]); i++) {
                Thread t = new Thread(() -> {
                    while (System.nanoTime() < end) {
                        long begin = System.nanoTime();
                        String what;
                        try {
                            what = p.sat(n, X.eq(1)) + " " + p.sat(n, X.eq(2));
                        } catch (Throwable e) {
                            what = "" + e;
                        }
                        how.merge(what, 1, Integer::sum);
                        longest.accumulateAndGet(since(begin), Math::max);
                    }
                }, "s2-caller");
                t.setDaemon(true);
                t.start();
                all.add(t);
            }
            long pause = Long.parseLong(a[1]);
            while (all.stream().anyMatch(Thread::isAlive) && System.nanoTime() < end + 60_000_000_000L) {
                if (pause > 0) {
                    Thread.sleep(pause);
                }
                all.forEach(Thread::interrupt);
            }
            System.out.println("SHAKEN " + String.join(" ", a) + ": " + how + ", longest two calls " + longest
                    + " ms, left " + all.stream().filter(Thread::isAlive).count());
            System.exit(0);
        }
    }

    /** By hand: contexts are closed, which wakes the solver thread, while it waits for the lock of the context. */
    static final class Closes {
        private Closes() {}

        /**
         * Prints the answer of a question that needs a new context.
         *
         * @param a contexts to close, ms for which a caller holds the lock
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            PathSolver p = new PathSolver(20_000, 2_000);
            long n = p.reset(X.gt(0), List.of());
            List<PathSolver> contexts = new ArrayList<>();
            for (int i = 0; i < Integer.parseInt(a[0]); i++) {
                contexts.add(p.newContext(TRUE, List.of()));
            }
            p.injectUnknown(0);
            assertEquals(UNKNOWN, p.sat());
            ReentrantLock lock = lock(p, "contextLock");
            CountDownLatch held = new CountDownLatch(1);
            start(() -> {
                lock.lock();
                held.countDown();
                Thread.sleep(Long.parseLong(a[1]));
                lock.unlock();
                return 0;
            });
            held.await();
            CompletableFuture<Answer> question = start(() -> p.sat(n, X.eq(1)));
            Thread.sleep(5);
            long begin = System.nanoTime();
            contexts.forEach(PathSolver::close);
            long time = since(begin);
            String got;
            try {
                got = "" + within(40, question);
            } catch (Failure e) {
                got = "" + e;
            }
            System.out.println("CLOSES " + String.join(" ", a) + ": closed in " + time + " ms, answer " + got);
            System.exit(0);
        }
    }

    /** By hand: the solver thread is woken without a pause while it waits for the lock of the context. */
    static final class Woken {
        private Woken() {}

        /**
         * Prints how a question that needs a new context ends.
         *
         * @param a "lost" or "held" (for 1 s of running time), threads that wake, s for which the JVM is stopped
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            PathSolver p = new PathSolver(20_000, 6_000);
            long n = p.reset(X.gt(0), List.of());
            p.injectUnknown(0);
            assertEquals(UNKNOWN, p.sat());
            if (a[0].equals("lost")) {
                loseLock(p, "contextLock");
            } else {
                Frozen.hold(lock(p, "contextLock"), 10).await();
            }
            Thread solver = S2Support.solverThreads().get(0);
            for (int i = 0; i < Integer.parseInt(a[1]); i++) {
                start(() -> {
                    while (true) {
                        LockSupport.unpark(solver);
                    }
                });
            }
            long begin = System.nanoTime();
            CompletableFuture<Answer> question = start(() -> p.sat(n, X.eq(0)));
            Thread.sleep(300);
            long stopped = a[2].equals("0") ? 0 : Frozen.freeze(Integer.parseInt(a[2]));
            String got;
            try {
                got = "" + within(60, question);
            } catch (Failure e) {
                got = "" + e;
            }
            System.out.println("WOKEN " + String.join(" ", a) + ": " + got + " after " + since(begin)
                    + " ms, stopped " + stopped);
            System.exit(0);
        }
    }

    /** By hand: the longest wait of one caller among busy ones. */
    static final class Fair {
        private Fair() {}

        /**
         * Prints the longest wait of each caller, sorted.
         *
         * @param a callers, seconds, ms of each question
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            int callers = Integer.parseInt(a[0]);
            long millis = Long.parseLong(a[2]);
            PathSolver p = new PathSolver();
            long n = p.reset(TRUE, list(X.eq(1)));
            p.beforeQuery(() -> Thread.sleep(millis));
            long end = System.nanoTime() + Long.parseLong(a[1]) * 1_000_000_000;
            List<CompletableFuture<long[]>> all = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                all.add(start(() -> {
                    long longest = 0;
                    long asked = 0;
                    while (System.nanoTime() < end) {
                        long begin = System.nanoTime();
                        assertEquals(SAT, p.sat(n, X.eq(1)));
                        longest = Math.max(longest, since(begin));
                        asked++;
                    }
                    return new long[] {longest, asked};
                }));
            }
            List<Long> waits = new ArrayList<>();
            List<Long> counts = new ArrayList<>();
            for (CompletableFuture<long[]> f : all) {
                long[] got = within(4_000, f);
                waits.add(got[0]);
                counts.add(got[1]);
            }
            Collections.sort(waits);
            Collections.sort(counts);
            System.out.println("FAIR callers " + callers + ", " + millis + " ms each, in the order of calls "
                    + callers * millis + " ms: longest wait " + waits.get(callers - 1) + ", median caller "
                    + waits.get(callers / 2) + ", questions per caller " + counts.get(0) + " to "
                    + counts.get(callers - 1));
            System.exit(0);
        }
    }

    /** By hand: many solvers one after the other, and the cost of the constructor. */
    static final class Many {
        private Many() {}

        /**
         * Prints threads and memory.
         *
         * @param a the number
         * @throws Exception never
         */
        public static void main(String[] a) throws Exception {
            int all = Integer.parseInt(a[0]);
            long begin = System.nanoTime();
            PathSolver first = new PathSolver();
            long time = since(begin);
            first.close();
            System.out.println("MANY first constructor " + time + " ms, resident " + S2Support.residentMb() + " MB");
            long made = 0;
            for (int i = 1; i <= all; i++) {
                begin = System.nanoTime();
                PathSolver p = new PathSolver();
                made += System.nanoTime() - begin;
                if (i % 2 == 0) {
                    assertEquals(UNSAT, p.sat(X.gt(i).and(X.lt(i))));
                }
                p.close();
                if (i == 100 || i == all) {
                    S2Support.awaitNoSolverThread();
                    System.gc();
                    System.out.println("MANY " + i + ": constructor " + made / i / 1_000 + " us, threads "
                            + Thread.activeCount() + ", resident " + S2Support.residentMb() + " MB");
                }
            }
            System.exit(0);
        }
    }
}
