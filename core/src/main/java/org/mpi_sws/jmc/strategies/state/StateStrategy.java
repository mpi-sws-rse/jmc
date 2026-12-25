package org.mpi_sws.jmc.strategies.state;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.consistency.TaskClocks;
import org.mpi_sws.jmc.mp.consistency.VectorClock;
import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Envelope;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.semantics.Buffers;
import org.mpi_sws.jmc.mp.semantics.Delivery;
import org.mpi_sws.jmc.mp.semantics.Pending;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.GraphRecorder;
import org.mpi_sws.jmc.mp.state.Identity;
import org.mpi_sws.jmc.mp.state.LocalKey;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.mp.state.StateKey;
import org.mpi_sws.jmc.mp.state.StateStore;
import org.mpi_sws.jmc.mp.state.TaskTrace;
import org.mpi_sws.jmc.mp.state.TraceEvent;
import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.strategies.mp.MpAwareStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The explicit-state strategy for message-passing programs, registered as {@code "mp-state"}: an
 * exhaustive depth-first search over the program's states that visits each state once.
 *
 * <p><b>What a state is.</b> The processes of a program are threads whose state cannot be read. The
 * strategy sees every event a task raises and gives every answer, so it keeps, per task, the trace of
 * its events and answers; a task is deterministic, so its trace (with the context it was started in)
 * determines its state. A global state is the traces of all tasks and the pending messages
 * ({@link StateKey}). The search itself, the set of visited states and the keys are in
 * {@code org.mpi_sws.jmc.mp.state}; this class turns runtime events into traces and the search's
 * decisions into scheduling choices.
 *
 * <p><b>Stable configurations and decisions</b> ({@link Granularity#BIG_STEP}, the default). A task
 * waits when it has raised a receive or a nondeterministic choice that is not answered, an
 * {@code mbox} send that is not emitted yet, or a request nothing answers (an await of a process that
 * ended blocked, a failed assume, main's final request). The strategy runs every task that does not
 * wait, lowest id first, until all wait or are inside an await: a <em>stable configuration</em>.
 * There it asks the search, which picks one <em>decision</em>: a waiting receive reads one of the
 * messages {@link Delivery#deliverable} allows, or nothing if it is non-blocking; a choice takes an
 * index; a deferred send is emitted; main's final request is answered (only when nothing else can
 * be decided). A send under {@code asyn}, {@code p2p} or {@code cd}, a creation, a start, a finish
 * and an await are not decisions: executing them as early as possible loses no behaviour. An
 * {@code mbox} send is a decision because the order of emissions to one destination is observable.
 * Under {@link Granularity#EVENT} every step of every task is a decision; this is the reference the
 * big steps are checked against. Its paths are all the interleavings of the tasks' steps, so it is
 * meant for small programs with {@link Store#FINE}, which visits each concrete configuration once.
 *
 * <p><b>One iteration.</b> The runtime executes the program from its start in every iteration. The
 * iteration first repeats the decisions recorded on the search's stack, then goes on into states not
 * visited before. It ends when it reaches a visited state (a <em>cut</em>), a state without decisions
 * (a <em>terminal</em> state: complete, or blocked if some task waits for what cannot come), a budget,
 * or an error. A program that behaves differently when repeated is reported as a drift, an error.
 * The run ends ({@link HaltCheckerException#ok()} from {@link #initIteration}) when the search has no
 * decision left; {@link #status()} says how.
 *
 * <p><b>Ending an iteration early.</b> One task per scheduling step, every process before main:
 * a process that can run is resumed, lowest id first; when none can, the process with the greatest
 * id among those paused on a request or a deferred send is blocked. A resumed task is dealt with at
 * its next event: a request is blocked in its turn; a start, a finish, an await request and the
 * completion of an await pass; any other event stops the task, which then counts as ended blocked.
 * A task inside an await is never blocked itself: it resumes when its target has ended, and if the
 * target ended blocked it raises a request of its own, which is blocked in its turn. So no task
 * returns from an await whose target did not finish, and what a task executes while the iteration is
 * being ended is what it would execute anyway between two events. An error that comes up then (a
 * failure of a process or of main, an await that closes a cycle) is therefore an error of the
 * program and is reported, with the decisions of the iteration as its path. Main is last, whether it
 * can run or is paused: once main has ended the scheduler is not asked again, and a process still
 * paused then is left to the runtime's reset, which ends it. That is also what happens when main
 * itself fails: the check ends with that iteration. An error of the iteration reaches main at its
 * next event, or as the answer to its request. Main may fail by itself before that event: the
 * checker then reports main's failure, {@link #errorMessage()} the iteration's first error; both
 * are errors of the program, on the same path.
 *
 * <p><b>Lifecycle rules.</b> When main finishes, every process that is not a daemon must have been
 * awaited, by main or by a process main awaited (and so on); a process that merely happens to have
 * finished is not enough, so that the verdict does not depend on the schedule. A process created and
 * never started is an error when main finishes and at a terminal state. An await that would close a
 * cycle of awaits is refused when it is requested. A failure of a process is the iteration's error.
 * Daemons are never awaited; a program with daemons ends through main's final request.
 *
 * <p><b>Restrictions.</b> The program uses only the message-passing API (any other event is refused).
 * A task must get the same id in every iteration, which holds when only main creates tasks; the run
 * fails otherwise. Clocks are kept only if the program uses {@code cd}: the first {@code cd} event of
 * a run without clocks restarts the search with clocks.
 *
 * <p><b>Guards</b> are evaluated here, on the scheduler's thread, each time the decisions of a stable
 * configuration are computed. A guard that throws is an error of the iteration. A guard must not call
 * the runtime (send, receive, choose, spawn, await); this is the program's obligation and is not
 * detected.
 */
public class StateStrategy extends TrackActiveTasksStrategy implements MpAwareStrategy {

    private static final Logger LOGGER = LogManager.getLogger(StateStrategy.class);

    /** How much of the execution is one decision. */
    public enum Granularity {
        /** A task runs to its next decision point; only receives, choices and mbox sends are decisions. */
        BIG_STEP,
        /** Every step of every task is a decision. */
        EVENT
    }

    /** Which states the search remembers, and how it compares them. */
    public enum Store {
        /**
         * No state is remembered: every path is executed to its end. Keys are of the identity the options
         * name ({@link Identity#FINE} unless stated).
         */
        OFF,
        /** States are remembered and compared with {@link Identity#FINE}. */
        FINE,
        /** States are remembered and compared with {@link Identity#VALUE}. */
        VALUE
    }

    /**
     * The options of a run.
     *
     * @param granularity what a decision is
     * @param store which states are remembered
     * @param identity the identity of the keys: that of the store, or either one without a store
     * @param recordGraphs whether the execution graph of every terminal execution is kept
     * @param maxDepth the greatest number of decisions on a path
     * @param maxStates the greatest number of states recorded
     * @param maxEagerSteps the greatest number of task steps between two stable configurations
     * @param maxMillis the wall time after which no new iteration starts; 0 for none
     */
    public record Options(
            Granularity granularity, Store store, Identity identity, boolean recordGraphs, int maxDepth,
            long maxStates, int maxEagerSteps, long maxMillis) {

        /** Checks that the store, if any, merges by the identity the keys are built with. */
        public Options {
            Objects.requireNonNull(granularity, "granularity");
            Objects.requireNonNull(store, "store");
            Objects.requireNonNull(identity, "identity");
            if (store == Store.VALUE && identity != Identity.VALUE
                    || store == Store.FINE && identity != Identity.FINE) {
                throw new IllegalArgumentException("store " + store + " needs keys of the same identity, not "
                        + identity);
            }
        }

        /**
         * Options whose keys have the identity of the store ({@code FINE} without a store).
         *
         * @param granularity what a decision is
         * @param store the visited-state store
         * @param recordGraphs whether to keep the graphs of terminal executions
         * @param maxDepth the greatest number of decisions on a path
         * @param maxStates the greatest number of states
         * @param maxEagerSteps the greatest number of task resumptions between two stable configurations
         * @param maxMillis the time limit in milliseconds, or 0 for none
         */
        public Options(
                Granularity granularity, Store store, boolean recordGraphs, int maxDepth, long maxStates,
                int maxEagerSteps, long maxMillis) {
            this(granularity, store, store == Store.VALUE ? Identity.VALUE : Identity.FINE, recordGraphs,
                    maxDepth, maxStates, maxEagerSteps, maxMillis);
        }

        /** The defaults: big steps, value identity, no graphs, generous budgets, no time limit. */
        public static final Options DEFAULT =
                new Options(Granularity.BIG_STEP, Store.VALUE, false, 100_000, Long.MAX_VALUE, 1_000_000, 0L);

        /**
         * These options with another granularity and store. The keys take the identity of the new store
         * ({@code FINE} without a store), whatever the identity of these options.
         *
         * @param g the granularity
         * @param s the store
         * @return the new options
         */
        public Options with(Granularity g, Store s) {
            return new Options(g, s, recordGraphs, maxDepth, maxStates, maxEagerSteps, maxMillis);
        }

        /**
         * These options without a store and with keys of the given identity. The terminal keys of such a
         * run are the images, under that identity, of every terminal configuration of the program.
         *
         * @param id the identity of the keys
         * @return the new options
         */
        public Options withoutStore(Identity id) {
            return new Options(granularity, Store.OFF, id, recordGraphs, maxDepth, maxStates, maxEagerSteps,
                    maxMillis);
        }

        /**
         * These options with graph recording on or off.
         *
         * @param on whether to keep the graphs of terminal executions
         * @return the new options
         */
        public Options withGraphs(boolean on) {
            return new Options(granularity, store, identity, on, maxDepth, maxStates, maxEagerSteps, maxMillis);
        }
    }

    /** What a waiting task waits on. */
    private enum WaitKind {
        RECV, CHOICE, DEFERRED_SEND, AWAIT_OF_BLOCKED, ASSUME, DRAIN, ENDING
    }

    /**
     * A waiting task's request. The annotation is the visibility the call gave a send or a receive; it is
     * written on the event of a recorded graph and is no part of a state.
     */
    private record Waiting(
            WaitKind kind, CommunicationModel model, Predicate<MpMessage> guard, boolean blocking, int optionCount,
            Envelope envelope, Annotation annotation) {

        Waiting(
                WaitKind kind, CommunicationModel model, Predicate<MpMessage> guard, boolean blocking,
                int optionCount, Envelope envelope) {
            this(kind, model, guard, blocking, optionCount, envelope, Annotation.DEFAULT);
        }
    }

    private static final long MAIN = 1L;
    /** The message of a failure of main whose text the checker did not report. */
    private static final String MAIN_FAILED = "the program's main failed";

    private final Options options;
    private final Identity identity;

    // ---- across iterations
    private Search search;
    private boolean clocksOn;
    private final Map<String, Long> idOfPath = new HashMap<>();
    private final Map<GraphCanon, ExecutionGraph> completeGraphs = new HashMap<>();
    private final Map<GraphCanon, ExecutionGraph> blockedGraphs = new HashMap<>();
    private final Map<StateKey, Boolean> terminalBlockedByKey = new HashMap<>();
    private StateKey lastKey;
    private JmcModelCheckerReport report;
    private int blockedIterations;
    private long startMillis;
    private String errorMessage;
    /** Whether {@link #errorMessage} waits for the checker's text of a failure of main, read at the teardown. */
    private boolean mainMessagePending;

    // ---- one iteration
    private Buffers buffers;
    private TaskClocks clocks = TaskClocks.EMPTY;
    private final Map<Long, Long> sendCount = new HashMap<>();
    private final Map<Long, TaskTrace> traces = new TreeMap<>();
    private final TreeMap<Long, Waiting> waiting = new TreeMap<>();
    private final Map<Long, SchedulingChoiceValue> answers = new HashMap<>();
    private final Map<Decision, Pending> candidates = new HashMap<>();
    private List<Object> transcript = new ArrayList<>();
    private final Map<Long, String> pathOf = new HashMap<>();
    private final Map<String, Integer> childCount = new HashMap<>();
    private final Set<Long> created = new TreeSet<>();
    private final Set<Long> notStarted = new TreeSet<>();
    private final Set<Long> daemons = new TreeSet<>();
    private final Map<Long, Set<Long>> awaited = new HashMap<>();
    private final Map<Long, Long> awaiting = new HashMap<>();
    private final Set<Long> finished = new TreeSet<>();
    private final List<Decision> replay;
    private int replayAt;
    private boolean replayEnded;
    private final List<Decision> fired = new ArrayList<>();
    private boolean lateError;
    private List<Decision> latePath = List.of();
    private GraphRecorder recorder;
    private int eagerSteps;
    /** The iteration is being ended: tasks are unwound, nothing is traced. */
    private boolean ending;
    /** The iteration reached a terminal state whose graph is to be kept when it has unwound. */
    private boolean terminalReached;
    private boolean terminalBlocked;
    /** Main's final request is being answered: the other waiting tasks are blocked first. */
    private boolean draining;
    private boolean drained;
    private boolean iterationOpen;
    private boolean searchClosed;
    private boolean restart;
    private HaltExecutionException fault;
    private boolean delivered;

    /**
     * Creates the strategy with the default options.
     *
     * @param seed unused (the search is deterministic); accepted for the factory's signature
     * @param reportPath unused
     */
    public StateStrategy(Long seed, String reportPath) {
        this(Options.DEFAULT);
    }

    /**
     * Creates the strategy.
     *
     * @param options the options of the run
     */
    public StateStrategy(Options options) {
        this(options, null);
    }

    /**
     * Creates the strategy for the replay of one path: a single execution that takes, at each stable
     * configuration, the next decision of {@code path}. The run ends with the error the path leads to, if
     * any (decisions of the path after the error are not examined); with {@code COMPLETE} if the path
     * ends in a terminal configuration; and with an error whose message starts with
     * {@code "mp-state replay:"} if a decision of the path is not enabled, if the execution ends with
     * decisions of the path left over, or if the path ends with decisions enabled and ending the
     * iteration there brings up no error.
     *
     * @param options the options of the run that produced the path
     * @param path the decisions to take, in order (for example a {@link #counterexample()}), or
     *     {@code null} for a search
     */
    public StateStrategy(Options options, List<Decision> path) {
        this.replay = path == null ? null : List.copyOf(path);
        this.options = options;
        this.identity = options.identity();
        this.search = newSearch();
    }

    private Search newSearch() {
        return new Search(options.store() == Store.OFF ? null : new StateStore(), options.maxDepth(),
                options.maxStates());
    }

    // ------------------------------------------------------------------ iteration boundaries

    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report) throws HaltCheckerException {
        super.initIteration(iteration, report);
        this.report = report;
        if (iteration == 0) {
            startMillis = System.currentTimeMillis();
        }
        if (options.maxMillis() > 0 && System.currentTimeMillis() - startMillis > options.maxMillis()) {
            search.stop();
        }
        if (search.status() != Search.Status.RUNNING) {
            throw HaltCheckerException.ok();
        }
        clearIteration();
        search.beginIteration();
        iterationOpen = true;
        searchClosed = false;
    }

    private void clearIteration() {
        buffers = Buffers.empty(clocksOn);
        clocks = TaskClocks.EMPTY;
        sendCount.clear();
        traces.clear();
        waiting.clear();
        answers.clear();
        candidates.clear();
        transcript = new ArrayList<>();
        pathOf.clear();
        childCount.clear();
        created.clear();
        created.add(MAIN);
        notStarted.clear();
        daemons.clear();
        awaited.clear();
        awaiting.clear();
        finished.clear();
        fired.clear();
        replayAt = 0;
        replayEnded = false;
        recorder = options.recordGraphs() ? new GraphRecorder() : null;
        eagerSteps = 0;
        ending = false;
        terminalReached = false;
        terminalBlocked = false;
        draining = false;
        drained = false;
        restart = false;
        fault = null;
        delivered = false;
        pathOf.put(MAIN, "main");
    }

    @Override
    public void resetIteration(int iteration) {
        // Before the runtime wakes the tasks still paused: their late events must be ignored.
        MpThread.newEpoch();
        super.resetIteration(iteration);
        boolean recorded = report != null && report.getErrorIteration() != null
                && report.getErrorIteration() == iteration;
        HaltExecutionException f = fault;
        if (iterationOpen) {
            iterationOpen = false;
            if (f == null && !recorded && replayEnded) {
                f = HaltExecutionException.error("mp-state replay: the path ended after " + replayAt
                        + " decisions with decisions still enabled and no error");
                errorMessage = f.getMessage();
                closeSearchOnError();
            } else if (f != null || recorded) {
                // Possibly an error the strategy did not raise itself: the program's main failed.
                closeSearchOnError();
                if (errorMessage == null) {
                    // The checker's text starts with the iteration's number, which a replay does not share.
                    if (f != null) {
                        errorMessage = f.getMessage();
                    } else if (report.getErrorMessage() != null) {
                        errorMessage = report.getErrorMessage().replaceFirst("^Halting execution: \\d+ due to ", "");
                    } else {
                        // Main failed by a throwable other than an assertion: the checker writes its
                        // message into the report only after this reset; it is read at the teardown.
                        errorMessage = MAIN_FAILED;
                        mainMessagePending = true;
                    }
                }
            } else if (restart) {
                search = newSearch();
                completeGraphs.clear();
                blockedGraphs.clear();
                terminalBlockedByKey.clear();
                blockedIterations = 0;
            } else if (search.status() == Search.Status.RUNNING) {
                if (!searchClosed) {
                    // Main ended the iteration by a path the strategy did not see as a state.
                    f = HaltExecutionException.error("mp-state: the execution ended outside a stable configuration");
                    closeSearchOnError();
                    errorMessage = f.getMessage();
                } else {
                    if (terminalReached && recorder != null) {
                        ExecutionGraph g = recorder.build();
                        (terminalBlocked ? blockedGraphs : completeGraphs).putIfAbsent(g.canon(), g);
                    }
                    if (terminalReached && terminalBlocked) {
                        blockedIterations++;
                        if (report != null) {
                            report.setBlockedIterations(blockedIterations);
                        }
                    }
                    search.endIteration();
                }
            }
        }
        fault = null;
        if (f != null && !recorded) {
            // The checker did not hear of this iteration's error: raise it here, as a last resort.
            throw f;
        }
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        super.teardown(report);
        report.setBlockedIterations(blockedIterations);
        if (mainMessagePending) {
            mainMessagePending = false;
            if (report.getErrorMessage() != null) {
                errorMessage = report.getErrorMessage().replaceFirst("^Model checking failed with ", "");
            }
        }
    }

    // ------------------------------------------------------------------ events

    @Override
    public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
        long task = event.getTaskId();
        if (fault != null && !delivered && task == MAIN) {
            delivered = true;
            throw fault;
        }
        JmcRuntimeEvent.Type type = event.getType();
        if (type == JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT) {
            // Refused before the task tracker sees the request: a refused awaiter registered as waiting
            // would be listed as active again when its target ends, and a later await of it would wait
            // for a task that has finished. Checked while an iteration is being ended too: the awaiter
            // would enter a JVM join that never returns.
            refuseAwaitCycle(task, event);
        }
        super.updateEvent(event);
        if (type == JmcRuntimeEvent.Type.FINISH_EVENT) {
            finished.add(task);
        }
        if (ending) {
            switch (type) {
                // The awaits are followed, for the cycle check.
                case JOIN_REQUEST_EVENT -> awaiting.put(task, event.getParam("waitingTask"));
                case JOIN_COMPLETE_EVENT -> awaiting.remove(task);
                // What a task does between two events is a step of the program wherever it happens, so a
                // failure is the program's error here too.
                case FINISH_EVENT ->
                {
                    if (task != MAIN && Boolean.TRUE.equals(param(event, "failed"))) {
                        latch("process " + task + " failed: " + param(event, "failure"));
                    }
                }
                // Unwinding: a request must still be parked so that it is blocked in its turn.
                case MP_RECV_REQUEST_EVENT, ND_EVENT ->
                        waiting.put(task, new Waiting(WaitKind.ENDING, null, null, true, 0, null));
                case START_EVENT ->
                {
                }
                // Any other event stops its task here, so that a task that never reaches a request
                // (a loop of sends, say) cannot keep the ended iteration alive.
                default -> throw HaltTaskException.blocked(task);
            }
            return;
        }
        switch (type) {
            case TASK_CREATED_EVENT -> onCreated(task, event);
            case START_EVENT -> onStart(task, event);
            case FINISH_EVENT -> onFinish(task, event);
            case JOIN_REQUEST_EVENT -> onAwaitRequest(task, event);
            case JOIN_COMPLETE_EVENT -> onAwaitComplete(task, event);
            case MP_SEND_EVENT -> onSend(task, event);
            case MP_RECV_REQUEST_EVENT -> onRequest(task, event);
            case ND_EVENT ->
            {
                int n = event.getParam("optionCount");
                park(task, new Waiting(WaitKind.CHOICE, null, null, true, n, null), TraceEvent.chooseRequest(n));
            }
            default -> fail("task " + task + " raised " + type + ", which is not an event of the message-passing"
                    + " API; mp-state runs programs that use only that API", task == MAIN);
        }
    }

    private void onCreated(long task, JmcRuntimeEvent event) {
        Long child = param(event, "createdTask") instanceof Long c ? c : null;
        if (child == null) {
            fail("a creation event of task " + task + " names no task", task == MAIN);
            return;
        }
        String parentPath = pathOf.get(task);
        int index = childCount.merge(parentPath, 1, Integer::sum) - 1;
        String path = parentPath + "/" + index;
        Long known = idOfPath.putIfAbsent(path, child);
        if (known != null && !known.equals(child)) {
            fail("the task created as " + path + " has id " + child + " in this execution and had id " + known
                    + " in an earlier one; mp-state needs every task to get the same id in every execution"
                    + " (create all tasks from main)", task == MAIN);
        }
        pathOf.put(child, path);
        created.add(child);
        notStarted.add(child);
        if (Boolean.TRUE.equals(param(event, "daemon"))) {
            daemons.add(child);
        }
        traces.put(child, TaskTrace.ofCreated(identity));
        record(task, TraceEvent.create(child));
    }

    private void onStart(long task, JmcRuntimeEvent event) {
        if (task == MAIN) {
            traces.put(MAIN, TaskTrace.ofMain(identity));
            return;
        }
        TaskTrace own = traces.get(task);
        Long starter = event.getParam("startedBy");
        if (own == null || starter == null || !traces.containsKey(starter)) {
            fail("task " + task + " was not created through the message-passing API", false);
            return;
        }
        notStarted.remove(task);
        record(starter, TraceEvent.start(task));
        own.start(traces.get(starter).key());
        if (clocksOn) {
            clocks = clocks.spawn(starter, task);
        }
        if (recorder != null) {
            recorder.started(task, starter);
        }
    }

    private void onFinish(long task, JmcRuntimeEvent event) {
        boolean failed = Boolean.TRUE.equals(param(event, "failed"));
        record(task, TraceEvent.finish(failed));
        if (task != MAIN) {
            if (failed) {
                latch("process " + task + " failed: " + param(event, "failure"));
            }
            return;
        }
        // Main finished: the lifecycle rules, then the last state of the execution.
        if (!notStarted.isEmpty()) {
            fail("process(es) " + notStarted + " were created and never started", true);
        }
        if (!daemons.isEmpty() && !drained) {
            fail("daemons were spawned but main did not end through MpProcess.runMain", true);
        }
        Set<Long> joined = new TreeSet<>();
        List<Long> todo = new ArrayList<>(awaited.getOrDefault(MAIN, Set.of()));
        while (!todo.isEmpty()) {
            long t = todo.remove(todo.size() - 1);
            if (joined.add(t)) {
                todo.addAll(awaited.getOrDefault(t, Set.of()));
            }
        }
        Set<Long> missing = new TreeSet<>(created);
        missing.remove(MAIN);
        missing.removeAll(daemons);
        missing.removeAll(joined);
        if (!missing.isEmpty()) {
            fail("main returned without process(es) " + missing + " having been awaited; every process that is"
                    + " not a daemon must be awaited, by main or by a process that main awaits", true);
        }
        if (replay != null && replayAt < replay.size()) {
            fail(replayLeftOver(), true);
        }
        Search.Step step = stable(List.of());
        if (step.kind() == Search.Step.Kind.TERMINAL) {
            terminalReached = true;
            terminalBlockedByKey.put(lastKey, terminalBlocked);
            search.terminal(terminalBlocked);
        } else if (step.kind() == Search.Step.Kind.DRIFT) {
            fail("mp-state: the program is not deterministic: " + step.message(), true);
        }
        searchClosed = true;
        ending = true;
    }

    private void onAwaitRequest(long task, JmcRuntimeEvent event) {
        Long target = event.getParam("waitingTask");
        awaiting.put(task, target);
        // Part of the task's key: between the request and the completion nothing else tells the two
        // configurations apart when every step is a decision.
        TraceEvent request = TraceEvent.awaitRequest(target);
        traces.get(task).request(request);
        transcript.add(List.of(task, request.key(Identity.FINE)));
    }

    /** Fails the iteration if this await request closes a cycle of awaits (a chain of length 0 included). */
    private void refuseAwaitCycle(long task, JmcRuntimeEvent event) {
        Long target = event.getParam("waitingTask");
        Long t = target;
        while (t != null && t != task) {
            t = awaiting.get(t);
        }
        if (t != null) {
            fail("task " + task + " awaits task " + target + ", which (through a chain of awaits) awaits task "
                    + task + ": an await cycle", task == MAIN);
        }
    }

    private void onAwaitComplete(long task, JmcRuntimeEvent event) {
        Long target = event.getParam("joinedTask");
        awaiting.remove(task);
        awaited.computeIfAbsent(task, k -> new TreeSet<>()).add(target);
        record(task, TraceEvent.await(target));
        if (clocksOn) {
            clocks = clocks.join(task, target);
        }
        if (recorder != null) {
            recorder.joined(task, target);
        }
    }

    private void onSend(long task, JmcRuntimeEvent event) {
        CommunicationModel model = event.getParam("model");
        Tid dst = event.getParam("dst");
        MpMessage value = event.getParam("value");
        if (!created.contains(dst.raw())) {
            fail("a send names task " + dst.raw() + ", which no process of this execution has", task == MAIN);
        }
        if (needsClocks(model)) {
            return;
        }
        long index = sendCount.merge(task, 1L, Long::sum) - 1;
        Envelope envelope = new Envelope(Tid.of(task), index, Tid.of(dst.raw()), model, value);
        if (model == CommunicationModel.MBOX && options.granularity() == Granularity.BIG_STEP) {
            park(task, new Waiting(WaitKind.DEFERRED_SEND, model, null, true, 0, envelope, annotationOf(event)),
                    TraceEvent.deferredSend(model, dst.raw(), ValueKey.of(value), index));
        } else {
            emit(task, envelope, annotationOf(event));
        }
    }

    /** The visibility an event's call gave it; {@code DEFAULT} for an event without the parameter. */
    private static Annotation annotationOf(JmcRuntimeEvent event) {
        return param(event, "annotation") instanceof Annotation a ? a : Annotation.DEFAULT;
    }

    private void emit(long task, Envelope e, Annotation annotation) {
        VectorClock stamp = null;
        if (clocksOn) {
            TaskClocks.Emission emission = clocks.emit(task);
            clocks = emission.clocks();
            stamp = emission.stamp();
        }
        buffers = buffers.emit(e, stamp);
        record(task, TraceEvent.send(e.model(), e.dst().raw(), ValueKey.of(e.value()), e.sendIndex()));
        if (recorder != null) {
            recorder.send(task, e.sendIndex(), e.model(), e.dst(), e.value(), annotation);
        }
    }

    private void onRequest(long task, JmcRuntimeEvent event) {
        CommunicationModel model = event.getParam("model");
        Predicate<MpMessage> guard = event.getParam("guard");
        boolean blocking = Boolean.TRUE.equals(event.getParam("blocking"));
        Object target = param(event, "awaitOfBlocked");
        if (target != null) {
            park(task, new Waiting(WaitKind.AWAIT_OF_BLOCKED, null, null, true, 0, null),
                    TraceEvent.awaitOfBlocked(target instanceof Long l ? l : -1L));
        } else if (Boolean.TRUE.equals(param(event, "assume"))) {
            park(task, new Waiting(WaitKind.ASSUME, null, null, true, 0, null), TraceEvent.assume());
        } else if (param(event, "drainDaemons") != null) {
            park(task, new Waiting(WaitKind.DRAIN, null, null, true, 0, null), TraceEvent.drain());
        } else if (needsClocks(model)) {
            // The iteration is being ended for the restart: this request is blocked in its turn.
            waiting.put(task, new Waiting(WaitKind.ENDING, null, null, true, 0, null));
        } else {
            park(task, new Waiting(WaitKind.RECV, model, guard, blocking, 0, null, annotationOf(event)),
                    TraceEvent.recvRequest(model, blocking));
        }
    }

    /** Whether this event needs clocks the run does not keep; if so the search is restarted with them. */
    private boolean needsClocks(CommunicationModel model) {
        if (model != CommunicationModel.CD || clocksOn) {
            return false;
        }
        LOGGER.info("mp-state: the program uses cd; restarting the search with clocks");
        clocksOn = true;
        restart = true;
        searchClosed = true;
        ending = true;
        return true;
    }

    private void park(long task, Waiting w, TraceEvent request) {
        waiting.put(task, w);
        traces.get(task).request(request);
        transcript.add(List.of(task, request.key(Identity.FINE)));
    }

    private void record(long task, TraceEvent event) {
        TaskTrace t = traces.get(task);
        if (t != null) {
            t.append(event);
        }
        transcript.add(List.of(task, event.key(Identity.FINE)));
    }

    // ------------------------------------------------------------------ faults

    /** Records the iteration's error and throws it on the calling thread. */
    private void fail(String message, boolean onMain) {
        latch(message);
        if (onMain) {
            delivered = true;
        }
        throw fault;
    }

    /**
     * Tells the search that the open iteration failed. If the search has already closed the iteration
     * (the error came up while the iteration was being ended), the search cannot take it: the strategy
     * then keeps the error and the decisions of the iteration itself, and stops the search.
     */
    private void closeSearchOnError() {
        if (!searchClosed) {
            searchClosed = true;
            try {
                search.error();
            } catch (IllegalStateException e) {
                search.stop();
            }
        }
        if (search.status() != Search.Status.ERROR && search.status() != Search.Status.DRIFT) {
            search.stop();
            restart = false;
            lateError = true;
            latePath = List.copyOf(fired);
        }
    }

    /**
     * Records the iteration's error (the first one only); main receives it on its next event, or as the
     * answer to its request when the other tasks have been ended.
     */
    private void latch(String message) {
        if (fault != null) {
            return;
        }
        LOGGER.error("mp-state fault: {}", message);
        fault = HaltExecutionException.error(message);
        delivered = false;
        errorMessage = message;
        closeSearchOnError();
        ending = true;
    }

    // ------------------------------------------------------------------ scheduling

    @Override
    public SchedulingChoice<?> nextTask() {
        try {
            return next();
        } catch (RuntimeException e) {
            // An exception here would end the scheduler's loop and hang the run.
            LOGGER.error("mp-state: failure while scheduling", e);
            latch("mp-state: " + e);
            closeSearchOnError();
            ending = true;
            return endStep();
        }
    }

    private SchedulingChoice<?> next() {
        while (true) {
            if (ending) {
                return endStep();
            }
            Set<Long> runnable = runnable();
            if (draining) {
                SchedulingChoice<?> c = drainStep(runnable);
                if (c != null) {
                    return c;
                }
                continue;
            }
            if (options.granularity() == Granularity.BIG_STEP && !runnable.isEmpty()) {
                if (++eagerSteps > options.maxEagerSteps()) {
                    search.bound();
                    searchClosed = true;
                    ending = true;
                    continue;
                }
                long t = runnable.iterator().next();
                return resume(t);
            }
            List<Decision> decisions = decisions(runnable);
            if (ending) {
                continue;
            }
            if (decisions.isEmpty() && runnable.isEmpty() && waiting.isEmpty()) {
                // Nothing is paused under this strategy's control (a task is inside the runtime).
                return null;
            }
            if (decisions.isEmpty() && !notStarted.isEmpty()) {
                latch("process(es) " + notStarted + " were created and never started");
                continue;
            }
            decisions = narrowToReplay(decisions);
            if (decisions == null) {
                continue;
            }
            Search.Step step = stable(decisions);
            switch (step.kind()) {
                case FIRE ->
                {
                    SchedulingChoice<?> c = apply(step.decision());
                    if (c != null) {
                        return c;
                    }
                }
                case TERMINAL ->
                {
                    terminalReached = true;
                    terminalBlocked = blockedNow();
                    terminalBlockedByKey.put(lastKey, terminalBlocked);
                    search.terminal(terminalBlocked);
                    searchClosed = true;
                    ending = true;
                }
                case CUT, BOUND ->
                {
                    searchClosed = true;
                    ending = true;
                }
                default ->
                {
                    searchClosed = true;
                    latch("mp-state: the program is not deterministic: " + step.message());
                }
            }
        }
    }

    /**
     * The tasks that can run now. A finished task is excluded explicitly: a task that failed at its own
     * await request is still registered as a waiter, and would be listed again when its target ends.
     */
    private Set<Long> runnable() {
        Set<Long> out = new TreeSet<>(getActiveTasks());
        out.removeAll(waiting.keySet());
        out.removeAll(finished);
        return out;
    }

    /**
     * In a replay, keeps of the enabled decisions only the next one of the given path.
     *
     * @return the decisions to report, or {@code null} after recording that the path does not replay
     */
    private List<Decision> narrowToReplay(List<Decision> decisions) {
        if (replay == null) {
            return decisions;
        }
        if (decisions.isEmpty()) {
            if (replayAt < replay.size()) {
                latch(replayLeftOver());
                return null;
            }
            return decisions;
        }
        if (replayAt >= replay.size()) {
            // The iteration is ended as at a bound; an error that comes up while it is ended is the
            // path's error, and without one the reset reports that the path ended early.
            replayEnded = true;
            search.bound();
            searchClosed = true;
            ending = true;
            return null;
        }
        Decision d = replay.get(replayAt);
        if (!decisions.contains(d)) {
            latch("mp-state replay: decision " + replayAt + " of the path, " + d + ", is not enabled; enabled: "
                    + decisions);
            return null;
        }
        replayAt++;
        return List.of(d);
    }

    private String replayLeftOver() {
        return "mp-state replay: the execution ended after " + replayAt + " of the path's " + replay.size()
                + " decisions";
    }

    /** Reports the current configuration to the search. */
    private Search.Step stable(List<Decision> decisions) {
        Map<Long, LocalKey> locals = new TreeMap<>();
        for (Map.Entry<Long, TaskTrace> e : traces.entrySet()) {
            locals.put(e.getKey(), e.getValue().key());
        }
        StateKey key = StateKey.of(locals, buffers, clocksOn ? clocks : null, identity);
        lastKey = key;
        List<Object> seen = Collections.unmodifiableList(transcript);
        transcript = new ArrayList<>();
        eagerSteps = 0;
        return search.onStable(key, decisions, seen);
    }

    /** The decisions enabled now; the messages behind the deliveries are kept in {@link #candidates}. */
    private List<Decision> decisions(Set<Long> runnable) {
        List<Decision> out = new ArrayList<>();
        candidates.clear();
        boolean drain = false;
        for (Map.Entry<Long, Waiting> e : waiting.entrySet()) {
            long task = e.getKey();
            Waiting w = e.getValue();
            switch (w.kind()) {
                case RECV ->
                {
                    List<Pending> ps;
                    try {
                        ps = Delivery.deliverable(buffers, w.model(), Tid.of(task), w.guard());
                    } catch (RuntimeException | Error ex) {
                        latch("the guard of a receive of task " + task + " failed: " + ex + "; a guard reads only"
                                + " its argument and captured values and never calls the runtime");
                        return List.of();
                    }
                    for (Pending p : ps) {
                        Decision d = Decision.deliver(task, p.envelope().src().raw(), p.envelope().sendIndex());
                        out.add(d);
                        candidates.put(d, p);
                    }
                    if (!w.blocking()) {
                        out.add(Decision.bottom(task));
                    }
                }
                case CHOICE ->
                {
                    for (int i = 0; i < w.optionCount(); i++) {
                        out.add(Decision.choose(task, i));
                    }
                }
                case DEFERRED_SEND -> out.add(Decision.emit(task));
                case DRAIN -> drain = true;
                default ->
                {
                }
            }
        }
        if (options.granularity() == Granularity.EVENT) {
            for (long t : runnable) {
                out.add(Decision.run(t));
            }
        }
        if (drain && out.isEmpty()) {
            out.add(Decision.drain(MAIN));
        }
        return out;
    }

    /** Whether the terminal configuration reached now is blocked. */
    private boolean blockedNow() {
        for (Map.Entry<Long, Waiting> e : waiting.entrySet()) {
            WaitKind k = e.getValue().kind();
            if (k == WaitKind.AWAIT_OF_BLOCKED || k == WaitKind.ASSUME) {
                return true;
            }
            if (k == WaitKind.RECV && !daemons.contains(e.getKey())) {
                return true;
            }
        }
        return terminalBlocked;
    }

    /** Takes a decision; {@code null} if no task is to be resumed yet (every step is a decision). */
    private SchedulingChoice<?> apply(Decision d) {
        fired.add(d);
        long task = d.task();
        boolean stepwise = options.granularity() == Granularity.EVENT;
        switch (d.kind()) {
            case RUN ->
            {
                return resume(task);
            }
            case DELIVER ->
            {
                Waiting w = waiting.remove(task);
                Pending p = candidates.get(d);
                Envelope e = p.envelope();
                buffers = buffers.remove(e);
                if (clocksOn) {
                    clocks = clocks.deliver(task, p.clock());
                }
                record(task, TraceEvent.recv(w.model(), w.blocking(), ValueKey.of(e.value()), e.src().raw(),
                        e.sendIndex()));
                if (recorder != null) {
                    recorder.recv(task, w.model(), w.blocking(), w.guard(), e.src().raw(), e.sendIndex(),
                            w.annotation());
                }
                answers.put(task, MpDeliveryValue.of(e.src(), e.sendIndex(), e.value()));
            }
            case BOTTOM ->
            {
                Waiting w = waiting.remove(task);
                record(task, TraceEvent.recvBottom(w.model()));
                if (recorder != null) {
                    recorder.recvBottom(task, w.model(), w.guard(), w.annotation());
                }
                answers.put(task, MpDeliveryValue.bottom());
            }
            case CHOOSE ->
            {
                Waiting w = waiting.remove(task);
                record(task, TraceEvent.chose(w.optionCount(), (int) d.a()));
                if (recorder != null) {
                    recorder.chose(task, w.optionCount(), (int) d.a());
                }
                answers.put(task, new PrimitiveValue((int) d.a()));
            }
            case EMIT ->
            {
                Waiting w = waiting.remove(task);
                emit(task, w.envelope(), w.annotation());
            }
            default ->
            {
                draining = true;
                return null;
            }
        }
        return stepwise ? null : resume(task);
    }

    private SchedulingChoice<?> resume(long task) {
        SchedulingChoiceValue answer = answers.remove(task);
        return answer != null ? SchedulingChoice.task(task, answer) : SchedulingChoice.task(task);
    }

    /**
     * Answers main's final request: every other waiting task is blocked first (greatest id first), tasks
     * they release run on, and main is resumed last.
     */
    private SchedulingChoice<?> drainStep(Set<Long> runnable) {
        if (!runnable.isEmpty()) {
            return resume(runnable.iterator().next());
        }
        long t = waiting.lastKey();
        if (t != MAIN) {
            Waiting w = waiting.remove(t);
            if (w.kind() != WaitKind.RECV || !daemons.contains(t)) {
                terminalBlocked = true;
            }
            if (recorder != null) {
                recorder.block(t);
            }
            transcript.add(List.of(t, "blocked"));
            return SchedulingChoice.blockTask(t);
        }
        waiting.remove(MAIN);
        draining = false;
        drained = true;
        record(MAIN, TraceEvent.drain());
        return SchedulingChoice.task(MAIN, new PrimitiveValue(0));
    }

    /** One step of ending the iteration (see the class documentation). */
    private SchedulingChoice<?> endStep() {
        // Main last, in every form: once main has ended the scheduler is not asked again, and a process
        // still paused then would outlive the iteration.
        Set<Long> runnable = runnable();
        boolean mainRunnable = runnable.remove(MAIN);
        if (!runnable.isEmpty()) {
            // A task that was answered and not yet resumed still gets its answer.
            return resume(runnable.iterator().next());
        }
        Waiting mainWaiting = waiting.remove(MAIN);
        if (!waiting.isEmpty()) {
            long t = waiting.lastKey();
            waiting.remove(t);
            if (mainWaiting != null) {
                waiting.put(MAIN, mainWaiting);
            }
            if (terminalReached && recorder != null) {
                recorder.block(t);
            }
            return SchedulingChoice.blockTask(t);
        }
        if (mainRunnable) {
            return resume(MAIN);
        }
        if (mainWaiting == null) {
            return null;
        }
        if (fault != null && !delivered) {
            delivered = true;
            return SchedulingChoice.task(MAIN, new MpFaultValue(fault.getMessage()));
        }
        if (terminalReached && recorder != null) {
            recorder.block(MAIN);
        }
        return SchedulingChoice.blockTask(MAIN);
    }

    private static Object param(JmcRuntimeEvent event, String key) {
        Map<String, Object> ps = event.getParams();
        return ps == null ? null : ps.get(key);
    }

    // ------------------------------------------------------------------ results

    /**
     * How the search stands: {@code COMPLETE} when every reachable state was visited, {@code BOUNDED}
     * when a budget ended it, {@code ERROR} when an execution failed (see {@link #errorMessage()} and
     * {@link #counterexample()}), {@code DRIFT} when the program did not repeat itself, {@code RUNNING}
     * while decisions remain.
     *
     * @return the status
     */
    public Search.Status status() {
        if (lateError) {
            return Search.Status.ERROR;
        }
        return search.status();
    }

    /**
     * The search, for its counters (states, transitions, iterations, cuts, terminal states).
     *
     * @return the search
     */
    public Search search() {
        return search;
    }

    /**
     * The decisions that lead to the error found.
     *
     * @return the path, or {@code null} if no error was found
     */
    public List<Decision> counterexample() {
        if (lateError) {
            return latePath;
        }
        return search.counterexample();
    }

    /**
     * The message of the error found. When the program's main failed by a throwable other than an
     * assertion, the checker reports its text only when the check ends: until then the message is a
     * placeholder. It stays the placeholder for an {@code Error} that is not an assertion: the checker
     * reports no text for it, and the caller of the check gets the {@code Error} itself.
     *
     * @return the message, or {@code null}
     */
    public String errorMessage() {
        return errorMessage;
    }

    /**
     * The distinct execution graphs of the executions that ended complete; kept only when the options
     * ask for graphs. With a store, executions are cut at visited states, so this is the full set of the
     * program's graphs only with {@link Store#OFF}.
     *
     * @return an unmodifiable view
     */
    public Set<GraphCanon> completeGraphs() {
        return Collections.unmodifiableSet(completeGraphs.keySet());
    }

    /**
     * The distinct execution graphs of the executions that ended blocked; see {@link #completeGraphs()}.
     *
     * @return an unmodifiable view
     */
    public Set<GraphCanon> blockedGraphs() {
        return Collections.unmodifiableSet(blockedGraphs.keySet());
    }

    /**
     * One execution graph, with its receive guards, for each element of {@link #completeGraphs()} and
     * of {@link #blockedGraphs()} (the first execution that produced it).
     *
     * @return the graphs, complete ones first
     */
    public List<ExecutionGraph> terminalGraphs() {
        List<ExecutionGraph> all = new ArrayList<>(completeGraphs.values());
        all.addAll(blockedGraphs.values());
        return Collections.unmodifiableList(all);
    }

    /**
     * The terminal states met, each with whether it is blocked.
     *
     * @return an unmodifiable view: key to {@code true} for blocked, {@code false} for complete
     */
    public Map<StateKey, Boolean> terminalStates() {
        return Collections.unmodifiableMap(terminalBlockedByKey);
    }
}
