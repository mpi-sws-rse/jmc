package org.mpi_sws.jmc.runtime.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.GenerationCarrier;
import org.mpi_sws.jmc.runtime.GenerationTestBridge;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeConfiguration;
import org.mpi_sws.jmc.runtime.LeftoverThreadExit;
import org.mpi_sws.jmc.runtime.TaskAlreadyPaused;

/**
 * Tests of the scheduler sites with a thread left over from an earlier iteration or check (a
 * generation carrier of an older generation). The cases:
 *
 * <ul>
 *   <li>a carrier that is left over before it calls a site ends at the site's entry check (the
 *       task manager's {@code pause}, or {@code terminate} in {@code JmcRuntime.join} for the
 *       non-pausing site and the "stop all" branch), with no {@code nextTask} call and without
 *       asking for the scheduler lock;
 *   <li>a carrier that turns left over after its entry check, while it waits for the scheduler
 *       lock, ends at the check under the lock: no {@code nextTask} call, no stop, the lock free
 *       afterwards, and the next site call runs its step;
 *   <li>such a carrier ends by that check also when the scheduler is shut down or has failed
 *       while it waits: the check comes before the shut-down and failure checks;
 *   <li>a {@link LeftoverThreadExit} raised inside a step leaves the step and the site, and is not
 *       a failure of the scheduler.
 * </ul>
 *
 * <p>"Without asking for the lock" is observed by holding the lock on the test thread during the
 * carrier's call: the call must end while the lock is held and no thread is queued on it.
 */
@Timeout(value = 20, unit = TimeUnit.SECONDS)
public class LeftoverSchedulerTest {

    /** A call made by a carrier. */
    interface Call {
        void run() throws Exception;
    }

    /** A carrier thread of the generation current at its construction; keeps what its call threw. */
    static final class Carrier extends Thread implements GenerationCarrier {
        private final long generation = Generation.current();
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        volatile boolean returned;

        Carrier(Call call) {
            super(null, null, "leftover-scheduler-carrier");
            setDaemon(true);
            this.call = call;
        }

        private final Call call;

        @Override
        public void run() {
            try {
                call.run();
                returned = true;
            } catch (Throwable t) {
                thrown.set(t);
            }
        }

        @Override
        public long carriedGeneration() {
            return generation;
        }
    }

    /** A scheduler with a task manager holding {@code tasks} tasks (ids 1..tasks), current 1. */
    private static final class Fixture {
        final InlineSchedulerTest.RecordingTaskManager tm =
                new InlineSchedulerTest.RecordingTaskManager();
        final InlineSchedulerTest.Script script;
        final Scheduler sched;

        Fixture(InlineSchedulerTest.Script script, int tasks) {
            this.script = script;
            this.sched = new Scheduler(script, 3, 0);
            script.scheduler = sched;
            for (int i = 0; i < tasks; i++) {
                tm.addNextTask();
            }
            sched.init(tm, 1L);
        }
    }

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

    private static void join(Thread t) throws InterruptedException {
        t.join(TimeUnit.SECONDS.toMillis(5));
        assertFalse(t.isAlive(), t.getName() + " did not finish");
    }

    private static void assertLeftoverExit(Carrier c) {
        assertFalse(c.returned, "the carrier's call returned");
        assertTrue(c.thrown.get() instanceof LeftoverThreadExit,
                "the carrier's call threw " + c.thrown.get());
    }

    private static CompletableFuture<?> yieldOn(Scheduler s) throws TaskAlreadyPaused {
        return s.yield();
    }

    /**
     * Runs {@code call} on a carrier that is left over before the call, while the test thread holds
     * the scheduler lock: the call must end by the exit, with nothing queued on the lock.
     */
    private static Carrier leftoverBeforeEntry(Scheduler sched, Call call) throws Exception {
        Carrier c = new Carrier(call);
        GenerationTestBridge.advance();
        sched.bodyLock().lock();
        try {
            c.start();
            // The carrier ends while the lock is held here: had it asked for the lock, it would still
            // be waiting and the join would fail.
            join(c);
        } finally {
            sched.bodyLock().unlock();
        }
        assertLeftoverExit(c);
        return c;
    }

    /**
     * Runs {@code call} on a carrier of the current generation, which queues on the scheduler lock
     * held by the test thread; the generation moves on while it waits, then the lock is released.
     */
    private static Carrier leftoverWhileQueued(Scheduler sched, Call call) throws Exception {
        Carrier c = new Carrier(call);
        sched.bodyLock().lock();
        try {
            c.start();
            await(() -> sched.bodyLock().hasQueuedThread(c), "carrier queued on the lock");
            GenerationTestBridge.advance();
        } finally {
            sched.bodyLock().unlock();
        }
        join(c);
        assertLeftoverExit(c);
        assertFalse(sched.bodyLock().isLocked(), "scheduler lock still held");
        return c;
    }

