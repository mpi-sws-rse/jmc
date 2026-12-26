package org.mpi_sws.jmc.runtime;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilder;
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilderFactory;
import org.apache.logging.log4j.core.config.builder.impl.BuiltConfiguration;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.scheduling.Scheduler;
import org.mpi_sws.jmc.strategies.JmcReplayUnsupported;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackExecutors;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;

/**
 * The Runtime environment complete with a scheduler and configuration options used by the model
 * checker.
 *
 * <p>Calls to the runtime are made by the instrumented byte code. These calls are used to record
 * events occurring during the execution of tasks or allow for scheduling changes. For example, the
 * runtime can be used to record thread creation and deletion.
 *
 * <p>The runtime is a static class that stores minimal states and delegates calls to the {@link
 * Scheduler} which retains all the state.
 */
public class JmcRuntime {

    /** Logger used to trace runtime setup, task switching, and event handling. */
    private static final Logger LOGGER = LogManager.getLogger(JmcRuntime.class);

    static {
        Generation.init();
        StartedThreads.init();
    }

    /**
     * Owns all per-task state (state machine and pausing futures).
     *
     * <p>Created once and reused across iterations; reset by {@link #resetIteration(int)} and {@link
     * #tearDown(JmcModelCheckerReport)}.
     */
    private static final TaskManager taskManager = new TaskManager();

    /**
     * The scheduler that owns the configured {@link SchedulingStrategy} and runs its scheduling
     * steps on the threads that call it.
     *
     * <p>Instantiated in {@link #setup(JmcRuntimeConfiguration)} or {@link
     * #setupReplay(JmcRuntimeConfiguration)} and shut down in {@link
     * #tearDown(JmcModelCheckerReport)}.
     */
    private static volatile Scheduler scheduler;

    /**
     * The active runtime configuration.
     *
     * <p>Set during setup and read by {@link #initIteration(int, JmcModelCheckerReport)} to configure
     * the scheduler and the strategy.
     */
    private static JmcRuntimeConfiguration config;

    /**
     * Sets up the runtime with the given configuration.
     *
     * @param config the configuration (instance of {@link JmcRuntimeConfiguration})
     */
    public static void setup(JmcRuntimeConfiguration config) {
        LOGGER.debug("Setting up!");
        Generation.takeExpiredWaits();
        JmcRuntime.config = config;
        scheduler =
                new Scheduler(
                        config.getStrategy(),
                        config.getSchedulerTries(),
                        config.getSchedulerTrySleepTimeNanos());
        scheduler.setMaxEvents(config.getMaxEvents());
        scheduler.start();
    }

    /**
     * Sets up the runtime to replay a previously recorded schedule.
     *
     * <p>The configured strategy must implement {@link ReplayableSchedulingStrategy}; otherwise a
     * {@link JmcReplayUnsupported} exception is thrown. The recorded trace is loaded via {@link
     * ReplayableSchedulingStrategy#replayRecordedTrace()} before the scheduler is created and
     * started.
     *
     * @param config the configuration (instance of {@link JmcRuntimeConfiguration})
     * @throws JmcCheckerException if the strategy does not support replay
     */
    public static void setupReplay(JmcRuntimeConfiguration config) throws JmcCheckerException {
        LOGGER.debug("Setting up for replay!");
        Generation.takeExpiredWaits();
        JmcRuntime.config = config;
        SchedulingStrategy strategy = config.getStrategy();
        if (!(strategy instanceof ReplayableSchedulingStrategy)) {
            LOGGER.error(
                    "The provided strategy is not replayable. Please use a replayable strategy.");
            throw new JmcReplayUnsupported();
        }
        ((ReplayableSchedulingStrategy) strategy).replayRecordedTrace();
        scheduler =
                new Scheduler(
                        strategy,
                        config.getSchedulerTries(),
                        config.getSchedulerTrySleepTimeNanos());
        scheduler.setMaxEvents(config.getMaxEvents());
        scheduler.start();
    }

