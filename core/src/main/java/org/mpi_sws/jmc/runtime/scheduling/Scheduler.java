package org.mpi_sws.jmc.runtime.scheduling;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.*;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * The scheduler is responsible for managing the execution of threads.
 *
 * <p>The scheduler uses the strategy to decide which thread to schedule. The decision (a
 * <em>scheduling step</em>: the "stop all" branch, or {@link SchedulingStrategy#nextTask()} with its
 * retries followed by the resulting choice) runs on the thread that calls one of the sites {@link
 * #yield()}, {@link #yield(Long)} or {@link #yieldWithoutPausing()}, under one scheduler lock that
 * serialises the steps. There is no separate scheduler thread. A site still pauses the caller and
 * returns its future as before; when the step resumes the caller itself, that future is already
 * complete when the caller waits on it.
 *
 * <p>Order of checks at a site, before the step: a step entered on a thread that already runs a
 * step is skipped and logged; a pending interrupt of the calling thread is cleared, logged, and the
 * step is skipped; then the lock is taken (not interruptibly). Under the lock, a thread left over
 * from an earlier iteration or check (see {@link Generation}) skips the step, releases the lock and
 * ends by {@link LeftoverThreadExit}; then the step is skipped if the scheduler was shut down or has
 * failed. A skipped step leaves the site's pause and returned future unchanged. Any other {@link
 * Throwable} of a step is caught and logged, and sets the scheduler's failure flag; every later step
 * of this scheduler is then skipped, so no scheduler exception reaches program code. A {@link
 * LeftoverThreadExit} raised inside a step is not a failure: it leaves the step and the site.
 */
public class Scheduler {

    /** Logger used to trace scheduling decisions and the "stop all" path. */
    private static final Logger LOGGER = LogManager.getLogger(Scheduler.class.getName());

    /** A step longer than this, waited for by {@link #shutdown(JmcModelCheckerReport)}, is logged. */
    private static final long SHUTDOWN_WAIT_LOG_MILLIS = 100;

    /** Slack, in milliseconds, added to the shut-down bound. */
    private static final long SHUTDOWN_SLACK_MILLIS = 1000;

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
     * The scheduler lock: serialises the scheduling steps. Non-fair; taken with {@link
     * ReentrantLock#lock()}, and with {@code tryLock}, for a limited time, by {@link
     * #awaitStep(long)} and {@link #shutdown(JmcModelCheckerReport)}. Never held while a thread waits
     * for its turn, except when a step's {@code nextTask} re-enters a pausing site and then waits;
     * never re-entered: a step reached on the thread that holds it is skipped.
     */
    private final ReentrantLock bodyLock = new ReentrantLock();

    /** How many calls of {@link #awaitStep(long)} ran out. One thread at a time ends an iteration. */
    private long expiredStepWaits = 0;

    /** Whether the scheduler is currently unwinding all tasks to end the execution. */
    private volatile boolean stopAllMode = false;

    /** Whether this execution ends because of a deadlock; reset with the iteration. */
    private volatile boolean deadlock = false;

    /** Whether {@link #shutdown(JmcModelCheckerReport)} has been called; later steps are skipped. */
    private volatile boolean shutDown = false;

    /**
     * Whether a step has thrown; later steps are skipped. Not cleared by {@link
     * #resetIteration(int)}.
     */
    private volatile boolean failed = false;

    /** Number of times {@link SchedulingStrategy#nextTask()} is tried per scheduling step. */
    private final int schedulerTries;

    /**
     * Sleep between those tries, as passed to {@link Thread#sleep(long)} (that is, in
     * milliseconds, although the configuration names the value in nanoseconds).
     */
    private final long schedulerTrySleep;

    /** The sleep used between tries. */
    private final Sleeper sleeper;

    /** The clock, in nanoseconds, used to sleep the rest of an interrupted try. */
    private final LongSupplier nanoClock;

    /** The bound on the events of an execution. */
    private EventBound bound = new EventBound(0);

    /** A sleep between tries; a seam for tests. */
    interface Sleeper {
        /**
         * Sleeps.
         *
         * @param millis the time to sleep, in milliseconds
         * @throws InterruptedException if the sleeping thread is interrupted
         */
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * Constructs a new Scheduler object.
     *
     * @param strategy the scheduling strategy
     * @param schedulerTries the number of times a scheduling step tries to obtain a runnable task
     *     before giving up
     * @param schedulerTrySleepTimeNanos the sleep between those tries, as passed to {@link
     *     Thread#sleep(long)}
     */
    public Scheduler(
            SchedulingStrategy strategy, int schedulerTries, long schedulerTrySleepTimeNanos) {
        this(strategy, schedulerTries, schedulerTrySleepTimeNanos, Thread::sleep,
                System::nanoTime);
    }

    /**
     * Constructs a new Scheduler object with a given sleep and clock (for tests).
     *
     * @param strategy the scheduling strategy
     * @param schedulerTries the number of tries per scheduling step
     * @param schedulerTrySleep the sleep between tries, in milliseconds
     * @param sleeper the sleep used between tries
     * @param nanoClock the clock, in nanoseconds
     */
    Scheduler(
            SchedulingStrategy strategy,
            int schedulerTries,
            long schedulerTrySleep,
            Sleeper sleeper,
            LongSupplier nanoClock) {
        this.strategy = strategy;
        this.schedulerTries = schedulerTries;
        this.schedulerTrySleep = schedulerTrySleep;
        this.sleeper = sleeper;
        this.nanoClock = nanoClock;
        this.currentTask = 0L;
    }

    /**
     * Does nothing: there is no scheduler thread to start. Kept for callers.
     */
    public void start() {
    }

    /**
     * Sets the largest number of events of an execution. An execution with more is ended by a halt of
     * main, and {@link #boundMessage()} says so.
     *
     * @param maxEvents the bound; 0 for none
     */
    public void setMaxEvents(long maxEvents) {
        this.bound = new EventBound(maxEvents);
    }

    /**
     * Ends the check at the next scheduling step, because the current execution cannot go on: main is
     * halted, and {@link #boundMessage()} is the reason.
     *
     * @param reason what to report
     */
    public void endCheck(String reason) {
        bound.stop(reason);
    }

    /**
     * What to report if the current execution was ended for its number of events or by {@link
     * #endCheck}.
     *
     * @return the text, or {@code null} if it was not
     */
    public String boundMessage() {
        return bound.message();
    }

    /** Counts an execution that has run to its end, but has passed the bound, as ended for it. */
    public void checkBound() {
        bound.end();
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
        bound.reset();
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
     * remaining tasks are stopped one per scheduling step, each run by the thread of the task
     * stopped before it as it unwinds.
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
        bound.nextStop(taskId);
        setCurrentTask(taskId);
        // We must reset the stopAllMode flag before trying to stop the main (last remaining active) thread
        if (taskId == 1L && !deadlock) {
            // Main task stopped, exit stop all mode. After a deadlock main is not scheduled again
            // either: it leaves its blocks and frees their monitors, for which others may wait.
            stopAllMode = false;
            LOGGER.debug("Exiting stop all mode.");
        }
        taskManager.stopTask(taskId);
    }

    /**
     * Counts a step of the current task that the strategy does not see, for the bound of the events.
     *
     * @return whether the bound is passed; the task then has to yield. {@code false} if no task has
     *     the turn: the caller then runs outside the schedule, and its step is not counted
     */
    public boolean countStep() {
        Long task = currentTask();
        if (isInStopAllMode() || strategy.endedInDeadlock()) {
            bound.countAfterTheStop(null);
            return false;
        }
        return task != null && bound.countStep(task);
    }

    /** Whether the current task has to yield, because the execution has passed the bound of the events. */
    public boolean isBoundPassed() {
        return currentTask() != null && !isInStopAllMode() && bound.passed();
    }

    /**
     * Forwards an event to the scheduling strategy.
     *
     * <p>No-op while the scheduler is in "stop all" mode: the event does not count for the bound either,
     * since a thread that is being stopped must reach its last step for the next one to be stopped.
     * The same holds for main after a deadlock. The strategy is told of the writes ({@link
     * SchedulingStrategy#writtenAfterTheEnd}), because their values stay in memory.
     *
     * @param event the event to be forwarded
     * @throws HaltTaskException if the strategy requires the originating task to be halted
     */
    public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException {
        if (isInStopAllMode()) {
            LOGGER.debug("Event {} received while in stop all mode, ignoring.", event);
            bound.countAfterTheStop(event.getType());
            noteWriteAfterTheEnd(event);
            return;
        }
        if (strategy.endedInDeadlock()) {
            // Main is stopped last, outside this mode.
            LOGGER.debug("Event {} received after a deadlock, ignoring.", event);
            bound.countAfterTheStop(event.getType());
            noteWriteAfterTheEnd(event);
            return;
        }
        bound.count(event);
        RegionProfiler.count(RegionProfiler.Counter.RT_EVENTS);
        RegionProfiler.enter(RegionProfiler.Region.STRAT_EVENT);
        try {
            strategy.updateEvent(event);
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.STRAT_EVENT);
        }
    }

    /** Tells the strategy of a write that it does not get as an event, because the task or the execution has ended. */
    public void noteWriteAfterTheEnd(JmcRuntimeEvent event) {
        // An update of an atomic object reports a read with the test that says whether it
        // writes, and then stores without a write event.
        if (event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT
                || (event.getType() == JmcRuntimeEvent.Type.READ_EVENT
                        && event.getParam("updateWrites") != null)) {
            strategy.writtenAfterTheEnd(event);
        }
    }

    /**
     * Pauses the current task and runs a scheduling step on the calling thread.
     *
     * <p>The call does not wait for the task's turn: it returns the task's future, which is already
     * complete if the step chose the task itself. In "stop all" mode it does nothing and returns
     * {@code null}.
     *
     * @return a future that completes when the task is resumed
     * @throws TaskAlreadyPaused if the current task is already paused
     */
    public CompletableFuture<?> yield() throws TaskAlreadyPaused {
        if (!isInStopAllMode()) {
            CompletableFuture<?> future;
            Long yielding;
            synchronized (currentTaskLock) {
                yielding = currentTask;
                future = taskManager.pause(currentTask);
                currentTask = null;
            }
            LOGGER.debug("Running a scheduling step.");
            RegionProfiler.sitePause(yielding);
            runBody(yielding);
            return future;
        }
        return null;
    }

    /**
     * Runs a scheduling step on the calling thread without pausing the current task.
     *
     * <p>Clears the current task and runs the step, but does not create a pausing future for the
     * caller. Used when the caller must not block (e.g. {@code JmcRuntime.join}). Also runs in
     * "stop all" mode, where the step stops the next task.
     *
     * @throws LeftoverThreadExit if the calling thread is left over
     */
    public void yieldWithoutPausing() {
        Generation.exitIfLeftover();
        Long yielding;
        synchronized (currentTaskLock) {
            yielding = currentTask;
            currentTask = null;
        }
        LOGGER.debug("Running a scheduling step.");
        RegionProfiler.siteEnd(yielding);
        runBody(null);
    }

    /**
     * Pauses the task with the given ID and runs a scheduling step on the calling thread.
     *
     * <p>The call does not wait for the task's turn: it returns the task's future, which is already
     * complete if the step chose that task. In "stop all" mode it does nothing and returns {@code
     * null}.
     *
     * @param taskId the ID of the task to be paused
     * @return a future that completes when the task is resumed
     * @throws TaskAlreadyPaused if the task is already paused
     */
    public CompletableFuture<?> yield(Long taskId) throws TaskAlreadyPaused {
        if (!isInStopAllMode()) {
            CompletableFuture<?> future = taskManager.pause(taskId);
            synchronized (currentTaskLock) {
                currentTask = null;
            }
            LOGGER.debug("Running a scheduling step.");
            RegionProfiler.siteFirst(taskId);
            runBody(taskId);
            return future;
        }
        return null;
    }

    /**
     * Runs one scheduling step on the calling thread, after the checks in the order of the class
     * comment. No JMC lock is held by the caller here.
     *
     * @param paused the task of the calling thread if it is to park after the step, else {@code null}
     * @throws LeftoverThreadExit if the calling thread is left over from an earlier iteration or
     *     check, found under the lock or raised inside the step
     */
    private void runBody(Long paused) {
        if (bodyLock.isHeldByCurrentThread()) {
            LOGGER.error("Re-entrant scheduler call skipped.");
            RegionProfiler.stepSkipped(RegionProfiler.SKIP_REENTRY);
            return;
        }
        // An execution that has passed the bound is ended also by an interrupted thread.
        if (Thread.interrupted() && !bound.passed()) {
            LOGGER.error("Running a scheduling step was interrupted; the step is skipped.");
            RegionProfiler.stepSkipped(RegionProfiler.SKIP_INTERRUPT);
            return;
        }
        RegionProfiler.enter(RegionProfiler.Region.SCHED);
        try {
            bodyLock.lock();
            try {
                try {
                    Generation.exitIfLeftover();
                } catch (LeftoverThreadExit e) {
                    // One read of the generation decides both the skip count and the exit.
                    RegionProfiler.stepSkipped(RegionProfiler.SKIP_LEFTOVER);
                    throw e;
                }
                if (shutDown) {
                    RegionProfiler.stepSkipped(RegionProfiler.SKIP_SHUTDOWN);
                    return;
                }
                if (failed) {
                    RegionProfiler.stepSkipped(RegionProfiler.SKIP_FAILED);
                    String boundMessage = bound.end();
                    if (boundMessage != null) {
                        endForBound(boundMessage);
                    }
                    return;
                }
                body(paused);
            } finally {
                bodyLock.unlock();
            }
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.SCHED);
        }
    }

    /**
     * The scheduling step: either advances "stop all" mode, or asks the strategy for the next task
     * (up to {@link #schedulerTries} tries with a sleep of {@link #schedulerTrySleep} between them)
     * and applies the resulting choice. Called with the scheduler lock held. Catches every {@link
     * Throwable} other than {@link LeftoverThreadExit}, which sets {@link #failed}; a {@link
     * LeftoverThreadExit} leaves the step without setting it. An interrupt that arrives during a
     * sleep between tries does not shorten the tries; it is re-asserted when the step ends.
     *
     * <p>If the calling thread becomes left over during the step, the step ends by a {@link
     * LeftoverThreadExit} after the current try, and a task the strategy has chosen is not scheduled.
     *
     * @param paused as for {@link #runBody}
     */
    private void body(Long paused) {
        boolean interrupted = false;
        RegionProfiler.stepBegin();
        try {
            if (isInStopAllMode()) {
                doNextStop();
                RegionProfiler.decisionDone();
                return;
            }
            SchedulingChoice<?> nextTask = null;
            // Past the bound the execution ends below, whatever the strategy would choose. It is not
            // asked: a strategy that follows a schedule would report the step as a wrong one.
            for (int i = 0; i < schedulerTries && !bound.passed(); i++) {
                RegionProfiler.enter(RegionProfiler.Region.STRAT_NEXT);
                try {
                    nextTask = strategy.nextTask();
                } finally {
                    RegionProfiler.exit(RegionProfiler.Region.STRAT_NEXT);
                }
                if (nextTask != null) {
                    break;
                }
                if (!interrupted
                        && taskManager.allParked(paused)
                        && strategy.endsExecutionAtDeadlock()) {
                    deadlock = true;
                    break;
                }
                if (schedulerTrySleep > 0) {
                    RegionProfiler.enter(RegionProfiler.Region.SCHED_SLEEP);
                    try {
                        interrupted |= sleepTry();
                    } finally {
                        RegionProfiler.exit(RegionProfiler.Region.SCHED_SLEEP);
                    }
                }
                Generation.exitIfLeftover();
            }
            // The iteration may have ended while the strategy chose: its choice is then dropped.
            Generation.exitIfLeftover();
            String boundMessage = bound.end();
            if (boundMessage != null) {
                RegionProfiler.decided(1L);
                endForBound(boundMessage);
                RegionProfiler.decisionDone();
            } else if (nextTask != null) {
                if (nextTask.isBlockExecution()) {
                    // A block-execution choice is decided in doNextStop.
                    RegionProfiler.blockChoice();
                } else {
                    RegionProfiler.decided(nextTask.getTaskId());
                }
                scheduleTask(nextTask);
                RegionProfiler.decisionDone();
            } else if (deadlock) {
                RegionProfiler.blockChoice();
                startStopAllMode();
                RegionProfiler.decisionDone();
            } else {
                RegionProfiler.stepIdle();
                LOGGER.error("No task to schedule.");
            }
        } catch (LeftoverThreadExit e) {
            // Not a failure of the scheduler: the calling thread ends.
            RegionProfiler.stepThrew(true);
            throw e;
        } catch (Throwable t) {
            // The flag first: the log line below calls getMessage, which may be program code.
            failed = true;
            RegionProfiler.stepThrew(false);
            try {
                String boundMessage = bound.end();
                if (boundMessage != null) {
                    endForBound(boundMessage);
                }
                LOGGER.error("Scheduler threw an exception: {}: {}", t.getClass().getName(),
                        t.getMessage());
            } catch (Throwable ignored) {
                // nothing may leave the step
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Ends the execution for its number of events: only main is resumed, by a halt. The other tasks
     * stay parked, and their threads are left over after the reset.
     */
    private void endForBound(String message) {
        setCurrentTask(1L);
        taskManager.error(1L, HaltExecutionException.error(message));
    }

    /**
     * Sleeps one try's sleep. An interrupt does not shorten it: the rest of the try is slept.
     *
     * @return whether an interrupt arrived during the sleep
     */
    private boolean sleepTry() {
        long sleepNanos = schedulerTrySleep > Long.MAX_VALUE / 1_000_000L
                ? Long.MAX_VALUE / 2 : schedulerTrySleep * 1_000_000L;
        long end = nanoClock.getAsLong() + sleepNanos;
        boolean interrupted = false;
        long millis = schedulerTrySleep;
        while (true) {
            try {
                sleeper.sleep(millis);
                return interrupted;
            } catch (InterruptedException e) {
                interrupted = true;
                long rest = end - nanoClock.getAsLong();
                if (rest <= 0) {
                    return true;
                }
                millis = (rest + 999_999L) / 1_000_000L;
            }
        }
    }

    /**
     * Returns the time {@link #shutdown(JmcModelCheckerReport)} waits for the scheduler lock:
     * twice the longest retry wait of one step plus one second.
     *
     * @return the bound, in milliseconds
     */
    long boundMillis() {
        long tries = Math.max(0, schedulerTries);
        long sleep = Math.max(0, schedulerTrySleep);
        long wait;
        try {
            wait = Math.multiplyExact(Math.multiplyExact(tries, sleep), 2L);
        } catch (ArithmeticException e) {
            wait = Long.MAX_VALUE - SHUTDOWN_SLACK_MILLIS;
        }
        return Math.min(wait, Long.MAX_VALUE - SHUTDOWN_SLACK_MILLIS) + SHUTDOWN_SLACK_MILLIS;
    }

    /**
     * Waits until the scheduling step in progress, if there is one, has ended, for at most the
     * given time. Called at the end of an iteration, after the {@link Generation} has moved on and
     * before the strategy is reset. A thread of the ended iteration that comes to its step later is
     * left over and runs none, so if the wait does not run out, no step that a thread of the ended
     * iteration asked for uses the strategy or the task manager from then on.
     *
     * <p>Two cases are not covered. A thread that carries no generation is never left over: its
     * step is neither skipped nor ended early, whether it asked for the step before or after the
     * generation moved. In a check the only such thread is the one that ends the iteration, and it
     * asks for its next step after the reset. If the calling thread itself runs a step (a strategy
     * that ends the iteration from {@code nextTask}), the method returns {@code true} at once,
     * since the thread cannot wait for itself. No strategy of JMC does that.
     *
     * <p>The wait is bounded because a step may be unable to end: a strategy may call program code
     * that parks. If a step of a thread that carries a generation outlasts the wait, it asks the
     * strategy at most once more and schedules a task only if its last look at the generation came
     * before the move. So with a limit of 0, or if the step is delayed for the whole limit after
     * that look, it can still use the strategy or schedule a task during or after the reset. An
     * interrupt of the calling thread neither shortens nor extends the wait; the thread's interrupt
     * flag is set when the method returns.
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
                    locked = bodyLock.tryLock();
                } else {
                    try {
                        locked = bodyLock.tryLock(left, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                        continue;
                    }
                }
                if (locked) {
                    bodyLock.unlock();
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
            if (deadlock) {
                stopAllMode = false;
                deadlock = false;
            }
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
     * <p>Waits for the scheduler lock for at most {@link #boundMillis()}, sets the shut-down flag
     * (so that no later scheduling step runs), releases the lock, and then tears down the strategy
     * (never under the lock). If the lock is not acquired in time, the flag is set without it and
     * the step in flight may still finish. If the calling thread is interrupted before or while it
     * waits, the flag is set, the strategy is torn down, and the interrupt is left cleared.
     *
     * @param report the model checker report, forwarded to the strategy teardown
     */
    public void shutdown(JmcModelCheckerReport report) {
        boolean held = false;
        long start = nanoClock.getAsLong();
        try {
            held = bodyLock.tryLock(boundMillis(), TimeUnit.MILLISECONDS);
            if (!held) {
                LOGGER.warn(
                        "Scheduler shut-down: lock not acquired in {} ms; tearing down without it.",
                        boundMillis());
            }
        } catch (InterruptedException e) {
            LOGGER.error("Shutting down the scheduler was interrupted: {}", e.getMessage());
        }
        try {
            long waitedMillis = (nanoClock.getAsLong() - start) / 1_000_000L;
            if (waitedMillis > SHUTDOWN_WAIT_LOG_MILLIS) {
                LOGGER.info("Scheduler shut-down waited {} ms for a scheduling step.", waitedMillis);
            }
            shutDown = true;
        } finally {
            if (held) {
                bodyLock.unlock();
            }
        }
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

    /** Whether the execution under way ends because of a deadlock. */
    public boolean endsForDeadlock() {
        return deadlock;
    }

    /**
     * Returns whether a scheduling step has failed: it has thrown something other than a {@link
     * LeftoverThreadExit}, which only ends a thread of an earlier iteration. Later steps are then
     * skipped, and the flag is never cleared.
     *
     * @return the failure flag
     */
    public boolean isFailed() {
        return failed;
    }

    /**
     * Returns the scheduler lock (for tests).
     *
     * @return the lock
     */
    ReentrantLock bodyLock() {
        return bodyLock;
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
