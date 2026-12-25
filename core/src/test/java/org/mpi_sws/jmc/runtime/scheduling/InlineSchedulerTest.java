package org.mpi_sws.jmc.runtime.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.TaskAlreadyPaused;
import org.mpi_sws.jmc.runtime.TaskManager;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

/**
 * Tests of the scheduler whose scheduling step runs on the thread that calls a site: whether the
 * returned future is complete on return, the "stop all" path, the retries, the failure and
 * shut-down flags, interrupts, mutual exclusion of the steps, and re-entry. The tests drive a real
 * {@link TaskManager} with a scripted strategy; "does not block" is observed as {@code isDone()}
 * of the returned future on return, without timing. Threads that wait for the scheduler lock are
 * awaited through {@link java.util.concurrent.locks.ReentrantLock#hasQueuedThread(Thread)}.
 */
@Timeout(value = 20, unit = TimeUnit.SECONDS)
public class InlineSchedulerTest {

    /** A strategy that answers {@code nextTask} from a script and records what it sees. */
    static final class Script implements SchedulingStrategy {
        /** The answers of the next calls, in order; when empty, {@link #fallback} answers. */
        final ConcurrentLinkedDeque<Supplier<SchedulingChoice<?>>> steps =
                new ConcurrentLinkedDeque<>();
        /** The answer when the script is empty. */
        volatile Supplier<SchedulingChoice<?>> fallback = () -> null;
        /** Number of {@code nextTask} calls. */
        final AtomicInteger calls = new AtomicInteger();
        /** The thread of each call. */
        final List<Thread> callThreads = Collections.synchronizedList(new ArrayList<>());
        /** Calls in progress, and their maximum. */
        final AtomicInteger inBody = new AtomicInteger();
        final AtomicInteger maxInBody = new AtomicInteger();
        /** Ordered marks: call starts and ends, tear-downs, and marks the tests add. */
        final List<String> log = Collections.synchronizedList(new ArrayList<>());
        /** The scheduler, for the tear-down check. */
        volatile Scheduler scheduler;
        /** Whether the scheduler lock was held when the strategy was torn down. */
        volatile Boolean lockedAtTeardown;
        /** Number of tear-downs. */
        final AtomicInteger teardowns = new AtomicInteger();

        Script then(Supplier<SchedulingChoice<?>> step) {
            steps.add(step);
            return this;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {}

        @Override
        public void updateEvent(JmcRuntimeEvent event) {}

        @Override
        public SchedulingChoice<?> nextTask() {
            int n = inBody.incrementAndGet();
            maxInBody.accumulateAndGet(n, Math::max);
            calls.incrementAndGet();
            callThreads.add(Thread.currentThread());
            log.add("call");
            try {
                Supplier<SchedulingChoice<?>> s = steps.poll();
                return (s != null ? s : fallback).get();
            } finally {
                inBody.decrementAndGet();
                log.add("end");
            }
        }

        @Override
        public void resetIteration(int iteration) {}

        @Override
        public void teardown(JmcModelCheckerReport report) {
            Scheduler s = scheduler;
            lockedAtTeardown = s != null && s.bodyLock().isLocked();
            log.add("teardown");
            teardowns.incrementAndGet();
        }
    }

    /** A task manager that records the order of the stops it is asked for. */
    static final class RecordingTaskManager extends TaskManager {
        /** The stopped ids, in order. */
        final List<Long> stops = Collections.synchronizedList(new ArrayList<>());
        /** The thread of each stop. */
        final List<Thread> stopThreads = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void stopTask(Long taskId) {
            stops.add(taskId);
            stopThreads.add(Thread.currentThread());
            super.stopTask(taskId);
        }
    }

    /** A scheduler with a task manager holding {@code tasks} tasks (ids 1..tasks), current 1. */
    private static final class Fixture {
        final RecordingTaskManager tm = new RecordingTaskManager();
        final Script script;
        final Scheduler sched;

        Fixture(Script script, int tasks, int tries, long sleep) {
            this(script, tasks, new Scheduler(script, tries, sleep));
        }

        Fixture(Script script, int tasks, Scheduler s) {
            this.script = script;
            this.sched = s;
            script.scheduler = s;
            for (int i = 0; i < tasks; i++) {
                tm.addNextTask();
            }
            s.init(tm, 1L);
        }

        void assertLockFree() {
            assertFalse(sched.bodyLock().isLocked(), "scheduler lock still held");
        }
    }

    private static Supplier<SchedulingChoice<?>> choose(long id) {
        return () -> SchedulingChoice.task(id);
    }

    /** {@link Scheduler#yield()}, with the checked exception made unchecked. */
    private static CompletableFuture<?> yieldOn(Scheduler s) {
        try {
            return s.yield();
        } catch (TaskAlreadyPaused e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@link Scheduler#yield(Long)}, with the checked exception made unchecked. */
    private static CompletableFuture<?> yieldOn(Scheduler s, Long id) {
        try {
            return s.yield(id);
        } catch (TaskAlreadyPaused e) {
            throw new IllegalStateException(e);
        }
    }

    /** Polls until the condition holds; fails after five seconds. */
    private static void await(BooleanSupplier cond, String what) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > end) {
                fail("timed out waiting for: " + what);
            }
            Thread.onSpinWait();
            Thread.yield();
        }
    }