    /**
     * Tears down the runtime by clearing the task manager and shutting down the scheduler.
     *
     * <p>Called once after all iterations are complete. Moves the {@link Generation} on first, so that
     * every thread still running or parked for this check is left over before any of them is
     * released. It waits for event deliveries in progress, as the iteration reset does; the
     * scheduler's shut-down waits for a scheduling step in progress, with a limit of its own.
     *
     * <p>Last, it waits until the released threads have ended, so that no code of the program, such as
     * a {@code finally} block, runs after the check: at most 1 s for all of them together, or the
     * number of milliseconds in the system property {@code jmc.teardown.threadWaitMillis}. If the time
     * runs out, a warning names the threads and the check ends without them; a result that is reported
     * after the check, such as that of a split worker, is then late by that time. Threads that do not end
     * with their task, such as workers of a pool, are not waited for. No lock is held during the wait.
     *
     * @param report the report passed to the strategy teardown via the scheduler
     */
    public static void tearDown(JmcModelCheckerReport report) {
        Generation.advance();
        LOGGER.debug("Tearing down!");
        taskManager.reset();
        Generation.awaitDeliveries();
        long expired = Generation.takeExpiredWaits();
        if (expired > 0) {
            LOGGER.warn(
                    "{} time(s) in this run the end of an iteration or of the run did not wait"
                            + " out an event delivery in progress (limit {} ms, system property"
                            + " {}): the strategy may have received an event of an iteration"
                            + " after that iteration's reset",
                    expired,
                    Generation.deliveryWaitMillis(),
                    Generation.DELIVERY_WAIT_PROPERTY);
        }
        long expiredSteps = scheduler.expiredStepWaits();
        if (expiredSteps > 0) {
            LOGGER.warn(
                    "{} time(s) in this run the end of an iteration did not wait out a scheduling"
                            + " step in progress (limit {} ms, system property {}): the step may"
                            + " have used the strategy during or after that iteration's reset",
                    expiredSteps,
                    Generation.deliveryWaitMillis(),
                    Generation.DELIVERY_WAIT_PROPERTY);
        }
        try {
            scheduler.shutdown(report);
        } finally {
            awaitStartedThreads();
        }
    }

    /** Waits for the threads that the tear-down has released, and warns if some have not ended. */
    private static void awaitStartedThreads() {
        List<Thread> running = StartedThreads.awaitEnd();
        if (!running.isEmpty()) {
            LOGGER.warn(
                    "{} thread(s) of the program still run after the check (limit {} ms, system"
                            + " property {}): {}",
                    running.size(),
                    StartedThreads.waitMillis(),
                    StartedThreads.WAIT_PROPERTY,
                    running.stream().map(Thread::getName).toList());
        }
    }

    /**
     * Reconfigures log4j to write runtime logs to a per-iteration file.
     *
     * <p>The file is named {@code jmc-runtime-<iteration>.log} under the configured report path.
     * Only invoked from {@link #initIteration(int, JmcModelCheckerReport)} when debug logging is
     * enabled.
     *
     * @param iteration the iteration number, used in the log file name
     */
    private static void updateLoggerFile(int iteration) {
        String fileName = config.getReportPath() + "/jmc-runtime-" + iteration + ".log";
        ConfigurationBuilder<BuiltConfiguration> builder =
                ConfigurationBuilderFactory.newConfigurationBuilder();
        Configuration configuration =
                builder.add(
                                builder.newAppender("FILE", "File")
                                        .addAttribute("fileName", fileName)
                                        .addAttribute("append", false)
                                        .add(
                                                builder.newLayout("PatternLayout")
                                                        .addAttribute(
                                                                "pattern",
                                                                "%d [%t] %5p %c{1.} - %m%n")))
                        .add(builder.newRootLogger(Level.DEBUG).add(builder.newAppenderRef("FILE")))
                        .build(false);
        Configurator.reconfigure(configuration);
    }