    /** The scheduler of the runtime, which {@code JmcRuntime} keeps private. */
    private static Scheduler runtimeScheduler() throws Exception {
        Field f = JmcRuntime.class.getDeclaredField("scheduler");
        f.setAccessible(true);
        return (Scheduler) f.get(null);
    }

    private static void setStopAllMode(Scheduler s) throws Exception {
        Field f = Scheduler.class.getDeclaredField("stopAllMode");
        f.setAccessible(true);
        f.setBoolean(s, true);
    }

    private static void setFailed(Scheduler s) throws Exception {
        Field f = Scheduler.class.getDeclaredField("failed");
        f.setAccessible(true);
        f.setBoolean(s, true);
    }

    /**
     * Runs {@code yield()} on a carrier of the current generation, which queues on the scheduler
     * lock held by the test thread; while it waits, the generation moves on and {@code stop} runs
     * on the test thread (which holds the lock); then the lock is released. The carrier must end by
     * the exit, not return from the skip that {@code stop} causes.
     */
    private static void leftoverWhileQueuedThenStopped(Fixture f, Call stop) throws Exception {
        Carrier c = new Carrier(() -> yieldOn(f.sched));
        f.sched.bodyLock().lock();
        try {
            c.start();
            await(() -> f.sched.bodyLock().hasQueuedThread(c), "carrier queued on the lock");
            GenerationTestBridge.advance();
            stop.run();
        } finally {
            f.sched.bodyLock().unlock();
        }
        join(c);
        assertLeftoverExit(c);
        assertEquals(0, f.script.calls.get());
        assertFalse(f.sched.bodyLock().isLocked(), "scheduler lock still held");
    }

    // Left over before the site: the entry check ends the thread.