    private static void awaitLatch(CountDownLatch l) {
        try {
            if (!l.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Starts a daemon thread; a throwable it throws is kept in {@code err}. */
    private static Thread start(String name, AtomicReference<Throwable> err, Runnable r) {
        Thread t = new Thread(() -> {
            try {
                r.run();
            } catch (Throwable e) {
                err.compareAndSet(null, e);
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void join(Thread t) throws InterruptedException {
        t.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse(t.isAlive(), t.getName() + " did not finish");
    }

    // 1, 2: the caller chosen -> its future is complete on return.

    /** {@code yield()}, the step chooses the caller: the future is complete normally. */
    @Test
    public void yieldChoosingTheCallerCompletesItsFuture() throws Exception {
        Fixture f = new Fixture(new Script().then(choose(1)), 1, 3, 0);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertNotNull(fut);
        assertTrue(fut.isDone());
        assertFalse(fut.isCompletedExceptionally());
        assertEquals(1, f.script.calls.get());
        assertSame(Thread.currentThread(), f.script.callThreads.get(0));
        f.assertLockFree();
    }

    /** {@code yield(2)}, the step chooses 2: the future is complete normally. */
    @Test
    public void yieldLongChoosingThatTaskCompletesItsFuture() {
        Fixture f = new Fixture(new Script().then(choose(2)), 2, 3, 0);
        CompletableFuture<?> fut = yieldOn(f.sched, 2L);
        assertNotNull(fut);
        assertTrue(fut.isDone());
        assertFalse(fut.isCompletedExceptionally());
        f.assertLockFree();
    }

    // 3: another task chosen.

    /** {@code yield()} by 1, the step chooses the paused task 2: 1 not complete, 2 complete. */
    @Test
    public void yieldChoosingAnotherTaskCompletesOnlyThatTasksFuture() throws Exception {
        Fixture f = new Fixture(new Script().then(choose(2)), 2, 3, 0);
        CompletableFuture<?> f2 = f.tm.pause(2L);
        CompletableFuture<?> f1 = yieldOn(f.sched);
        assertFalse(f1.isDone());
        assertTrue(f2.isDone());
        assertFalse(f2.isCompletedExceptionally());
        f.assertLockFree();
    }

    // 4: the non-pausing site.

    /** {@code yieldWithoutPausing}, the step chooses 2: 2's future is complete. */
    @Test
    public void yieldWithoutPausingCompletesTheChosenTasksFuture() throws Exception {
        Fixture f = new Fixture(new Script().then(choose(2)), 2, 3, 0);
        CompletableFuture<?> f2 = f.tm.pause(2L);
        f.sched.yieldWithoutPausing();
        assertTrue(f2.isDone());
        assertEquals(1, f.script.calls.get());
        assertEquals(2L, f.sched.currentTask());
        f.assertLockFree();
    }

    // 5, 6: block-task and block-execution for the caller.

    /** A block-task choice for the caller completes its future exceptionally (blocked). */
    @Test
    public void blockTaskForTheCallerCompletesExceptionally() throws Exception {
        Fixture f = new Fixture(new Script().then(() -> SchedulingChoice.blockTask(1L)), 1, 3, 0);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertTrue(fut.isDone());
        assertTrue(fut.isCompletedExceptionally());
        try {
            fut.get();
            fail("expected an exception");
        } catch (java.util.concurrent.ExecutionException e) {
            assertTrue(e.getCause() instanceof HaltTaskException);
            assertTrue(((HaltTaskException) e.getCause()).isBlocked());
        }
        f.assertLockFree();
    }

    /**
     * Tasks 1 and 2 started, the caller is 2 (the highest started id); a block-execution choice
     * stops 2 (its future completes exceptionally), and "stop all" mode stays on (2 is not 1).
     */
    @Test
    public void blockExecutionWithTheCallerHighestStopsTheCaller() throws Exception {
        Fixture f = new Fixture(new Script().then(SchedulingChoice::blockExecution), 2, 3, 0);
        f.sched.setCurrentTask(2L);
        CompletableFuture<?> f1 = f.tm.pause(1L);
        CompletableFuture<?> f2 = yieldOn(f.sched);
        assertTrue(f2.isDone());
        assertTrue(f2.isCompletedExceptionally());
        assertFalse(f1.isDone());
        assertTrue(f.sched.isInStopAllMode());
        f.assertLockFree();
    }

    // 7, 8: sites in "stop all" mode.

    /** In "stop all" mode, {@code yield()} and {@code yield(Long)} return null and run no step. */
    @Test
    public void pausingSitesInStopAllModeReturnNullWithoutStep() throws Exception {
        Fixture f = new Fixture(new Script().then(SchedulingChoice::blockExecution), 3, 3, 0);
        f.sched.setCurrentTask(2L);
        f.tm.pause(1L);
        yieldOn(f.sched);
        assertTrue(f.sched.isInStopAllMode());
        assertEquals(1, f.script.calls.get());
        f.sched.setCurrentTask(3L);
        assertNull(yieldOn(f.sched));
        assertNull(yieldOn(f.sched, 3L));
        assertEquals(1, f.script.calls.get());
        f.assertLockFree();
    }

    /** In "stop all" mode, {@code yieldWithoutPausing} issues the next stop. */
    @Test
    public void yieldWithoutPausingInStopAllModeIssuesTheNextStop() throws Exception {
        Fixture f = new Fixture(new Script().then(SchedulingChoice::blockExecution), 2, 3, 0);
        f.sched.setCurrentTask(2L);
        CompletableFuture<?> f1 = f.tm.pause(1L);
        yieldOn(f.sched);
        assertTrue(f.sched.isInStopAllMode());
        f.tm.terminate(2L);
        f.sched.yieldWithoutPausing();
        assertTrue(f1.isDone());
        assertTrue(f1.isCompletedExceptionally());
        assertFalse(f.sched.isInStopAllMode());
        assertEquals(1, f.script.calls.get());
        f.assertLockFree();
    }

    // 9: the stop chain, inline on the unwinding threads.

    /** Tasks 3, 2, 1 on three threads unwind in the order 3, 2, 1; the mode is off after 1. */
    @Test
    public void stopChainRunsInlineInDescendingOrder() throws Exception {
        Fixture f = new Fixture(new Script().then(SchedulingChoice::blockExecution), 3, 3, 0);
        List<Long> stopped = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<Throwable> err = new AtomicReference<>();
        f.tm.pause(1L);
        f.tm.pause(2L);
        List<Thread> threads = new ArrayList<>();
        for (long id = 1; id <= 2; id++) {
            final long me = id;
            threads.add(start("t" + me, err, () -> unwind(f, me, stopped)));
        }
        f.sched.setCurrentTask(3L);
        threads.add(start("t3", err, () -> {
            yieldOn(f.sched);
            unwind(f, 3L, stopped);
        }));
        for (Thread t : threads) {
            join(t);
        }
        assertNull(err.get());
        assertEquals(List.of(3L, 2L, 1L), f.tm.stops, "stops " + f.tm.stops + ", unwound " + stopped);
        assertEquals(List.of(3L, 2L, 1L), stopped);
        assertFalse(f.sched.isInStopAllMode());
        f.assertLockFree();
    }

    /** Waits as a task, and on the stop unwinds as {@code JmcRuntime.join} does. */
    private static void unwind(Fixture f, long me, List<Long> stopped) {
        try {
            // Long, not long: f.tm.wait(long) would be Object.wait.
            f.tm.wait(Long.valueOf(me));
            fail("task " + me + " was resumed, not stopped");
        } catch (Exception e) {
            stopped.add(me);
        }
        f.tm.terminate(me);
        f.sched.yieldWithoutPausing();
    }

    // 10: null choices.

    /** Null on every try: the caller's future is not complete, all tries were made. */
    @Test
    public void nullOnEveryTryLeavesTheCallerWaiting() {
        Fixture f = new Fixture(new Script(), 1, 4, 1);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertFalse(fut.isDone());
        assertEquals(4, f.script.calls.get());
        assertFalse(f.sched.isFailed());
        f.assertLockFree();
    }

    // 11, 12: the failure flag.

    /** A {@code RuntimeException} in {@code nextTask} sets the failure flag. */
    @Test
    public void runtimeExceptionSetsTheFailureFlag() throws Exception {
        failureFlag(() -> {
            throw new IllegalStateException("boom");
        });
    }

    /** An {@code Error} ({@code AssertionError}) in {@code nextTask} sets the failure flag. */
    @Test
    public void errorSetsTheFailureFlag() throws Exception {
        failureFlag(() -> {
            throw new AssertionError("boom");
        });
    }

    private void failureFlag(Supplier<SchedulingChoice<?>> thrower) throws Exception {
        Fixture f = new Fixture(new Script().then(thrower), 2, 3, 0);
        CompletableFuture<?> f1 = yieldOn(f.sched);
        assertNotNull(f1);
        assertFalse(f1.isDone());
        assertTrue(f.sched.isFailed());
        f.assertLockFree();
        AtomicReference<CompletableFuture<?>> later = new AtomicReference<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread other = start("other", err, () -> {
            f.sched.setCurrentTask(2L);
            later.set(yieldOn(f.sched));
        });
        join(other);
        assertNull(err.get());
        assertNotNull(later.get());
        assertFalse(later.get().isDone());
        assertEquals(1, f.script.calls.get());
        f.assertLockFree();
        f.sched.resetIteration(1);
        assertTrue(f.sched.isFailed());
    }

    // 13: flags per instance.

    /** A new scheduler works after one failed and after one was shut down. */
    @Test
    public void newSchedulerWorksAfterFailedAndShutDownOnes() {
        Fixture bad = new Fixture(new Script().then(() -> {
            throw new IllegalStateException("boom");
        }), 1, 3, 0);
        yieldOn(bad.sched);
        assertTrue(bad.sched.isFailed());
        Fixture after1 = new Fixture(new Script().then(choose(1)), 1, 3, 0);
        assertFalse(after1.sched.isFailed());
        assertTrue(yieldOn(after1.sched).isDone());
        Fixture down = new Fixture(new Script(), 1, 3, 0);
        down.sched.shutdown(null);
        Fixture after2 = new Fixture(new Script().then(choose(1)), 1, 3, 0);
        assertTrue(yieldOn(after2.sched).isDone());
        assertEquals(1, after2.script.calls.get());
    }

    // 14-16: interrupts.

    /** A pending interrupt at a site: no step, the interrupt is cleared, the future not complete. */
    @Test
    public void pendingInterruptSkipsTheStepAndIsCleared() {
        Fixture f = new Fixture(new Script().then(choose(1)), 1, 3, 0);
        Thread.currentThread().interrupt();
        CompletableFuture<?> fut = yieldOn(f.sched);
        boolean still = Thread.interrupted();
        assertFalse(still, "interrupt not cleared");
        assertNotNull(fut);
        assertFalse(fut.isDone());
        assertEquals(0, f.script.calls.get());
        f.assertLockFree();
    }

    /**
     * The strategy interrupts its own thread in the first call and returns null: all tries are
     * made, and the interrupt is set when the site returns.
     */
    @Test
    public void interruptDuringTheRetriesIsReassertedOnExit() {
        Script script = new Script().then(() -> {
            Thread.currentThread().interrupt();
            return null;
        });
        Fixture f = new Fixture(script, 1, 3, 5);
        CompletableFuture<?> fut = yieldOn(f.sched);
        boolean interrupted = Thread.interrupted();
        assertTrue(interrupted, "interrupt not re-asserted");
        assertEquals(3, f.script.calls.get());
        assertFalse(f.sched.isFailed());
        assertFalse(fut.isDone());
        f.assertLockFree();
    }

    /**
     * B is interrupted while it waits for the lock held by A's step: B's step still runs after A's,
     * and B's interrupt is set when its site returns.
     */
    @Test
    public void interruptWhileWaitingForTheLockDoesNotSkipTheStep() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script().then(() -> {
            inA.countDown();
            awaitLatch(release);
            return SchedulingChoice.task(1L);
        }).then(choose(2));
        Fixture f = new Fixture(script, 2, 1, 0);
        AtomicReference<Throwable> err = new AtomicReference<>();
        AtomicReference<CompletableFuture<?>> fa = new AtomicReference<>();
        AtomicReference<CompletableFuture<?>> fb = new AtomicReference<>();
        AtomicBoolean interruptedB = new AtomicBoolean();
        Thread a = start("A", err, () -> fa.set(yieldOn(f.sched)));
        awaitLatch(inA);
        Thread b = start("B", err, () -> {
            fb.set(yieldOn(f.sched, 2L));
            interruptedB.set(Thread.interrupted());
        });
        await(() -> f.sched.bodyLock().hasQueuedThread(b), "B queued on the lock");
        b.interrupt();
        release.countDown();
        join(a);
        join(b);
        assertNull(err.get());
        assertEquals(2, f.script.calls.get());
        assertSame(b, f.script.callThreads.get(1));
        assertTrue(fb.get().isDone());
        assertTrue(fa.get().isDone());
        assertTrue(interruptedB.get());
        f.assertLockFree();
    }

    // 17-21: shut-down.

    /** After shut-down a site still pauses and returns a future that is not complete; no step. */
    @Test
    public void afterShutdownSitesRunNoStep() throws Exception {
        Fixture f = new Fixture(new Script(), 6, 3, 0);
        f.script.fallback = () -> SchedulingChoice.task(1L);
        f.sched.shutdown(null);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertNotNull(fut);
        assertFalse(fut.isDone());
        AtomicReference<Throwable> err = new AtomicReference<>();
        List<Thread> ts = new ArrayList<>();
        List<CompletableFuture<?>> futs = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch go = new CountDownLatch(1);
        for (long id = 2; id <= 5; id++) {
            final long me = id;
            ts.add(start("r" + me, err, () -> {
                awaitLatch(go);
                futs.add(yieldOn(f.sched, me));
            }));
        }
        go.countDown();
        for (Thread t : ts) {
            join(t);
        }
        assertNull(err.get());
        assertEquals(4, futs.size());
        for (CompletableFuture<?> c : futs) {
            assertNotNull(c);
            assertFalse(c.isDone());
        }
        assertEquals(0, f.script.calls.get());
        f.assertLockFree();
    }

    /** A step in flight: shut-down waits for it, and tears down after it ended, without the lock. */
    @Test
    public void shutdownWaitsForTheStepInFlight() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script().then(() -> {
            inA.countDown();
            awaitLatch(release);
            return SchedulingChoice.task(1L);
        });
        Fixture f = new Fixture(script, 1, 3, 0);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = start("A", err, () -> yieldOn(f.sched));
        awaitLatch(inA);
        Thread sd = start("shutdown", err, () -> f.sched.shutdown(null));
        await(() -> f.sched.bodyLock().hasQueuedThread(sd), "shut-down queued on the lock");
        assertEquals(0, f.script.teardowns.get());
        release.countDown();
        join(a);
        join(sd);
        assertNull(err.get());
        assertEquals(List.of("call", "end", "teardown"), f.script.log);
        assertEquals(Boolean.FALSE, f.script.lockedAtTeardown);
        f.assertLockFree();
    }

    /**
     * The bound expires (tries 1, sleep 0: one second): shut-down returns while the step is still
     * in flight and tears down before it ends; that step then finishes, and a later site runs no
     * step.
     */
    @Test
    public void shutdownExpiresAndLaterStepsAreSkipped() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script().then(() -> {
            inA.countDown();
            awaitLatch(release);
            return SchedulingChoice.task(1L);
        });
        Fixture f = new Fixture(script, 3, 1, 0);
        assertEquals(1000, f.sched.boundMillis());
        AtomicReference<Throwable> err = new AtomicReference<>();
        AtomicReference<CompletableFuture<?>> fa = new AtomicReference<>();
        Thread a = start("A", err, () -> fa.set(yieldOn(f.sched)));
        awaitLatch(inA);
        AtomicLong elapsed = new AtomicLong(-1);
        Thread sd = start("shutdown", err, () -> {
            long t0 = System.nanoTime();
            f.sched.shutdown(null);
            elapsed.set(System.nanoTime() - t0);
        });
        join(sd);
        assertTrue(a.isAlive(), "step in flight ended before shut-down returned");
        assertTrue(elapsed.get() >= TimeUnit.MILLISECONDS.toNanos(1000),
                "shut-down returned after " + elapsed.get() + " ns");
        assertEquals(List.of("call", "teardown"), f.script.log);
        release.countDown();
        join(a);
        assertNull(err.get());
        assertTrue(fa.get().isDone());
        f.script.fallback = () -> SchedulingChoice.task(3L);
        CompletableFuture<?> later = yieldOn(f.sched, 3L);
        assertFalse(later.isDone());
        assertEquals(1, f.script.calls.get());
        f.assertLockFree();
    }

    /** Shut-down with a pending interrupt: the flag is set, teardown runs, the interrupt is cleared. */
    @Test
    public void interruptedShutdownSetsTheFlagAndTearsDown() throws Exception {
        Fixture f = new Fixture(new Script().then(choose(2)), 2, 3, 0);
        Thread.currentThread().interrupt();
        f.sched.shutdown(null);
        assertFalse(Thread.interrupted(), "interrupt left set");
        assertEquals(1, f.script.teardowns.get());
        CompletableFuture<?> later = yieldOn(f.sched, 2L);
        assertFalse(later.isDone());
        assertEquals(0, f.script.calls.get());
        f.assertLockFree();
    }

    /** Shut-down interrupted while it waits for the lock: as above. */
    @Test
    public void shutdownInterruptedWhileWaitingSetsTheFlagAndTearsDown() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script().then(() -> {
            inA.countDown();
            awaitLatch(release);
            return SchedulingChoice.task(1L);
        });
        Fixture f = new Fixture(script, 2, 3, 0);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = start("A", err, () -> yieldOn(f.sched));
        awaitLatch(inA);
        AtomicBoolean leftInterrupted = new AtomicBoolean(true);
        Thread sd = start("shutdown", err, () -> {
            f.sched.shutdown(null);
            leftInterrupted.set(Thread.interrupted());
        });
        await(() -> f.sched.bodyLock().hasQueuedThread(sd), "shut-down queued on the lock");
        sd.interrupt();
        join(sd);
        assertFalse(leftInterrupted.get(), "interrupt left set");
        assertEquals(1, f.script.teardowns.get());
        release.countDown();
        join(a);
        assertNull(err.get());
        f.script.fallback = () -> SchedulingChoice.task(2L);
        CompletableFuture<?> later = yieldOn(f.sched, 2L);
        assertFalse(later.isDone());
        assertEquals(1, f.script.calls.get());
        f.assertLockFree();
    }

    /** The strategy is torn down without the scheduler lock held. */
    @Test
    public void teardownRunsWithoutTheLock() {
        Fixture f = new Fixture(new Script(), 1, 3, 0);
        f.sched.shutdown(null);
        assertEquals(Boolean.FALSE, f.script.lockedAtTeardown);
        f.assertLockFree();
    }

    /**
     * Shut-down whose clock throws on its second read, after the lock was taken: the exception
     * leaves {@code shutdown}, and the lock is released all the same. The flag is not set and the
     * strategy is not torn down (the throw comes before both), so a later step runs.
     */
    @Test
    public void shutdownWhoseClockThrowsReleasesTheLock() {
        AtomicInteger reads = new AtomicInteger();
        Script script = new Script().then(choose(1));
        Fixture f = new Fixture(script, 1, new Scheduler(script, 3, 0, ms -> {}, () -> {
            if (reads.incrementAndGet() == 2) {
                throw new IllegalStateException("clock failed");
            }
            return 0L;
        }));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> f.sched.shutdown(null));
        assertEquals("clock failed", e.getMessage());
        assertEquals(2, reads.get());
        f.assertLockFree();
        assertEquals(0, f.script.teardowns.get());
        assertTrue(yieldOn(f.sched).isDone());
        assertEquals(1, f.script.calls.get());
    }

    // Steps queued on the lock while a flag is set, failures outside nextTask, the bound.

    /**
     * A's step is in flight; shut-down queues on the lock, then B's site queues behind it. When A's
     * step ends, shut-down takes the lock first and sets the flag, so B's step, which was already
     * waiting for the lock, does not start.
     */
    @Test
    public void stepQueuedBehindShutdownDoesNotStart() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script().then(() -> {
            inA.countDown();
            awaitLatch(release);
            return SchedulingChoice.task(1L);
        });
        script.fallback = () -> SchedulingChoice.task(2L);
        // tries 1, sleep 1000: the shut-down bound is 3 s, far above the time the test needs.
        Fixture f = new Fixture(script, 2, 1, 1000);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = start("A", err, () -> yieldOn(f.sched));
        awaitLatch(inA);
        Thread sd = start("shutdown", err, () -> f.sched.shutdown(null));
        await(() -> f.sched.bodyLock().hasQueuedThread(sd), "shut-down queued on the lock");
        AtomicReference<CompletableFuture<?>> fb = new AtomicReference<>();
        Thread b = start("B", err, () -> fb.set(yieldOn(f.sched, 2L)));
        await(() -> f.sched.bodyLock().hasQueuedThread(b), "B queued on the lock");
        release.countDown();
        join(a);
        join(sd);
        join(b);
        assertNull(err.get());
        assertEquals(1, script.calls.get());
        assertNotNull(fb.get());
        assertFalse(fb.get().isDone());
        f.assertLockFree();
    }

    /**
     * A's step is in flight and then throws; B's site queues on the lock meanwhile. B's step, which
     * was already waiting when the flag was set, does not start.
     */
    @Test
    public void stepQueuedBehindFailingStepDoesNotStart() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script().then(() -> {
            inA.countDown();
            awaitLatch(release);
            throw new IllegalStateException("boom");
        });
        script.fallback = () -> SchedulingChoice.task(2L);
        Fixture f = new Fixture(script, 2, 1, 0);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = start("A", err, () -> yieldOn(f.sched));
        awaitLatch(inA);
        AtomicReference<CompletableFuture<?>> fb = new AtomicReference<>();
        Thread b = start("B", err, () -> fb.set(yieldOn(f.sched, 2L)));
        await(() -> f.sched.bodyLock().hasQueuedThread(b), "B queued on the lock");
        release.countDown();
        join(a);
        join(b);
        assertNull(err.get());
        assertTrue(f.sched.isFailed());
        assertEquals(1, script.calls.get());
        assertFalse(script.callThreads.contains(b));
        assertFalse(fb.get().isDone());
        f.assertLockFree();
    }

