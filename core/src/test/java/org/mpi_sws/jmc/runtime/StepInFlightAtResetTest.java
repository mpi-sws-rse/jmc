package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.await;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.Checker;
import org.mpi_sws.jmc.runtime.ParkedDeliveryAtResetTest.WarnCapture;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * A scheduling step of an iteration while the thread that runs the model checker ends that
 * iteration.
 *
 * <p>Property: a step asked for by a task of an iteration either has ended before the strategy is
 * reset for that iteration, or never asks the strategy. The wait for a step in progress is
 * bounded; a wait that runs out is reported by one warning at the tear-down.
 *
 * <p>Set-up: the runtime is set up with a {@link StepStrategy} and no iteration is started; the
 * test plays the model checker. A {@link Task} is a plain thread that carries the generation
 * current at its construction and ends a task, which asks for one scheduling step. The strategy
 * records {@code "step-in"} and {@code "step-out"} around {@code nextTask}, which can be held, and
 * {@code "reset-in"} and {@code "reset-out"} around its reset.
 */
class StepInFlightAtResetTest {

    /** Directory of the report passed to the tear-down. */
    private static final String REPORT = "build/test-results/jmc-report";

    /** The limit of the test in which the wait runs out, in milliseconds. */
    private static final long SHORT_MS = 200L;

    /** Strategy that records its steps and resets and holds its first step. */
    private static final class StepStrategy implements SchedulingStrategy {
        /** Every entry and exit, in order. */
        final List<String> log = Collections.synchronizedList(new ArrayList<>());
        /** Released when the first step has recorded its entry. */
        final CountDownLatch stepEntered = new CountDownLatch(1);
        /** The first step waits for it. */
        final CountDownLatch hold = new CountDownLatch(1);
        /** The thread that ran the first step. */
        volatile Thread stepThread;
        /** What every step returns; {@code null}, the default, means that no task can run. */
        volatile SchedulingChoice<?> choice;

        /** Returns a copy of the records. */
        List<String> snapshot() {
            synchronized (log) {
                return new ArrayList<>(log);
            }
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {}

        @Override
        public void updateEvent(JmcRuntimeEvent event) {}

        @Override
        public SchedulingChoice<?> nextTask() {
            log.add("step-in");
            if (stepThread == null) {
                stepThread = Thread.currentThread();
            }
            stepEntered.countDown();
            log.add(await(hold) ? "step-out" : "step-hold-timeout");
            return choice;
        }

        @Override
        public void resetIteration(int iteration) {
            log.add("reset-in");
            log.add("reset-out");
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {}
    }

    /** A thread of the current generation that ends a task and so asks for one scheduling step. */
    private static final class Task extends Thread implements GenerationCarrier {
        /** The generation current when the thread was constructed. */
        private final long generation = Generation.current();
        /** The task the thread ends. */
        private final long taskId;
        /** Whether the call returned, with no exit of a leftover thread. */
        volatile boolean asked;

        /** Creates a daemon thread that ends the given task. */
        Task(long taskId) {
            super("task-" + taskId);
            this.taskId = taskId;
            setDaemon(true);
        }

        @Override
        public final long carriedGeneration() {
            return generation;
        }

        @Override
        public void run() {
            try {
                JmcRuntime.join(taskId);
                asked = true;
            } catch (LeftoverThreadExit x) {
                // The iteration ended first; no step is run for this task.
            }
        }
    }

    private final StepStrategy strategy = new StepStrategy();
    private final List<Thread> started = new ArrayList<>();
    private boolean tornDown;
    private long previousLimit;

    @BeforeEach
    void setUp() {
        previousLimit = DeliveryWait.setLimit(DeliveryWait.LONG_MS);
        DeliveryWait.clearExpired();
        JmcRuntime.setup(
                new JmcRuntimeConfiguration.Builder().strategy(strategy)
                        .schedulerTries(3)
                        .schedulerTrySleepTimeNanos(0)
                        .build());
    }

    @AfterEach
    void cleanUp() {
        strategy.hold.countDown();
        DeliveryWait.restore(previousLimit);
        try {
            for (Thread t : started) {
                assertTrue(joinBounded(t), t.getName() + " did not end");
            }
        } finally {
            tearDown();
        }
    }

    /** Tears the runtime down once. */
    private void tearDown() {
        if (!tornDown) {
            tornDown = true;
            JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT));
        }
    }

    private <T extends Thread> T start(T t) {
        started.add(t);
        t.start();
        return t;
    }

    /** Starts a task whose step is held inside the strategy, and returns when it is there. */
    private void startHeldStep() {
        start(new Task(1L));
        assertTrue(await(strategy.stepEntered), "the scheduling step did not begin");
    }

