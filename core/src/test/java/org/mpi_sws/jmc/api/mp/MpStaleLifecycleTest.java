package org.mpi_sws.jmc.api.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.RuntimeTestAccess;
import org.mpi_sws.jmc.runtime.TaskManager;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The lifecycle of a stale process: a process thread left over from a failed run while the next run
 * starts in the same JVM. In {@code api.mp}'s package for {@link MpThread#daemonsCreated()}.
 *
 * <p>Every test first runs a <b>holding run</b> (mp-random, one iteration) that fails while a process,
 * {@code holder}, is parked inside the runtime: main receives the holder's "ready", then awaits a
 * process that throws {@link #FAILURE}. The holder's body is {@code try { send ready; recv } finally
 * { ... }}, so after the run its thread is a stale thread whose {@code finally} the test controls with
 * latches. A second run in the same JVM then shows what the stale thread can and cannot do.
 *
 * <p>M1 (the creation barrier): a new run's first process creation waits until the threads of
 * earlier runs have ended. In one test the holder is held by the runtime's wake hook for tests
 * ({@link TaskManager#setWakeHookForTesting}) between its wake-up and the removal of its task's
 * future, so the new run cannot get past its first creation until the test lets the holder go; in
 * the other the holder never ends, and the creation fails after the barrier's bound. M2 (stale
 * unwinding): the holder's {@code finally} calls into {@code api.mp} after the next run started;
 * every such call must end the thread (with {@link MpThread.Stale}) before touching the runtime or
 * the package's shared state. Every wait is bounded, so a hang fails the test.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MpStaleLifecycleTest {

    private static final String REPORT_PATH = "build/test-results/ci1-r3";
    private static final String FAILURE = "CI1 r3 deliberate failure";
    private static final CommunicationModel M = CommunicationModel.ASYN;

    record Ready(int v) implements MpMessage {}

    record Never(int v) implements MpMessage {}

    record Ping(Tid from, int v) implements MpMessage {}

    record Pong(int v) implements MpMessage {}

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ci1-r3-check");
        t.setDaemon(true);
        return t;
    });

    /** What the test controls and observes about the holder. */
    static final class Hold {
        volatile Thread thread;
        final CountDownLatch inFinally = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        /** Lets the holder go when it is held by the wake hook ({@link #holdWhenWoken}). */
        final CountDownLatch letGo = new CountDownLatch(1);
        volatile Runnable action = () -> {};
        volatile boolean actionReturned;
        volatile Throwable actionThrew;
        volatile MpProcess.Handle other;
        /** Whether the next run begins although the holder is alive; otherwise it waits for the holder first. */
        volatile boolean unknownToTheNextRun;
    }

    record Outcome(JmcModelCheckerReport report, String failure) {}

    static Future<JmcModelCheckerReport> start(String name, int iterations, long seed, Runnable body) {
        return POOL.submit(() -> new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyType("mp-random").numIterations(iterations).seed(seed).reportPath(REPORT_PATH).build())
                .check(new JmcFunctionalTestTarget(name, body::run)));
    }

    /**
     * Waits without a limit, which is that of the class: a thread that waits for a check with a limit goes on, and the
     * check refuses because of it.
     */
    static Outcome await(Future<JmcModelCheckerReport> f) {
        try {
            return new Outcome(f.get(), null);
        } catch (ExecutionException e) {
            return new Outcome(null, chain(e.getCause()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(null, "interrupted");
        }
    }

    static String chain(Throwable thrown) {
        StringBuilder out = new StringBuilder();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            out.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append(" | ");
            if (t.getCause() == t) {
                break;
            }
        }
        return out.toString();
    }

    static void awaitQuietly(CountDownLatch l) {
        try {
            l.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Once the holder is parked in the runtime's wait, arms the wake hook so that its next wake-up
     * holds it, before its task's future is removed, until {@link Hold#letGo} is released. Other
     * threads pass the hook at once.
     */
    static void holdWhenWoken(Hold h) {
        Thread t = h.thread;
        long deadline = System.currentTimeMillis() + 10_000L;
        while (t.getState() != Thread.State.WAITING) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("holder never parked: " + t.getState());
            }
            Thread.onSpinWait();
        }
        TaskManager.setWakeHookForTesting(id -> {
            if (Thread.currentThread() == t) {
                awaitQuietly(h.letGo);
            }
        });
    }

    /** The holding run's main body. */
    static Runnable holding(Hold h, boolean hold) {
        return () -> {
            final Tid main = MpProcess.self();
            MpProcess.spawn("holder", () -> {
                h.thread = Thread.currentThread();
                if (h.unknownToTheNextRun) {
                    RuntimeTestAccess.keepCallerIntoTheNextExecution();
                }
                try {
                    Channel.send(M, main, new Ready(0));
                    Channel.recv(M, Never.class);
                } finally {
                    h.inFinally.countDown();
                    awaitQuietly(h.release);
                    try {
                        h.action.run();
                        h.actionReturned = true;
                    } catch (RuntimeException | Error e) {
                        h.actionThrew = e;
                        throw e;
                    }
                }
            });
            Channel.recv(M, Ready.class);
            if (hold) {
                holdWhenWoken(h);
            }
            MpProcess.Handle failer = MpProcess.spawn("failer", () -> {
                throw new IllegalStateException(FAILURE);
            });
            h.other = failer;
            failer.await();
        };
    }

    /** A round trip that always completes: main pings a responder, which answers, and main awaits it. */
    static void pingPong() {
        final Tid main = MpProcess.self();
        MpProcess.Handle responder = MpProcess.spawn("responder", () -> {
            Ping p = Channel.recv(M, Ping.class);
            Channel.send(M, p.from(), new Pong(p.v() + 1));
        });
        Channel.send(M, responder.tid(), new Ping(main, 41));
        Pong reply = Channel.recv(M, Pong.class);
        if (reply.v() != 42) {
            throw new IllegalStateException("wrong reply " + reply.v());
        }
        responder.await();
    }

    static void holdingRunFails(Hold h, boolean hold) {
        Outcome o = await(start("ci1-r3-holding", 1, 7L, holding(h, hold)));
        assertTrue(o.failure() != null && o.failure().contains(FAILURE),
                "the holding run must fail with the deliberate failure: " + o);
    }

    // ------------------------------------------------------------------ M1: the barrier

    /**
     * M1 (a): the holder is held by the wake hook when the holding run ends, between its wake-up and
     * the removal of its task's future, so its thread is alive. The next run's main reaches
     * {@code point} only after creating {@code responder}, and that creation waits at the barrier
     * until the holder has ended: {@code point} is not reached while the holder is held. Once let go,
     * the holder removes its own future, exits silently, the creation proceeds, and the run completes
     * (1 iteration, 0 blocked). The start of the next run is told nothing of the holder here.
     */
    @Test
    void m1_barrier_newRunWaitsForTheStaleThread_thenCompletes() throws Exception {
        m1a(true);
    }

    /** As above, but the next run knows the holder: it waits before its main begins. */
    @Test
    void m1_start_newRunWaitsForTheStaleThread_thenCompletes() throws Exception {
        m1a(false);
    }

    private static void m1a(boolean unknownToTheNextRun) throws Exception {
        Hold h = new Hold();
        h.unknownToTheNextRun = unknownToTheNextRun;
        h.release.countDown();
        try {
            m1a(h);
        } finally {
            h.letGo.countDown();
            TaskManager.setWakeHookForTesting(null);
        }
    }

    /**
     * Waits until a check is in the wait for threads of earlier runs: that of a creation, or that of the start of an
     * execution. Says whether it is still there 500 ms later: neither returns or gives up before 30 s.
     */
    private static boolean nextRunWaits(boolean creation) throws InterruptedException {
        String method = creation ? "awaitOlderThreads" : "awaitEndBeforeNext";
        long begin = System.nanoTime();
        while (!checkIsIn(method)) {
            if (System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(20)) {
                return false;
            }
            Thread.sleep(5);
        }
        Thread.sleep(500);
        return checkIsIn(method);
    }

    private static boolean checkIsIn(String method) {
        return Thread.getAllStackTraces().entrySet().stream().anyMatch(e -> e.getKey().getName().equals("ci1-r3-check")
                && java.util.Arrays.stream(e.getValue()).anyMatch(f -> f.getMethodName().equals(method)));
    }

    private static void m1a(Hold h) throws Exception {
        holdingRunFails(h, true);
        assertTrue(h.thread.isAlive(), "the held holder is alive");
        CountDownLatch began = new CountDownLatch(1);
        CountDownLatch point = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        Future<JmcModelCheckerReport> run2 = start("ci1-r3-next", 1, 11L, () -> {
            began.countDown();
            final Tid main = MpProcess.self();
            MpProcess.Handle responder = MpProcess.spawn("responder", () -> {
                Ping p = Channel.recv(M, Ping.class);
                Channel.send(M, p.from(), new Pong(p.v() + 1));
            });
            point.countDown();
            awaitQuietly(go);
            Channel.send(M, responder.tid(), new Ping(main, 41));
            Channel.recv(M, Pong.class);
            responder.await();
        });
        List<String> seen = new ArrayList<>();
        // Not after a fixed time: a run that is slow to begin has not reached the point either.
        seen.add("the next run waits: " + nextRunWaits(h.unknownToTheNextRun));
        seen.add("point reached while the holder was held: " + (point.getCount() == 0));
        seen.add("main began while the holder was held: " + (began.getCount() == 0));
        h.letGo.countDown();
        h.thread.join(10_000L);
        seen.add("holder alive after it was let go: " + h.thread.isAlive());
        seen.add("point reached after it was let go: " + point.await(10, TimeUnit.SECONDS));
        go.countDown();
        Outcome o = await(run2);
        seen.add("next run: " + (o.failure() != null ? o.failure()
                : "total " + o.report().getTotalIterations() + " blocked " + o.report().getBlockedIterations()));
        System.out.println("CI1-R3 m1a " + seen);
        assertEquals(List.of("the next run waits: true", "point reached while the holder was held: false",
                "main began while the holder was held: " + h.unknownToTheNextRun,
                "holder alive after it was let go: false", "point reached after it was let go: true",
                "next run: total 1 blocked 0"), seen);
    }

    /**
     * M1 (b): the holder's {@code finally} never returns (its latch is released only at the end), so a
     * thread of an earlier iteration stays alive; the next run's first process creation fails after the
     * barrier's bound (30 s) with the message naming the holder's task id 2. The start of the next run is told
     * nothing of the holder here: it would wait for it first.
     */
    @Test
    void m1_barrier_failsLoudlyWhenTheStaleThreadNeverEnds() throws Exception {
        Hold h = new Hold();
        try {
            h.unknownToTheNextRun = true;
            holdingRunFails(h, false);
            assertTrue(h.inFinally.await(10, TimeUnit.SECONDS), "the stale holder is in its finally");
            Outcome o = await(start("ci1-r3-next", 1, 11L, MpStaleLifecycleTest::pingPong));
            System.out.println("CI1-R3 m1b " + o);
            assertTrue(o.failure() != null && o.failure().contains("process thread(s) [2] of an earlier iteration"),
                    "the next run must fail naming the stale thread: " + o);
        } finally {
            h.release.countDown();
        }
    }

    /** As above, but the next run knows the holder: it is refused before its main takes a step. */
    @Test
    void m1_start_isRefusedWhenTheStaleThreadNeverEnds() throws Exception {
        Hold h = new Hold();
        AtomicBoolean ran = new AtomicBoolean();
        try {
            holdingRunFails(h, false);
            assertTrue(h.inFinally.await(10, TimeUnit.SECONDS), "the stale holder is in its finally");
            Outcome o = await(start("ci1-r3-next", 1, 11L, () -> ran.set(true)));
            assertTrue(
                    o.failure() != null
                            && o.failure().contains(", of an earlier check in this JVM, still runs after the time limit"),
                    "the next run must be refused: " + o);
            assertFalse(ran.get(), "main has run");
        } finally {
            h.release.countDown();
        }
    }

    // ------------------------------------------------------------------ M2: stale unwinding

    /**
     * M2: the holder's {@code finally} runs {@code action} while the next run's main is running (before
     * it creates any process). Derived: the action throws {@link MpThread.Stale} before touching the
     * runtime, the holder's thread ends, and the next run completes (3 iterations, 0 blocked).
     */
    static List<String> staleAction(Hold h) throws Exception {
        h.unknownToTheNextRun = true;
        holdingRunFails(h, false);
        assertTrue(h.inFinally.await(10, TimeUnit.SECONDS), "the stale holder is in its finally");
        CountDownLatch point = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        Future<JmcModelCheckerReport> run2 = start("ci1-r3-next", 3, 11L, () -> {
            point.countDown();
            awaitQuietly(go);
            pingPong();
        });
        List<String> seen = new ArrayList<>();
        seen.add("next run's main reached the point: " + point.await(10, TimeUnit.SECONDS));
        h.release.countDown();
        h.thread.join(10_000L);
        seen.add("holder alive: " + h.thread.isAlive());
        seen.add("action returned: " + h.actionReturned);
        seen.add("action threw: " + (h.actionThrew == null ? null : h.actionThrew.getClass().getSimpleName()));
        go.countDown();
        Outcome o = await(run2);
        seen.add("next run: " + (o.failure() != null ? o.failure()
                : "total " + o.report().getTotalIterations() + " blocked " + o.report().getBlockedIterations()));
        System.out.println("CI1-R3 m2 " + seen);
        return seen;
    }

    static final List<String> DERIVED = List.of("next run's main reached the point: true", "holder alive: false",
            "action returned: false", "action threw: Stale", "next run: total 3 blocked 0");

    @Test
    void m2_staleFinally_await() throws Exception {
        Hold h = new Hold();
        h.action = () -> h.other.await();
        assertEquals(DERIVED, staleAction(h));
    }

    @Test
    void m2_staleFinally_constructProcess() throws Exception {
        Hold h = new Hold();
        h.action = () -> new MpThread(() -> {}, "late");
        assertEquals(DERIVED, staleAction(h));
    }

    @Test
    void m2_staleFinally_constructDaemon_daemonCountUnchanged() throws Exception {
        Hold h = new Hold();
        int[] before = {-1};
        h.action = () -> {
            before[0] = MpThread.daemonsCreated();
            new MpThread(() -> {}, true);
        };
        List<String> seen = new ArrayList<>(staleAction(h));
        seen.add("daemon count changed: " + (MpThread.daemonsCreated() != before[0]));
        List<String> derived = new ArrayList<>(DERIVED);
        derived.add("daemon count changed: false");
        assertEquals(derived, seen);
    }

    @Test
    void m2_staleFinally_send() throws Exception {
        Hold h = new Hold();
        h.action = () -> Channel.send(M, Tid.of(1L), new Ready(9));
        assertEquals(DERIVED, staleAction(h));
    }

    @Test
    void m2_staleFinally_recv() throws Exception {
        Hold h = new Hold();
        h.action = () -> Channel.recv(M);
        assertEquals(DERIVED, staleAction(h));
    }

    @Test
    void m2_staleFinally_nondet() throws Exception {
        Hold h = new Hold();
        h.action = () -> Nondet.chooseBoolean();
        assertEquals(DERIVED, staleAction(h));
    }

    /** M2: {@code runMain} is main-only; a process calling it fails, and so does the run. */
    @Test
    void m2_runMainOnProcessThread_throws() {
        Outcome o = await(start("ci1-r3-runmain", 1, 7L, () -> {
            MpProcess.Handle p = MpProcess.spawn("p", () -> MpProcess.runMain(() -> {}));
            p.await();
        }));
        System.out.println("CI1-R3 runMain " + o);
        assertTrue(o.failure() != null && o.failure().contains("MpProcess.runMain is for the program's main task"),
                "a process calling runMain must fail the run: " + o);
    }

    /**
     * The current process comes from the package's own mapping, set by the harness, not from the thread's class:
     * inside a process body it is that process, on main it is none, before the process starts and after it ends
     * too. Derived: main sees {@code null} before, after the spawn and after the await (four entries, the body's
     * and main's second in either order); the body sees its own
     * {@code MpThread} (the same object as {@code Thread.currentThread()} on today's platform threads). On platform
     * threads both lookups agree, so this test does not tell the mapping from the class test; the nested case below
     * checks that the mapping is restored, not cleared, when a nested harness ends.
     */
    @Test
    void current_isTheProcessInItsBody_noneOnMain() {
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        Outcome o = await(start("mapping-current", 1, 7L, () -> {
            seen.add("main-before " + (MpThread.current() == null));
            MpProcess.Handle p = MpProcess.spawn("p", () -> {
                MpThread c = MpThread.current();
                System.out.println("mapping: mode: virtual threads " + MpThread.virtualThreads() + ", body on "
                        + Thread.currentThread() + ", JDK " + Runtime.version().feature());
                seen.add("body " + (c != null && c.runningThread() == Thread.currentThread() && "p".equals(c.role())
                        && isVirtual(Thread.currentThread()) == MpThread.virtualThreads()));
            });
            seen.add("main-spawned " + (MpThread.current() == null));
            p.await();
            seen.add("main-after " + (MpThread.current() == null));
        }));
        System.out.println("mapping: current " + o + " " + seen);
        assertTrue(o.failure() == null, "the run must pass: " + o);
        // the body's entry and main's second one may come in either order
        assertEquals(java.util.Set.of("main-before true", "main-spawned true", "body true", "main-after true"),
                java.util.Set.copyOf(seen));
        assertEquals(4, seen.size());
    }

    /** {@code Thread.isVirtual()}, false on a JDK without it. */
    static boolean isVirtual(Thread t) {
        try {
            return (Boolean) Thread.class.getMethod("isVirtual").invoke(t);
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /**
     * An await returns only after the thread that ran the process has ended, in either mode: the process records
     * its own {@code MpThread}, and once main's await returns, its running thread is {@code TERMINATED} (with
     * virtual threads: the virtual thread, not the never-started {@code MpThread} object, whose state stays {@code
     * NEW}). Three processes, each awaited, over 20 iterations.
     */
    @Test
    void await_returnsAfterTheRunningThreadEnded() {
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        Outcome o = await(start("mapping-await-ended", 20, 7L, () -> {
            for (int i = 0; i < 3; i++) {
                java.util.concurrent.atomic.AtomicReference<MpThread> self = new java.util.concurrent.atomic.AtomicReference<>();
                MpProcess.Handle p = MpProcess.spawn("p" + i, () -> self.set(MpThread.current()));
                p.await();
                Thread running = self.get().runningThread();
                if (running.getState() != Thread.State.TERMINATED
                        || (MpThread.virtualThreads() && (running == self.get() || !isVirtual(running)))) {
                    seen.add("p" + i + " running " + running + " " + running.getState());
                }
            }
        }));
        System.out.println("mapping: await-ended " + o + " " + seen);
        assertTrue(o.failure() == null, "the run must pass: " + o);
        assertEquals(List.of(), seen);
    }

    record Go(int v) implements MpMessage {}

    /**
     * A joiner that holds a shared {@code MpThread} can join it while its starter is still inside {@code start()};
     * the join must still wait for the thread that ran the process. Main creates {@code t}, hands it to {@code j} (a
     * {@code Go} message) and starts it; {@code j} joins {@code t}. Two test hooks open the window:
     * <ul>
     *   <li>with the flag, main is held right after the virtual thread starts, where a publication after the start
     *       would still be pending, until {@code j}'s join returned (at most 200 ms);
     *   <li>{@code t}'s thread, once its harness returned, stays alive until {@code j}'s join returned (at most
     *       200 ms).
     * </ul>
     * Derived: a join that waits for the running thread returns only after that thread ended, so right after it
     * returns, {@code t.runningThread()} is TERMINATED (with the flag, a virtual thread, not {@code t} itself). A join
     * that found no published thread (it joined the never-started {@code t} and returned at once) sees the running
     * thread still alive. With the flag, at least one of the 100 iterations must have {@code j} enter the join while
     * main is held, or the window was not opened.
     */
    @Test
    void sharedProcess_joinWhileTheStarterIsInsideStart_waitsForTheRunningThread() {
        List<String> bad = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicInteger exposed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<CountDownLatch> returned = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean held = new java.util.concurrent.atomic.AtomicBoolean();
        MpThread.afterVirtualStartForTesting = () -> {
            CountDownLatch l = returned.get();
            if (l != null) {
                held.set(true);
                try {
                    l.await(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    held.set(false);
                }
            }
        };
        MpThread.afterHarnessForTesting = () -> {
            MpThread self = MpThread.current();
            CountDownLatch l = returned.get();
            if (l != null && self != null && "t".equals(self.role())) {
                try {
                    l.await(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            Outcome o = await(start("mapping-shared-join", 100, 11L, () -> {
                CountDownLatch l = new CountDownLatch(1);
                returned.set(l);
                java.util.concurrent.atomic.AtomicReference<MpThread> shared = new java.util.concurrent.atomic.AtomicReference<>();
                MpProcess.Handle j = MpProcess.spawn("j", () -> {
                    Channel.recv(M, Go.class);
                    MpThread t = shared.get();
                    if (held.get()) {
                        exposed.incrementAndGet();
                    }
                    try {
                        t.join1();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    Thread running = t.runningThread();
                    Thread.State state = running.getState();
                    l.countDown();
                    if (state != Thread.State.TERMINATED
                            || (MpThread.virtualThreads() && (running == t || !isVirtual(running)))) {
                        bad.add("running " + running + " " + state);
                    }
                });
                MpThread t = new MpThread(() -> {}, "t");
                shared.set(t);
                Channel.send(M, j.tid(), new Go(1));
                t.start();
                j.await();
                returned.set(null);
            }));
            System.out.println("mapping: shared-join " + o + " virtual " + MpThread.virtualThreads() + " exposed "
                    + exposed.get() + " bad " + bad.size() + " " + bad.stream().limit(3).toList());
            assertTrue(o.failure() == null, "the run must pass: " + o);
            assertEquals(List.of(), bad);
            if (MpThread.virtualThreads()) {
                assertTrue(exposed.get() > 0, "no iteration had the joiner enter the join while the starter was held");
            }
        } finally {
            MpThread.afterVirtualStartForTesting = null;
            MpThread.afterHarnessForTesting = null;
        }
    }

    /**
     * A process spawns and awaits a process of its own (with the flag: a virtual parent starting and awaiting a
     * virtual child), over 10 iterations. Derived, per iteration and in this order: the parent's entry, the child's
     * body, the parent after its await; each sees itself as the current process, running on its running thread (a
     * virtual one exactly when the flag is set); main is no process before and after.
     */
    @Test
    void nestedSpawn_parentAwaitsItsChild_inOrderWithMapping() {
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        Outcome o = await(start("mapping-nested-spawn", 10, 13L, () -> {
            seen.add("main " + (MpThread.current() == null));
            MpProcess.Handle p = MpProcess.spawn("p", () -> {
                seen.add("p start " + mapped("p"));
                MpProcess.Handle c = MpProcess.spawn("c", () -> seen.add("c body " + mapped("c")));
                c.await();
                seen.add("p after await " + mapped("p"));
            });
            p.await();
            seen.add("main end " + (MpThread.current() == null));
        }));
        System.out.println("mapping: nested-spawn " + o + " virtual " + MpThread.virtualThreads() + " " + seen.size());
        assertTrue(o.failure() == null, "the run must pass: " + o);
        List<String> one = List.of("main true", "p start true", "c body true", "p after await true", "main end true");
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            expected.addAll(one);
        }
        assertEquals(expected, seen);
    }

    /** Whether the calling thread runs the process with this role, mapped and of the kind the flag selects. */
    static boolean mapped(String role) {
        MpThread c = MpThread.current();
        return c != null && role.equals(c.role()) && c.runningThread() == Thread.currentThread()
                && isVirtual(Thread.currentThread()) == MpThread.virtualThreads();
    }

    /**
     * On a JDK without virtual threads, setting {@link MpThread#VIRTUAL_THREADS_PROPERTY} makes loading the class
     * fail with a cause that names the property. Run in a child JVM of the same JDK (the property is read when the
     * class loads); skipped on a JDK that has virtual threads.
     */
    @Test
    void virtualThreadsFlag_onAJdkWithout_failsNamingTheProperty() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Runtime.version().feature() < 21,
                "this JDK has virtual threads");
        String javaBin = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(javaBin, "-D" + MpThread.VIRTUAL_THREADS_PROPERTY + "=true", "-cp",
                System.getProperty("java.class.path"), LoadMpThread.class.getName())
                .redirectErrorStream(true).start();
        String out;
        try {
            child.getOutputStream().close();
            Future<byte[]> read = POOL.submit(() -> child.getInputStream().readAllBytes());
            assertTrue(child.waitFor(60, TimeUnit.SECONDS), "the child JVM must end within 60 s");
            out = new String(read.get(10, TimeUnit.SECONDS), java.nio.charset.StandardCharsets.UTF_8);
        } finally {
            child.destroyForcibly();
        }
        System.out.println("mapping: flag on JDK " + Runtime.version().feature() + ": " + out.trim());
        // the child's own output only; logging configuration messages may come before it
        List<String> result = out.lines().filter(l -> l.startsWith("ExceptionInInitializerError cause: ")
                || l.equals("loaded") || l.startsWith("not found: ")).toList();
        assertEquals(List.of("ExceptionInInitializerError cause: java.lang.IllegalStateException: "
                + MpThread.VIRTUAL_THREADS_PROPERTY + " is set but this JVM (" + System.getProperty("java.version")
                + ") has no virtual threads"), result);
    }

    /** The child JVM of {@link #virtualThreadsFlag_onAJdkWithout_failsNamingTheProperty}: loads {@link MpThread}. */
    static final class LoadMpThread {
        public static void main(String[] args) {
            try {
                Class.forName("org.mpi_sws.jmc.api.mp.MpThread");
                System.out.println("loaded");
            } catch (ExceptionInInitializerError e) {
                System.out.println("ExceptionInInitializerError cause: " + e.getCause());
            } catch (ClassNotFoundException e) {
                System.out.println("not found: " + e);
            }
        }
    }

    /**
     * A {@code run()} called inside a process body on the process of an earlier run (its harness returns at once:
     * its iteration is over) leaves the caller the current process. Derived: after the nested call, {@code q}'s body
     * still sees itself as current and {@code MpProcess.runMain} is still refused there; had the nested harness
     * cleared the mapping, the caller would count as main and runMain would run.
     */
    @Test
    void current_nestedRunOfAnOlderProcess_keepsTheCallerCurrent() {
        java.util.concurrent.atomic.AtomicReference<MpThread> older = new java.util.concurrent.atomic.AtomicReference<>();
        Outcome first = await(start("mapping-nested-1", 1, 7L, () -> {
            MpProcess.Handle p = MpProcess.spawn("p", () -> older.set(MpThread.current()));
            p.await();
        }));
        assertTrue(first.failure() == null && older.get() != null, "the first run must pass and record p: " + first);
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        Outcome o = await(start("mapping-nested-2", 1, 7L, () -> {
            MpProcess.Handle q = MpProcess.spawn("q", () -> {
                MpThread self = MpThread.current();
                older.get().run();
                seen.add("current " + (MpThread.current() == self && self != null && "q".equals(self.role())));
                try {
                    MpProcess.runMain(() -> {});
                    seen.add("runMain refused false");
                } catch (IllegalStateException e) {
                    seen.add("runMain refused true");
                }
            });
            q.await();
        }));
        System.out.println("mapping: nested " + o + " " + seen);
        assertTrue(o.failure() == null, "the run must pass: " + o);
        assertEquals(List.of("current true", "runMain refused true"), seen);
    }

    // ------------------------------------------------------------------ round 04 (Codex J7a round 02)

    /**
     * Codex round-02 M1: a failed {@code start()} (a finished process started again) must not leave an
     * {@code ALIVE} entry. The first run's main starts {@code p}, awaits it, then starts it again: the
     * JVM refuses ({@code IllegalThreadStateException}) and the run fails with it. Derived: the next
     * run's process creation does not fail, so a ping-pong completes (1 iteration, 0 blocked); with the
     * leak it would wait 30 s and fail naming the process.
     */
    @Test
    void r4_failedStart_leavesNoAliveEntry() {
        Outcome first = await(start("ci1-r4-restart", 1, 7L, () -> {
            MpThread p = new MpThread(() -> {}, "p");
            p.start();
            try {
                p.join1();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            p.start();
        }));
        System.out.println("CI1-R4 restart " + first);
        assertTrue(first.failure() != null && first.failure().contains("IllegalThreadStateException"),
                "starting a finished process again must fail the run: " + first);
        long t0 = System.currentTimeMillis();
        Outcome next = await(start("ci1-r4-next", 1, 11L, MpStaleLifecycleTest::pingPong));
        long ms = System.currentTimeMillis() - t0;
        System.out.println("CI1-R4 next after restart " + next + " in " + ms + " ms");
        assertTrue(next.failure() == null && next.report().getTotalIterations() == 1
                && next.report().getBlockedIterations() == 0, "the next run must complete at once: " + next);
    }

    /**
     * Codex round-02 m1: between runs (no current task) the stale holder's {@code finally} calls
     * {@code action}; derived: it ends through {@link MpThread.Stale}, not "No current task".
     */
    static String betweenRuns(Runnable action) throws Exception {
        Hold h = new Hold();
        h.action = action;
        holdingRunFails(h, false);
        assertTrue(h.inFinally.await(10, TimeUnit.SECONDS), "the stale holder is in its finally");
        h.release.countDown();
        h.thread.join(10_000L);
        assertTrue(!h.thread.isAlive(), "the holder ended");
        String seen = h.actionReturned ? "returned"
                : h.actionThrew == null ? "nothing" : h.actionThrew.getClass().getSimpleName() + ": "
                        + h.actionThrew.getMessage();
        System.out.println("CI1-R4 between runs " + seen);
        return seen;
    }

    @Test
    void r4_noCurrentTask_self_endsThroughStale() throws Exception {
        assertTrue(betweenRuns(() -> MpProcess.self()).startsWith("Stale: "));
    }

    @Test
    void r4_noCurrentTask_recv_endsThroughStale() throws Exception {
        assertTrue(betweenRuns(() -> Channel.recv(M)).startsWith("Stale: "));
    }

    @Test
    void r4_noCurrentTask_nondet_endsThroughStale() throws Exception {
        assertTrue(betweenRuns(() -> Nondet.chooseBoolean()).startsWith("Stale: "));
    }
}