    /**
     * Initializes the runtime for a given iteration and starts the main task.
     *
     * <p>When debug logging is enabled, redirects logs to a per-iteration file. Initializes the
     * strategy for the iteration, creates the main task (marking it {@link
     * TaskManager.TaskState#BLOCKED}), binds the scheduler to the task manager, emits the {@link
     * JmcRuntimeEvent.Type#START_EVENT} for the main task, and yields control to the scheduler. From
     * the second iteration onward, re-invokes the static initializers of instrumented classes.
     *
     * @param iteration the iteration number
     * @param report the model checker report, forwarded to the strategy via the scheduler
     */
    public static void initIteration(int iteration, JmcModelCheckerReport report) {
        RegionProfiler.iterationBegin();
        RegionProfiler.enter(RegionProfiler.Region.RESET_INIT);
        try {
            if (config.getDebug()) {
                updateLoggerFile(iteration);
            }
            LOGGER.debug("Initializing iteration");
            scheduler.initIteration(iteration, report);
            Long mainThreadId = taskManager.addNextTask();
            RegionProfiler.count(RegionProfiler.Counter.TASKS);
            taskManager.markStatus(mainThreadId, TaskManager.TaskState.BLOCKED);

            scheduler.init(taskManager, mainThreadId);
            try {
                scheduler.updateEvent(
                        new JmcRuntimeEvent.Builder()
                                .type(JmcRuntimeEvent.Type.START_EVENT)
                                .taskId(mainThreadId)
                                .param("startedBy", 1L)
                                .build());
            } catch (HaltTaskException ignored) {
                LOGGER.error("Failed to start main thread.");
            }
            JmcRuntime.yield();
            if (iteration != 0) {
                RegionProfiler.enter(RegionProfiler.Region.RESET_STATICS);
                try {
                    JmcRuntimeUtils.invokeStaticInitializedClasses(iteration);
                } finally {
                    RegionProfiler.exit(RegionProfiler.Region.RESET_STATICS);
                }
            }
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.RESET_INIT);
        }
        RegionProfiler.firstStartOpen();
    }

    /**
     * Resets the runtime at the end of an iteration.
     *
     * <p>Moves the {@link Generation} on first, so that every thread still running or parked for this
     * iteration is left over before any of them is released. Then waits, for a bounded time, for the
     * deliveries of events that are in progress and, for up to the same time again, for a scheduling
     * step that is in progress. Then resets the strategy, clears the task manager, and clears the
     * synchronized-method/-block lock store so the next iteration starts from a clean state.
     *
     * @param iteration the iteration number being reset
     */
    public static void resetIteration(int iteration) {
        RegionProfiler.enter(RegionProfiler.Region.RESET_ADVANCE);
        try {
            Generation.advance();
            Generation.awaitDeliveries();
            scheduler.awaitStep(Generation.deliveryWaitMillis());
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.RESET_ADVANCE);
        }
        RegionProfiler.enter(RegionProfiler.Region.RESET_STRATEGY);
        try {
            scheduler.resetIteration(iteration);
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.RESET_STRATEGY);
        }
        RegionProfiler.enter(RegionProfiler.Region.RESET_TASKS);
        try {
            RegionProfiler.startsAtReset();
            taskManager.reset();
            StartedThreads.dropEnded();
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.RESET_TASKS);
        }
        RegionProfiler.enter(RegionProfiler.Region.RESET_SYNC);
        try {
            JmcRuntimeUtils.clearSyncLocks();
        } finally {
            RegionProfiler.exit(RegionProfiler.Region.RESET_SYNC);
        }
    }

    /**
     * What to report if the current execution, or the last one after the end of a check, was ended
     * for its number of events.
     *
     * @return the text, or {@code null} if it was not
     */
    public static String boundMessage() {
        return scheduler == null ? null : scheduler.boundMessage();
    }

    /**
     * Whether a scheduling step of the current check has failed, see {@link Scheduler#isFailed()}. A
     * strategy that waits for the scheduler uses it to tell a lost scheduler from a slow one. Any
     * thread may ask.
     *
     * @return whether a step has failed; it stays so for the later executions of the check, and after
     *     its end until {@link #setup} or {@link #setupReplay} makes a new scheduler. {@code false}
     *     before the first check
     */
    public static boolean schedulerFailed() {
        Scheduler current = scheduler;
        return current != null && current.isFailed();
    }

    /** Counts an execution that has run to its end, but has passed the bound, as ended for it. */
    public static void checkBound() {
        scheduler.checkBound();
    }

    /**
     * Records the current schedule via the scheduler.
     *
     * <p>Effective only when the configured strategy is replayable; used to persist a buggy
     * schedule for later replay.
     */
    public static void recordTrace() {
        scheduler.recordTrace();
    }

    /**
     * Pauses the current task that invokes this method and yields control to the scheduler. The
     * call returns only when the task that invoked this method is resumed.
     *
     * @param <T> the type of the value delivered when the task is resumed
     * @return the value the scheduler attached when resuming the task (used for reactive events such
     *     as a strategy-provided random value or a symbolic result); may be {@code null}
     */
    public static <T> T yield() {
        Long currentTask = scheduler.currentTask();
        try {
            LOGGER.debug("Yielding task {}", currentTask);
            scheduler.yield();
        } catch (TaskAlreadyPaused e) {
            LOGGER.error("Yielding an already paused task.");
            throw HaltExecutionException.error("Yielding an already paused task.");
        }
        return wait(currentTask);
    }

    /**
     * Pauses the task with the given ID and yields the control to the scheduler. The call returns
     * only when the task with the given ID is resumed.
     *
     * <p>Use with Caution! It is meant to be called when a new concurrent task starts and yields
     * with the new task id. Should not be used otherwise.
     *
     * @param taskId the ID of the task to be paused
     */
    public static void yield(Long taskId) throws HaltTaskException, HaltExecutionException {
        RegionProfiler.threadStart();
        try {
            LOGGER.debug("Yielding task explicitly {}", taskId);
            scheduler.yield(taskId);
        } catch (TaskAlreadyPaused e) {
            LOGGER.error("Yielding an already paused task.");
            throw HaltExecutionException.error("Yielding an already paused task.");
        }
        wait(taskId);
    }

    /**
     * Pauses the task.
     *
     * @param taskId the ID of the task to be paused
     */
    public static void pause(Long taskId) {
        RegionProfiler.startupUntilResume();
        try {
            taskManager.pause(taskId);
        } catch (TaskAlreadyPaused e) {
            LOGGER.error("Current thread is already paused.");
            throw HaltExecutionException.error("Current thread is already paused.");
        }
    }

    /**
     * Blocks until the task with the given ID is resumed and returns the delivered value.
     *
     * <p>Delegates to {@link TaskManager#wait(Long)}. If re-execution of the iteration is requested,
     * a {@link HaltExecutionException#reexecutionNeeded()} is propagated; any other failure is
     * rethrown as a {@link HaltExecutionException} error.
     *
     * @param <T> the type of the value delivered when the task is resumed
     * @param taskId the ID of the task to wait on
     * @return the value delivered when the task is resumed; may be {@code null}
     */
    public static <T> T wait(Long taskId) {
        try {
            return taskManager.wait(taskId);
        } catch (HaltExecutionException e) {
            if (e.isReexecutionNeeded()) {
                LOGGER.debug("Re-execution needed, throwing HaltExecutionException");
                throw HaltExecutionException.reexecutionNeeded();
            } else {
                LOGGER.error("Failed to wait for task: {}", taskId);
                Throwable cause = e.getCause();
                throw HaltExecutionException.error(cause.getMessage());
            }
        } catch (ExecutionException | InterruptedException e) {
            LOGGER.error("Failed to wait for task: {}", taskId);
            Throwable cause = e.getCause();
            throw HaltExecutionException.error(cause.getMessage());
        }
    }

    /**
     * Updates the TaskManager to terminate the task with the given ID and yields control to the
     * scheduler to schedule other tasks.
     *
     * @param taskId the ID of the task to be terminated
     */
    public static void join(Long taskId) {
        LOGGER.debug("Joining task {}", taskId);
        //try {
        taskManager.terminate(taskId);
        //scheduler.yield();
        scheduler.yieldWithoutPausing();
        RegionProfiler.threadDone();
        /*} catch (TaskAlreadyPaused e) {
            LOGGER.error("Joining an already paused task.");
            throw HaltExecutionException.error("Joining an already paused task.");
        }*/
    }

    /**
     * The strategy of the current run, which a process thread may consult (e.g. whether a failed assertion of a
     * process is summarised).
     *
     * @return the strategy, or {@code null} before the runtime is set up
     */
    public static org.mpi_sws.jmc.strategies.SchedulingStrategy strategy() {
        return scheduler == null ? null : scheduler.getStrategy();
    }

    /**
     * Returns the current task id.
     *
     * @return the current task id
     */
    public static Long currentTask() {
        Generation.exitIfLeftover();
        Long currentTask = scheduler.currentTask();
        if (currentTask == null) {
            LOGGER.error("No current task.");
            throw HaltExecutionException.error("No current task.");
        }
        return currentTask;
    }

    /**
     * Adds a new event to the scheduler which is passed to the strategy.
     *
     * <p>The leftover check and the call of the strategy are one delivery (see {@link
     * Generation#beginDelivery()}): the iteration reset and the tear-down wait for it before they
     * reset or tear down the strategy, for a bounded time ({@link Generation#awaitDeliveries()}).
     * Unless that wait runs out, or the reset is called from inside a delivery, the strategy
     * gets no event of a thread that carries an iteration's generation during or after its reset
     * for that iteration.
     *
     * @param event to be added
     */
    public static void updateEvent(JmcRuntimeEvent event) throws HaltTaskException {
        RegionProfiler.runtimeEntry();
        Generation.beginDelivery();
        try {
            StartedThreads.note(event);
            deliver(event);
        } finally {
            Generation.endDelivery();
        }
    }

    /**
     * Hands the event to the scheduler and so to the strategy. The caller has begun a delivery
     * ({@link Generation#beginDelivery()}) and ends it when this method returns or throws.
     */
    private static void deliver(JmcRuntimeEvent event) throws HaltTaskException {
        LOGGER.debug("Updating event: {}", event);
        try {
            scheduler.updateEvent(event);
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to update event: {}", event);
            taskManager.terminate(event.getTaskId());
            throw e;
        } catch (HaltExecutionException e) {
            if (e.isReexecutionNeeded()) {
                throw HaltExecutionException.reexecutionNeeded();
            }
            throw e;
        } catch (Exception e) {
            LOGGER.error("Failed to update event: {}", event, e);
            throw HaltExecutionException.error(e.getMessage(), e);
        }
    }

    /**
     * Terminates the task with the given ID.
     *
     * @param taskId the ID of the task to be terminated
     */
    public static void terminate(Long taskId) {
        LOGGER.debug("Terminating task {}", taskId);
        taskManager.terminate(taskId);
    }

    /**
     * Adds a new event to the runtime and yields the control to the scheduler.
     *
     * @param event the new event
     */
    public static <T> T updateEventAndYield(JmcRuntimeEvent event) throws HaltTaskException {
        updateEvent(event);
        T value = JmcRuntime.yield();
        if (RegionProfiler.ON && event.getType() == JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT) {
            // The caller now waits for the joined thread's OS thread to end.
            RegionProfiler.teardownUntilEntry();
        }
        return value;
    }

    /**
     * Adds a new task to the runtime and creates a future for that task.
     *
     * @return the ID of the new task
     */
    public static Long addNewTask() {
        Long newTaskId = taskManager.addNextTask();
        RegionProfiler.count(RegionProfiler.Counter.TASKS);
        RegionProfiler.firstStartClose();
        LOGGER.debug("Adding new task {}", newTaskId);
        return newTaskId;
    }

    /**
     * Internal testing support, not part of JMC's user API: the task manager of the runtime. No
     * production code reads it.
     *
     * @return the task manager
     */
    static TaskManager taskManagerForTest() {
        return taskManager;
    }
}