    /**
     * {@code nextTask} throws an exception whose {@code getMessage()} throws in turn (program code
     * in the failure log): nothing propagates, the flag is set, the lock is free.
     */
    @Test
    public void failureWhoseMessageThrowsStillSetsTheFlag() {
        Fixture f = new Fixture(new Script().then(() -> {
            throw new MessageThrows();
        }), 1, 1, 0);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertNotNull(fut);
        assertFalse(fut.isDone());
        assertTrue(f.sched.isFailed());
        f.assertLockFree();
    }

    /** An exception whose message cannot be read. */
    static final class MessageThrows extends RuntimeException {
        private static final long serialVersionUID = 1L;

        @Override
        public String getMessage() {
            throw new IllegalStateException("message not available");
        }
    }

    /**
     * A throw outside {@code nextTask} also sets the flag, in three cases: a choice for a task
     * without a future ({@code resume} throws); a block-execution choice with no started task to stop
     * ({@code doNextStop} finds none); and the "stop all" branch at the top of a step when every task
     * has ended ({@code doNextStop} finds none there too).
     */
    @Test
    public void throwOutsideNextTaskSetsTheFlag() throws Exception {
        Fixture f = new Fixture(new Script().then(choose(5)), 1, 1, 0);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertFalse(fut.isDone());
        assertTrue(f.sched.isFailed());
        f.assertLockFree();
        Fixture g = new Fixture(new Script().then(SchedulingChoice::blockExecution), 2, 1, 0);
        g.sched.yieldWithoutPausing();
        assertTrue(g.sched.isFailed());
        assertTrue(g.tm.stops.isEmpty());
        g.assertLockFree();
        // The stop-all branch at the top of a step: the mode is on, every task has ended, so
        // doNextStop finds none.
        Fixture h = new Fixture(new Script().then(SchedulingChoice::blockExecution), 2, 1, 0);
        h.sched.setCurrentTask(2L);
        h.tm.pause(1L);
        yieldOn(h.sched);
        assertTrue(h.sched.isInStopAllMode());
        assertFalse(h.sched.isFailed());
        h.tm.terminate(2L);
        h.tm.terminate(1L);
        h.sched.yieldWithoutPausing();
        assertTrue(h.sched.isFailed());
        assertEquals(List.of(2L), h.tm.stops);
        assertEquals(1, h.script.calls.get());
        h.assertLockFree();
    }

