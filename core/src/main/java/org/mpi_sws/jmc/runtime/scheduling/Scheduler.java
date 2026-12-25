package org.mpi_sws.jmc.runtime.scheduling;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.*;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The scheduler is responsible for managing the execution of threads.
 *
 * <p>The scheduler uses the strategy to decide which thread to Schedule. To do so, it instantiates
 * a separate SchedulerThread that is blocked whenever other threads are running and unblocked only
 * when it needs to pick the next thread to schedule.
 *
 * <p>To interact with the scheduler, invoke the {@link Scheduler#yield()} which will defer control
 * the scheduler thread.
 */
public class Scheduler {

    /** Logger used to trace scheduling decisions and the "stop all" path. */
    private static final Logger LOGGER = LogManager.getLogger(Scheduler.class.getName());

    /**
     * The thread manager used to manage the thread states.
     */
    private TaskManager taskManager;

    /**
     * The scheduling strategy used to decide which thread to schedule.
     */
    private final SchedulingStrategy strategy;

    /**
     * The ID of the current thread. Protected by the lock for accesses to read and write
     */
    private Long currentTask;

    /** Lock guarding {@link #currentTask}. */
    private final Object currentTaskLock = new Object();

    /**
     * The scheduler thread instance.
     */
    private final SchedulerThread schedulerThread;

    /** Held by the scheduler thread for the length of a scheduling step. */
    private final ReentrantLock stepLock = new ReentrantLock();

    /** How many calls of {@link #awaitStep(long)} ran out. One thread at a time ends an iteration. */
    private long expiredStepWaits = 0;

    /** Whether the scheduler is currently unwinding all tasks to end the execution. */
    private boolean stopAllMode = false;

    /**
     * Constructs a new Scheduler object.
     *
     * @param strategy the scheduling strategy
     * @param schedulerTries the number of times the scheduler thread retries obtaining a runnable
     *     task before giving up
     * @param schedulerTrySleepTimeNanos the sleep, in nanoseconds, between those retries
     */
    public Scheduler(
            SchedulingStrategy strategy, int schedulerTries, long schedulerTrySleepTimeNanos) {
        this.strategy = strategy;
        this.schedulerThread =
                new SchedulerThread(this, strategy, schedulerTries, schedulerTrySleepTimeNanos);
        this.currentTask = 0L;
    }

    /**
     * Starts the scheduler thread.
     */
    public void start() {
        schedulerThread.start();
    }

    /**
     * Initializes the scheduler with the task manager and the main thread.
     *
     * @param taskManager the task manager
     * @param mainTaskId  the ID of the main thread
     */
    public void init(TaskManager taskManager, Long mainTaskId) {
        this.taskManager = taskManager;
        this.setCurrentTask(mainTaskId);
    }

    /**
     * Initializes the strategy for a new iteration.
     *
     * @param iteration the number of the iteration
     * @param report the model checker report, forwarded to the strategy
     * @throws HaltCheckerException if the strategy decides the whole check must stop
     */
    public void initIteration(int iteration, JmcModelCheckerReport report)
            throws HaltCheckerException {
        // Ask the tastManager if the all thread are finished. If not block it
        // clear the threads state
        RegionProfiler.enter(RegionProfiler.Region.STRAT_INIT);
        try {
            strategy.initIteration(iteration, report);
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.STRAT_INIT);
        }
    }

    /**
     * Returns the ID of the current task.
     *
     * @return the ID of the current task
     */
    public Long currentTask() {
        synchronized (currentTaskLock) {
            return currentTask;
        }
    }

    /**
     * Sets the ID of the current task.
     *
     * @param taskId the ID of the current task
     */
    protected void setCurrentTask(Long taskId) {
        synchronized (currentTaskLock) {
            currentTask = taskId;
        }
    }

    /**
     * Performs the scheduling choice (instance of {@link SchedulingChoice}) indicated. Either
     * resuming the task, stopping the task or stopping all tasks.
     *
     * @param choice The scheduling choice to make.
     */
    protected <T extends SchedulingChoiceValue> void scheduleTask(SchedulingChoice<T> choice) {
        if (choice.isBlockExecution()) {
            LOGGER.debug("Stopping all tasks.");
            startStopAllMode();
        } else if (choice.isBlockTask()) {
            Long taskId = choice.getTaskId();
            setCurrentTask(taskId);
            taskManager.error(taskId, HaltTaskException.blocked(taskId));
        } else {
            Long taskId = choice.getTaskId();
            if (taskId == null) {
                LOGGER.error("Resuming a task with null ID.");
                throw HaltExecutionException.error("Resuming a task with null ID.");
            }
            setCurrentTask(taskId);
            try {
                LOGGER.debug("Resuming task {} with value {}", taskId, choice.getValue());
                if (taskId == null) {
                    LOGGER.error("Task ID is null, cannot resume task.");
                    throw HaltExecutionException.error("Task ID is null, cannot resume task.");
                }
                if (choice.getValue() != null) {
                    taskManager.resume(taskId, choice.getValue());
                } else {
                    taskManager.resume(taskId);
                }
            } catch (TaskNotExists e) {
                LOGGER.error("Resuming a non existent task: {}", e.getMessage());
                throw HaltExecutionException.error(e.getMessage());
            }
        }
    }

    /**
     * Enters "stop all" mode and stops the first task.
     *
     * <p>Sets {@link #stopAllMode} and immediately stops one task via {@link #doNextStop()}; the
     * remaining tasks are stopped incrementally as the scheduler thread runs.
     */
    private void startStopAllMode() {
        stopAllMode = true;
        doNextStop();
    }

    /**
     * Stops the next task while unwinding the execution.
     *
     * <p>Selects the next task to stop via {@link TaskManager#doNextStop()}, makes it current, and
     * stops it via {@link TaskManager#stopTask(Long)}. When the main task (id {@code 1}) is stopped,
     * "stop all" mode is exited. Throws a {@link HaltExecutionException} if no task can be selected.
     */
    private void doNextStop() {
        Long taskId = taskManager.doNextStop();
        if (taskId == -1L) {
            LOGGER.error("Task ID is null, cannot stop the task.");
            throw HaltExecutionException.error("Task ID is null, cannot stop the task.");
        }
        LOGGER.debug("The next task to be stopped: {}", taskId);
        RegionProfiler.decidedStop(taskId);
        setCurrentTask(taskId);
        // We must reset the stopAllMode flag before trying to stop the main (last remaining active) thread
        if (taskId == 1L) {
            // Main task stopped, exit stop all mode
            stopAllMode = false;
            LOGGER.debug("Exiting stop all mode.");
        }
        taskManager.stopTask(taskId);
    }

    /**
     * Forwards an event to the scheduling strategy.
     *
     * <p>No-op while the scheduler is in "stop all" mode.
     *
     * @param event the event to be forwarded
     * @throws HaltTaskException if the strategy requires the originating task to be halted
     */
    public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException {
        if (isInStopAllMode()) {
            LOGGER.debug("Event {} received while in stop all mode, ignoring.", event);
            return;
        }
        RegionProfiler.count(RegionProfiler.Counter.RT_EVENTS);
        RegionProfiler.enter(RegionProfiler.Region.STRAT_EVENT);
        try {
            strategy.updateEvent(event);
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.STRAT_EVENT);
        }
    }

    /**
     * Pauses the current task and yields the control to the scheduler.
     *
     * <p>The call is non-blocking and returns immediately.
     *
     * @return a future that completes when the task is resumed
     * @throws TaskAlreadyPaused if the current task is already paused
     */
    public CompletableFuture<?> yield() throws TaskAlreadyPaused {
        if (!isInStopAllMode()) {
            CompletableFuture<?> future;
            // Read before the leftover check that pausing makes; see SchedulerThread.enable.
            long generation = Generation.current();
            Long yielding;
            synchronized (currentTaskLock) {
                yielding = currentTask;
                future = taskManager.pause(currentTask);
                currentTask = null;
            }
            // Release the scheduler thread
            LOGGER.debug("Enabling scheduler thread.");
            RegionProfiler.handoffPause(yielding);
            schedulerThread.enable(generation);
            return future;
        }
        return null;
    }

    /**
     * Yields control to the scheduler thread without pausing the current task.
     *
     * <p>Clears the current task and enables the scheduler thread, but does not create a pausing
     * future for the caller. Used when the caller must not block (e.g. {@code JmcRuntime.join}).
     *
     * @throws LeftoverThreadExit if the calling thread is left over
     */
    public void yieldWithoutPausing() {
        // Read before the leftover check; see SchedulerThread.enable.
        long generation = Generation.current();
        Generation.exitIfLeftover();
        Long yielding;
        synchronized (currentTaskLock) {
            yielding = currentTask;
            currentTask = null;
        }
        // Release the scheduler thread
        LOGGER.debug("Enabling scheduler thread.");
        RegionProfiler.handoffEnd(yielding);
        schedulerThread.enable(generation);
    }

    /**
     * Pauses the task with the given ID and yields the control to the scheduler.
     *
     * <p>The call is non-blocking and returns immediately.
     *
     * @param taskId the ID of the task to be paused
     * @return a future that completes when the task is resumed
     * @throws TaskAlreadyPaused if the task is already paused
     */
    public CompletableFuture<?> yield(Long taskId) throws TaskAlreadyPaused {
        if (!isInStopAllMode()) {
            // Read before the leftover check that pausing makes; see SchedulerThread.enable.
            long generation = Generation.current();
            CompletableFuture<?> future = taskManager.pause(taskId);
            synchronized (currentTaskLock) {
                currentTask = null;
            }
            // Release the scheduler thread
            LOGGER.debug("Enabling scheduler thread.");
            RegionProfiler.handoffFirst(taskId);
            schedulerThread.enable(generation);
            return future;
        }
        return null;
    }

    /**
     * Waits until the scheduling step in progress, if there is one, has ended, for at most the
     * given time. Called at the end of an iteration, after the {@link Generation} has moved on and
     * before the strategy is reset. A step that was asked for before the generation moved and has
     * not begun is skipped, so if the wait does not run out, no step that a thread of the ended
     * iteration asked for uses the strategy or the task manager from then on.
     *
     * <p>Two cases are not covered. A thread that carries no generation is never left over: a step
     * it asks for after the generation has moved counts as a step of the new iteration. In a check
     * the only such thread is the one that ends the iteration, and it asks for its next step after
     * the reset. If the calling thread itself runs a step (a strategy that ends the iteration from
     * {@code nextTask}), the method returns {@code true} at once, since the thread cannot wait for
     * itself. No strategy of JMC does that.
     *
     * <p>The wait is bounded because a step may be unable to end: a strategy may call program code
     * that parks. A step that outlasts the wait asks the strategy at most once more and schedules a
     * task only if its last look at the generation came before the move. So with a limit of 0, or
     * if the step is delayed for the whole limit after that look, it can still use the strategy or
     * schedule a task during or after the reset. An interrupt of the calling thread neither
     * shortens nor extends the wait; the thread's interrupt flag is set when the method returns.
     *
     * @param limitMillis the longest time to wait, in milliseconds; 0 means no wait
     * @return {@code false} if the wait ran out
     */
    public boolean awaitStep(long limitMillis) {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMillis);
        try {
            while (true) {
                long left = deadline - System.nanoTime();
                boolean locked;
                if (left <= 0) {
                    // the last attempt cannot be interrupted, so the loop ends here
                    locked = stepLock.tryLock();
                } else {
                    try {
                        locked = stepLock.tryLock(left, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                        continue;
                    }
                }
                if (locked) {
                    stepLock.unlock();
                    return true;
                }
                expiredStepWaits++;
                return false;
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Returns how many calls of {@link #awaitStep(long)} ran out.
     *
     * @return the number of calls that returned {@code false}
     */
    public long expiredStepWaits() {
        return expiredStepWaits;
    }

    /**
     * Resets the scheduling strategy for a new iteration.
     *
     * @param iteration the iteration number being reset
     */
    public void resetIteration(int iteration) {
        RegionProfiler.enter(RegionProfiler.Region.STRAT_RESET);
        try {
            strategy.resetIteration(iteration);
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.STRAT_RESET);
        }
    }

    /**
     * Records the current schedule if the strategy supports replay.
     *
     * <p>If the strategy is a {@link ReplayableSchedulingStrategy}, records its trace; otherwise logs
     * a warning. Recording failures are logged and swallowed.
     */
    public void recordTrace() {
        if (strategy instanceof ReplayableSchedulingStrategy) {
            try {
                ((ReplayableSchedulingStrategy) strategy).recordTrace();
            } catch (JmcCheckerException e) {
                LOGGER.error("Failed to record trace: {}", e.getMessage());
            }
        } else {
            LOGGER.warn("Recording trace is not supported by the current scheduling strategy");
        }
    }

    /**
     * Shuts down the scheduler.
     *
     * <p>Stops the scheduler thread and tears down the strategy.
     *
     * @param report the model checker report, forwarded to the strategy teardown
     */
    public void shutdown(JmcModelCheckerReport report) {
        schedulerThread.shutdown();
        strategy.teardown(report);
    }

    /**
     * Returns whether the scheduler is currently unwinding all tasks.
     *
     * @return {@code true} if in "stop all" mode
     */
    public boolean isInStopAllMode() {
        return stopAllMode;
    }

    /**
     * The SchedulerThread class is responsible for scheduling the tasks.
     */
    private static class SchedulerThread extends Thread {

        /** Logger used to trace the scheduler thread's lifecycle and per-step activity. */
        private static final Logger LOGGER = LogManager.getLogger(SchedulerThread.class.getName());

        /**
         * The scheduler instance.
         */
        private final Scheduler scheduler;

        /**
         * The scheduling strategy used by the scheduler.
         */
        private final SchedulingStrategy strategy;

        /**
         * A queue used to enable the scheduler thread. Adding a generation enables the scheduler to
         * run one step for that generation, while adding {@link #SHUTDOWN} shuts down the scheduler.
         */
        private final LinkedBlockingQueue<Long> enablingQueue;

        /** The value of {@link #enablingQueue} that ends the scheduler thread; no generation. */
        private static final Long SHUTDOWN = Long.MIN_VALUE;

        /** Number of times {@link SchedulingStrategy#nextTask()} is retried per scheduling step. */
        private final int schedulerTries;

        /** Sleep, in nanoseconds, between retries of {@link SchedulingStrategy#nextTask()}. */
        private final long schedulerTrySleepTimeNanos;

        /**
         * Constructs a new SchedulerThread object.
         *
         * @param scheduler the scheduler instance
         * @param strategy  the scheduling strategy
         * @param schedulerTries the number of retries to obtain a runnable task per step
         * @param schedulerTrySleepTimeNanos the sleep, in nanoseconds, between those retries
         */
        public SchedulerThread(
                Scheduler scheduler,
                SchedulingStrategy strategy,
                int schedulerTries,
                long schedulerTrySleepTimeNanos) {
            this.scheduler = scheduler;
            this.strategy = strategy;
            this.enablingQueue = new LinkedBlockingQueue<>();
            this.schedulerTries = schedulerTries;
            this.schedulerTrySleepTimeNanos = schedulerTrySleepTimeNanos;
        }

        /**
         * Enables the scheduler to run one step. The step is skipped if the generation has moved on
         * when the step begins.
         *
         * <p>The caller reads the generation before it checks that its thread is not left over. If
         * the check passes and the thread carries a generation, it is the one that was read. If the
         * iteration ends after the check and before the step begins, the step is skipped; if it
         * ends during the step, the reset waits for the step.
         *
         * @param generation the generation the step is for
         */
        public void enable(long generation) {
            try {
                enablingQueue.put(generation);
            } catch (InterruptedException e) {
                LOGGER.error("Enabling the scheduler thread was interrupted: {}", e.getMessage());
            }
        }

        /**
         * Shuts down the scheduler.
         */
        public void shutdown() {
            try {
                enablingQueue.put(SHUTDOWN);
            } catch (InterruptedException e) {
                LOGGER.error(
                        "Shutting down the scheduler thread was interrupted: {}", e.getMessage());
            }
        }

        /**
         * The main loop of the scheduler thread.
         *
         * <p>Blocks on {@link #enablingQueue} until enabled by a yielding task (or signalled to shut
         * down). On each step it either advances "stop all" mode, or asks the strategy for the next
         * task (retrying up to {@link #schedulerTries} times with a sleep of {@link
         * #schedulerTrySleepTimeNanos}) and applies the resulting choice via {@link
         * Scheduler#scheduleTask(SchedulingChoice)}. Any exception ends the loop. A step holds the
         * step lock of the scheduler; it is skipped if its generation has ended.
         */
        @Override
        public void run() {
            LOGGER.info("Scheduler thread started.");
            while (true) {
                // Wait for the scheduler to be enabled
                try {
                    boolean emptyBefore = RegionProfiler.ON && enablingQueue.isEmpty();
                    Long generation = enablingQueue.take();
                    if (generation.equals(SHUTDOWN)) {
                        LOGGER.info("Shutting down scheduler thread.");
                        break;
                    }
                    RegionProfiler.schedulerWoke(emptyBefore);
                    LOGGER.debug("Scheduler thread enabled.");
                    scheduler.stepLock.lock();
                    try {
                        // Checked under the lock: the end of an iteration moves the generation on
                        // and then waits for the lock.
                        if (generation != Generation.current()) {
                            LOGGER.debug("Skipping a scheduling step of an ended iteration.");
                            RegionProfiler.schedulerIdle();
                            continue;
                        }
                        step(generation);
                    } finally {
                        scheduler.stepLock.unlock();
                    }
                } catch (Exception e) {
                    RegionProfiler.schedulerLoopExit();
                    LOGGER.error("Scheduler thread threw an exception: {}", e.getMessage());
                    break;
                }
            }
            LOGGER.info("Scheduler thread finished.");
        }

        /**
         * Runs one scheduling step. It ends early if the generation moves on while it waits for the
         * strategy or sleeps between two tries.
         *
         * @param generation the generation the step is for
         * @throws InterruptedException if the sleep between two tries is interrupted
         */
        private void step(long generation) throws InterruptedException {
            // Repeat until the task is not null. Error out after trying x times.
            // It is possible that the scheduler is enabled but no task is available.
            // The solution is to just wait for something to become available. and throw an
            // error otherwise.

            if (scheduler.isInStopAllMode()) {
                scheduler.doNextStop();
                RegionProfiler.decisionDone();
                return;
            }

            SchedulingChoice<?> nextTask = null;
            for (int i = 0; i < schedulerTries; i++) {
                RegionProfiler.enter(RegionProfiler.Region.STRAT_NEXT);
                try {
                    nextTask = strategy.nextTask();
                } finally {
                    RegionProfiler.exit(RegionProfiler.Region.STRAT_NEXT);
                }
                if (nextTask != null) {
                    break;
                }
                if (schedulerTrySleepTimeNanos > 0) {
                    RegionProfiler.enter(RegionProfiler.Region.SCHED_SLEEP);
                    try {
                        Thread.sleep(schedulerTrySleepTimeNanos);
                    } finally {
                        RegionProfiler.exit(RegionProfiler.Region.SCHED_SLEEP);
                    }
                }
                if (generation != Generation.current()) {
                    break;
                }
            }
            if (generation != Generation.current()) {
                RegionProfiler.schedulerIdle();
                LOGGER.debug("The iteration of this scheduling step has ended.");
                return;
            }
            if (nextTask != null) {
                if (nextTask.isBlockExecution()) {
                    // A block-execution choice is decided in doNextStop.
                    RegionProfiler.blockChoice();
                } else {
                    RegionProfiler.decided(nextTask.getTaskId());
                }
                scheduler.scheduleTask(nextTask);
                RegionProfiler.decisionDone();
            } else {
                RegionProfiler.schedulerIdle();
                LOGGER.error("No task to schedule.");
            }
        }
    }

    /**
     * The strategy this scheduler consults.
     *
     * @return the strategy
     */
    public SchedulingStrategy getStrategy() {
        return strategy;
    }
}