    /** {@code yield()}: the carrier ends in {@code pause}; no step, no lock request. */
    @Test
    public void leftoverBeforeYieldEndsAtTheEntryCheck() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script(), 1);
        leftoverBeforeEntry(f.sched, () -> yieldOn(f.sched));
        assertEquals(0, f.script.calls.get());
        assertFalse(f.sched.isFailed());
    }

    /** {@code yield(Long)}: the carrier ends in {@code pause}; no step, no lock request. */
    @Test
    public void leftoverBeforeYieldLongEndsAtTheEntryCheck() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script(), 2);
        leftoverBeforeEntry(f.sched, () -> f.sched.yield(2L));
        assertEquals(0, f.script.calls.get());
        assertFalse(f.sched.isFailed());
    }

    /**
     * {@code yieldWithoutPausing}, entered through {@code JmcRuntime.join}: the carrier ends in
     * {@code terminate}; no step, no lock request.
     */
    @Test
    public void leftoverBeforeJoinEndsAtTheEntryCheck() throws Exception {
        InlineSchedulerTest.Script script = new InlineSchedulerTest.Script();
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(script).schedulerTries(3)
                .schedulerTrySleepTimeNanos(0).build());
        try {
            Scheduler sched = runtimeScheduler();
            leftoverBeforeEntry(sched, () -> JmcRuntime.join(1L));
            assertEquals(0, script.calls.get());
            assertFalse(sched.isFailed());
        } finally {
            JmcRuntime.tearDown(null);
        }
    }

    /**
     * The "stop all" branch, entered through {@code JmcRuntime.join} in "stop all" mode: the
     * carrier ends in {@code terminate}; no stop, no lock request.
     */
    @Test
    public void leftoverBeforeJoinInStopAllModeEndsAtTheEntryCheck() throws Exception {
        InlineSchedulerTest.Script script = new InlineSchedulerTest.Script();
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(script).schedulerTries(3)
                .schedulerTrySleepTimeNanos(0).build());
        try {
            Scheduler sched = runtimeScheduler();
            setStopAllMode(sched);
            leftoverBeforeEntry(sched, () -> JmcRuntime.join(1L));
            assertTrue(sched.isInStopAllMode(), "a stop was issued");
            assertEquals(0, script.calls.get());
        } finally {
            JmcRuntime.tearDown(null);
        }
    }

    // Left over while queued on the lock: the check under the lock ends the thread.

    /** {@code yield()}: no step for the carrier; the lock is free; the next site runs its step. */
    @Test
    public void leftoverWhileQueuedAtYieldEndsUnderTheLock() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script().then(() -> SchedulingChoice.task(1L)), 1);
        leftoverWhileQueued(f.sched, () -> yieldOn(f.sched));
        assertEquals(0, f.script.calls.get());
        assertFalse(f.sched.isFailed());
        f.sched.yieldWithoutPausing();
        assertEquals(1, f.script.calls.get());
        assertFalse(f.sched.bodyLock().isLocked());
    }

    /** {@code yield(Long)}: as for {@code yield()}. */
    @Test
    public void leftoverWhileQueuedAtYieldLongEndsUnderTheLock() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script().then(() -> SchedulingChoice.task(2L)), 2);
        leftoverWhileQueued(f.sched, () -> f.sched.yield(2L));
        assertEquals(0, f.script.calls.get());
        assertFalse(f.sched.isFailed());
        f.sched.yieldWithoutPausing();
        assertEquals(1, f.script.calls.get());
        assertFalse(f.sched.bodyLock().isLocked());
    }

    /** {@code yieldWithoutPausing}: as for {@code yield()}. */
    @Test
    public void leftoverWhileQueuedAtYieldWithoutPausingEndsUnderTheLock() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script().then(() -> SchedulingChoice.task(2L)), 2);
        f.tm.pause(2L);
        leftoverWhileQueued(f.sched, f.sched::yieldWithoutPausing);
        assertEquals(0, f.script.calls.get());
        assertFalse(f.sched.isFailed());
        f.sched.yieldWithoutPausing();
        assertEquals(1, f.script.calls.get());
        assertFalse(f.sched.bodyLock().isLocked());
    }

    /**
     * The "stop all" branch: tasks 1 and 2, task 2 stopped by a block-execution step and ended;
     * the carrier's {@code yieldWithoutPausing} issues no stop; the next site stops task 1.
     */
    @Test
    public void leftoverWhileQueuedInStopAllModeIssuesNoStop() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script().then(SchedulingChoice::blockExecution), 2);
        f.sched.setCurrentTask(2L);
        CompletableFuture<?> f1 = f.tm.pause(1L);
        yieldOn(f.sched);
        assertTrue(f.sched.isInStopAllMode());
        assertEquals(1, f.tm.stops.size());
        f.tm.terminate(2L);
        leftoverWhileQueued(f.sched, f.sched::yieldWithoutPausing);
        assertEquals(1, f.tm.stops.size());
        assertTrue(f.sched.isInStopAllMode());
        assertFalse(f.sched.isFailed());
        f.sched.yieldWithoutPausing();
        assertEquals(2, f.tm.stops.size());
        assertEquals(Long.valueOf(1L), f.tm.stops.get(1));
        assertTrue(f1.isDone());
        assertFalse(f.sched.isInStopAllMode());
        assertFalse(f.sched.bodyLock().isLocked());
    }

    // The order of the checks under the lock: the leftover check comes before the shut-down and
    // failure checks, so a left-over thread ends rather than returns from a skipped step.

    /** The scheduler is shut down while the carrier waits: the carrier still ends by the exit. */
    @Test
    public void leftoverWhileQueuedEndsBeforeTheShutDownCheck() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script(), 1);
        leftoverWhileQueuedThenStopped(f, () -> f.sched.shutdown(null));
    }

    /** The scheduler has failed while the carrier waits: the carrier still ends by the exit. */
    @Test
    public void leftoverWhileQueuedEndsBeforeTheFailureCheck() throws Exception {
        Fixture f = new Fixture(new InlineSchedulerTest.Script(), 1);
        leftoverWhileQueuedThenStopped(f, () -> setFailed(f.sched));
    }

    // Raised inside the step.

    /**
     * The carrier turns left over inside {@code nextTask}, which then raises the exit: the exit
     * leaves the site, the failure flag stays unset, the lock is free, and the next site runs its
     * step.
     */
    @Test
    public void leftoverExitInsideTheStepIsNotAFailure() throws Exception {
        InlineSchedulerTest.Script script = new InlineSchedulerTest.Script().then(() -> {
            GenerationTestBridge.advance();
            Generation.exitIfLeftover();
            return SchedulingChoice.task(1L);
        }).then(() -> SchedulingChoice.task(1L));
        Fixture f = new Fixture(script, 1);
        Carrier c = new Carrier(() -> yieldOn(f.sched));
        c.start();
        join(c);
        assertLeftoverExit(c);
        assertEquals(1, script.calls.get());
        assertFalse(f.sched.isFailed(), "the exit was taken for a failure");
        assertFalse(f.sched.bodyLock().isLocked(), "scheduler lock still held");
        f.sched.yieldWithoutPausing();
        assertEquals(2, script.calls.get());
        assertFalse(f.sched.isFailed());
    }
}
