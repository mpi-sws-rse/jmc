package org.mpi_sws.jmc.runtime;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilder;
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilderFactory;
import org.apache.logging.log4j.core.config.builder.impl.BuiltConfiguration;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.scheduling.Scheduler;
import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.JmcReplayUnsupported;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackExecutors;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Predicate;
import java.util.stream.Stream;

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

    /** Why the running check, or the last one, is incomplete. */
    private static final Set<String> INCOMPLETE = new ConcurrentSkipListSet<>();

    /**
     * Notes that the check has not explored every execution, although its strategy would do so. It then
     * ends as incomplete with this reason, and not as completed, unless it finds a failure.
     *
     * @param reason what the check has not seen
     */
    static void noteIncomplete(String reason) {
        INCOMPLETE.add(reason);
    }

    /** The classes that the running check, or the last one, has named as not tracked. */
    private static final Set<String> NOT_TRACKED = new ConcurrentSkipListSet<>();

    /**
     * Notes that code of a class with a finalizer runs. The agent puts the call there, since it leaves such a
     * class as it is: an access to a field or a lock in it is no event. This is a limit of the result; a check
     * whose strategy claims to explore every execution, such as {@code trust}, is also incomplete.
     *
     * <p>The thread of the JVM that runs the finalizers notes nothing: it can have an object of an earlier check.
     *
     * @param type the name of the class
     */
    public static void noteClassWithFinalizer(String type) {
        noteNotTracked(type, "the code of the class " + type + " is not tracked, because it has a finalizer");
    }

    /**
     * Notes that the code of an enum uses a field of an object that is no constant of an enum. The agent puts the call
     * there, since it leaves an enum as it is: the access is no event. The consequences are those of {@link
     * #noteClassWithFinalizer}.
     *
     * @param type the name of the enum
     */
    public static void noteEnumUsesFields(String type) {
        noteNotTracked(
                type,
                "the code of the enum " + type + " reads or writes fields of other classes, which JMC does not see");
    }

    private static void noteNotTracked(String type, String limit) {
        if (NOT_TRACKED.contains(type)
                || !JmcRefusal.inACheck()
                || Generation.isLeftover()
                || Thread.currentThread().getClass().getName().equals("java.lang.ref.Finalizer$FinalizerThread")) {
            return;
        }
        CheckLimits.note(limit);
        JmcArrays.noteIfNeeded(limit);
        if (CheckLimits.noted().contains(limit)) {
            // Not if the execution of this thread has ended meanwhile: the next one has to note it.
            NOT_TRACKED.add(type);
        }
    }

    /** The reason if main has ended the check itself. */
    public static final String ENDED_BY_THE_PROGRAM = "the program ended the check with HaltCheckerException";

    /** Notes that main has ended the check itself: the check ends as incomplete, and says so. */
    public static void noteEndedByTheProgram() {
        noteIncomplete(ENDED_BY_THE_PROGRAM);
    }

    /**
     * Notes that the bound on iterations has ended the check before its strategy had explored every execution.
     *
     * @param iterations the bound
     */
    public static void noteEndedByTheBound(int iterations) {
        noteIncomplete(
                "the bound of "
                        + iterations
                        + (iterations == 1 ? " iteration" : " iterations")
                        + " ended the exploration");
    }

    /**
     * Notes that a limit of the strategy itself (its time limit or a bound of its search, say) has ended the
     * exploration before every execution was explored, or has cut a part of it while the rest goes on. The
     * strategy calls this before it ends the check: the
     * report takes the reasons when the check ends, which is before the strategy is torn down.
     *
     * @param limit what ended the exploration, as the report is to say it
     */
    public static void noteEndedByALimit(String limit) {
        noteIncomplete(limit);
    }

    /**
     * Why the check has not explored every execution, although its strategy would do so.
     *
     * @return the reasons, or {@code null} if there is none
     */
    public static String incomplete() {
        return INCOMPLETE.isEmpty() ? null : String.join("; ", INCOMPLETE);
    }

    /** Whether an execution of a check is under way, or about to begin. */
    private static volatile boolean running;

    /** What {@link #currentTask()} returns outside a check. Main of an execution has the ID 1. */
    private static final Long NO_TASK = 0L;

    /** The events of code outside a check that need no scheduler: that code runs as plain Java. */
    private static final Set<JmcRuntimeEvent.Type> PLAIN_OUTSIDE =
            EnumSet.of(
                    JmcRuntimeEvent.Type.READ_EVENT,
                    JmcRuntimeEvent.Type.WRITE_EVENT,
                    JmcRuntimeEvent.Type.REACTIVE_EVENT_RANDOM_VALUE,
                    JmcRuntimeEvent.Type.EXECUTOR_SHUTDOWN_EVENT,
                    JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT,
                    JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT);

    /**
     * Whether the calling thread runs instrumented code while no execution is under way: before the
     * first check, after a check, or between two executions. Such code runs as plain Java. What needs
     * a scheduler is refused by {@link #refuseOutside}.
     *
     * <p>Code that JMC refuses in a check, but that has to come to its end, runs in the same way: on a
     * thread that JMC does not control, and in the work that a task takes over from such threads.
     *
     * @return {@code false} for a task in an execution
     * @throws LeftoverThreadExit if the calling thread is left over from an execution
     */
    public static boolean isOutside() {
        return isUncontrolled() || isBetweenExecutions();
    }

    /**
     * {@link #isOutside} for a caller that has just found that it is not refused. It does not ask that again:
     * another thread can be refused in between, and the answer would change.
     *
     * @return {@code true} if no execution is under way
     */
    public static boolean isBetweenExecutions() {
        if (running) {
            return false;
        }
        Generation.exitIfLeftover();
        return true;
    }

    /**
     * Whether the calling thread runs code that JMC has refused and that goes on as plain Java while the
     * check runs: a thread that JMC does not control, or a task in the work that it takes over from one.
     *
     * @return {@code false} if no check is running
     */
    public static boolean isUncontrolled() {
        return JmcRefusal.isUnknownThread() || running && JmcRefusal.helpsAfterARefusal();
    }

    /**
     * As {@link #isUncontrolled}, but refuses divided work here if nothing has been refused before.
     *
     * @return {@code true} if the calling thread goes on as plain Java
     * @throws JmcUnsupportedFeatureException if it is refused and cannot go on
     */
    public static boolean refusesCaller() {
        return JmcRefusal.isUnknownThread() || running && JmcRefusal.refuseDividedWork(true);
    }

    /**
     * Refuses an operation outside a check; does nothing in an execution.
     *
     * @param operation the operation, for the message
     * @throws JmcUnsupportedFeatureException if no execution is under way
     */
    public static void refuseOutside(String operation) {
        if (isOutside()) {
            throw new JmcUnsupportedFeatureException(
                    "not supported outside a check: " + operation + " in instrumented code");
        }
    }

    /**
     * Ends the time outside a check: what the code before it has left in the runtime does not belong
     * to the first execution.
     *
     * @throws JmcUnsupportedFeatureException if a thread holds a lock or a monitor
     */
    private static void leaveOutside() {
        synchronized (JmcReentrantLock.OUTSIDE) {
            Thread holder = JmcReentrantLock.holderOutside();
            if (holder != null) {
                throw new JmcUnsupportedFeatureException(
                        "not supported: a check that starts while a thread holds a lock or a monitor"
                                + " that instrumented code has taken before the check; the thread is "
                                + holder.getName());
            }
            Generation.advance();
            JmcRuntimeUtils.clearSyncLocks();
        }
    }

    /**
     * Sets up the runtime with the given configuration.
     *
     * @param config the configuration (instance of {@link JmcRuntimeConfiguration})
     * @throws JmcUnsupportedFeatureException if a thread holds a lock that it has taken before
     */
    public static void setup(JmcRuntimeConfiguration config) {
        LOGGER.debug("Setting up!");
        leaveOutside();
        Generation.takeExpiredWaits();
        forgetTaskFailures();
        JmcRuntime.config = config;
        INCOMPLETE.clear();
        NOT_TRACKED.clear();
        JmcArrays.begin(config.getStrategy());
        scheduler =
                new Scheduler(
                        config.getStrategy(),
                        config.getSchedulerTries(),
                        config.getSchedulerTrySleepTimeNanos());
        scheduler.setMaxEvents(config.getMaxEvents());
        scheduler.start();
        running = true;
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
        leaveOutside();
        Generation.takeExpiredWaits();
        forgetTaskFailures();
        JmcRuntime.config = config;
        INCOMPLETE.clear();
        NOT_TRACKED.clear();
        JmcArrays.begin(config.getStrategy());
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
        running = true;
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
        forgetTaskFailures();
        LOGGER.debug("Tearing down!");
        try {
            taskManager.reset();
            Generation.awaitDeliveries();
        } finally {
            running = false;
        }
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
            JmcArrays.end();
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
     * Counts that the calling thread is told to end because its execution is over; it can catch this and go on.
     * For the errors that do not say it with a {@link LeftoverThreadExit}, which counts itself.
     */
    public static void noteToldToEnd() {
        StartedThreads.noteExit();
    }

    /**
     * Initializes the runtime for a given iteration and starts the main task.
     *
     * <p>When debug logging is enabled, redirects logs to a per-iteration file. Initializes the
     * strategy for the iteration, waits until the threads of the execution before have ended, or refuses the check
     * if one does not ({@link StartedThreads#awaitEndBeforeNext()}), creates the main task (marking it {@link
     * TaskManager.TaskState#BLOCKED}), binds the scheduler to the task manager, emits the {@link
     * JmcRuntimeEvent.Type#START_EVENT} for the main task, and yields control to the scheduler. Then
     * re-invokes the static initializers of the instrumented classes that the JVM has initialized
     * so far, in this check or an earlier one.
     *
     * @param iteration the iteration number
     * @param report the model checker report, forwarded to the strategy via the scheduler
     */
    public static void initIteration(int iteration, JmcModelCheckerReport report) {
        running = true;
        RegionProfiler.iterationBegin();
        RegionProfiler.enter(RegionProfiler.Region.RESET_INIT);
        try {
            if (config.getDebug()) {
                updateLoggerFile(iteration);
            }
            LOGGER.debug("Initializing iteration");
            scheduler.initIteration(iteration, report);
            // After the strategy, which can end the check here: then no execution follows.
            String runs = StartedThreads.awaitEndBeforeNext();
            if (runs != null) {
                // A failure that the strategy holds, waiting for more executions, comes first.
                if (strategy() instanceof ExecutionReportingStrategy reporting) {
                    reporting.reportLastIteration();
                }
                // What it still writes would be seen by the next execution.
                JmcRefusal.record(runs);
                JmcRefusal.throwIfRefused();
            }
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
            // In the first iteration too: an earlier check in this JVM can have initialized classes,
            // and all iterations have to begin with the same steps.
            RegionProfiler.enter(RegionProfiler.Region.RESET_STATICS);
            try {
                initializersRunAgain = true;
                try {
                    JmcRuntimeUtils.invokeStaticInitializedClasses(iteration);
                } finally {
                    initializersRunAgain = false;
                    noteHeldBack();
                }
            } finally {
                RegionProfiler.exit(RegionProfiler.Region.RESET_STATICS);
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
            forgetTaskFailures();
            Generation.awaitDeliveries();
            scheduler.awaitStep(Generation.deliveryWaitMillis());
        } finally {
            running = false;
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
     * What a task did or met that fails the check: an {@link Error} that the body of a task other than
     * main, or a direct call of a run method, did not catch, an operation that the strategy refused, or
     * an error of the strategy while it handled an event of the task, main included.
     *
     * @param taskId the task whose body threw or whose event failed; {@code null} for a call of JMC while no
     *     task had the turn
     * @param error what was thrown; for a refused operation the {@link
     *     JmcUnsupportedEventException} itself, not the halt that carried it
     * @param text the text of {@code error} ({@link #textOf})
     */
    public record TaskFailure(Long taskId, Throwable error, String text) {
        /** What failed, as the start of a sentence. */
        public String who() {
            return taskId == null ? "A call of JMC where no task runs, such as in the guard of a receive," : "Task " + taskId;
        }
    }

    /** Stands in {@link #TASK_FAILURES} for an iteration whose record was read without one. */
    private static final TaskFailure NO_FAILURE = new TaskFailure(0L, null, "");

    /**
     * The first failure of a task per generation. A thread writes under the generation of its
     * own work only, so a thread left over from an earlier iteration cannot write into the
     * current one; the checker reads, and thereby closes, the entry of the current generation.
     */
    private static final ConcurrentHashMap<Long, TaskFailure> TASK_FAILURES =
            new ConcurrentHashMap<>();

    /**
     * The generation in which the calling thread's task was told to stop ({@link #noteStop()}):
     * its wait for a turn ended with a halt, its event was answered with a halt of the task or
     * with the request to execute the iteration again, or an assumption that does not hold
     * halted it. Unset if it was not told so.
     */
    private static final ThreadLocal<Long> TOLD_TO_STOP = new ThreadLocal<>();

    /** Set if the last stop of the calling thread was a failed assumption of its task. */
    private static final ThreadLocal<Boolean> BY_ASSUMPTION = new ThreadLocal<>();

    /** Set if the calling thread, a worker of a pool, has begun another task since it was told to stop. */
    private static final ThreadLocal<Boolean> NEXT_TASK_BEGUN = new ThreadLocal<>();

    /**
     * The generation in which the calling thread began a task while the scheduler stopped all tasks, or {@code null}. A
     * stopped task has started it in its clean-up code, or it waited in a pool for the worker of a stopped task. It is
     * no part of the execution, and runs until its first scheduling point.
     */
    private static final ThreadLocal<Long> BEGUN_WHILE_STOPPING = new ThreadLocal<>();

    private static boolean wasBegunWhileStopping() {
        Long begun = BEGUN_WHILE_STOPPING.get();
        return begun != null && begun == Generation.ofCallingThread();
    }

    /** Called by the worker of a pool before it runs a task. */
    public static void noteNextTask() {
        NEXT_TASK_BEGUN.set(Boolean.TRUE);
        CUT_SHORT.remove();
    }

    /**
     * Whether the calling thread was told to stop ({@link #noteStop()}) in the task that it runs, and
     * not in an earlier one. The guard of a receive is none of that task's code: the thread of any task can
     * evaluate it.
     *
     * @return whether the current task is halted
     */
    public static boolean isTaskHalted() {
        Long stopped = TOLD_TO_STOP.get();
        return stopped != null
                && IN_GUARD.get() == null
                && stopped == Generation.ofCallingThread()
                && NEXT_TASK_BEGUN.get() == null;
    }

    /**
     * Notes that the calling thread's task is told to stop: what it throws from now on in this
     * iteration, from a {@code finally} block for example, is no failure of the check ({@link
     * #taskFailed}). Called by the runtime, and by an operation of the API that ends the
     * calling task with a halt of its own.
     */
    public static void noteStop() {
        TOLD_TO_STOP.set(Generation.ofCallingThread());
        BY_ASSUMPTION.remove();
        NEXT_TASK_BEGUN.remove();
    }

    /**
     * As {@link #noteStop()}, for a task that ends itself by an assumption that does not hold. Under an estimator its
     * {@code finally} blocks run while the other tasks go on: see {@link #isPastItsEnd()}. The other strategies keep
     * the task at the assumption until the execution is over.
     */
    public static void noteFailedAssumption() {
        if (isStoppedByJmc()) {
            // An assumption in the clean-up code of a stopped task changes nothing.
            return;
        }
        noteStop();
        BY_ASSUMPTION.set(Boolean.TRUE);
    }

    /**
     * Whether the calling task runs clean-up code that Java would not run at this point: JMC has stopped the
     * task, whose wait never ends for example, or the execution has ended ({@link #hasExecutionEnded()}). What
     * such code does is no part of an execution. Under an estimator it is one after a failed assumption of the task
     * itself: the other tasks can see what the code does, and what is missing. If JMC stops the task later on, the
     * assumption does not matter any more.
     *
     * @return {@code false} for a task that was not stopped, or only by its own assumption
     */
    public static boolean isPastItsEnd() {
        return isStoppedByJmc() || hasExecutionEnded();
    }

    private static boolean isStoppedByJmc() {
        return isTaskHalted() && BY_ASSUMPTION.get() == null;
    }

    /**
     * By what JMC has ended an operation of a thread, the generation of that, and whether it stays the
     * reason whatever follows.
     */
    private record CutShort(long generation, Throwable reason, boolean kept) {}

    /**
     * Set if an event, a wait for a turn or an acquire of a lock of the calling thread has ended by a
     * throwable. A wait that was interrupted is not noted here, unless it was for a lock: the program
     * can handle that.
     */
    private static final ThreadLocal<CutShort> CUT_SHORT = new ThreadLocal<>();

    /**
     * Notes that an operation of the calling thread ends by a throwable that Java does not have there. A
     * stop of the task stays the reason: what ends an operation of its clean-up is only a consequence. Two
     * things that happen in the clean-up take its place, and the first of them stays, also if the program
     * catches it: a request to run the execution again, and an exception of the strategy on an event that
     * is no refusal of an operation. If nothing has stopped the task, or only its own
     * assumption, the check fails with the exception of a strategy in any case ({@link #updateEvent}). After a
     * stop by JMC it does so only if the exception is main's and main ends by a throwable.
     */
    public static void noteCutShort(Throwable reason) {
        noteCutShort(reason, false);
    }

    /**
     * As {@link #noteCutShort(Throwable)}.
     *
     * @param byTheStrategy whether an exception of the strategy would arrive here
     */
    private static void noteCutShort(Throwable reason, boolean byTheStrategy) {
        long generation = Generation.ofCallingThread();
        CutShort first = CUT_SHORT.get();
        boolean kept = isReexecution(reason);
        if (first != null && first.generation() == generation) {
            if (first.kept()) {
                return;
            }
            if (first.reason().getClass() == HaltTaskException.class) {
                kept |= byTheStrategy && isError(reason);
                if (!kept) {
                    return;
                }
            }
        }
        CUT_SHORT.set(new CutShort(generation, reason, kept));
    }

    private static boolean isReexecution(Throwable reason) {
        return reason.getClass() == HaltExecutionException.class
                && ((HaltExecutionException) reason).isReexecutionNeeded();
    }

    /** Whether this is a halt for an exception that neither refuses an operation nor stops anything. */
    private static boolean isError(Throwable reason) {
        if (reason.getClass() != HaltExecutionException.class || isReexecution(reason)) {
            return false;
        }
        Throwable cause = ((HaltExecutionException) reason).givenCause();
        if (cause != null && cause.getClass() == RuntimeException.class && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return !(cause instanceof JmcUnsupportedEventException
                || cause instanceof JmcUnsupportedFeatureException
                || cause != null && cause.getClass() == HaltTaskException.class
                || cause != null && isReexecution(cause));
    }

    private static HaltExecutionException stopped(HaltExecutionException reason) {
        noteStop();
        noteCutShort(reason);
        return reason;
    }

    /**
     * Throws the reason again if JMC has ended an operation of the calling thread in this execution.
     * The thread is then on its way out. Called where the thread misses something, such as a lock,
     * which it would have in Java: an exception for that would take the place of the reason.
     */
    public static void rethrowIfCutShort() {
        CutShort cut = CUT_SHORT.get();
        if (cut == null || cut.generation() != Generation.ofCallingThread()) {
            if (isPastItsEnd()) {
                Long task = scheduler.currentTask();
                throw HaltTaskException.blocked(task == null ? 1L : task);
            }
            return;
        }
        // A new exception: a try with resources cannot add one to itself.
        Throwable reason = cut.reason();
        if (reason.getClass() == HaltTaskException.class) {
            throw HaltTaskException.blocked(((HaltTaskException) reason).getTaskId());
        }
        if (reason.getClass() == HaltExecutionException.class) {
            HaltExecutionException halt = (HaltExecutionException) reason;
            throw new HaltExecutionException(halt.getType(), halt.getMessage(), halt.givenCause());
        }
        throw HaltExecutionException.error(textOf(reason), reason);
    }

    /**
     * Halts the calling task again, which is halted already ({@link #isTaskHalted()}), also if by its own
     * assumption. Called where a halted task must not go on as in Java, such as at a wait.
     */
    public static void haltAgain() {
        rethrowIfCutShort();
        throw HaltTaskException.blocked(currentTask());
    }

    /**
     * The error of the virtual machine, such as a stack that is too small, for which a task has ended: the throwable
     * itself, a cause of it, or one that {@code close()} has thrown and Java has suppressed. It is reported even if the
     * task was stopped before, because it can have cut short what JMC does itself; but not after the bound of events.
     * Not found is one inside an exception class of the program: a class can
     * override {@code getCause()}, and no code of the program is run here.
     *
     * @return the error, or {@code null}
     */
    public static VirtualMachineError errorOfTheVirtualMachine(Throwable thrown) {
        if (thrown == null) {
            return null;
        }
        if (thrown instanceof VirtualMachineError error) {
            // At once: there may be no memory for the rest.
            return error;
        }
        ArrayDeque<Throwable> left = new ArrayDeque<>();
        left.add(thrown);
        // Causes can form a cycle.
        for (int seen = 0; !left.isEmpty() && seen < 100; seen++) {
            Throwable t = left.remove();
            if (t instanceof VirtualMachineError error) {
                return error;
            }
            if (t.getClass().getName().startsWith("java.") && t.getCause() != null) {
                left.add(t.getCause());
            }
            left.addAll(Arrays.asList(t.getSuppressed()));
        }
        return null;
    }

    /**
     * If the calling task is halted, also by its own assumption, throws what has halted it. Called with what
     * the code of the task has thrown in the end: that is then no behaviour of the program.
     */
    public static void rethrowIfHalted() {
        if (isTaskHalted()) {
            haltAgain();
        }
    }

    /**
     * Stops the calling task because it waits for the result of a task that JMC has stopped: the program
     * would never get one.
     *
     * @param reason what ended the other task, or {@code null} if it has returned
     */
    public static void stopWith(Throwable reason) {
        noteStop();
        if (reason != null && isReexecution(reason)) {
            HaltExecutionException halt = HaltExecutionException.reexecutionNeeded();
            noteCutShort(halt);
            throw halt;
        }
        HaltTaskException halt = HaltTaskException.blocked(currentTask());
        noteCutShort(halt);
        throw halt;
    }

    /**
     * Stops the calling task again after code that ran as a part of it and was halted. If that was by an
     * assumption, it was the assumption of the calling task ({@link #isPastItsEnd()}).
     *
     * @param reason what the code has thrown, or {@code null} if it has returned
     */
    public static void stopAgain(Throwable reason) {
        if (BY_ASSUMPTION.get() == null || reason != null && isReexecution(reason)) {
            stopWith(reason);
        }
        // Not noted as what has cut an operation short: the clean-up goes on as in Java.
        noteStop();
        BY_ASSUMPTION.set(Boolean.TRUE);
        throw HaltTaskException.blocked(currentTask());
    }

    /**
     * Whether the task that the calling thread runs is halted ({@link #isTaskHalted()}), or the scheduler
     * is stopping all tasks, or the execution was ended for its number of events or in a deadlock.
     */
    public static boolean isToldToStop() {
        return isTaskHalted() || hasExecutionEnded();
    }

    /**
     * Whether the execution under way has ended and only the clean-up of its tasks still runs: the scheduler
     * is stopping all tasks, or the execution was ended for its number of events or in a deadlock. No other
     * task sees what a task does then. After a halt of one task alone the others go on, and can.
     */
    public static boolean hasExecutionEnded() {
        Scheduler stopping = scheduler;
        return stopping != null
                && (stopping.isInStopAllMode()
                        || stopping.boundMessage() != null
                        || endsForDeadlock());
    }

    /** Forgets the records of all generations, also of {@link #noteMissingWakeUp}: called where no iteration is under way. */
    private static void forgetTaskFailures() {
        TASK_FAILURES.clear();
        MISSING_WAKE_UP.set(null);
    }

    /** Whether the failure of a task is recorded for the iteration under way; does not read it. */
    public static boolean hasTaskFailure() {
        return TASK_FAILURES.containsKey(Generation.current());
    }

    /**
     * The classes whose message {@link #textOf} gives: classes of the Java platform that take
     * {@code getMessage} from {@link Throwable} unchanged, and the runtime's own refusal and
     * halt, whose message names what was refused or what failed.
     */
    private static final Class<?>[] CLASSES_WITH_TEXT = {
        AssertionError.class,
        Error.class,
        Exception.class,
        RuntimeException.class,
        IllegalStateException.class,
        IllegalArgumentException.class,
        UnsupportedOperationException.class,
        StackOverflowError.class,
        OutOfMemoryError.class,
        NoClassDefFoundError.class,
        NoSuchMethodError.class,
        NoSuchFieldError.class,
        ExceptionInInitializerError.class,
        IncompatibleClassChangeError.class,
        AbstractMethodError.class,
        IllegalAccessError.class,
        UnsatisfiedLinkError.class,
        VerifyError.class,
        ClassCastException.class,
        ArithmeticException.class,
        IndexOutOfBoundsException.class,
        ArrayIndexOutOfBoundsException.class,
        ArrayStoreException.class,
        NegativeArraySizeException.class,
        IllegalMonitorStateException.class,
        InterruptedException.class,
        JmcUnsupportedEventException.class,
        HaltExecutionException.class,
    };

    /**
     * A text for a throwable that runs no code of the program: the name of its class, and its
     * message if its class is exactly one of a fixed list ({@link #CLASSES_WITH_TEXT}: {@link
     * AssertionError}, {@link Error} and other classes of the Java platform that take {@code
     * getMessage} from {@link Throwable} unchanged, and the runtime's {@link
     * JmcUnsupportedEventException} and {@link HaltExecutionException}). A throwable of any
     * other class, every class of the program and every subclass of a listed one, is named
     * by its class alone: its method may wait
     * for another task or for a monitor, or never return. Nothing is asked of the class
     * beyond its identity and its name, so no class loader and no security manager of the
     * program is called either.
     *
     * <p>So a throwable of a class that is not listed, the failed assertion of a testing
     * library or a platform exception outside the list, is reported without its message. The
     * error object itself still has it: a check passes it on as the cause of its exception; a
     * replay does not.
     *
     * @param error the throwable
     * @return its text; never {@code null}
     */
    public static String textOf(Throwable error) {
        if (error == null) {
            return "null";
        }
        Class<?> type = error.getClass();
        String name = type.getName();
        for (Class<?> listed : CLASSES_WITH_TEXT) {
            if (type == listed) {
                String message = error.getMessage();
                return message == null ? name : name + ": " + message;
            }
        }
        return name;
    }

    /**
     * Tells the runtime that the body of a thread or task other than main ended with {@code error},
     * or that the strategy failed on an operation of any task, main included, and records it if it
     * is a failure of the check. The checker fails the check with the record when the iteration
     * ends; the other tasks are not stopped.
     *
     * <p>What is a failure of the check is decided here alone, so a caller passes whatever
     * ended the body:
     *
     * <ul>
     *   <li>nothing is one if the runtime had told the task to stop before ({@link
     *       #noteStop()}), while the scheduler is stopping all tasks, or once the execution
     *       was ended for its number of events: what a task throws on its way out,
     *       from a {@code finally} block for example, is not a behaviour of the program. Only an
     *       error of the virtual machine is one after such a stop of this task
     *       ({@link #errorOfTheVirtualMachine});
     *   <li>an {@link Error} (a failed assertion, a linkage error) is one, wherever the program
     *       threw it, unless it is a {@link ThreadExit};
     *   <li>an operation that the strategy refused ({@link JmcUnsupportedEventException}) is
     *       one, also when it arrives as the cause of the halt below: the refusal itself is
     *       recorded;
     *   <li>a halt of the execution of type {@link HaltExecutionException.Type#PROGRAM_ERROR}
     *       is one: the strategy or the runtime failed on an event of this task. An exception
     *       that a strategy throws while it handles an event arrives as such a halt. An {@code
     *       Error} thrown there arrives unchanged and counts as an error of the program: a
     *       strategy may evaluate code of the program, a guard of a receive for example, while
     *       it handles an event;
     *   <li>any other throwable is none: an exception ends its thread or task as in Java, also
     *       when an {@code Error} or a refusal is its cause, and so do the other halts of the
     *       runtime.
     * </ul>
     *
     * <p>A halt is recognised by its exact class: a subclass of a halt class is an exception
     * like any other. So only the class of {@code error}, and the type and the cause of the
     * runtime's own halt as given at its construction, are looked at: no method that the
     * program can override is called and no monitor of a throwable is taken, and this method
     * returns whatever the throwable is. The first failure of an iteration is
     * the one kept, under the generation of the calling thread's work: a thread left over from
     * an earlier iteration records nothing for the current one. Nothing is recorded once the
     * checker has read the record of the iteration ({@link #taskFailure()}). Never throws.
     *
     * @param taskId the failing task
     * @param error what its body threw
     * @return a text for {@code error} that runs no code of the program ({@link #textOf})
     */
    public static String taskFailed(Long taskId, Throwable error) {
        String text;
        try {
            text = textOf(error);
        } catch (Throwable unexpected) {
            // The failure is still classified and recorded below, under this text.
            text = "unreadable";
        }
        try {
            long generation = Generation.ofCallingThread();
            Long stopped = TOLD_TO_STOP.get();
            // A guard is none of the stopped task's code.
            boolean stoppedBefore = stopped != null && stopped == generation && IN_GUARD.get() == null;
            // The program's own claim after a failed assumption says nothing, and the worker of a pool has no next
            // task then. A refusal and a failure of the strategy count: the other tasks go on without what the
            // task would have done.
            // Not for the next task of the thread, which could not run if the stopped one waits for ever.
            VirtualMachineError ofTheJvm = isTaskHalted() ? errorOfTheVirtualMachine(error) : null;
            if (error == null
                    || stoppedBefore
                            && ofTheJvm == null
                            && (BY_ASSUMPTION.get() == null || error instanceof Error)) {
                return text;
            }
            Scheduler stopping = scheduler;
            if (stopping != null
                    && (stopping.boundMessage() != null || stopping.isInStopAllMode() && ofTheJvm == null)) {
                return text;
            }
            Throwable failure = null;
            if (ofTheJvm != null) {
                failure = ofTheJvm;
            } else if (error instanceof Error) {
                failure = error instanceof ThreadExit ? null : error;
            } else if (error instanceof JmcUnsupportedEventException) {
                failure = error;
            } else if (error.getClass() == HaltExecutionException.class) {
                HaltExecutionException halt = (HaltExecutionException) error;
                if (halt.getType() == HaltExecutionException.Type.PROGRAM_ERROR) {
                    // Of the runtime's own class: its cause is what a strategy threw.
                    Throwable cause = halt.givenCause();
                    failure = cause instanceof JmcUnsupportedEventException ? cause : halt;
                }
            }
            if (failure != null) {
                String recorded = text;
                if (failure != error) {
                    try {
                        recorded = textOf(failure);
                    } catch (Throwable unexpected) {
                        recorded = "unreadable";
                    }
                }
                if (ofTheJvm != null) {
                    recorded += " (in the clean-up of a task that JMC had stopped)";
                }
                TASK_FAILURES.putIfAbsent(generation, new TaskFailure(taskId, failure, recorded));
            }
        } catch (Throwable unexpected) {
            // the caller is ending a task; it must not get another throwable from here
        }
        return text;
    }

    /**
     * Records that the strategy gave the current task no answer to its question. The program can catch the
     * exception.
     *
     * @param type the type of the event that asked
     * @param by who did not answer
     * @return the exception for the caller to throw
     */
    public static JmcUnsupportedEventException unanswered(JmcRuntimeEvent.Type type, String by) {
        JmcUnsupportedEventException e = new JmcUnsupportedEventException(type, by);
        JmcRefusal.tellTheRun(e.getMessage());
        taskFailed(currentTask(), e);
        return e;
    }

    /**
     * The failure of a task recorded in the current iteration. The first call for an iteration
     * closes its record: a failure that a task meets later in that iteration is not recorded,
     * and every call for the iteration returns the same answer.
     *
     * @return the record, or {@code null} if no task failed
     */
    public static TaskFailure taskFailure() {
        TaskFailure failed = TASK_FAILURES.putIfAbsent(Generation.current(), NO_FAILURE);
        return failed == null || failed == NO_FAILURE ? null : failed;
    }

    /** An operation of {@link #noteMissingWakeUp} and the generation of the work that called it. */
    private record MissingWakeUp(long generation, String operation) {}

    /** The first one of the latest generation that has any. */
    private static final AtomicReference<MissingWakeUp> MISSING_WAKE_UP = new AtomicReference<>();

    /**
     * Notes that the program has called an operation that can end the wait of a task in Java, but not
     * in JMC, for example by an interrupt. If all tasks wait later in this execution, that is no
     * deadlock of the program. A thread left over from an earlier execution cannot note anything for
     * the current one.
     *
     * @param operation the operation, for the message
     */
    public static void noteMissingWakeUp(String operation) {
        MissingWakeUp noted = new MissingWakeUp(Generation.ofCallingThread(), operation);
        MISSING_WAKE_UP.accumulateAndGet(
                noted, (old, now) -> old == null || old.generation() < now.generation() ? now : old);
    }

    /**
     * The first operation of {@link #noteMissingWakeUp} in the execution under way.
     *
     * @return what to say of it, or {@code null} if there was none
     */
    public static String missingWakeUp() {
        MissingWakeUp noted = MISSING_WAKE_UP.get();
        return noted == null || noted.generation() != Generation.current() ? null : noted.operation();
    }

    /**
     * Whether the execution under way ends because of a deadlock, found by the scheduler or by the
     * strategy ({@link org.mpi_sws.jmc.strategies.SchedulingStrategy#endedInDeadlock}). What the
     * program throws then is no failure.
     */
    public static boolean endsForDeadlock() {
        Scheduler current = scheduler;
        return current != null
                && (current.endsForDeadlock() || current.getStrategy().endedInDeadlock());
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

    /**
     * Ends the check at the next scheduling step, because the strategy cannot explore the current
     * execution. The caller yields after it. The check is reported as incomplete, for this reason.
     * Does nothing where the execution has already ended, in a deadlock for example, and the calling
     * task is only being stopped: what it calls then, from a {@code finally} block for example, is
     * not part of the execution. The next task of a worker whose task was halted does end the check:
     * a free worker could have run it.
     *
     * @param reason what to report
     */
    public static void endCheck(String reason) {
        if (isStoppedByJmc()
                || scheduler.isInStopAllMode()
                || strategy().endedInDeadlock()) {
            return;
        }
        scheduler.endCheck(reason);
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
        if (isOutside()) {
            return null;
        }
        Long currentTask = IN_GUARD.get() == null ? scheduler.currentTask() : currentTask();
        try {
            LOGGER.debug("Yielding task {}", currentTask);
            if (scheduler.yield() == null && wasBegunWhileStopping()) {
                // No turn comes for this task, and a stopped task that has started it waits for its end.
                noteStop();
                throw HaltTaskException.blocked(currentTask);
            }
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
            if (scheduler.yield(taskId) == null) {
                BEGUN_WHILE_STOPPING.set(Generation.ofCallingThread());
            } else {
                // The worker of a pool may have begun its last task in that time.
                BEGUN_WHILE_STOPPING.remove();
            }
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
     * Called before the program interrupts a thread, and decides whether it does. JMC does not
     * model the interrupt: a thread that waits for its turn would end by it, and the calls that
     * wait in the program would not throw {@link InterruptedException}. So during a check the
     * interrupt is refused, and the check ends as not supported. Outside a check the caller
     * goes on to interrupt the thread. A task that is past its end ({@link #isPastItsEnd()}:
     * the runtime halted it, all tasks are being stopped, or the execution was ended for its
     * number of events or in a deadlock) is on its way out: its interrupt is neither refused
     * nor made, because the flag would stay with a thread that the next iteration uses again.
     * The stops that JMC makes itself do not come here.
     *
     * @param target the thread to be interrupted; not used yet, {@code null} if there are several
     * @param name the name of the program's call, for the message
     * @return whether the caller is to interrupt the thread
     * @throws org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException during a check
     */
    public static boolean interruptByProgram(Thread target, String name) {
        if (!JmcRefusal.inACheck()) {
            return true;
        }
        Generation.exitIfLeftover();
        if (isPastItsEnd()) {
            return false;
        }
        JmcRefusal.refuse(name);
        return false;
    }

    /**
     * As {@link #interruptByProgram(Thread, String)} for a call of {@code interrupt()} on an
     * object whose class is known only when the program runs: a thread, or a group of threads.
     * A method of that name on another object is called as it is.
     *
     * @param target the object of the call
     * @return whether the caller is to make the call
     */
    public static boolean interruptByProgram(Object target) {
        if (target instanceof Thread thread) {
            return interruptByProgram(thread, "java.lang.Thread.interrupt()");
        }
        if (target instanceof ThreadGroup) {
            // Interrupts every thread of the group: as for one thread, whichever it is.
            return interruptByProgram((Thread) null, "java.lang.ThreadGroup.interrupt()");
        }
        return true;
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
            T answer = taskManager.wait(taskId);
            if (answer instanceof MpFaultValue fault) {
                // The task throws it as a halt, which the program can catch, as in updateEvent.
                taskFailed(taskId, HaltExecutionException.error(fault.message()));
            }
            return answer;
        } catch (HaltTaskException e) {
            noteStop();
            noteCutShort(e);
            throw e;
        } catch (HaltExecutionException e) {
            if (e.isReexecutionNeeded()) {
                LOGGER.debug("Re-execution needed, throwing HaltExecutionException");
                throw stopped(HaltExecutionException.reexecutionNeeded());
            } else {
                LOGGER.error("Failed to wait for task: {}", taskId);
                Throwable cause = e.getCause();
                throw stopped(HaltExecutionException.error(cause.getMessage()));
            }
        } catch (ExecutionException e) {
            LOGGER.error("Failed to wait for task: {}", taskId);
            Throwable cause = e.getCause();
            throw stopped(HaltExecutionException.error(cause.getMessage()));
        } catch (InterruptedException e) {
            // Not a stop by the runtime: the thread was interrupted from outside while it
            // waited for its turn, and the runtime no longer controls when it runs.
            LOGGER.error("Interrupted while waiting for task: {}", taskId);
            throw HaltExecutionException.error("Interrupted while waiting for its turn", e);
        }
    }

    /** Whether a task has ended. */
    public static boolean hasEnded(Long taskId) {
        return taskManager.isTaskOfStatus(taskId, TaskManager.TaskState.TERMINATED);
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
     * Yields after an operation that reports no event. Under a strategy that needs an event in each
     * step ({@link org.mpi_sws.jmc.strategies.SchedulingStrategy#needsAnEventInEachStep}), the task
     * goes on instead, and the operation is only counted. Outside a check it does nothing.
     */
    public static void yieldWithoutEvent() {
        if (isOutside()) {
            return;
        }
        if (strategy().needsAnEventInEachStep()) {
            countStep();
        } else {
            JmcRuntime.yield();
        }
    }

    /**
     * Counts a step of the calling task that is no event and no scheduling point, such as taking a
     * lock again that it holds. A loop of such steps then ends with the bound of the events. Ends a
     * thread that is left over from an earlier execution, as an event does.
     */
    public static void countStep() {
        if (isOutside() || JmcRefusal.refuseDividedWork(true)) {
            return;
        }
        if (IN_GUARD.get() != null) {
            currentTask();
        }
        boolean passed;
        Generation.beginDelivery();
        try {
            passed = scheduler.countStep();
        } finally {
            Generation.endDelivery();
        }
        if (passed) {
            JmcRuntime.yield();
        }
    }

    /** What a call of JMC in the guard of a receive throws. */
    public static final String CALL_IN_GUARD =
            "No current task. A receive guard performed an instrumented access or called JMC; a guard may read"
                    + " only its argument and captured locals or final fields";

    /** Set while the calling thread evaluates the guard of a receive. */
    private static final ThreadLocal<Boolean> IN_GUARD = new ThreadLocal<>();

    /**
     * The guard of a receive, as the strategies get it. A strategy evaluates a guard when it needs its value, on
     * the turn of the receiver or of another task or on no turn: no call of JMC in it has a current task.
     *
     * @param guard the guard of the program
     * @return a guard with the same values, in which {@link #currentTask()} throws
     */
    public static <T> Predicate<T> asGuard(Predicate<T> guard) {
        return m -> {
            Boolean outer = IN_GUARD.get();
            IN_GUARD.set(Boolean.TRUE);
            try {
                return guard.test(m);
            } finally {
                if (outer == null) {
                    IN_GUARD.remove();
                }
            }
        };
    }

    /**
     * Returns the current task id: that of the task whose turn it is. A thread that runs no task is
     * refused, because it would be taken for that task. A call while no task has the turn, as in the guard of
     * a receive, fails the check, also if the program catches the exception.
     *
     * @return the current task id
     */
    public static Long currentTask() {
        Generation.exitIfLeftover();
        if (isOutside()) {
            return NO_TASK;
        }
        Long currentTask = IN_GUARD.get() == null ? scheduler.currentTask() : null;
        if (currentTask == null) {
            org.mpi_sws.jmc.strategies.mp.ApiCallers.noteEvaluation();
            String text = IN_GUARD.get() == null ? "No current task." : CALL_IN_GUARD;
            LOGGER.error(text);
            HaltExecutionException e = HaltExecutionException.error(text);
            if (JmcRefusal.inACheck()) {
                // The program can catch it, in the guard of a receive for example, and go on without the result.
                taskFailed(null, e);
            }
            throw e;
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
     * <p>If the strategy fails, the caller gets the failure as a halt of the execution, and the check
     * fails with it, even if the program catches the halt. In the clean-up of a task that JMC has stopped, other
     * than by an assumption of the task, it does so only if the task is main and main ends by a throwable.
     *
     * @param event to be added
     */
    public static void updateEvent(JmcRuntimeEvent event) throws HaltTaskException {
        if (isOutside()) {
            // The strategy does not get the event, so a cutoff run is told here. It knows already of a thread that
            // isOutside() has refused; this is for the time after the check, and for an evaluation at a reset.
            org.mpi_sws.jmc.strategies.mp.ApiCallers.noteEvaluation();
            org.mpi_sws.jmc.strategies.mp.ApiCallers.note();
            if (Generation.isFinishingAnInitializer()) {
                noteLateWrite(event);
            }
            if (!PLAIN_OUTSIDE.contains(event.getType())) {
                refuseOutside("the operation of a " + event.getType());
            }
            return;
        }
        RegionProfiler.runtimeEntry();
        if (JmcRefusal.refuseDividedWork(PLAIN_OUTSIDE.contains(event.getType()))) {
            return;
        }
        HaltTaskException stop = null;
        Generation.beginDelivery();
        try {
            StaticInit.beforeEvent();
            StartedThreads.note(event);
            SharedArrays.event(event);
            deliver(event);
        } catch (HaltTaskException t) {
            noteCutShort(t, true);
            stop = t;
        } catch (Throwable t) {
            noteCutShort(t, true);
            if (t instanceof HaltExecutionException) {
                // The program can catch it, and then nobody else learns that the strategy has failed.
                taskFailed(event.getTaskId(), t);
            }
            throw t;
        } finally {
            Generation.endDelivery();
        }
        if (stop != null) {
            // Not for the start of a task: the turn is still that of the starter, and the step of the new task follows.
            if (scheduler.isBoundPassed() && Objects.equals(event.getTaskId(), scheduler.currentTask())) {
                // The program can catch the stop and call again, for ever. No scheduling step comes then unless this
                // one, and only such a step ends the execution at the bound of the events.
                JmcRuntime.yield();
            }
            throw stop;
        }
    }

    /** The value that a late initializer writes stays in memory, as one that other clean-up code writes. */
    private static void noteLateWrite(JmcRuntimeEvent event) {
        if (running && Generation.tryBeginDelivery()) {
            try {
                scheduler.noteWriteAfterTheEnd(event);
            } finally {
                Generation.endDelivery();
            }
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
            if (e.getClass() != HaltTaskException.class) {
                // A subclass is an exception of the strategy like any other, not a stop.
                throw HaltExecutionException.error(
                        "The strategy threw " + e.getClass().getName(), e);
            }
            noteStop();
            taskManager.terminate(event.getTaskId());
            throw e;
        } catch (HaltExecutionException e) {
            if (e.getClass() != HaltExecutionException.class) {
                throw HaltExecutionException.error(
                        "The strategy threw " + e.getClass().getName(), e);
            }
            if (e.isReexecutionNeeded()) {
                noteStop();
                throw HaltExecutionException.reexecutionNeeded();
            }
            throw e;
        } catch (Exception e) {
            LOGGER.error("Failed to update event: {}", event, e);
            if (e.getClass() == RuntimeException.class) {
                // A strategy may pass a halt on wrapped: it is a stop all the same.
                Throwable wrapped = e.getCause();
                if (wrapped != null
                        && (wrapped.getClass() == HaltTaskException.class
                                || (wrapped.getClass() == HaltExecutionException.class
                                        && ((HaltExecutionException) wrapped)
                                                .isReexecutionNeeded()))) {
                    noteStop();
                }
            }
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
        return addNewTask(false);
    }

    /**
     * Adds the task of a thread that the program makes, and may never start ({@link #threadStarts}).
     *
     * @return the ID of the new task
     */
    public static Long addNewThread() {
        return addNewTask(true);
    }

    /**
     * Notes that a task has to wait in the queue of a pool, because no worker is free ({@link #threadStarts}).
     *
     * @param taskId the task
     */
    public static void taskWaitsForAWorker(Long taskId) {
        taskManager.waitsForAWorker(taskId);
    }

    /**
     * Notes that a thread of {@link #addNewThread} is started, or given to a pool, or that a worker has taken a
     * task of {@link #taskWaitsForAWorker}.
     *
     * @param taskId the task
     */
    public static void threadStarts(Long taskId) {
        StartedThreads.noteWorker();
        taskManager.starts(taskId);
    }

    private static Long addNewTask(boolean ofAThread) {
        refuseOutside("a new thread or a task of a thread pool");
        Long newTaskId = ofAThread ? taskManager.addThread() : taskManager.addNextTask();
        RegionProfiler.count(RegionProfiler.Counter.TASKS);
        RegionProfiler.firstStartClose();
        LOGGER.debug("Adding new task {}", newTaskId);
        org.mpi_sws.jmc.strategies.SchedulingStrategy current = strategy();
        if (current != null) {
            current.newTask(newTaskId);
        }
        return newTaskId;
    }

    /**
     * Internal testing support, not part of JMC's user API: from here on the code is in an execution,
     * as after {@link #initIteration}, but without its events.
     */
    static void beginExecutionForTest() {
        running = true;
    }

    /**
     * Internal testing support, not part of JMC's user API: the task that the scheduler has made the
     * current one, also after the end of an iteration.
     *
     * @return its ID, or {@code null} if there is none
     */
    static Long scheduledTaskForTest() {
        return scheduler.currentTask();
    }

    /**
     * The number of tasks of the execution under way, main included.
     *
     * @return the number of tasks
     */
    static int taskCount() {
        return taskManager.size();
    }

    /**
     * The task that the calling thread runs, or {@code null} if it runs none now or only the clean-up of a stopped
     * one. Refuses nothing.
     */
    static Long taskOfCaller() {
        return running
                        && IN_GUARD.get() == null
                        && !Generation.isOfAnEarlierOne()
                        && JmcRefusal.isOfTheCheck()
                        && !isPastItsEnd()
                ? scheduler.currentTask()
                : null;
    }

    /** Whether JMC runs the static initializers of the known classes again, before the program. */
    private static volatile boolean initializersRunAgain;

    /**
     * The classes whose constructors have run in that time, before there was another task. Nothing is missed if there is
     * still none at the end: every thread that starts later has the write before its start.
     */
    private static final Set<String> HELD_BACK = new ConcurrentSkipListSet<>();

    private static void noteHeldBack() {
        if (taskCount() > 1) {
            HELD_BACK.forEach(JmcRuntime::handsOutBeforeItsEnd);
        }
        HELD_BACK.clear();
    }

    /**
     * Notes the constructor of a class if the strategy misses executions because of it. While JMC runs static
     * initializers again, also those of classes that this program does not use, the note can wait: see {@link
     * #HELD_BACK}.
     */
    static void handsOutBeforeItsEnd(String type) {
        if (taskOfCaller() == null || !strategy().missesDefaultsOfFinalFields()) {
            return;
        }
        if (initializersRunAgain && taskCount() == 1) {
            HELD_BACK.add(type);
            return;
        }
        try {
            Generation.beginDelivery();
        } catch (LeftoverThreadExit e) {
            // The execution has ended meanwhile, and the note would count for the next check.
            return;
        }
        try {
            if (taskOfCaller() != null) {
                noteIncomplete(
                        "the constructor of "
                                + type
                                + " writes a final field (perhaps one that the compiler has added) and can then give its"
                                + " object to other code before it ends; if another thread gets the object by a data"
                                + " race, Java also allows it to read the default value of the field, and such"
                                + " executions are not explored");
            }
        } finally {
            Generation.endDelivery();
        }
    }

    /**
     * Tells the strategy of an object that the calling task has created, if it is one of the check. Not while the JVM
     * runs a static initializer in the calling thread: for an enum, an interface, a class with a finalizer and a class
     * that is not instrumented it does so once, and only one execution would have the object. The initializer of any other class
     * runs again in every execution, but only the first time by the JVM: a strategy that is told of such objects has to
     * look at the event of its start.
     */
    static void created(Object object) {
        if (taskOfCaller() == null || !strategy().needsCreatedObjects() || isBelowAStaticInitializer()) {
            return;
        }
        try {
            Generation.beginDelivery();
        } catch (LeftoverThreadExit e) {
            // The execution has ended meanwhile. The next event of the thread ends it; no event stands here.
            return;
        }
        try {
            Long task = taskOfCaller();
            if (task != null) {
                strategy().created(task, object);
            }
        } finally {
            Generation.endDelivery();
        }
    }

    /**
     * The class whose static initializer the calling thread runs, if the JVM runs that initializer only once: the
     * execution that uses the class first then has events that no other one has. The innermost initializer decides. That
     * of an enum, an interface, a class with a finalizer or a class that is not instrumented runs once; that of any
     * other class runs again in every execution. JMC repeats the events of an interface that an earlier execution has
     * initialized: those are not such events.
     * What a thread that such an initializer starts does is not seen here: a caller has to ask when the task is made.
     * Walks the stack.
     *
     * @return the name of the class, or {@code null} if there is none
     */
    public static String initializerThatRunsOnce() {
        if (FRAMES.walk(JmcRuntime::areAllInitialized)) {
            return null;
        }
        return FRAMES.walk(
                frames -> {
                    List<Class<?>> seen = new ArrayList<>();
                    Class<?> innermost = null;
                    boolean known = false;
                    Iterator<StackWalker.StackFrame> all = frames.iterator();
                    while (all.hasNext()) {
                        StackWalker.StackFrame f = all.next();
                        Class<?> type = f.getDeclaringClass();
                        if (type == JmcModelChecker.class) {
                            break;
                        }
                        seen.add(type);
                        if (known || !OutsideStatics.isInitializer(f.getMethodName())) {
                            continue;
                        }
                        if (innermost == null) {
                            if (OutsideStatics.runsAgain(f)) {
                                return null;
                            }
                            innermost = type;
                        }
                        if (type != innermost) {
                            known = true;
                        } else if (f.getMethodName().equals("$staticInitExplicit")) {
                            return null;
                        }
                    }
                    if (innermost == null) {
                        seen.forEach(type -> INITIALIZED.get(type)[0] = true);
                        return null;
                    }
                    return innermost.getName();
                });
    }

    private static final StackWalker FRAMES =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /**
     * Whether a thread has run a method of the class with no static initializer on its stack. Then the JVM has
     * initialized the class, so no stack has its initializer from then on. An instance method can also run while another
     * thread initializes the class; that thread has made an event or a task before, and was asked about then. This saves the
     * names of the methods, which are most of the cost of a walk.
     */
    private static final ClassValue<boolean[]> INITIALIZED =
            new ClassValue<>() {
                @Override
                protected boolean[] computeValue(Class<?> type) {
                    return new boolean[1];
                }
            };

    private static boolean areAllInitialized(Stream<StackWalker.StackFrame> frames) {
        Iterator<StackWalker.StackFrame> all = frames.iterator();
        while (all.hasNext()) {
            Class<?> type = all.next().getDeclaringClass();
            if (type == JmcModelChecker.class) {
                return true;
            }
            if (!INITIALIZED.get(type)[0]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBelowAStaticInitializer() {
        // The frames above the call of the checker are no part of the program.
        return StackWalker.getInstance()
                .walk(
                        frames ->
                                frames.takeWhile(f -> !f.getClassName().equals(CHECKER))
                                        .anyMatch(f -> f.getMethodName().equals("<clinit>")));
    }

    private static final String CHECKER = "org.mpi_sws.jmc.checker.JmcModelChecker";

    /** Called by a replacement that tells the calling task without an event that other tasks have ended. */
    public static void noteOrdered() {
        SharedArrays.ordered();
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
