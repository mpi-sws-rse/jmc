package org.mpi_sws.jmc.strategies.trust;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.RegionProfiler;
import org.mpi_sws.jmc.runtime.RegionProfiler.Counter;
import org.mpi_sws.jmc.runtime.RegionProfiler.Region;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.strategies.StaticInitRules;
import org.mpi_sws.jmc.strategies.estimation.EstimationStrategy;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;
import org.mpi_sws.jmc.util.FileUtil;

import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

/**
 * A wrapper around the {@link Algo} algorithm that implements a scheduling strategy based on trust.
 * The class implements the {@link ReplayableSchedulingStrategy} and {@link
 * org.mpi_sws.jmc.strategies.SchedulingStrategy} and uses the {@link TrackActiveTasksStrategy} to
 * track active tasks during the execution.
 */
public class TrustStrategy extends TrackActiveTasksStrategy
        implements ReplayableSchedulingStrategy {

    private final Logger LOGGER = LogManager.getLogger(TrustStrategy.class);

    static {
        if (RegionProfiler.ON) {
            String[] eventKinds = new String[Event.Type.values().length];
            for (Event.Type t : Event.Type.values()) {
                eventKinds[t.ordinal()] = t.name();
            }
            RegionProfiler.kindNames(Counter.EV_GUIDED, eventKinds);
            RegionProfiler.kindNames(Counter.EV_FRESH, eventKinds);
            RegionProfiler.kindNames(Counter.GRAPH_ADD, eventKinds);
            String[] itemKinds = new String[ExplorationStack.ItemType.values().length];
            for (ExplorationStack.ItemType t : ExplorationStack.ItemType.values()) {
                itemKinds[t.ordinal()] = t.name();
            }
            RegionProfiler.kindNames(Counter.PUSHED, itemKinds);
            RegionProfiler.kindNames(Counter.POPPED, itemKinds);
            RegionProfiler.kindNames(Counter.POPPED_VALID, itemKinds);
            RegionProfiler.kindNames(Counter.POPPED_INVALID, itemKinds);
        }
    }

    /** The TruSt algorithm driver this strategy adapts to the scheduler contract. */
    protected final Algo algoInstance;
    /** The fallback policy used to pick among schedulable active tasks when not guiding. */
    private final SchedulingPolicy policy;
    /** RNG used by the {@code RANDOM} fallback policy. */
    private final Random random;

    /** When true, dumps execution graphs and consistency checks each iteration for debugging. */
    private final boolean debug;
    /** Directory where replay traces and debug artifacts are written. */
    private final String reportPath;
    /** The schedule currently being replayed, or {@code null} when exploring normally. */
    private List<SchedulingChoice<?>> recordedTrace;
    /** Whether an assumption of a task has failed in this iteration. */
    private boolean assumptionFailed;
    /** Whether main has ended in the current iteration; the other tasks may still run. */
    private boolean mainEnded;

    /**
     * The task id used in the execution graph for the {@code k}-th task started by a task, keyed
     * by the graph id of the starting task and {@code k}. Kept for the whole check: the same
     * start has the same graph id in every iteration, whatever id the runtime gave the task.
     */
    private final Map<List<Long>, Long> graphIdOfStart = new HashMap<>();

    /** The next unused graph id; main is 1. */
    private long nextGraphId = 2;

    /** Runtime task id to graph task id, for the tasks started in the current iteration. */
    private final Map<Long, Long> graphIds = new HashMap<>();

    /** Graph task id to runtime task id, for the tasks started in the current iteration. */
    private final Map<Long, Long> runtimeIds = new HashMap<>();

    /** The highest start number each task (by graph id) has used in the current iteration. */
    private final Map<Long, Long> startsMade = new HashMap<>();

    /**
     * The joins of the program that are not completed and not yet looked at by {@link
     * #checkStartsOfJoins()}: the joining and the joined task, by their runtime ids.
     */
    private final Map<Long, Long> joinsToCheck = new HashMap<>();

    /** The tasks that wait in {@code awaitTermination}, by their runtime ids. */
    private final Set<Long> awaitingTermination = new HashSet<>();

    /** The name of a join that this strategy refuses. */
    private static final String UNORDERED_JOIN =
            "joining a thread whose start is not ordered before the join, under trust";

    /** The name of a notification that this strategy refuses. */
    private static final String NOTIFY_OF_SEVERAL =
            "java.lang.Object.notify() while several threads wait on the object, under trust";

    /** Whether every task of the current iteration has the same id in the graph and at runtime. */
    private boolean sameIds = true;

    /**
     * Whether a task of the current iteration has another runtime id than the one recorded
     * with its start event in the execution graph, that is, than it had in the execution
     * that added the start.
     */
    private boolean idsChanged = false;

    /**
     * The error that ended the check, or null. An error found while a task reports an event
     * is not thrown there, on that task's thread, where it might end only that thread; it is
     * kept here and thrown when the iteration is reset, which the checker itself does. The
     * execution is stopped first, by an exception inside the program; if the main thread of
     * the program turns that into a failed assertion, {@link #recordTrace()} throws this error
     * in its place. If it turns it into another exception, the checker reports that one and
     * only logs this error.
     */
    private HaltCheckerException refusal;

    /** How the message starts that ends a check whose program does not repeat an execution. */
    private static final String NOT_REPEATED =
            "This is no result about the program: it did not repeat an execution that trust ran"
                    + " again. Under trust, what the program does must depend on the order of its"
                    + " threads only. Usual causes are a static field that keeps its value from an"
                    + " earlier execution, the clock, random numbers, and static initialisers: the"
                    + " execution that uses a class first in the JVM runs its initialiser at that"
                    + " point, later ones at their start. The first difference is, ";

    /** Whether the current execution has ended in a deadlock; see {@link #endDeadlock()}. */
    private boolean deadlocked = false;

    /** The number of executions of this check that ended in a deadlock. */
    private int deadlocks = 0;

    /**
     * While a recorded trace is replayed: the runtime id of each task by its name in the record,
     * which is the position of its start (main is 1, the task started first is 2).
     */
    private final Map<Long, Long> replayedTasks = new HashMap<>();

    /**
     * While a recorded trace is replayed: for a task that has reported a symbolic condition, by
     * its runtime id, the recorded result, until the task is scheduled again.
     */
    private final Map<Long, SchedulingChoiceValue> replayedAnswers = new HashMap<>();

    /**
     * While a recorded trace is replayed: the object on which a task waits, by the runtime id of the
     * task, until a notification.
     */
    private final Map<Long, Object> replayedWaits = new HashMap<>();

    /** Creates a strategy with a time-based seed, FIFO policy, no debug, and the default report path. */
    public TrustStrategy() {
        this(System.nanoTime(), SchedulingPolicy.FIFO, false, "build/test-results/jmc-report");
    }

    /**
     * Creates a strategy with the given seed, policy, debug flag, and report path (no solver).
     *
     * @param randomSeed seed for the {@code RANDOM} fallback policy.
     * @param policy the fallback scheduling policy.
     * @param debug whether to emit debug artifacts.
     * @param reportPath directory for replay traces and debug output.
     */
    public TrustStrategy(
            Long randomSeed, SchedulingPolicy policy, boolean debug, String reportPath) {
        super(List.of(new TrackTasks()));
        this.random = new Random(randomSeed);
        this.algoInstance = new Algo(false, "off", randomSeed);
        this.policy = policy;
        this.debug = debug;
        this.reportPath = reportPath;
        this.recordedTrace = null;
    }

    /**
     * As {@link #TrustStrategy(Long, SchedulingPolicy, boolean, String)}, additionally selecting the
     * SMT solver that enables the concolic (ConDpor) extension.
     *
     * @param randomSeed seed for the {@code RANDOM} fallback policy and, with a solver, for the
     *     first concrete values of symbolic variables.
     * @param policy the fallback scheduling policy.
     * @param debug whether to emit debug artifacts.
     * @param reportPath directory for replay traces and debug output.
     * @param solver the solver selection ({@code "off"} disables symbolic exploration).
     */
    public TrustStrategy(
            Long randomSeed, SchedulingPolicy policy, boolean debug, String reportPath, String solver) {
        super(List.of(new TrackTasks()));
        this.random = new Random(randomSeed);
        this.algoInstance = new Algo(false, solver, randomSeed);
        this.policy = policy;
        this.debug = debug;
        this.reportPath = reportPath;
        this.recordedTrace = null;
    }

    /**
     * As {@link #TrustStrategy(Long, SchedulingPolicy, boolean, String, String)}, additionally
     * enabling the exploration-tree logger.
     *
     * @param randomSeed seed for the {@code RANDOM} fallback policy and, with a solver, for the
     *     first concrete values of symbolic variables.
     * @param policy the fallback scheduling policy.
     * @param debug whether to emit debug artifacts.
     * @param reportPath directory for replay traces and debug output.
     * @param hasTreeLogger whether to record the exploration tree.
     * @param solver the solver selection ({@code "off"} disables symbolic exploration).
     */
    public TrustStrategy(
            Long randomSeed, SchedulingPolicy policy, boolean debug, String reportPath, boolean hasTreeLogger, String solver) {
        super(List.of(new TrackTasks()));
        this.random = new Random(randomSeed);
        this.algoInstance = new Algo(hasTreeLogger, solver, randomSeed);
        this.policy = policy;
        this.debug = debug;
        this.reportPath = reportPath;
        this.recordedTrace = null;
    }

    /**
     * Prepares for an iteration: resets the active-task tracking and asks the algorithm to build the
     * guiding schedule for the next pending revisit (a no-op on iteration 0).
     *
     * @param iteration the iteration index.
     * @param report the model-checker report.
     */
    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report) {
        super.initIteration(iteration, report);
        graphIds.clear();
        runtimeIds.clear();
        startsMade.clear();
        joinsToCheck.clear();
        awaitingTermination.clear();
        sameIds = true;
        idsChanged = false;
        deadlocked = false;
        mainEnded = false;
        assumptionFailed = false;
        algoInstance.initIteration(iteration, report);
        if (debug) {
            algoInstance.writeExecutionGraphToFile(
                    Paths.get(this.reportPath, "iteration-guiding-" + iteration + ".json")
                            .toString());
        }
    }

    /**
     * Returns the next scheduling choice, trying three sources in order: the recorded trace being
     * replayed, the algorithm's guiding schedule, and finally a schedulable active task chosen by
     * the fallback {@link #policy}. Task ids are converted from Trust's 0-indexed scheme to the
     * runtime's 1-indexed scheme here.
     *
     * <p>Three numberings of tasks meet here. The algorithm and the graph use graph ids (a
     * task is named by its starter and the number of the start); the returned choice carries
     * the runtime id of the current execution; a recorded trace numbers tasks in the order of
     * their start events, and its entries are mapped to the runtime ids of the replay. After
     * an error that ends the check (see {@link #refuse}), and after a deadlock, the choice blocks
     * the execution.
     *
     * @return the next scheduling choice, or {@code null} if no task can be scheduled.
     */
    @Override
    public SchedulingChoice<?> nextTask() {
        if (recordedTrace != null) {
            return nextReplayedTask();
        }

        if (refusal != null || deadlocked) {
            // Nothing more of this execution is run. After a refusal, the check has ended with an
            // error, which the reset of the iteration raises.
            return SchedulingChoice.blockExecution();
        }

        // Always add 1 to the return value the strategy expects 1-indexed tasks, but we store
        // 0-indexed tasks

        // Otherwise, return an active, schedule-able task based on the policy
        Set<Long> activeTasks = getActiveTasks();
        // If the algorithm has a task to execute, return it
        SchedulingChoice<?> guided = algoInstance.nextTask();
        if (endsAtReplayDifference()) {
            return SchedulingChoice.blockExecution();
        }
        if (guided != null) {
            SchedulingChoice<?> nextTask = inRuntimeIds(guided);
            if (!activeTasks.contains(nextTask.getTaskId())) {
                LOGGER.debug("Guiding trace led us to a task={} that is not" +
                        " in active={}", nextTask, activeTasks);
            }
            // Update it's value based on value tracker in the algo
            super.updateExternalValue(nextTask);
            algoInstance.updateExternalValue(guided);
            if (nextTask != guided && guided.getValue() != null) {
                nextTask.setValue(guided.getValue());
            }
            return nextTask;
        }

        checkStartsOfJoins();
        if (refusal != null || deadlocked) {
            return SchedulingChoice.blockExecution();
        }

        List<Long> activeScheduleAbleTasks =
                algoInstance.getSchedulableTasks().stream()
                        // Adding 1 here for all further uses of the task ID
                        // A task of the graph that has not started in this run cannot be chosen.
                        .filter((t) -> sameIds || runtimeIds.containsKey(t + 1))
                        .map((t) -> runtimeId(t + 1))
                        .filter(activeTasks::contains)
                        .toList();

        if (activeScheduleAbleTasks.isEmpty()
                && !(algoInstance.getLockWaiters().isEmpty()
                        && algoInstance.getWaitingTasks().isEmpty())) {
            endDeadlock();
            return SchedulingChoice.blockExecution();
        }
        if (assumptionFailed && activeScheduleAbleTasks.isEmpty() && !(mainEnded && isOnlyWaitingForEver(true))) {
            // Main or another task has stopped at its assumption, or waits for one that has. The wait can end in Java.
            endDeadlock();
            return SchedulingChoice.blockExecution();
        }
        if (mainEnded && activeScheduleAbleTasks.isEmpty()) {
            // No other task can run any more: main ends the iteration.
            return SchedulingChoice.task(1L);
        }

        // If the policy is FIFO, return the first active, schedule-able task
        SchedulingChoice<?> next = SchedulingChoice.task(
                switch (policy) {
                    case FIFO -> activeScheduleAbleTasks.isEmpty()
                            ? null
                            : activeScheduleAbleTasks.get(0);
                    case LIFO -> activeScheduleAbleTasks.isEmpty()
                            ? null
                            : activeScheduleAbleTasks.get(activeScheduleAbleTasks.size() - 1);
                    case RANDOM -> {
                        int size = activeScheduleAbleTasks.size();
                        yield size == 0 ? null : activeScheduleAbleTasks.get(random.nextInt(size));
                    }
                });

        // Update it's value based on value tracker in the algo
        if (next != null) {
            super.updateExternalValue(next);
            if (sameIds || next.getTaskId() == null) {
                algoInstance.updateExternalValue(next);
            } else {
                SchedulingChoice<?> inGraph = SchedulingChoice.task(graphId(next.getTaskId()));
                algoInstance.updateExternalValue(inGraph);
                if (inGraph.getValue() != null) {
                    next.setValue(inGraph.getValue());
                }
            }
        }
        return next;
    }

    /**
     * Ends the check if a join waits for a thread whose start is not ordered before the join. In
     * Java there is then an execution in which the join comes first and returns at once, and this
     * strategy does not explore it. Called when the schedule taken from the graph has ended: the
     * last event of the joining task in the graph is then the one before the join. A join that the
     * graph already has was looked at in the execution that added it.
     */
    private void checkStartsOfJoins() {
        for (Map.Entry<Long, Long> join : joinsToCheck.entrySet()) {
            Long joined = join.getValue();
            boolean ordered =
                    graphIds.containsKey(joined)
                            && algoInstance
                                    .getExecutionGraph()
                                    .isStartOrderedBeforeNextEvent(
                                            graphId(joined) - 1, graphId(join.getKey()) - 1);
            if (!ordered) {
                refuseUnorderedJoin();
                break;
            }
        }
        joinsToCheck.clear();
    }

    /** Ends the check at a wait that this strategy does not support. */
    private void refuseUnsupportedWait(JmcRuntimeEvent event) {
        if (!supportsWait()) {
            JmcRefusal.refuse("java.lang.Object.wait() under an estimator of trust");
        }
        if (Boolean.TRUE.equals(event.getParam("onThread"))) {
            // Java notifies all waiting threads when that thread ends; JMC does not.
            JmcRefusal.refuse("java.lang.Object.wait() on a thread, under trust");
        }
        if (event.getParam("timeout") instanceof Long limit && limit != 0) {
            JmcRefusal.refuse("java.lang.Object.wait() with a time limit, under trust");
        }
    }

    /**
     * Whether the strategy explores programs that call {@code Object.wait}.
     *
     * @return {@code true} unless a subclass does not support it
     */
    public boolean supportsWait() {
        return true;
    }

    /** Ends the check at a join that this strategy does not support. */
    private void refuseUnorderedJoin() {
        endUnlessFailed("not supported: " + UNORDERED_JOIN);
    }

    /**
     * Ends the check at the next scheduling step. After the failure of a task only this execution ends:
     * the checker reports a refusal in place of a failure.
     *
     * @param message why the check ends
     */
    private void endUnlessFailed(String message) {
        if (JmcRuntime.hasTaskFailure()) {
            deadlocked = true;
            return;
        }
        // Recorded for the checker too: main can end by another exception when it is stopped.
        JmcRefusal.recordMessage(message);
        refuse(message);
    }

    /**
     * Ends the check if the execution, which is run again, has not repeated what it did before. A
     * failure of a task that came first is reported instead.
     */
    private boolean endsAtReplayDifference() {
        Algo.ReplayDifference difference = algoInstance.getReplayDifference();
        if (difference == null) {
            return false;
        }
        endUnlessFailed(
                difference.unsupported()
                        ? "not supported: " + difference.what()
                        : NOT_REPEATED + difference.what());
        return true;
    }

    /** Why a program would go on in Java where no task can run here, or {@code null}. */
    private String waitThatEndsInJava() {
        if (assumptionFailed && isOnlyWaitingForEver(mainEnded)) {
            return null;
        }
        if (algoInstance.isWaitingForItself()) {
            return "taking a lock or monitor again while holding it, under trust";
        }
        if (!awaitingTermination.isEmpty()) {
            return "awaitTermination of a thread pool in a deadlock, under trust";
        }
        return JmcRuntime.missingWakeUp();
    }

    /**
     * Ends an execution in which no task can run and at least one waits for a lock or for a
     * notification. It is counted as blocked, and the check goes on with the other executions. A task
     * that waits for a lock it holds itself is no deadlock in Java: the check ends with an error, because trust does not
     * count how often a lock is held. It ends with an error too if a task waits in {@code
     * awaitTermination}: in Java the time runs out there and the program goes on. The same holds
     * after an operation that ends a wait in Java but not here, such as {@code Future.cancel}. This
     * holds also after a false assumption, which can depend on what the program does after the wait.
     * The failure of a task that came before is reported instead.
     */
    protected void endDeadlock() {
        String unsupported = waitThatEndsInJava();
        // A refusal would be reported in place of a failure that came before it.
        if (unsupported != null && !JmcRuntime.hasTaskFailure()) {
            // Recorded for the checker too: main can end by another exception when it is stopped.
            JmcRefusal.record(unsupported);
            refuse("not supported: " + unsupported);
            return;
        }
        deadlocked = true;
        deadlocks++;
        List<Long> waiting =
                Stream.concat(
                                algoInstance.getLockWaiters().stream(),
                                algoInstance.getWaitingTasks().stream())
                        .map((t) -> runtimeId(t + 1))
                        .toList();
        if (assumptionFailed) {
            LOGGER.debug("The execution is blocked: an assumption of a task has failed");
        } else if (deadlocks == 1) {
            LOGGER.warn(
                    "Deadlock, or a lock held by a task that has ended: no task can run, and the"
                            + " tasks {} wait for a lock or a notification. The execution is"
                            + " counted as blocked."
                            + " Later ones are only counted.",
                    waiting);
        } else {
            LOGGER.debug("Deadlock: the tasks {} wait for a lock or a notification", waiting);
        }
        algoInstance.exploreLockWaiters();
    }

    /** Whether this is a replay of a recorded trace, which does not track locks after the end of the trace. */
    public boolean isReplay() {
        return recordedTrace != null;
    }

    @Override
    public boolean endedInDeadlock() {
        return deadlocked;
    }

    /** The guiding schedule and a recorded trace have one entry for each event of the graph. */
    @Override
    public boolean needsAnEventInEachStep() {
        return true;
    }

    /**
     * Returns the next choice of a replay. The recorded trace leads to the last event of the
     * recorded execution; its last entry marks the end and names no task. What the program does
     * after that event, such as the assertion that failed, is not in the trace: from there on the
     * active task with the lowest id goes on, which is main while it is active, except for a task that
     * waits for a notification. The replay ends when main does, or when no task can go on.
     *
     * <p>A replay is meant to reach the recorded failure. What a changed program does after the
     * end of the trace need not be an execution of it: locks are not tracked there, and a new
     * symbolic condition gets no result, which ends its task with an error.
     *
     * @return the next choice; without a task if none is left.
     */
    private SchedulingChoice<?> nextReplayedTask() {
        SchedulingChoice<?> recorded =
                recordedTrace.isEmpty() ? SchedulingChoice.end() : recordedTrace.remove(0);
        LOGGER.debug("Returning recorded task: {}", recorded);
        if (recorded.isBlockTask() || recorded.isBlockExecution()) {
            Long blocked = recorded.getTaskId();
            return forTask(recorded, replayedTasks.getOrDefault(blocked, blocked));
        }
        Long task;
        if (recorded.isEnd()) {
            // After the end of main, the others run on; main then ends the replay.
            task =
                    getActiveTasks().stream()
                            .filter(t -> !replayedWaits.containsKey(t))
                            .min(Long::compare)
                            .orElse(mainEnded ? 1L : null);
            if (task == null && (assumptionFailed || !replayedWaits.isEmpty())) {
                return SchedulingChoice.blockExecution();
            }
        } else {
            task = replayedTasks.getOrDefault(recorded.getTaskId(), recorded.getTaskId());
        }
        SchedulingChoice<?> next = SchedulingChoice.task(task);
        if (task != null) {
            super.updateExternalValue(next);
            SchedulingChoiceValue answer = replayedAnswers.remove(task);
            if (answer != null) {
                next.setValue(answer);
            }
        }
        if (recorded.getValue() != null) {
            // The answer to the event that the task reports in this step. The task gets it when
            // it is scheduled again.
            replayedAnswers.put(task, recorded.getValue());
        }
        return next;
    }

    /**
     * Returns the graph id of a task of the current iteration.
     *
     * @param runtimeId the id the runtime gave the task.
     * @return its id in the execution graph; the same id for a task whose start was not seen.
     */
    private Long graphId(Long runtimeId) {
        if (sameIds || runtimeId == null) {
            return runtimeId;
        }
        return graphIds.getOrDefault(runtimeId, runtimeId);
    }

    /**
     * Returns the runtime id of a task of the current iteration.
     *
     * @param graphId the id of the task in the execution graph.
     * @return the id the runtime gave it; the same id for a task that has not started yet.
     */
    private Long runtimeId(Long graphId) {
        if (sameIds || graphId == null) {
            return graphId;
        }
        return runtimeIds.getOrDefault(graphId, graphId);
    }

    /**
     * Gives the task of a start event its graph id.
     *
     * <p>The runtime numbers tasks in the order in which they are constructed, and that order
     * can differ between two runs of the same graph when tasks other than main construct tasks.
     * The graph therefore names a task by who started it and as which of its starts, which is
     * the same in every run that follows the graph.
     *
     * <p>The number of a start is the parameter {@code startNumber} of the event if it has
     * one, and otherwise one more than the highest number its starter has used in this
     * iteration. Counting by arrival is right for tasks started by {@link Thread#start()},
     * whose start events arrive in the order of the starts. It is not stable for starts that
     * may arrive in another order than they were made, such as the workers of several thread
     * pools fed by one task: those need the parameter, and a task that numbers one of its
     * starts has to number all of them. A start number is at least 1 and less than {@link
     * Long#MAX_VALUE}; another one ends the check with an error, and so do two tasks of one
     * execution under the same name.
     *
     * @param start a start event, with runtime ids.
     */
    private void nameStartedTask(JmcRuntimeEvent start) {
        Long task = start.getTaskId();
        Long starter = start.getParam("startedBy");
        Long id = task;
        if (task != null && task != 1L && starter != null) {
            Long starterInGraph = graphId(starter);
            // The number of the start among the starts of its starter: the one the event
            // carries, taken where the start was made, or else the order of arrival here.
            Long nth = start.getParam("startNumber");
            long made = startsMade.getOrDefault(starterInGraph, 0L);
            if (nth == null) {
                // A start counted by arrival takes the number after the highest one in use.
                nth = made + 1L;
            }
            if (nth < 1L || nth == Long.MAX_VALUE) {
                refuse("The number of a start is out of range: start " + nth + " of task "
                        + starter);
                return;
            }
            startsMade.put(starterInGraph, Math.max(made, nth));
            id = graphIdOfStart.get(List.of(starterInGraph, nth));
            if (id == null) {
                id = nextGraphId++;
                graphIdOfStart.put(List.of(starterInGraph, nth), id);
            }
        }
        if (task == null) {
            return;
        }
        Long named = runtimeIds.get(id);
        if (named != null && !named.equals(task)) {
            refuse(
                    "Two tasks of one execution were started under the same name: tasks "
                            + named
                            + " and "
                            + task
                            + " as start "
                            + start.getParam("startNumber")
                            + " of task "
                            + starter);
            return;
        }
        if (sameIds && !task.equals(id)) {
            // From here on the two numberings differ: every task seen so far kept its id.
            sameIds = false;
        }
        graphIds.put(task, id);
        runtimeIds.put(id, task);
        // A start that the graph already has is the start of the same task as in the
        // execution that added it. A start that the graph does not have is a new one,
        // whatever task had that name in a part of an earlier execution that is gone.
        Long earlier = algoInstance.getExecutionGraph().runtimeTaskOfStart(id);
        if (earlier != null && !earlier.equals(task)) {
            idsChanged = true;
        }
    }

    /**
     * Records an error that ends the check. From then on events are dropped and the next
     * scheduling step blocks the execution; the reset of the iteration raises the error.
     *
     * @param message what the strategy cannot go on with.
     */
    private void refuse(String message) {
        if (refusal == null) {
            refusal = HaltCheckerException.error(message);
        }
    }

    /**
     * Returns the event with graph ids in place of runtime ids.
     *
     * @param event an event of the runtime.
     * @return the event itself if no id changes, a copy with the graph ids otherwise.
     */
    private JmcRuntimeEvent inGraphIds(JmcRuntimeEvent event) {
        if (event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
            nameStartedTask(event);
        }
        if (sameIds) {
            return event;
        }
        Map<String, Object> params =
                event.getParams() == null ? new HashMap<>() : new HashMap<>(event.getParams());
        for (String key : TASK_PARAMS) {
            if (params.get(key) instanceof Long other) {
                params.put(key, graphId(other));
            }
        }
        if (event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
            params.put("runtimeTask", event.getTaskId());
        }
        return new JmcRuntimeEvent(event.getType(), graphId(event.getTaskId()), params);
    }

    /**
     * The events on symbolic values. A symbolic variable is named after the runtime id of the
     * task that creates it, and the solver keeps constraints by name from one execution to the
     * next. Once a task has another runtime id than in the execution that added its start to
     * the graph, a constraint kept for it would no longer be about the variable the task uses,
     * so the check ends with an error at such an event.
     */
    private static final Set<JmcRuntimeEvent.Type> SYMBOLIC_EVENTS =
            Set.of(
                    JmcRuntimeEvent.Type.SYMBOLIC_EVENT,
                    JmcRuntimeEvent.Type.SYMB_ARTH_EVENT,
                    JmcRuntimeEvent.Type.SYM_ASSUME_EVENT,
                    JmcRuntimeEvent.Type.SYMB_ASSUME_EVENT,
                    JmcRuntimeEvent.Type.SYMB_ASSERT_EVENT);

    /**
     * The parameters of runtime events that hold the id of another task. {@code
     * workerPreviousTask} is translated for whoever reads it; this strategy does not.
     */
    private static final String[] TASK_PARAMS = {"startedBy", "joinedTask", "workerPreviousTask"};

    /**
     * Returns the choice with the runtime id of its task in place of the graph id.
     *
     * @param choice a choice of the algorithm.
     * @return the choice itself if the id does not change, a copy otherwise.
     */
    private SchedulingChoice<?> inRuntimeIds(SchedulingChoice<?> choice) {
        Long id = choice.getTaskId();
        Long atRuntime = runtimeId(id);
        if (id == null || id.equals(atRuntime)) {
            return choice;
        }
        return forTask(choice, atRuntime);
    }

    /**
     * Returns the choice with another task in place of its own.
     *
     * @param choice a choice that names a task.
     * @param task the task to name instead.
     * @return the choice itself if it names that task already, a copy with its value otherwise.
     */
    static SchedulingChoice<?> forTask(SchedulingChoice<?> choice, Long task) {
        if (task == null || task.equals(choice.getTaskId())) {
            return choice;
        }
        if (choice.isBlockTask()) {
            return SchedulingChoice.blockTask(task);
        }
        SchedulingChoice<?> copy = SchedulingChoice.task(task);
        if (choice.getValue() != null) {
            copy.setValue(choice.getValue());
        }
        return copy;
    }

    /**
     * Updates the active-task trackers and feeds the event to the algorithm (translated via {@link
     * EventFactory}). While replaying a recorded trace, the algorithm is not updated. A symbolic condition of the
     * message-passing API is refused in both cases.
     *
     * @param event the runtime event.
     * @throws HaltTaskException if the current task must halt.
     * @throws HaltExecutionException if the whole execution must halt.
     */
    @Override
    public void updateEvent(JmcRuntimeEvent event)
            throws HaltTaskException, HaltExecutionException {
        if (event.getType() == JmcRuntimeEvent.Type.WAIT_EVENT) {
            refuseUnsupportedWait(event);
        }
        boolean joinOfTheProgram =
                recordedTrace == null
                        && event.getType() == JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT
                        && Boolean.TRUE.equals(event.getParam("joinOfTheProgram"));
        if (joinOfTheProgram && Boolean.TRUE.equals(event.getParam("threadNotStarted"))) {
            // Nobody starts it, or only later, or a pool runs its task, which starts no thread.
            // The scheduling step that follows the request ends the execution.
            refuseUnorderedJoin();
            return;
        }
        if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT && event.getTaskId() == 1L) {
            mainEnded = true;
        }
        // The active-task bookkeeping serves the scheduling decision.
        RegionProfiler.enter(Region.SCHED);
        try {
            super.updateEvent(event);
        } finally {
            RegionProfiler.exit(Region.SCHED);
        }
        if (event.getType() == JmcRuntimeEvent.Type.ASSUME_EVENT
                && Boolean.FALSE.equals(event.getParam("result"))
                && !(this instanceof EstimationStrategy)) {
            // The task waits here for ever; no task sees what its clean-up does.
            waitForEver(event.getTaskId());
            assumptionFailed = true;
        }
        if (event.getType() == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT) {
            // Here and not only in the EventFactory: a replay does not reach that.
            throw JmcRefusal.recorded(new JmcUnsupportedEventException(event.getType(), "trust"));
        }
        if (recordedTrace != null) {
            // If we are replaying a recorded trace, we do not update the algorithm with new events
            if (event.getType() == JmcRuntimeEvent.Type.START_EVENT
                    && event.getTaskId() != null
                    && event.getTaskId() != 1L) {
                replayedTasks.put(replayedTasks.size() + 2L, event.getTaskId());
            } else if (event.getType() == JmcRuntimeEvent.Type.WAIT_EVENT) {
                replayedWaits.put(event.getTaskId(), event.getParam("object"));
            } else if (event.getType() == JmcRuntimeEvent.Type.NOTIFY_EVENT
                    || event.getType() == JmcRuntimeEvent.Type.NOTIFY_ALL_EVENT) {
                // A recorded notify() finds one waiting task at most.
                Object monitor = event.getParam("object");
                replayedWaits.values().removeIf(waitedFor -> waitedFor == monitor);
            }
            LOGGER.debug("Skipping event update during trace replay: {}", event);
            return;
        }
        if (joinOfTheProgram) {
            joinsToCheck.put(event.getTaskId(), event.getParam("waitingTask"));
        } else if (event.getType() == JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT) {
            if (event.getParam(TrackTasks.JOIN_ENDS) != null) {
                // Trust refuses or ends at once every other wait that ends in Java by itself.
                awaitingTermination.add(event.getTaskId());
            }
        } else if (event.getType() == JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT) {
            joinsToCheck.remove(event.getTaskId());
            awaitingTermination.remove(event.getTaskId());
        }
        JmcRuntimeEvent named = inGraphIds(event);
        if (idsChanged && refusal == null && SYMBOLIC_EVENTS.contains(event.getType())) {
            refuse(
                    "Symbolic values are not supported under trust in a program whose tasks"
                            + " are constructed in different orders in different executions:"
                            + " the name of a symbolic variable contains the number the runtime"
                            + " gave its task, which differs between such executions");
        }
        if (refusal != null) {
            // Not thrown here: this is the thread of the task, and a task that ends by an
            // exception leaves the execution without its turn. The event is dropped, the next
            // scheduling step blocks the execution and the reset of the iteration raises the
            // error.
            return;
        }
        Region region =
                RegionProfiler.ON && algoInstance.areWeGuiding() ? Region.REPLAY : Region.EVENT;
        RegionProfiler.enter(region);
        try {
            List<Event> trustEvents = EventFactory.ofWaitOrNotification(named);
            if (trustEvents.isEmpty()) {
                trustEvents = EventFactory.fromRuntimeEvent(named);
            } else if (EventUtils.isNotificationOfOne(trustEvents.get(0))
                    && algoInstance.countWaitingFor(trustEvents.get(0)) > 1) {
                // Which of them wakes is a choice that is not explored. The next scheduling step ends
                // the execution.
                endUnlessFailed("not supported: " + NOTIFY_OF_SEVERAL);
                return;
            }
            if (trustEvents.isEmpty()) {
                algoInstance.noteUnrecorded(named.getType());
            }
            for (Event e : trustEvents) {
                LOGGER.debug("Received event: {}", e);
                try {
                    algoInstance.updateEvent(e);
                } catch (Exception ex) {
                    LOGGER.error("Failed to update event: {}", e, ex);
                    throw new RuntimeException(ex);
                }
                if (endsAtReplayDifference()) {
                    return;
                }
            }
        } finally {
            RegionProfiler.exit(region);
        }
    }

    /** {@inheritDoc} */
    @Override
    public boolean repeatsExecutions() {
        return true;
    }

    /** {@inheritDoc} */
    @Override
    public boolean needsArrayElements() {
        return true;
    }

    /** {@inheritDoc} */
    @Override
    public boolean needsOrderOfPoolTasks() {
        return true;
    }

    /**
     * Whether main has ended in the current iteration.
     *
     * @return {@code true} from main's finish event on
     */
    protected final boolean hasMainEnded() {
        return mainEnded;
    }

    /** {@inheritDoc} */
    @Override
    public boolean runsTasksAfterMain() {
        return true;
    }

    /**
     * Resets per-iteration state, verifying consistency of the explored graph when debugging.
     *
     * @param iteration the iteration index.
     */
    @Override
    public void resetIteration(int iteration) {
        resetIteration(iteration, true);
    }

    /**
     * Resets per-iteration state.
     *
     * @param iteration the iteration index.
     * @param checkConsistency when true (and debug is on), asserts the explored graph is consistent.
     */
    protected void resetIteration(int iteration, boolean checkConsistency) {
        LOGGER.debug("Resetting iteration {} with clearGraph={}", iteration, checkConsistency);
        if (RegionProfiler.ON) {
            ExecutionGraph g = algoInstance.getExecutionGraph();
            RegionProfiler.iterationEnded(g.size(), g.isBlocked());
        }
        super.resetIteration(iteration);
        if (refusal != null) {
            throw refusal;
        }
        if (debug) {
            algoInstance.logStackState();
            // A task that waits for a lock or a notification at the end, or has stopped at an assumption, has no
            // last event.
            if (checkConsistency
                    && !assumptionFailed
                    && algoInstance.getLockWaiters().isEmpty()
                    && algoInstance.getWaitingTasks().isEmpty()
                    && !algoInstance.getExecutionGraph().checkExtensiveConsistency()) {
                throw HaltCheckerException.error("Explored an inconsistent execution graph");
            }
            algoInstance.writeExecutionGraphToFile(
                    Paths.get(this.reportPath, "iteration-complete-" + iteration + ".json")
                            .toString());
        }
    }

    /**
     * Returns the algorithm's current execution graph (used in tests and debugging).
     *
     * @return the current execution graph.
     */
    public ExecutionGraph getExecutionGraph() {
        return algoInstance.getExecutionGraph();
    }

    /** The items that are left can all lead to inconsistent graphs, so the next execution is searched for. */
    @Override
    public boolean hasUnexplored() {
        return algoInstance.hasUnexplored();
    }

    /**
     * Tears down the strategy at the end of a run and, if the tree logger is enabled, writes the
     * exploration-tree report.
     *
     * @param report the model-checker report.
     */
    @Override
    public void teardown(JmcModelCheckerReport report) {
        super.teardown(report);
        algoInstance.teardown(report);
        if (deadlocks > 0) {
            LOGGER.warn(
                    "Executions that ended with tasks waiting for a lock or a notification: {}",
                    deadlocks);
        }
        StringBuilder tLogger = algoInstance.getTreeLog();
        StringBuilder inConGraphLogger = algoInstance.getInconsistentGraphLog();
        StringBuilder blockedGraphLogger = algoInstance.getBlockedGraphLog();
        StringBuilder leafSizeLogger = algoInstance.getLeafSizeLog();
        if (tLogger != null) {
            recordTreeLoggger(tLogger, inConGraphLogger, blockedGraphLogger, leafSizeLogger);
        }
    }

    /**
     * Appends the inconsistent-graph, blocked-graph, and leaf-size sections to the tree log and
     * writes it to {@code trust-tree-logger.txt} under the report path.
     *
     * @param tLogger the main tree log.
     * @param inConGraphLogger the inconsistent-graph log (may be {@code null}).
     * @param blockedGraphLogger the blocked-graph log (may be {@code null}).
     * @param leafSizeLogger the leaf-size log (may be {@code null}).
     */
    private void recordTreeLoggger(StringBuilder tLogger, StringBuilder inConGraphLogger, StringBuilder blockedGraphLogger, StringBuilder leafSizeLogger) {
        if (inConGraphLogger != null) {
            tLogger.append(System.lineSeparator()).append("$INCONSISTENT GRAPH:").append(System.lineSeparator()).append(inConGraphLogger);
        }
        if (blockedGraphLogger != null) {
            tLogger.append(System.lineSeparator()).append("$BLOCKED GRAPH:").append(System.lineSeparator()).append(blockedGraphLogger);
        }
        if (leafSizeLogger != null) {
            tLogger.append(System.lineSeparator()).append("$LEAF SIZE LOG:").append(System.lineSeparator()).append(leafSizeLogger);
        }
        String filePath = Paths.get(this.reportPath, "trust-tree-logger.txt").toString();
        LOGGER.info("Recording tree logger to {}", filePath);
        FileUtil.unsafeStoreToFile(filePath, tLogger.toString());
    }

    /**
     * Serializes the current consistent execution graph's schedule to {@code replay_trace.json}; called by
     * the model checker when a violation is found so the interleaving can be reproduced.
     *
     * @throws JmcCheckerException if the schedule cannot be written.
     */
    @Override
    public void recordTrace() throws JmcCheckerException {
        if (refusal != null) {
            // The execution was ended by an error of the check: whatever the program made of
            // its own end is not a result, and there is no trace of one to record.
            throw refusal;
        }
        String filePath = Paths.get(this.reportPath, "replay_trace.json").toString();
        LOGGER.info("Recording trace to {}", filePath);
        algoInstance.recordTaskSchedule(filePath);
    }

    /**
     * Loads {@code replay_trace.json} into {@link #recordedTrace} so the next iteration replays it.
     *
     * <p>The trace has the results of symbolic conditions, not the concrete values of symbolic
     * variables: a program that reads such a value can get another one in the replay.
     *
     * @throws JmcCheckerException if the schedule cannot be read.
     */
    @Override
    public void replayRecordedTrace() throws JmcCheckerException {
        replayedTasks.clear();
        replayedAnswers.clear();
        replayedWaits.clear();
        recordedTrace =
                FileUtil.readTaskSchedule(Paths.get(this.reportPath, "replay_trace.json").toString());
    }

    /** The fallback policy for choosing among schedulable active tasks when not guiding. */
    public enum SchedulingPolicy {
        /** Pick the schedulable active task with the lowest id in the execution graph. */
        FIFO,
        /** Pick a uniformly random schedulable active task. */
        RANDOM,
        /** Pick the schedulable active task with the highest id in the execution graph. */
        LIFO,
        // TODO : add RR
    }

    /** {@inheritDoc} Not for a subclass: an estimate does not know of an initializer that belongs to one task. */
    @Override
    public StaticInitRules staticInitRules() {
        return getClass() == TrustStrategy.class ? StaticInitRules.SAME_EVENTS : StaticInitRules.NONE;
    }
}