    /**
     * A pausing site that passed its "stop all" check while the mode was off waits for the lock
     * while another step enters the mode; under the lock it then runs the stop branch (one more
     * stop, on its own thread, no {@code nextTask} call).
     */
    @Test
    public void pausingSiteFindingStopAllUnderTheLockRunsTheStopBranch() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script().then(() -> {
            inA.countDown();
            awaitLatch(release);
            return SchedulingChoice.blockExecution();
        });
        Fixture f = new Fixture(script, 3, 1, 0);
        f.tm.pause(1L);
        f.sched.setCurrentTask(3L);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = start("A", err, () -> yieldOn(f.sched));
        awaitLatch(inA);
        AtomicReference<CompletableFuture<?>> fb = new AtomicReference<>();
        Thread b = start("B", err, () -> fb.set(yieldOn(f.sched, 2L)));
        await(() -> f.sched.bodyLock().hasQueuedThread(b), "B queued on the lock");
        release.countDown();
        join(a);
        join(b);
        assertNull(err.get());
        assertNotNull(fb.get());
        assertEquals(1, script.calls.get());
        assertEquals(2, f.tm.stops.size());
        assertSame(a, f.tm.stopThreads.get(0));
        assertSame(b, f.tm.stopThreads.get(1));
        assertTrue(f.sched.isInStopAllMode());
        assertFalse(f.sched.isFailed());
        f.assertLockFree();
    }

    /** The shut-down bound: 3000 ms by default, 1000 ms without retries, saturating. */
    @Test
    public void shutdownBoundDefaultAndSaturation() {
        assertEquals(3000, new Scheduler(new Script(), 10, 100).boundMillis());
        assertEquals(1000, new Scheduler(new Script(), 0, 100).boundMillis());
        assertEquals(1000, new Scheduler(new Script(), 10, -5).boundMillis());
        assertEquals(Long.MAX_VALUE,
                new Scheduler(new Script(), Integer.MAX_VALUE, Long.MAX_VALUE).boundMillis());
        assertEquals(Long.MAX_VALUE,
                new Scheduler(new Script(), 2, Long.MAX_VALUE / 3).boundMillis());
    }

    // 22: mutual exclusion.

    /**
     * A's step waits until B is queued on the lock or has entered {@code nextTask} itself; B's step
     * never overlaps A's. Then a soak of eight threads.
     */
    @Test
    public void racingStepsNeverOverlap() throws Exception {
        AtomicReference<Thread> threadB = new AtomicReference<>();
        CountDownLatch inA = new CountDownLatch(1);
        Script script = new Script();
        AtomicReference<Scheduler> schedRef = new AtomicReference<>();
        script.then(() -> {
            inA.countDown();
            await(() -> {
                Thread b = threadB.get();
                return b != null && (schedRef.get().bodyLock().hasQueuedThread(b)
                        || script.inBody.get() == 2);
            }, "B queued or inside nextTask");
            return SchedulingChoice.task(1L);
        }).then(choose(2));
        Fixture f = new Fixture(script, 2, 1, 0);
        schedRef.set(f.sched);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = start("A", err, () -> yieldOn(f.sched));
        awaitLatch(inA);
        Thread b = new Thread(() -> yieldOn(f.sched, 2L), "B");
        b.setDaemon(true);
        threadB.set(b);
        b.start();
        join(a);
        join(b);
        assertNull(err.get());
        assertEquals(1, script.maxInBody.get());
        assertEquals(2, script.calls.get());
        // Soak: eight threads, 200 steps each, each step blocks an absent task.
        Script soak = new Script();
        soak.fallback = () -> SchedulingChoice.blockTask(99L);
        Fixture g = new Fixture(soak, 1, 1, 0);
        List<Thread> ts = new ArrayList<>();
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < 8; i++) {
            ts.add(start("soak" + i, err, () -> {
                awaitLatch(go);
                for (int k = 0; k < 200; k++) {
                    g.sched.yieldWithoutPausing();
                }
            }));
        }
        go.countDown();
        for (Thread t : ts) {
            join(t);
        }
        assertNull(err.get());
        assertEquals(1600, soak.calls.get());
        assertEquals(1, soak.maxInBody.get());
        g.assertLockFree();
    }

    // 23, 23b, 23c: re-entry.

    /** {@code nextTask} calls {@code yieldWithoutPausing} on its thread: the inner step is skipped. */
    @Test
    public void reentryThroughYieldWithoutPausingIsSkipped() {
        AtomicReference<Scheduler> schedRef = new AtomicReference<>();
        Script script = new Script().then(() -> {
            schedRef.get().yieldWithoutPausing();
            return SchedulingChoice.task(1L);
        });
        Fixture f = new Fixture(script, 1, 1, 0);
        schedRef.set(f.sched);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertEquals(1, script.calls.get());
        assertTrue(fut.isDone());
        assertFalse(f.sched.isFailed());
        f.assertLockFree();
    }

    /**
     * {@code nextTask} makes 2 current and calls {@code yield()}: the inner step is skipped and its
     * future is not complete when it returns; the outer step then chooses 2 and completes it.
     */
    @Test
    public void reentryThroughYieldIsSkippedAndTheOuterStepCompletesTheFuture() {
        AtomicReference<Scheduler> schedRef = new AtomicReference<>();
        AtomicReference<CompletableFuture<?>> inner = new AtomicReference<>();
        AtomicInteger callsAtInnerReturn = new AtomicInteger(-1);
        AtomicBoolean innerDoneAtReturn = new AtomicBoolean(true);
        Script script = new Script();
        script.then(() -> {
            schedRef.get().setCurrentTask(2L);
            CompletableFuture<?> c = yieldOn(schedRef.get());
            inner.set(c);
            callsAtInnerReturn.set(script.calls.get());
            innerDoneAtReturn.set(c.isDone());
            return SchedulingChoice.task(2L);
        });
        Fixture f = new Fixture(script, 2, 1, 0);
        schedRef.set(f.sched);
        yieldOn(f.sched);
        assertNotNull(inner.get());
        assertEquals(1, callsAtInnerReturn.get());
        assertFalse(innerDoneAtReturn.get());
        assertTrue(inner.get().isDone());
        assertEquals(1, script.calls.get());
        f.assertLockFree();
    }

    /**
     * The lock is held across a re-entrant wait: A's {@code nextTask} makes 2 current, calls
     * {@code yield()} (inner step skipped) and waits on 2's future as the runtime's wait does; B's
     * {@code yieldWithoutPausing} queues on the lock; the test completes 2's future as 2's
     * unwinding join does; A's call returns null, and then B's step runs on B.
     */
    @Test
    public void lockIsHeldAcrossReentrantWait() throws Exception {
        AtomicReference<Fixture> fixtureRef = new AtomicReference<>();
        Script script = new Script();
        CountDownLatch waiting = new CountDownLatch(1);
        script.then(() -> {
            Fixture f = fixtureRef.get();
            f.sched.setCurrentTask(2L);
            yieldOn(f.sched);
            waiting.countDown();
            try {
                f.tm.wait(Long.valueOf(2L));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        Fixture f = new Fixture(script, 2, 1, 0);
        fixtureRef.set(f);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = start("A", err, () -> yieldOn(f.sched));
        awaitLatch(waiting);
        Thread b = start("B", err, () -> f.sched.yieldWithoutPausing());
        await(() -> f.sched.bodyLock().hasQueuedThread(b), "B queued on the lock");
        script.log.add("terminate");
        f.tm.terminate(2L);
        join(a);
        join(b);
        assertNull(err.get());
        assertEquals(2, script.calls.get());
        assertSame(a, script.callThreads.get(0));
        assertSame(b, script.callThreads.get(1));
        assertEquals(List.of("call", "terminate", "end", "call", "end"), script.log);
        assertFalse(f.sched.isFailed());
        f.assertLockFree();
    }

    // 24: visibility of the "stop all" flag.

    /**
     * A thread spinning on {@code isInStopAllMode()} sees the flag a step sets. The property rests on
     * the Java memory model ({@code volatile}); the test can show a missing {@code volatile} only
     * when the JIT hoists the read out of the loop, so it is evidence, not proof.
     */
    @Test
    public void stopAllModeSetByStepIsSeenBySpinningReader() throws Exception {
        Fixture f = new Fixture(new Script().then(SchedulingChoice::blockExecution), 2, 3, 0);
        f.sched.setCurrentTask(2L);
        f.tm.pause(1L);
        AtomicBoolean spinning = new AtomicBoolean();
        Thread r = new Thread(() -> {
            spinning.set(true);
            while (!f.sched.isInStopAllMode()) {
                // spin without synchronisation
            }
        }, "reader");
        r.setDaemon(true);
        r.start();
        await(spinning::get, "reader spinning");
        Thread.sleep(500);
        yieldOn(f.sched);
        r.join(5000);
        assertFalse(r.isAlive(), "reader did not see the flag");
    }

    // 25, 26: the retry sleep.

    /** A fake clock and sleep: an interrupt in the first sleep does not shorten the total wait. */
    @Test
    public void interruptedSleepSleepsTheRestOfTheTry() {
        AtomicLong clock = new AtomicLong(0);
        AtomicInteger sleeps = new AtomicInteger();
        Scheduler.Sleeper sleeper = ms -> {
            if (sleeps.getAndIncrement() == 0) {
                clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(40));
                throw new InterruptedException("fake");
            }
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(ms));
        };
        Script script = new Script();
        Fixture f = new Fixture(script, 1, new Scheduler(script, 3, 100, sleeper, clock::get));
        CompletableFuture<?> fut = yieldOn(f.sched);
        boolean interrupted = Thread.interrupted();
        assertEquals(TimeUnit.MILLISECONDS.toNanos(300), clock.get());
        assertTrue(interrupted, "interrupt not re-asserted");
        assertEquals(3, script.calls.get());
        assertFalse(fut.isDone());
        assertFalse(f.sched.isFailed());
        f.assertLockFree();
    }

    /**
     * A fake clock and sleep: the rest of a try after an interrupt is rounded up to whole
     * milliseconds (59.999999 ms left gives a sleep of 60 ms).
     */
    @Test
    public void restOfAnInterruptedTryIsRoundedUp() {
        AtomicLong clock = new AtomicLong(0);
        List<Long> asked = new ArrayList<>();
        Scheduler.Sleeper sleeper = ms -> {
            asked.add(ms);
            if (asked.size() == 1) {
                clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(40) + 1L);
                throw new InterruptedException("fake");
            }
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(ms));
        };
        Script script = new Script();
        Fixture f = new Fixture(script, 1, new Scheduler(script, 1, 100, sleeper, clock::get));
        yieldOn(f.sched);
        assertTrue(Thread.interrupted(), "interrupt not re-asserted");
        assertEquals(List.of(100L, 60L), asked);
        f.assertLockFree();
    }

    /**
     * A fake clock and sleep: a sleep whose nanoseconds overflow a {@code long} is capped (at half
     * of {@code Long.MAX_VALUE} nanoseconds), so an interrupt in it still leaves the rest of the try
     * to sleep instead of ending the try at once.
     */
    @Test
    public void overflowingSleepIsCappedAndItsRestSlept() {
        long sleepMillis = Long.MAX_VALUE / 1_000_000L + 1L;
        AtomicLong clock = new AtomicLong(0);
        List<Long> asked = new ArrayList<>();
        Scheduler.Sleeper sleeper = ms -> {
            asked.add(ms);
            if (asked.size() == 1) {
                throw new InterruptedException("fake");
            }
        };
        Script script = new Script();
        Fixture f = new Fixture(script, 1, new Scheduler(script, 1, sleepMillis, sleeper, clock::get));
        yieldOn(f.sched);
        assertTrue(Thread.interrupted(), "interrupt not re-asserted");
        assertEquals(List.of(sleepMillis, (Long.MAX_VALUE / 2 + 999_999L) / 1_000_000L), asked);
        f.assertLockFree();
    }

    /**
     * A re-entrant site call with a pending interrupt is skipped as a re-entry: the re-entry check
     * comes first, so the interrupt is not consumed by the inner call.
     */
    @Test
    public void reentryIsCheckedBeforeTheInterrupt() {
        AtomicReference<Scheduler> schedRef = new AtomicReference<>();
        AtomicBoolean keptInterrupt = new AtomicBoolean();
        Script script = new Script().then(() -> {
            Thread.currentThread().interrupt();
            schedRef.get().yieldWithoutPausing();
            keptInterrupt.set(Thread.interrupted());
            return SchedulingChoice.task(1L);
        });
        Fixture f = new Fixture(script, 1, 1, 0);
        schedRef.set(f.sched);
        CompletableFuture<?> fut = yieldOn(f.sched);
        assertTrue(keptInterrupt.get(), "the inner call consumed the interrupt");
        assertFalse(Thread.interrupted());
        assertEquals(1, script.calls.get());
        assertTrue(fut.isDone());
        f.assertLockFree();
    }

    /** A's retries (null, sleep, null, sleep) all run before B's step, which waits on the lock. */
    @Test
    public void retriesRunUnderTheLock() throws Exception {
        CountDownLatch inSleep = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> threadA = new AtomicReference<>();
        Scheduler.Sleeper sleeper = ms -> {
            if (Thread.currentThread() == threadA.get() && inSleep.getCount() > 0) {
                inSleep.countDown();
                awaitLatch(release);
            }
        };
        Script script = new Script();
        Fixture f = new Fixture(script, 2, new Scheduler(script, 2, 1, sleeper, System::nanoTime));
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread a = new Thread(() -> yieldOn(f.sched), "A");
        a.setDaemon(true);
        threadA.set(a);
        a.start();
        awaitLatch(inSleep);
        Thread b = start("B", err, () -> yieldOn(f.sched, 2L));
        await(() -> f.sched.bodyLock().hasQueuedThread(b), "B queued on the lock");
        release.countDown();
        join(a);
        join(b);
        assertNull(err.get());
        assertEquals(List.of(a, a, b, b), new ArrayList<>(script.callThreads));
        f.assertLockFree();
    }

    // 27: the lock is free after every skipped step.

    /** After a skipped step of each kind the lock is free and a site on another thread proceeds. */
    @Test
    public void lockIsFreeAfterEverySkippedStep() throws Exception {
        // Re-entry.
        AtomicReference<Scheduler> schedRef = new AtomicReference<>();
        Script re = new Script().then(() -> {
            schedRef.get().yieldWithoutPausing();
            return SchedulingChoice.task(1L);
        }).then(choose(2));
        Fixture f1 = new Fixture(re, 2, 1, 0);
        schedRef.set(f1.sched);
        yieldOn(f1.sched);
        f1.assertLockFree();
        assertTrue(otherThreadSite(f1).isDone());
        // Interrupt.
        Fixture f2 = new Fixture(new Script().then(choose(2)), 2, 1, 0);
        Thread.currentThread().interrupt();
        yieldOn(f2.sched);
        assertFalse(Thread.interrupted());
        f2.assertLockFree();
        assertTrue(otherThreadSite(f2).isDone());
        // Shut-down.
        Fixture f3 = new Fixture(new Script(), 2, 1, 0);
        f3.sched.shutdown(null);
        yieldOn(f3.sched);
        f3.assertLockFree();
        assertFalse(otherThreadSite(f3).isDone());
        f3.assertLockFree();
        // Failure.
        Fixture f4 = new Fixture(new Script().then(() -> {
            throw new IllegalStateException("boom");
        }), 3, 1, 0);
        yieldOn(f4.sched);
        assertTrue(f4.sched.isFailed());
        f4.sched.setCurrentTask(3L);
        yieldOn(f4.sched);
        f4.assertLockFree();
        assertFalse(otherThreadSite(f4).isDone());
        f4.assertLockFree();
    }

    /** Runs {@code yield(2)} on another thread with the script choosing 2; returns its future. */
    private static CompletableFuture<?> otherThreadSite(Fixture f) throws Exception {
        AtomicReference<CompletableFuture<?>> out = new AtomicReference<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        f.script.fallback = () -> SchedulingChoice.task(2L);
        Thread t = start("other", err, () -> out.set(yieldOn(f.sched, 2L)));
        join(t);
        assertNull(err.get());
        assertNotNull(out.get());
        return out.get();
    }
}