    /** Starts the reset, and returns when its thread waits with a time limit or has ended. */
    private Checker startReset() {
        Checker checker = start(new Checker("checker-reset", () -> JmcRuntime.resetIteration(0)));
        long deadline = System.currentTimeMillis() + LeftoverSupport.BOUND_MS;
        while (checker.isAlive()
                && checker.getState() != Thread.State.TIMED_WAITING
                && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
        }
        return checker;
    }

    /** Waits until the thread is parked at the start of a scheduling step, within the bound. */
    private static boolean awaitAtSchedulerLock(Thread t) {
        long deadline = System.currentTimeMillis() + LeftoverSupport.BOUND_MS;
        while (t.isAlive() && System.currentTimeMillis() < deadline) {
            if (t.getState() == Thread.State.WAITING) {
                for (StackTraceElement f : t.getStackTrace()) {
                    if (f.getMethodName().equals("runBody")) {
                        return true;
                    }
                }
            }
            Thread.onSpinWait();
        }
        return false;
    }

    /** The strategy is reset only after the step in progress has left it. */
    @Test
    @Timeout(60)
    void resetWaitsForAStepInProgress() {
        startHeldStep();
        Checker checker = startReset();
        strategy.hold.countDown();
        assertTrue(joinBounded(checker), "the reset did not return");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(
                List.of("step-in", "step-out", "reset-in", "reset-out"),
                strategy.snapshot(),
                "records of the strategy");
    }

    /**
     * Two tasks ask for a step before the iteration ends; the step of the first is in progress, the
     * second waits for the scheduler's lock. The second must not use the strategy after its reset.
     */
    @Test
    @Timeout(60)
    void stepThatHasNotBegunIsSkipped() {
        startHeldStep();
        Task second = start(new Task(2L));
        assertTrue(awaitAtSchedulerLock(second), "the second task did not wait for its step");
        Checker checker = startReset();
        strategy.hold.countDown();
        assertTrue(joinBounded(checker), "the reset did not return");
        assertTrue(joinBounded(second), "the second task did not end");
        assertFalse(second.asked, "the second task has run its step");
        assertEquals(
                List.of("step-in", "step-out", "reset-in", "reset-out"),
                strategy.snapshot(),
                "records of the strategy: only the step of task 1, then the reset");
    }

    /** The strategy picks a task in a step whose iteration has ended: the task is not scheduled. */
    @Test
    @Timeout(60)
    void choiceOfAnEndedIterationIsNotScheduled() {
        strategy.choice = SchedulingChoice.task(7L);
        startHeldStep();
        Checker checker = startReset();
        strategy.hold.countDown();
        assertTrue(joinBounded(checker), "the reset did not return");
        tearDown();
        assertTrue(joinBounded(strategy.stepThread), "the thread of the step did not end");
        // The end of task 1 has left no current task; scheduling task 7 would make it current.
        assertThrows(
                HaltExecutionException.class, JmcRuntime::currentTask, "a task was scheduled");
        assertEquals(
                List.of("step-in", "step-out", "reset-in", "reset-out"),
                strategy.snapshot(),
                "records of the strategy");
    }

    /**
     * A step that does not end keeps the reset waiting for the limit only; one warning says so. When
     * the step returns from the strategy after the reset, it does not ask the strategy again.
     */
    @Test
    @Timeout(60)
    void resetGoesOnWhenTheWaitRunsOut() {
        DeliveryWait.setLimit(SHORT_MS);
        String loggerName = JmcRuntime.class.getName();
        Level previousLevel = LogManager.getLogger(loggerName).getLevel();
        Configurator.setLevel(loggerName, Level.INFO);
        org.apache.logging.log4j.core.Logger core =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(loggerName);
        WarnCapture capture = new WarnCapture();
        capture.start();
        core.addAppender(capture);
        try {
            startHeldStep();
            Checker checker = start(new Checker("checker-reset", () -> JmcRuntime.resetIteration(0)));
            assertTrue(joinBounded(checker), "the reset did not return");
            assertEquals("returned", checker.outcome.get(), "resetIteration");
            assertEquals(
                    List.of("step-in", "reset-in", "reset-out"),
                    strategy.snapshot(),
                    "records of the strategy while the step is held");
            strategy.hold.countDown();
            assertTrue(joinBounded(started.get(0)), "the task did not end");
            tearDown();
            assertTrue(joinBounded(strategy.stepThread), "the thread of the step did not end");
            assertEquals(
                    List.of("step-in", "reset-in", "reset-out", "step-out"),
                    strategy.snapshot(),
                    "records of the strategy after the step has ended");
        } finally {
            core.removeAppender(capture);
            capture.stop();
            Configurator.setLevel(loggerName, previousLevel);
        }
        assertEquals(
                List.of("1 time(s) in this run the end of an iteration did not wait out a scheduling"
                        + " step in progress (limit " + SHORT_MS + " ms, system property "
                        + DeliveryWait.PROPERTY + "): the step may have used the strategy during or"
                        + " after that iteration's reset"),
                capture.warnings,
                "warnings of the run");
    }
}
