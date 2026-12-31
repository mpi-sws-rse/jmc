package org.mpi_sws.jmc.strategies.state;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.mp.Premise;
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
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.strategies.mp.MpAwareStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The explicit-state strategy for message-passing programs, registered as {@code "mp-state"}: a depth-first
 * search over the program's states. With a set of visited states (the default) each state is expanded at
 * most once, and an execution that comes to a visited state is cut; a state on the current path is passed
 * again whenever that path is executed again.
 *
 * <p><b>One object, one check.</b> An object of this class holds the search of one check and serves that check
 * only. A second check that is given the same object is refused with {@link #USED_BEFORE} before it runs
 * anything; {@link #status()}, {@link #errorMessage()} and the other results then still describe the first
 * check. Make a new object for each check.
 *
 * <p><b>What a state is.</b> The processes of a program are threads whose state cannot be read. The strategy
 * sees every event a task raises and gives every answer, so it keeps, per task, the trace of its events and
 * answers; a task is deterministic, so its trace (with the context it was started in) determines its state.
 * A global state is the traces of all tasks, the pending messages and, if the program uses {@code cd}, the
 * task clocks ({@link StateKey}). The search itself, the set of visited states and the keys are in {@code
 * org.mpi_sws.jmc.mp.state}; this class turns runtime events into traces and the search's decisions into
 * scheduling choices.
 *
 * <p><b>The communication models</b> are written {@code asyn}, {@code p2p}, {@code mbox} and {@code cd}
 * below, for {@link CommunicationModel#ASYN}, {@link CommunicationModel#P2P}, {@link
 * CommunicationModel#MBOX} and {@link CommunicationModel#CD} (causal delivery). {@link Delivery} holds the
 * rule of each.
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
 * <p><b>One iteration.</b> The runtime executes the program from its start in every iteration. The iteration
 * first repeats the decisions recorded on the search's stack, then goes on into states not visited before.
 * It ends when it reaches a visited state (a <em>cut</em>), a state without decisions (a <em>terminal</em>
 * state: complete, or blocked if some task waits for what cannot come), a budget, or an error. A program
 * that behaves differently while the recorded path is repeated ends the run with the status {@code DRIFT}.
 * If the events, the decisions or the state differ, the iteration fails with an error that says so. If main
 * or a process fails there, that failure is the error reported, without a path. If the budget of eager
 * steps runs out there, the iteration fails with the same kind of error: the execution that recorded the
 * path stayed within the budget. The run ends ({@link
 * HaltCheckerException#ok()} from {@link #initIteration}) when the search has no decision left; {@link
 * #status()} says how.
 *
 * <p><b>Ending an iteration early.</b> One task per scheduling step, every process before main: a process
 * that can run is resumed, lowest id first; when none can, the process with the greatest id among those
 * paused on a request or a deferred send is blocked. A resumed task is dealt with at its next event: a
 * request is blocked in its turn; a start, a finish, an await request and the completion of an await pass;
 * any other event stops the task, which then counts as ended blocked. A task inside an await is never
 * blocked itself: it resumes when its target has ended, and if the target ended blocked it raises a request
 * of its own, which is blocked in its turn. So no task returns from an await whose target did not finish,
 * and what a task executes while the iteration is being ended is what it would execute anyway between two
 * events. An error that comes up then (a failure of a process or of main, an await that closes a cycle) is
 * therefore an error of the program and is reported, with the decisions of the iteration as its path
 * (without a path if the search has ended in a drift). This holds for a task that was not itself halted.
 * A process that the strategy has blocked or stopped may still run code (a {@code finally} block, a
 * handler that catches the halt). That code is no part of an execution of the program: what it throws is
 * no failure, its sends, requests and creations stop it again, and the process counts as ended blocked. A
 * process whose await of it returns all the same is treated alike, and if main's await of it returns, the
 * execution ends there as one in which main is blocked. What such code
 * throws in main itself is no failure either. A limitation: a process released from its await of
 * a halted process is resumed once more than it would be had the halt passed through, which counts against
 * the budget of eager steps, so a budget between the two counts gives a search that is not complete where
 * the other gives the program's result. Main is last, whether it can run or is paused: once
 * main has ended the scheduler is not asked again, and a process still paused then is left to the runtime's
 * reset, which ends it. That is also what happens when main itself fails: the check ends with that
 * iteration. An error of the iteration reaches main at its next event or, if main is paused, as the answer
 * to its request. A receive, an await of a blocked process, a failed assume and the final request throw it.
 * The two other requests cannot: a choice is answered with its first option and a deferred send is resumed
 * without its message being emitted, and main gets the error at its next event after that, which is its
 * end at the latest. Only a main that catches the error and returns leaves it to {@link #resetIteration}.
 * Main may fail by itself before that event: the checker then reports main's
 * failure, {@link #errorMessage()} the iteration's first error; both are errors of the program. The path
 * reported is that of the first error; main's own failure may lie one decision further (the choice or the
 * emission main was resumed past).
 *
 * <p>Limitation: a task is ended by an exception thrown from its request, or from any other event of the
 * API (a send, for one) while the iteration is being ended. A task that catches every exception around
 * such a call in a loop and calls again is stopped again each time, until the execution has more events than
 * the check allows ({@code maxEvents}); without that bound the iteration does not end. A program must let that
 * exception pass.
 *
 * <p><b>Lifecycle rules.</b> When main finishes, every process that is not a daemon must have been
 * awaited, by main or by a process main awaited (and so on); a process that merely happens to have
 * finished is not enough, so that the verdict does not depend on the schedule. A process created and
 * never started is an error when main finishes and at a terminal state. An await that would close a
 * cycle of awaits is refused when it is requested. A failure of a process is the iteration's error.
 * Daemons are never awaited; a program with daemons ends through main's final request.
 *
 * <p><b>Restrictions.</b> The processes communicate only through the message-passing API. A read or a
 * write of a field, which instrumented code reports as an event, is passed over: it is no part of a trace,
 * of a state or of a recorded graph, and the task that raised it goes on at once, without a decision. The
 * start and the end of a class's static initialiser are passed over in the same way; a static initialiser
 * must itself raise no event of the message-passing API (it first runs in whichever task first uses the
 * class, and the runtime runs its body again on main at the start of each later iteration, so its events
 * would not be the same in every execution). Memory that two
 * processes share is therefore not seen: if a process changes what another one reads, states that differ
 * can have equal keys, and with a store the search may then miss behaviour. Keeping every mutable object
 * inside one process is the program's obligation and is not checked, with one exception: a read of
 * memory that a halted process wrote after its halt is an error (see {@link #onMemoryAccess}). No budget
 * counts these events, so a
 * task that loops over memory without ever raising an event of the message-passing API (waiting for a
 * shared flag, say) is not stopped and the run does not end. Any other event that is not of the
 * message-passing API (a lock, a wait, a thread of another kind) is refused with an error. A task must
 * get the same id in every iteration, which holds when only main creates tasks; the run fails otherwise.
 * Clocks are kept only if the program uses {@code cd}: the first {@code cd} send or
 * receive of a run without clocks turns them on and asks for a fresh search with clocks. An event raised
 * while an iteration is being ended does not ask for it, and an error found while that iteration is ended
 * is reported instead of the restart.
 *
 * <p><b>Guards</b> are evaluated here, on the scheduler's thread, each time the decisions of a stable
 * configuration are computed. A guard that throws is an error of the iteration. A guard must not call
 * the runtime (send, receive, choose, spawn, await); this is the program's obligation and is not
 * detected.
 */
public class StateStrategy extends TrackActiveTasksStrategy implements MpAwareStrategy {

    /**
     * The logger. It gets the errors recorded by {@link #latch}, failures while scheduling, and the restart
     * with clocks.
     */
    private static final Logger LOGGER = LogManager.getLogger(StateStrategy.class);

    /** How much of the execution is one decision. */
    public enum Granularity {
        /**
         * A task runs to its next decision point; the decisions are the answers to receives and choices, the
         * emission of mbox sends, and the answer to main's final request.
         */
        BIG_STEP,
        /** Every step of every task is a decision. */
        EVENT
    }

    /** Which states the search remembers, and how it compares them. */
    public enum Store {
        /**
         * No state is remembered, so no execution is cut: each one goes on until it ends, fails or exhausts
         * a budget. Keys are of the identity the options name ({@link Identity#FINE} unless stated).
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
     * @param maxEagerSteps the greatest number of task resumptions between two stable configurations,
     *     without the one that carries out a decision; it applies between two decisions under {@link
     *     Granularity#BIG_STEP} and, under both granularities, while main's final request is being answered;
     *     not while an iteration is being ended
     * @param maxMillis the wall time after which no new iteration starts; 0 for none
     */
    public record Options(
            Granularity granularity, Store store, Identity identity, boolean recordGraphs, int maxDepth,
            long maxStates, int maxEagerSteps, long maxMillis) {

        /**
         * Checks that the store, if any, merges by the identity the keys are built with.
         *
         * @throws NullPointerException if the granularity, the store or the identity is {@code null}
         * @throws IllegalArgumentException if the store and the identity do not agree
         */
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
         * @param maxEagerSteps the greatest number of task resumptions between two stable configurations, as
         *     in the component of this name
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
         * These options without a store and with keys of the given identity. If a search with them ends
         * {@code COMPLETE}, its terminal keys are the images, under that identity, of every terminal
         * configuration of the program. This does not hold for the replay of a path, which takes only the
         * decisions of the path.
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
        /** A receive that is not answered. */
        RECV,
        /** A nondeterministic choice that is not answered. */
        CHOICE,
        /** An {@code mbox} send that is not emitted yet ({@link Granularity#BIG_STEP} only). */
        DEFERRED_SEND,
        /** An await of a process that ended blocked; never answered. */
        AWAIT_OF_BLOCKED,
        /** A failed assume; never answered. */
        ASSUME,
        /** Main's final request, answered when nothing else can be decided. */
        DRAIN,
        /** A request raised while the iteration is being ended; it is parked only to be blocked in its turn. */
        ENDING
    }

    /**
     * A waiting task's request. The annotation is the visibility the call gave a send or a receive; it is
     * written on the event of a recorded graph and is no part of a state.
     *
     * @param kind what the task waits on
     * @param model the model of a receive or of a deferred send; otherwise {@code null}
     * @param guard the guard of a receive; otherwise {@code null}
     * @param blocking whether a receive is blocking; {@code true} for every other kind
     * @param optionCount the number of options of a choice; otherwise 0
     * @param envelope the message of a deferred send; otherwise {@code null}
     * @param annotation the visibility of a receive or a deferred send; otherwise {@link Annotation#DEFAULT}
     */
    private record Waiting(
            WaitKind kind, CommunicationModel model, Predicate<MpMessage> guard, boolean blocking, int optionCount,
            Envelope envelope, Annotation annotation) {

        /**
         * Creates a request without an annotation of its own.
         *
         * @param kind what the task waits on
         * @param model the model, or {@code null}
         * @param guard the guard, or {@code null}
         * @param blocking whether it is blocking
         * @param optionCount the number of options, or 0
         * @param envelope the message, or {@code null}
         */
        Waiting(
                WaitKind kind, CommunicationModel model, Predicate<MpMessage> guard, boolean blocking,
                int optionCount, Envelope envelope) {
            this(kind, model, guard, blocking, optionCount, envelope, Annotation.DEFAULT);
        }
    }

    /**
     * The events the strategy follows: the life cycle of tasks and the message-passing API. Every other
     * event is either passed over (an access to memory, a static initialiser) or refused.
     */
    private static final Set<JmcRuntimeEvent.Type> FOLLOWED = Collections.unmodifiableSet(EnumSet.of(
            JmcRuntimeEvent.Type.TASK_CREATED_EVENT, JmcRuntimeEvent.Type.START_EVENT,
            JmcRuntimeEvent.Type.FINISH_EVENT, JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT,
            JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT, JmcRuntimeEvent.Type.MP_SEND_EVENT,
            JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT, JmcRuntimeEvent.Type.ND_EVENT));

    /** The id of the main task: the runtime numbers the tasks of an execution from 1, main first. */
    private static final long MAIN = 1L;
    /** The message of a failure of main whose text the checker did not report. */
    private static final String MAIN_FAILED = "the program's main failed";

    /** The options of the run. */
    private final Options options;

    /** The identity the keys are built with; {@link Options#identity()}. */
    private final Identity identity;

    // ---- across iterations
    /** The search; replaced by a new one when the run is restarted with clocks. */
    private Search search;

    /**
     * Whether clocks are kept. {@code true} from the first {@code cd} send or receive that {@link
     * #needsClocks} sees until the end of the run. An event raised while an iteration is being ended is not
     * looked at.
     */
    private boolean clocksOn;

    /**
     * The id every creation path (see {@link #pathOf}) had when it was first seen in the run. Later
     * iterations are checked against it: the keys name tasks by id, so a task whose id changed would make two
     * states wrongly equal or different.
     */
    private final Map<String, Long> idOfPath = new HashMap<>();

    /**
     * The graphs of the complete terminal executions, by canonical form; the first execution of each form is
     * kept.
     */
    private final Map<GraphCanon, ExecutionGraph> completeGraphs = new HashMap<>();

    /** The graphs of the blocked terminal executions, as {@link #completeGraphs}. */
    private final Map<GraphCanon, ExecutionGraph> blockedGraphs = new HashMap<>();

    /** The key of every terminal state met, with whether it is blocked. */
    private final Map<StateKey, Boolean> terminalBlockedByKey = new HashMap<>();

    /**
     * The key of the last configuration reported to the search; set by {@link #stable}, read right after it.
     */
    private StateKey lastKey;

    /**
     * The checker's report, given at the start of each iteration. It tells the reset whether the checker has
     * recorded an error, and takes the number of blocked iterations.
     */
    private JmcModelCheckerReport report;

    /** The number of iterations that ended in a blocked terminal state. */
    private int blockedIterations;

    /**
     * The number of iterations that ended in a complete terminal state. The other iterations, neither completed
     * nor blocked, stopped at a state visited before or at a limit.
     */
    private int completedIterations;

    /** Main has ended the check itself: the search was stopped there, and the log says so. */
    private boolean endedByProgram;

    /**
     * What the report says when a limit of this strategy was reached: the time limit, which ends the search, or
     * the length of a path, the number of states or the steps between two decisions, which cut one execution.
     */
    public static final String ENDED_BY_A_LIMIT =
            "mp-state reached a limit of its own (its time limit, the length of a path, the number of states or the"
                    + " steps of the processes between two decisions)";

    /** What the report says when the search was stopped because the heap was nearly full. */
    public static final String ENDED_BY_THE_HEAP =
            "mp-state ended its search because the heap was nearly full; give the JVM more memory (-Xmx) or bound"
                    + " the search";

    /** The time of the start of iteration 0; the time limit counts from it. */
    private long startMillis;

    /** Whether a check has begun with this object. */
    private boolean usedForACheck;

    /**
     * Whether the check that is running is one that was refused because the object had been used. Its teardown
     * then writes nothing of the first check into the report of the refused one.
     */
    private boolean refusedAsUsed;

    /** The failure of a second check that is given an object which a check has used. */
    public static final String USED_BEFORE =
            "mp-state: this strategy object was used for a check before; make a new one for each check";

    /** Tells when the heap is nearly full of what the search remembers; looked at between iterations. */
    private HeapWatch heap = HeapWatch.ofJvm();

    @Override
    public String premise() {
        return Premise.NOTHING_SHARED;
    }

    @Override
    public boolean watchesTheHeap() {
        return true;
    }

    /** Whether the search was stopped because the heap was nearly full. Never reset. */
    private boolean heapFull;

    /**
     * Whether a limit had cut an execution while the search was still running, as seen when an iteration was
     * about to begin. Never reset.
     */
    private boolean limitCut;

    /**
     * The message of the first error found, or {@code null}. Never reset. May be {@link #MAIN_FAILED} until
     * the teardown, and after it if the checker reports no text.
     */
    private String errorMessage;
    /** Whether {@link #errorMessage} waits for the checker's text of a failure of main, read at the teardown. */
    private boolean mainMessagePending;

    // ---- one iteration
    /** The pending messages. The value is immutable and is replaced at every emission and delivery. */
    private Buffers buffers;

    /**
     * The clock of every task; stays empty while {@link #clocksOn} is {@code false}. Immutable and replaced.
     */
    private TaskClocks clocks = TaskClocks.EMPTY;

    /**
     * The number of sends of each task that were given an index in this iteration, which is the index of its
     * next send. A deferred send counts from its request; a send that is refused or that starts the restart
     * with clocks does not count.
     */
    private final Map<Long, Long> sendCount = new HashMap<>();

    /** The trace of every task created so far, main included, by task id. */
    private final Map<Long, TaskTrace> traces = new TreeMap<>();

    /**
     * The requests of the tasks paused on one, by task id. A task is removed when its request is answered or
     * when it is blocked. Sorted, because decisions are listed by ascending id and tasks are blocked by
     * descending id.
     */
    private final TreeMap<Long, Waiting> waiting = new TreeMap<>();

    /**
     * Answers that are decided and not handed over yet. {@link #resume} takes a task's answer when it resumes
     * the task; when every step is a decision, other tasks can move in between.
     */
    private final Map<Long, SchedulingChoiceValue> answers = new HashMap<>();

    /**
     * The message behind each delivery among the decisions computed last. Rebuilt by {@link #decisions}, read
     * by {@link #apply}.
     */
    private final Map<Decision, Pending> candidates = new HashMap<>();

    /**
     * What the tasks did since the last stable configuration, in order, always in terms of {@link
     * Identity#FINE}. The search compares it when the path is repeated. The list is handed over at each
     * stable configuration and a new one is started.
     */
    private List<Object> transcript = new ArrayList<>();

    /**
     * The creation path of every task: {@code "main"} for main, and for any other task its creator's path, a
     * slash and its position among its creator's children. Unlike the id, it says which task of the program
     * this is.
     */
    private final Map<Long, String> pathOf = new HashMap<>();

    /** The number of tasks created so far by the task with a given creation path. */
    private final Map<String, Integer> childCount = new HashMap<>();

    /** The ids of the tasks that exist in this iteration, main included, started or not. */
    private final Set<Long> created = new TreeSet<>();

    /** The tasks that are created and not started. */
    private final Set<Long> notStarted = new TreeSet<>();

    /** The daemons: processes that nobody awaits and that main need not wait for. */
    private final Set<Long> daemons = new TreeSet<>();

    /** Per task, the tasks whose await it has completed; the base of the rule that every process is awaited. */
    private final Map<Long, Set<Long>> awaited = new HashMap<>();

    /**
     * Per task inside an await, the task it awaits. Set at the request, removed at the completion; the cycle
     * check follows these entries.
     */
    private final Map<Long, Long> awaiting = new HashMap<>();

    /** The tasks that raised their finish event, including processes that ended blocked or failed. */
    private final Set<Long> finished = new TreeSet<>();

    /** The path to replay, or {@code null} for a search. Fixed for the life of the strategy. */
    private final List<Decision> replay;

    /** The number of decisions of {@link #replay} used so far in this iteration. */
    private int replayAt;

    /**
     * Whether the path to replay was used up at a configuration that still has decisions. The iteration is
     * then ended, and the reset reports an error unless ending it brought one up.
     */
    private boolean replayEnded;

    /**
     * The decisions taken in this iteration, in order; the path of an error the search cannot take any more.
     */
    private final List<Decision> fired = new ArrayList<>();

    /**
     * Whether the strategy itself keeps the error, because it came up when the search could no longer take
     * it (usually after the search had closed the iteration). The search then holds no counterexample, and
     * the strategy reports {@link Search.Status#ERROR} and {@link #latePath} itself. Never reset.
     */
    private boolean lateError;

    /** The decisions that lead to the error, if {@link #lateError}; otherwise empty. */
    private List<Decision> latePath = List.of();

    /** Builds the graph of this iteration; {@code null} if the options do not ask for graphs. */
    private GraphRecorder recorder;

    /**
     * The number of times {@link #next} has picked a runnable task since the last stable configuration,
     * checked against {@link Options#maxEagerSteps()}: a task that never waits would otherwise keep the
     * iteration alive. The pick that exceeds the limit is counted and not carried out. Counted are the
     * picks between two decisions under {@link Granularity#BIG_STEP} and, under both granularities, the
     * picks of {@link #drainStep}. Not counted are the resumption that carries out a decision, the steps
     * of {@link #endStep}, and the other steps under {@link Granularity#EVENT}, where every step is a
     * decision.
     */
    private int eagerSteps;

    /**
     * The task that raised a read or a write of memory and has not been resumed since, or {@code null}.
     * Such an event is passed over, but the runtime pauses its task after it like after any event; {@link
     * #next} resumes this task before anything else, so that the pause is not a scheduling point. Set by
     * {@link #updateEvent}; cleared by {@link #next}, by the next event that is not such an access (the task
     * was not paused then: the access itself threw), and at the start of an iteration. Not used while an
     * iteration is being ended, where a paused task that can run is resumed in its turn anyway.
     */
    private Long passingTask;
    /** The iteration is being ended: tasks are unwound, nothing is traced. */
    private boolean ending;
    /** The iteration reached a terminal state whose graph is to be kept when it has unwound. */
    private boolean terminalReached;

    /**
     * Whether the execution is blocked rather than complete. Set when a terminal state is reached, or
     * earlier, when answering main's final request blocks a task that may not end so ({@link #drainStep}).
     */
    private boolean terminalBlocked;
    /** Main's final request is being answered: the other waiting tasks are blocked first. */
    private boolean draining;

    /** Whether main's final request has been answered. A program with daemons may end only after that. */
    private boolean drained;

    /**
     * Whether an iteration was begun and not reset. The reset looks at the outcome only then; it is also
     * called after an iteration that {@link #initIteration} refused to start.
     */
    private boolean iterationOpen;

    /**
     * Whether the search needs no further report about this iteration: it has been told how the iteration
     * ended, has answered that it ends (a cut or a budget), or is about to be replaced by the restart. The
     * search cannot take an error found from then on ({@link #closeSearchOnError}).
     */
    private boolean searchClosed;

    /**
     * Whether the search must start again with clocks. Set by {@link #needsClocks}, carried out by the reset,
     * and withdrawn if an error comes up while the iteration is being ended.
     */
    private boolean restart;

    /**
     * The processes of this iteration that the strategy has halted: blocked at a request, or stopped at an
     * event while the iteration was being ended; also a process started by the code of such a process. The
     * code of a halted process that still runs (a {@code finally} block, a handler that catches the halt)
     * runs only because of the halt, where the program would have gone on waiting or computing: it is no
     * part of an execution of the program. Its events are dealt with by
     * {@link #onEventAfterHalt}. A process whose await of a halted process completes is added too: in the
     * program that await does not return. Main is never in the set: see {@link #endForMain}.
     */
    private final Set<Long> halted = new HashSet<>();

    /**
     * The memory that halted processes have written in this iteration, since their halt: for each object
     * (compared by identity; {@link #STATIC} stands for the static fields) the fields or array elements
     * written (a field by its declaring class and name, an array element by its index), each with the
     * process that wrote it last. See {@link #onMemoryAccess}.
     */
    private final Map<Object, Map<String, Long>> writtenAfterHalt = new IdentityHashMap<>();

    /**
     * The halted processes that have read a place of {@link #writtenAfterHalt} in this iteration. What a
     * static initialiser writes is not excused for them (see {@link #initialises}): it may be a copy.
     */
    private final Set<Long> readAfterHaltWrites = new HashSet<>();

    /** The key of the static fields in {@link #writtenAfterHalt}. */
    private static final Object STATIC = new Object();

    /**
     * The class that declares a field, by the class named at an access and the field's name: the same field
     * is named through a subclass at one access and through its own class at another.
     */
    private final Map<String, String> declaringClass = new HashMap<>();

    /**
     * For each field named at a write without an object (class, dot, name): the name of the class that declares
     * it if it is a static field, the class named at the write if the field cannot be looked up, and the empty
     * string if it is a field of objects.
     */
    private final Map<String, String> staticFieldOwner = new HashMap<>();

    /** The first error of this iteration, or {@code null}. Set by {@link #latch}, cleared by the reset. */
    private HaltExecutionException fault;

    /**
     * Whether main has been given {@link #fault}, by an exception or as the answer to a request that throws
     * it. Main is told once; {@link #resetIteration} raises the error if the checker has recorded none for
     * the iteration.
     */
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
     * Creates the strategy for the replay of one path: an execution that takes, at each stable
     * configuration, the next decision of {@code path}. The first {@code cd} send or receive met before
     * the execution is being ended turns the clocks on and asks for another execution, with clocks; an
     * event raised while the execution is ended does not ask for it, and an error found while it is ended
     * is reported instead. The run ends with the error the path leads to, if any (decisions of
     * the path after the error are not examined); with {@code COMPLETE} if the path ends in a terminal
     * configuration, which says nothing about the decisions the path does not take; with {@code BOUNDED} if
     * a budget of the options stops it first; and with an error whose message starts with {@code "mp-state
     * replay:"} if a decision of the path is not enabled, if the execution ends with decisions of the path
     * left over, or if the path ends with decisions enabled and ending the iteration there brings up no
     * error.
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

    /**
     * Creates a search with the budgets of the options, and with an empty set of visited states unless the
     * store is {@link Store#OFF}.
     *
     * @return the search
     */
    private Search newSearch() {
        return new Search(options.store() == Store.OFF ? null : new StateStore(), options.maxDepth(),
                options.maxStates());
    }

    // ------------------------------------------------------------------ iteration boundaries

    /**
     * Starts the next iteration, or ends the run if the search is over.
     *
     * @param iteration the number of the iteration; 0 starts the clock of the time limit
     * @param report the checker's report
     * @throws HaltCheckerException always {@link HaltCheckerException#ok()}, when the search is over, the
     *     time limit has passed or the heap is nearly full (a search only, not a replay). {@link
     *     #status()} says how the search ended, not which budget stopped it: it is {@code BOUNDED} after
     *     the time limit, a full heap and another budget alike ({@link #stoppedByHeap()} tells the heap
     *     apart), and {@code DRIFT} if the budget of eager steps ran out while the recorded path was
     *     repeated
     */
    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report) throws HaltCheckerException {
        super.initIteration(iteration, report);
        this.report = report;
        if (iteration == 0) {
            if (usedForACheck) {
                // The search of the first check is over, or holds that check's states: a second check would
                // run no execution and pass, or search the wrong program.
                refusedAsUsed = true;
                throw HaltCheckerException.error(USED_BEFORE);
            }
            usedForACheck = true;
            startMillis = System.currentTimeMillis();
        }
        // The time limit is looked at only between iterations, so it never interrupts an iteration.
        if (search.status() == Search.Status.RUNNING && search.cutByABudget()) {
            // Asked before the stops below: after a stop the search no longer tells a cut from the stop itself.
            limitCut = true;
        }
        if (options.maxMillis() > 0 && System.currentTimeMillis() - startMillis > options.maxMillis()) {
            search.stop();
        }
        // So is the heap. The states and graphs that the search keeps are never given back, and a JVM whose
        // heap is full of them does not fail: it collects garbage without end. The search is ended while
        // it still can be, as one that a budget stopped. A replay keeps one path only and is never ended
        // so: it is the confirmation of an error, and may run in a JVM that an earlier search has filled.
        if (replay == null && search.status() == Search.Status.RUNNING && iteration > 0 && heap.full()) {
            heapFull = true;
            search.stop();
        }
        // The search is over: no decision is left, or a budget or the time limit ended it. No iteration is
        // begun, and the checker ends the run normally.
        if (search.status() != Search.Status.RUNNING) {
            if (search.status() == Search.Status.BOUNDED && !endedByProgram) {
                // The report is built when the check ends, before the teardown. A limit that a search meets
                // in an iteration is noted when that iteration ends; the time limit, looked at above, is not.
                noteLimits();
            }
            throw HaltCheckerException.ok();
        }
        clearIteration();
        search.beginIteration();
        iterationOpen = true;
        searchClosed = false;
    }

    @Override
    public boolean repeatsExecutions() {
        return true;
    }

    @Override
    public boolean knowsUpdateEvents() {
        return true;
    }

    /**
     * Prepares the fields of one iteration, all but {@link #iterationOpen} and {@link #searchClosed}, which
     * {@link #initIteration} sets once the search has begun the iteration. The path to replay and a late
     * error are kept. Done before the search begins the iteration, and with {@link #clocksOn} as the
     * previous iteration left it: after a restart the buffers expect stamped messages.
     */
    private void clearIteration() {
        halted.clear();
        writtenAfterHalt.clear();
        readAfterHaltWrites.clear();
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
        // Main exists from the start: no creation event announces it.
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
        passingTask = null;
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

    /**
     * Settles the outcome of the iteration that just ended: an error, a restart with clocks, or a state for
     * the search to go on from.
     *
     * @param iteration the number of the iteration
     * @throws HaltExecutionException the iteration's error, if the checker has not recorded one for this
     *     iteration
     */
    /**
     * Main has ended the check itself, in the middle of an execution or after it: no execution follows, so the
     * states that were left are never visited. The search is stopped and ends {@code BOUNDED}, never {@code
     * COMPLETE}, also when the execution under way was the last one it had to make; the log names the reason.
     * A restart with clocks that was due is given up with it.
     *
     * <p>An error that the strategy has recorded in this execution and that main has not been given, such as
     * the failure of a process while main waited for something else, is returned: the checker hears of no
     * failure from a process by itself, and what the end of the iteration throws is only logged once main
     * has ended the check. The search is then left as it is, and the end of the iteration closes it at
     * that error.
     *
     * @return the error recorded in this execution, or {@code null} if there is none
     */
    @Override
    public String endedByTheProgram() {
        if (fault != null) {
            return fault.getMessage();
        }
        if (replay == null && search.status() == Search.Status.RUNNING) {
            if (search.cutByABudget()) {
                // The program ends a search of which a limit had already cut an execution: the report names
                // the limit beside the program's end.
                JmcRuntime.noteEndedByALimit(ENDED_BY_A_LIMIT);
            }
            endedByProgram = true;
            restart = false;
            search.stop();
        }
        return null;
    }

    /**
     * Whether the bound on iterations ended the check while the search still had decisions to take. The search
     * decides at the end of each iteration whether a decision is left, so the answer is no if the bound is exactly
     * the number of iterations that the search needs. A replay explores nothing and says no.
     *
     * <p>The limits of this strategy (its time limit, the depth of a path, the number of states, the heap) do not
     * come here when they have ended the search or cut its last execution: the check then ends when the next
     * iteration would begin, with {@link #ENDED_BY_A_LIMIT} or {@link #ENDED_BY_THE_HEAP} as the reason in the
     * report. If a limit has cut an execution and the search still had decisions to take when the bound on
     * iterations ended the check, the answer is yes and the limit is noted here as a second reason: the checker
     * asks this once, when the bound has ended the check, and builds its report next.
     */
    @Override
    public boolean hasUnexplored() {
        boolean unexplored = replay == null && search.status() == Search.Status.RUNNING;
        if (unexplored && search.cutByABudget()) {
            JmcRuntime.noteEndedByALimit(ENDED_BY_A_LIMIT);
        }
        return unexplored;
    }

    /**
     * Notes in the report why a search that ended {@code BOUNDED} is incomplete: the heap, a limit, or both if a
     * limit had cut an execution before the heap ended the search.
     */
    private void noteLimits() {
        if (heapFull) {
            JmcRuntime.noteEndedByALimit(ENDED_BY_THE_HEAP);
        }
        if (!heapFull || limitCut) {
            JmcRuntime.noteEndedByALimit(ENDED_BY_A_LIMIT);
        }
    }

    /**
     * Whether the search was stopped because main ended the check itself, with {@code HaltCheckerException}.
     *
     * @return true if it was
     */
    public boolean stoppedByTheProgram() {
        return endedByProgram;
    }

    @Override
    public void resetIteration(int iteration) {
        // Before the runtime wakes the tasks still paused: their late events must be ignored.
        MpThread.newEpoch();
        super.resetIteration(iteration);
        // The checker sees the exceptions of main only. If one has ended this iteration, the report names the
        // iteration.
        boolean recorded = report != null && report.getErrorIteration() != null
                && report.getErrorIteration() == iteration;
        HaltExecutionException f = fault;
        if (iterationOpen) {
            iterationOpen = false;
            if (f == null && !recorded && replayEnded) {
                // The path stopped short of an error or an end. Known only now, because ending the iteration
                // could still have brought up the error the path leads to.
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
                // Everything found so far was found without clocks and is dropped: a new search starts from
                // the first path. The ids by creation path are kept: they do not depend on clocks.
                search = newSearch();
                completeGraphs.clear();
                blockedGraphs.clear();
                terminalBlockedByKey.clear();
                blockedIterations = 0;
                completedIterations = 0;
            } else if (search.status() == Search.Status.RUNNING) {
                if (!searchClosed) {
                    // Main ended the iteration by a path the strategy did not see as a state.
                    f = HaltExecutionException.error("mp-state: the execution ended outside a stable configuration");
                    closeSearchOnError();
                    errorMessage = f.getMessage();
                } else {
                    // Built now and not when the terminal state was reached: the block events of the waiting
                    // tasks are added while the iteration is being ended.
                    if (terminalReached && recorder != null) {
                        ExecutionGraph g = recorder.build();
                        (terminalBlocked ? blockedGraphs : completeGraphs).putIfAbsent(g.canon(), g);
                    }
                    if (terminalReached && terminalBlocked) {
                        blockedIterations++;
                    } else if (terminalReached) {
                        completedIterations++;
                    }
                    if (report != null) {
                        report.setBlockedIterations(blockedIterations);
                        report.setCompletedIterations(completedIterations);
                    }
                    // Backtracks: the next iteration takes the next open decision.
                    search.endIteration();
                }
            }
        }
        if (search.status() == Search.Status.BOUNDED && !endedByProgram) {
            // Noted here as well as where the next iteration would begin: if the bound on iterations falls on
            // this iteration, the check ends without asking for another one.
            noteLimits();
        }
        fault = null;
        if (f != null && !recorded) {
            // The checker did not hear of this iteration's error: raise it here, as a last resort.
            throw f;
        }
    }

    /**
     * Ends the run: writes the number of blocked iterations into the report, completes the message of a
     * failure of main, and writes how the search ended to the log.
     *
     * @param report the checker's report
     */
    @Override
    public void teardown(JmcModelCheckerReport report) {
        super.teardown(report);
        if (refusedAsUsed) {
            // The counts and the outcome that this object holds are those of the first check.
            return;
        }
        report.setBlockedIterations(blockedIterations);
        report.setCompletedIterations(completedIterations);
        logOutcome();
        if (mainMessagePending) {
            mainMessagePending = false;
            // By now the checker has written the text, behind a prefix of its own. If there is none, main
            // failed with an Error, which the checker passes on without a text, and the placeholder stays.
            if (report.getErrorMessage() != null) {
                errorMessage = report.getErrorMessage().replaceFirst("^Model checking failed with ", "");
            }
        }
    }

    // ------------------------------------------------------------------ events

    /**
     * Takes in one event of the program, on the thread of the task that raises it. Only one task runs at a
     * time, and the scheduler runs only while all tasks are paused, so the state of the strategy needs no
     * lock.
     *
     * @param event the event
     * @throws HaltTaskException if the event is one that stops its task: the iteration is being ended, or the
     *     task is a process that was halted before
     * @throws HaltExecutionException if the event is an error of the program (among them any event of the
     *     API, other than a further final request, that main raises after its final request was
     *     answered), if main raises it and an earlier error waits to be delivered, if a halted process
     *     requests an await (which ends it, and is no error), or if main's await of a halted process
     *     returned (which ends the execution without one)
     */
    @Override
    public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
        long task = event.getTaskId();
        // An error found on another thread does not reach the checker by itself, which hears of main's
        // exceptions only. Main gets it here, at its first event after the error, before that event has any
        // effect.
        if (fault != null && !delivered && task == MAIN) {
            delivered = true;
            throw fault;
        }
        JmcRuntimeEvent.Type type = event.getType();
        if (type == JmcRuntimeEvent.Type.READ_EVENT || type == JmcRuntimeEvent.Type.WRITE_EVENT) {
            // An access to memory, reported by instrumented code (a read of a static field such as a
            // constant, a field of an object of the process). It is no event of the program's communication:
            // nothing is traced, and neither the task tracker nor the search hears of it. The runtime pauses
            // the task after the event all the same, so it is noted for next() to resume it at once; while
            // an iteration is being ended the task is resumed in its turn like any task that can run.
            if (type == JmcRuntimeEvent.Type.WRITE_EVENT) {
                refuseUnresetStaticWrite(task, event);
            }
            onMemoryAccess(task, type == JmcRuntimeEvent.Type.WRITE_EVENT, event);
            if (!ending) {
                passingTask = task;
            }
            return;
        }
        // Any other event shows that the task noted above, if any, was not paused after its access: the
        // access itself threw (a field of a null reference, say) and the task went on, or ended. The note
        // must not outlive that, or next() would resume a task that waits for an answer, without one.
        passingTask = null;
        if (type == JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT
                || type == JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT) {
            // The static initialiser of a class that is first used during the check. The runtime does not
            // pause the task for these two events, and they are no part of the program's communication.
            return;
        }
        if (!FOLLOWED.contains(type)) {
            // An event of another kind (a lock, a wait, a thread that is no process) is refused here, before
            // the task tracker hears of it. The tracker would act on some of them (a wait takes its task out
            // of the active tasks), and a task it no longer lists could not be resumed to end the
            // iteration: main, awaiting that task, would never get the error.
            if (ending || halted.contains(task)) {
                // Stopped like any event that ends a task while the iteration is being ended, or any event
                // of a process that was halted.
                if (task != MAIN) {
                    halted.add(task);
                }
                throw HaltTaskException.blocked(task);
            }
            fail("task " + task + " raised " + type + ", which is not an event of the message-passing"
                    + " API; mp-state runs programs whose processes communicate only through that API",
                    task == MAIN);
        }
        if (task == MAIN && drained && !ending && type != JmcRuntimeEvent.Type.FINISH_EVENT
                && param(event, "drainDaemons") == null) {
            // Main's final request ends the program: it is answered when no other task can move, and the
            // tasks that still waited then were ended for good. What main does through the API after that
            // would not be followed to its end: a daemon it creates or starts need not be awaited, so main
            // could end before the daemon has run and a failure of the daemon would not be seen; a message
            // it sends to a process that was ended is never received. So every such call is refused,
            // whatever it is. Main's end is accepted, and so is a further final request: a program that
            // calls runMain itself and is run by a launcher that calls it too raises the request twice,
            // without having done anything in between, and the second one finds no task that can move. (A
            // second main body run through runMain is refused at its first call if the first body had
            // daemons: the strategy is not told that a second body began.)
            fail(afterFinalRequest(type), true);
        }
        if (type == JmcRuntimeEvent.Type.START_EVENT && drained && !ending
                && Long.valueOf(MAIN).equals(event.getParam("startedBy"))) {
            // The same rule for the one call of main that raises no event of main: the start of a process
            // or daemon that was created before the final request. Its start event is raised on the new
            // thread, before the body runs. An exception here would end that thread without the pause that
            // main, inside the start call, waits for, so the error is only noted: the iteration is ended,
            // the event is handled like any start, and main is given the error at its next event.
            latch(afterFinalRequest(type));
        }
        if (type == JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT) {
            // Refused before the task tracker sees the request: a refused awaiter registered as waiting would
            // be listed as active again when its target ends, and a later await of it would wait for a task
            // that has finished. Checked while an iteration is being ended too: the tasks of the cycle would
            // wait for each other for ever, and the iteration could not be ended.
            if (halted.contains(task)) {
                // An await by the code of a halted process is no await of the program, and it is not carried
                // out: neither the task tracker nor the cycle check hears of it, and the process does not
                // pause in it. An await cannot be stopped by blocking its task (it goes on to wait for the
                // other thread), so the process is ended by an exception that the await lets pass. It is not
                // recorded: what a halted process throws is no failure. The process may not know yet that it is
                // halted, if the await of a halted process has returned to it.
                JmcRuntime.noteStop();
                throw HaltExecutionException.error("task " + task + " was halted; its await is not carried"
                        + " out");
            }
            refuseAwaitCycle(task, event);
        }
        if (type == JmcRuntimeEvent.Type.START_EVENT && halted.contains(event.<Long>getParam("startedBy"))) {
            // Started by the code of a halted process: in the program it does not start.
            halted.add(task);
        }
        super.updateEvent(event);
        if (type == JmcRuntimeEvent.Type.FINISH_EVENT) {
            finished.add(task);
        }
        if (halted.contains(task)) {
            onEventAfterHalt(task, type, event);
            return;
        }
        if (type == JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT
                && halted.contains(event.<Long>getParam("joinedTask"))) {
            // The awaited process was halted, and in the program this await does not return. It returned
            // here because the code of the halted process ended otherwise than by its halt.
            awaiting.remove(task);
            if (task == MAIN) {
                endForMain(event.<Long>getParam("joinedTask"));
            }
            halted.add(task);
            // In the program the awaiter is blocked at its await; the graph of a terminal state says so.
            // (While main's final request is being answered nothing more is recorded: the awaited process
            // was not awaited by main, or it would have ended before that request, so main's end is an
            // error of the lifecycle rules and no terminal state follows.)
            if (terminalReached && recorder != null) {
                recorder.block(task);
            }
            return;
        }
        // The outcome of the iteration is settled. Events are followed only to bring the tasks to their end,
        // and to find errors of the program on the way.
        if (ending) {
            switch (type) {
                // The awaits are followed, for the cycle check.
                case JOIN_REQUEST_EVENT -> awaiting.put(task, event.getParam("waitingTask"));
                case JOIN_COMPLETE_EVENT -> awaiting.remove(task);
                // What a task does between two events is a step of the program wherever it happens, so a
                // failure is the program's error here too. (A task that was halted does not come here.)
                case FINISH_EVENT ->
                {
                    if (task != MAIN && Boolean.TRUE.equals(param(event, "failed"))) {
                        latch("process " + task + " failed: " + param(event, "failure"));
                    }
                }
                // Unwinding: a request must still be parked so that it is blocked in its turn.
                case MP_RECV_REQUEST_EVENT, ND_EVENT ->
                        waiting.put(task, new Waiting(WaitKind.ENDING, null, null, true, 0, null));
                // A process that was just being started still starts; its later events are treated by the
                // rules of this switch.
                case START_EVENT ->
                {
                }
                // Any other event stops its task here, so that a task that never reaches a request
                // (a loop of sends, say) cannot keep the ended iteration alive.
                default ->
                {
                    if (task != MAIN) {
                        halted.add(task);
                    }
                    throw HaltTaskException.blocked(task);
                }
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
            // Not reached: an event that is not followed was refused above.
            default -> throw new IllegalStateException("event " + type + " is not followed");
        }
    }

    /**
     * A task was created. It gets its path and a trace, so that a message to it can be pending before it
     * starts.
     *
     * @param task the creator
     * @param event the event; it names the new task and says whether it is a daemon
     * @throws HaltExecutionException if the event names no task, or the task has another id than in an
     *     earlier iteration
     */
    private void onCreated(long task, JmcRuntimeEvent event) {
        Long child = param(event, "createdTask") instanceof Long c ? c : null;
        if (child == null) {
            fail("a creation event of task " + task + " names no task", task == MAIN);
            return;
        }
        String parentPath = pathOf.get(task);
        int index = childCount.merge(parentPath, 1, Integer::sum) - 1;
        String path = parentPath + "/" + index;
        // The first iteration that creates this task fixes its id; every later one must agree.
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

    /**
     * Refuses a write to a static field of a class that is not registered with a static initializer.
     *
     * <p>The search runs the program once per execution in one JVM. The runtime runs the static initializer
     * of every registered class again at the start of each execution, and that is all that
     * gives static fields their initial values back. A class without a static initializer (and an enum, and
     * a class that is not instrumented) is not registered, so a value written to one of its static fields in
     * one execution is still there in the next: the next execution starts from a state that the program does
     * not start from, and the check can pass or fail wrongly. Such a write ends the check with "not
     * supported". The class asked about is the one that declares the field, also where the write names a
     * subclass: the initializer of a subclass does not give a field of its superclass its value back.
     *
     * <p>A write made while the static initializer of an instrumented class runs is not refused, whichever
     * class the field belongs to: the runtime repeats that initializer, and with it the write, in later
     * executions. This also keeps a check apart from classes that an earlier check of the same JVM
     * registered, whose initializers the runtime runs again whether or not the program uses them. Of
     * several initializers on the stack the innermost decides, and the initializer of an interface, an enum
     * or a class that is not instrumented does not count: the runtime does not run its code again.
     *
     * <p>The answer is asked at each write. Limits, where a check can still pass or fail wrongly:
     *
     * <ul>
     *   <li>A registered class is not refused, although its initializer gives back only what it assigns: a
     *       static field declared without an initial value and not assigned in the initializer keeps its
     *       value between executions, as does an object that the initializer does not create anew. The
     *       same holds for a write that an initializer makes on some of its runs only, and for one whose
     *       value depends on what was there before (a counter of another class that the initializer
     *       advances gives 1 in the first execution and 2 in the second).
     *   <li>An initializer that reads a static field of another class is run again before the execution
     *       starts, so it reads the initial value where the program would have changed the field before
     *       the first use of the class.
     *   <li>The initializer of an interface, an enum or a class that is not instrumented runs once in the
     *       JVM: the objects it creates and what it does to other classes are not renewed.
     *   <li>An initializer that failed with an exception is not run again: what it wrote before it failed
     *       was accepted and stays.
     *   <li>A write accepted because an initializer makes it is repeated only as that initializer is run
     *       again: in the order in which the initializers finished, not in the order of this execution,
     *       and before the execution starts, so an execution that does not use the writing class, or reads
     *       the field before it uses that class, finds the value already written. Initializers that need
     *       each other in a cycle are refused by the runtime, and a dependence that goes through no static
     *       field (a file, a system property) is not seen.
     *   <li>The event of a write to a static field comes after the write. A refused write has therefore
     *       happened, and the value is there for a later check in the same JVM. So is everything else in
     *       this list that an initializer does not give back: initializers run again before every
     *       execution of a check, also its first, and what they do not assign, or compute from what was
     *       there before, comes from the check before.
     *   <li>Changes to an object that a static field of any class refers to are writes to that object, not
     *       to the field, and are not seen here.
     *   <li>Only writes that instrumented code reports are seen, those by {@code Field.set} included: not
     *       those of an enum's own code or of a class that is not instrumented, not a {@code Field.set}
     *       that the program calls by {@code Method.invoke}, not a write by a handle that a library
     *       invokes, and none at all where the agent is told to report synchronisation points only.
     *   <li>The declaring class is looked up through the context class loader of the writing thread. Where
     *       that loader does not find the class named at the write, the named class decides: a write
     *       through a registered subclass to a field of a superclass without an initializer is then
     *       accepted.
     *   <li>A write by a process that was halted, or while the execution is being ended, is not looked at:
     *       such code does not run in turn with the other tasks, and the registry of classes must be asked
     *       only by the task whose turn it is. The value it writes is there in the next execution as well.
     *   <li>Outside a check (the strategy driven by hand) nothing is refused.
     * </ul>
     *
     * @param task the task that writes
     * @param event the write
     * @throws HaltExecutionException if the write is refused
     */
    private void refuseUnresetStaticWrite(long task, JmcRuntimeEvent event) {
        if (event.getParam("instance") != null || ending || halted.contains(task)) {
            return;
        }
        if (!(event.getParam("owner") instanceof String owner)) {
            return;
        }
        String name = String.valueOf((Object) event.getParam("name"));
        String type = staticFieldOwner(owner.replace('/', '.'), name);
        if (type.isEmpty() || JmcRuntimeUtils.isRegisteredWithStaticInitializer(type)
                || inInitializerThatIsRunAgain()) {
            return;
        }
        String message;
        try {
            // Records the refusal for the checker, which reports it in place of any other failure of the
            // check. Outside a check nothing is recorded and nothing thrown.
            JmcRefusal.refuse("a write to the static field " + type + "." + name + " under mp-state: the class"
                    + " has no static initializer that JMC runs again, so the field would keep the value in the"
                    + " next execution");
            return;
        } catch (JmcUnsupportedFeatureException refused) {
            message = refused.getMessage();
        }
        // Ends the execution by the strategy's own way; the exception of the refusal could be caught by the
        // program.
        fail(message, task == MAIN);
    }

    /**
     * The class whose static field a write without an object goes to. A write to a field of an object
     * through a null reference is reported like a write to a static field, without an object, before it
     * throws; the declaration tells the two apart.
     *
     * @param named the class named at the access, with dots
     * @param name the field's name
     * @return the name of the declaring class, with dots; {@code named} if the field cannot be looked up (it
     *     then counts as a static field of that class); the empty string if the field is found and is not
     *     static
     */
    private String staticFieldOwner(String named, String name) {
        return staticFieldOwner.computeIfAbsent(named + "." + name, k -> {
            try {
                ClassLoader loader = Thread.currentThread().getContextClassLoader();
                Class<?> declaring = declaring(Class.forName(named, false, loader), name);
                if (declaring != null) {
                    return java.lang.reflect.Modifier.isStatic(declaring.getDeclaredField(name).getModifiers())
                            ? declaring.getName() : "";
                }
            } catch (ReflectiveOperationException | LinkageError | SecurityException e) {
                // Not a field that can be looked up here.
            }
            return named;
        });
    }

    /**
     * Whether this thread is running a static initializer that the runtime runs again. The agent moves the
     * initializer of a class it instruments into methods named {@code $staticInit...} (the name {@code
     * $jmc$staticInit...} is accepted as well, for a class whose static state the runtime manages itself);
     * the class's own {@code <clinit>} calls them at the first use of the class, and the runtime again in
     * later executions, unless the initializer failed. So the innermost initializer on the
     * stack decides, since a write is repeated only if the initializer that makes it is run again: it must
     * be such a method of a class. A frame {@code <clinit>} innermost is the initializer of an interface, an
     * enum or a class that is not instrumented, which runs once in the JVM; the method of that name which the
     * agent makes for an interface does not run the interface's code. The registry of classes is not asked:
     * the frame says the same, also while the class's first initialization is still running.
     *
     * @return whether the innermost initializer on the stack of this thread is one that is run again
     */
    private static boolean inInitializerThatIsRunAgain() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                .filter(f -> f.getMethodName().equals("<clinit>") || isInitializerRunAgain(f.getMethodName()))
                .findFirst()
                .map(f -> isInitializerRunAgain(f.getMethodName()) && !f.getDeclaringClass().isInterface())
                .orElse(false));
    }

    /**
     * Whether a method name is one of those under which the agent keeps the body of a static initializer so
     * that the runtime can run it again: {@code $staticInit...}, or {@code $jmc$staticInit...} for a class
     * whose static state the runtime manages itself.
     *
     * @param method the name of a method
     * @return whether it is such a name
     */
    private static boolean isInitializerRunAgain(String method) {
        return method.startsWith("$staticInit") || method.startsWith("$jmc$staticInit");
    }

    /**
     * An access to memory that instrumented code reported. The strategy does not follow memory, with one
     * exception. The code of a halted process that still runs (a {@code finally} block, a handler) is no
     * part of an execution, but what it writes to memory stays written. A task of the program that reads
     * such a place afterwards (main, after its final request has ended a waiting daemon whose {@code
     * finally} block set a flag) would see a value that no execution of the program produces, and the
     * check could pass where the program fails. So the places that halted processes write are remembered,
     * and a read of one of them by a task that was not halted is an error. A write by such a task makes
     * the place one of the program again.
     *
     * <p>Not checked while the iteration is being ended: its outcome is settled then. The initial state
     * that a static initialiser builds is not remembered, whichever task runs the initialiser (see {@link
     * #initialises}). Seen only for accesses that are reported: fields in instrumented classes of a check
     * that runs with the agent, and array elements and atomic updates when the agent also reports those.
     * Memory behind classes that are not instrumented (a list, a string builder) is not seen.
     *
     * @param task the task that accesses memory
     * @param write whether it writes
     * @param event the event; it names the object (none for a static field), the class and the field, or
     *     for an array the index
     * @throws HaltExecutionException if a task that was not halted reads what a halted process wrote
     */
    private void onMemoryAccess(long task, boolean write, JmcRuntimeEvent event) {
        boolean byHalted = halted.contains(task);
        if (!byHalted && writtenAfterHalt.isEmpty()) {
            // The usual case: nothing to remember and nothing to look up.
            return;
        }
        Object instance = event.getParam("instance");
        Object object = instance != null ? instance : STATIC;
        String owner = String.valueOf(param(event, "owner")).replace('/', '.');
        String name = String.valueOf(param(event, "name"));
        String place = place(owner, name);
        // An atomic update is reported as a read that carries the update. Whether it writes depends on the
        // value it finds, which the strategy does not know: by a halted process it is taken for a write
        // (the safe side: at worst an error where the update changed nothing), and by any other task for a
        // read only, so that it does not make a place clean that it may have left as it was.
        boolean update = param(event, "updateWrites") != null;
        Map<String, Long> places = writtenAfterHalt.get(object);
        if (byHalted) {
            if (!write && places != null && places.containsKey(place)) {
                // It has read what clean-up code wrote. An initialiser it runs from now on may copy that
                // value into the initial state of a class, so its initialisers are no longer excused.
                readAfterHaltWrites.add(task);
            }
            if ((write || update) && (readAfterHaltWrites.contains(task)
                    || !initialises(instance == null ? place : null, name))) {
                writtenAfterHalt.computeIfAbsent(object, k -> new HashMap<>()).put(place, task);
            }
            return;
        }
        if (places == null) {
            return;
        }
        if (write) {
            places.remove(place);
            return;
        }
        Long writer = places.get(place);
        if (writer != null && !ending) {
            fail("task " + task + " read " + owner + "." + name + ", which process " + writer + " wrote after"
                    + " the check had ended it (in a finally block, or in a handler that caught the end);"
                    + " that write is no part of an execution of the program, so the value is not one the"
                    + " program produces. A process must not pass results to another task through memory",
                    task == MAIN);
        }
    }

    /**
     * Whether a write on the calling thread belongs to the initial state that a static initialiser builds.
     * That state is taken to be the same whichever task happens to use the class first, so it is not held
     * against the halted process that did. For a static field this is a write by the initialiser of the
     * field's own class; a write of an initialiser to a static field of another class is a side effect like
     * any other. For a field of an object or an array element it is any write while a static initialiser
     * runs: the objects that an initialiser creates and fills are part of what it sets up. The caller does
     * not excuse a process that has read a place still remembered as written after a halt: its
     * initialisers may copy that.
     *
     * <p>This is a rule of thumb, and it is wrong for an initialiser whose result depends on who runs it or
     * when. How far that matters depends on the class.
     *
     * <p>A class that JMC initialises again in each execution does not keep what an initialiser set up when
     * only a halted process had used the class: the runtime initialises it again when a task of the program
     * first uses it, in that task, so the program reads what its own first use gives. The excuse then covers
     * writes that are thrown away. What still goes unnoticed, so that a check can pass where the program
     * fails: an initialiser that changes an object which existed before, since that object keeps the change.
     * A write of such an initialiser to a static field of another class is not excused here, and the runtime
     * refuses a later use of that class.
     *
     * <p>A class that JMC does not initialise again (an enum, an interface, a class that the agent does not
     * instrument in full) keeps the values of the one run that the JVM gave it, whoever ran it. There more
     * goes unnoticed: an initialiser that records its thread or the time, and one that copies memory which
     * the program changes later (run early by clean-up code, it has copied the old value). And there more
     * is remembered, and reported when a task that was not halted reads it, although the program has no
     * error: an initialiser's write to a static field of another class whose own initialiser is not
     * running on that thread (inside a nested initialisation the outer class's fields are excused), which
     * the program's own first use of the class would have made too; and the ordinary initial values of a
     * class first used by a halted process that has read a place still remembered as written after a halt,
     * whichever process wrote it, since from then on none of its initialisers is excused.
     *
     * @param staticPlace for a static field its place, as {@link #place} gives it (the declaring class, a
     *     dot, the name); {@code null} for a field of an object or an array element
     * @param name the field's name
     * @return whether such an initialiser is on the stack of this thread
     */
    private static boolean initialises(String staticPlace, String name) {
        String declaring = staticPlace == null ? null
                : staticPlace.substring(0, staticPlace.length() - name.length() - 1);
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(f -> f.getMethodName().equals("<clinit>")
                && (declaring == null || f.getClassName().equals(declaring))));
    }

    /**
     * The name of a field for the memory check: its declaring class and its name. An access names the class
     * through which the field is used, which may be a subclass of the one that declares it; the field is
     * looked up as the language does, in that class and then in its superclasses and their interfaces. For
     * an array element (the name is the index, and no class has such a field) and for a class that cannot
     * be looked up, the names are used as they are. Classes are told apart by name: two classes of the same
     * name from different class loaders are taken for one, which the check does not support.
     *
     * @param owner the class named at the access
     * @param name the field's name
     * @return the place
     */
    private String place(String owner, String name) {
        return declaringClass.computeIfAbsent(owner + "." + name, k -> {
            try {
                ClassLoader loader = Thread.currentThread().getContextClassLoader();
                Class<?> declaring = declaring(Class.forName(owner, false, loader), name);
                if (declaring != null) {
                    return declaring.getName() + "." + name;
                }
            } catch (ClassNotFoundException | LinkageError | SecurityException e) {
                // Not a class that can be looked up here: the names as given.
            }
            return k;
        });
    }

    /**
     * The class or interface that declares the field found under a name from a class: the class itself, else
     * its interfaces, else its superclass, in that order at each level.
     *
     * @param from the class to start at
     * @param name the field's name
     * @return the declaring class, or {@code null} if there is no such field
     */
    private static Class<?> declaring(Class<?> from, String name) {
        if (from == null) {
            return null;
        }
        for (java.lang.reflect.Field f : from.getDeclaredFields()) {
            if (f.getName().equals(name)) {
                return from;
            }
        }
        for (Class<?> i : from.getInterfaces()) {
            Class<?> found = declaring(i, name);
            if (found != null) {
                return found;
            }
        }
        return declaring(from.getSuperclass(), name);
    }

    /**
     * The error for a call of the API that main makes after its final request was answered.
     *
     * @param type the type of the event that the call raised
     * @return the message
     */
    private static String afterFinalRequest(JmcRuntimeEvent.Type type) {
        return "main used the message-passing API after its final request was answered (" + type
                + " after MpProcess.runMain returned); that request ends the program's processes, so the"
                + " whole program must run inside runMain";
    }

    /**
     * A task started. For main this is the first event of the iteration.
     *
     * @param task the started task
     * @param event the event; it names the task that started it
     * @throws HaltExecutionException if a process has no trace because its creation was not reported, or if
     *     the event names no starter that has a trace
     */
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
        // The start is recorded in the starter's trace first and the context taken after it: the context then
        // names the started task, and fixes the values its body captured.
        record(starter, TraceEvent.start(task));
        own.start(traces.get(starter).key());
        if (clocksOn) {
            // What the starter knows at this point is in the causal past of everything the started task does.
            clocks = clocks.spawn(starter, task);
        }
        if (recorder != null) {
            recorder.started(task, starter);
        }
    }

    /**
     * A task finished. A failure of a process is the iteration's error. When main finishes, the lifecycle
     * rules are checked and the final state is reported to the search.
     *
     * @param task the finished task
     * @param event the event; for a process it says whether the body failed, and with what
     * @throws HaltExecutionException if main finished against a lifecycle rule or a replayed path has
     *     decisions left, or if the program is not deterministic
     */
    private void onFinish(long task, JmcRuntimeEvent event) {
        boolean failed = Boolean.TRUE.equals(param(event, "failed"));
        record(task, TraceEvent.finish(failed));
        if (task != MAIN) {
            if (failed) {
                // Only recorded: main gets the error at its next event. Throwing here would end the process's
                // thread before it hands control back to the scheduler.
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
        // The processes awaited by main, by a process main awaited, and so on. That a process merely finished
        // does not count: another schedule may finish it later.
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
        // Every process has ended here, awaited or, for a daemon, by the answer to main's final request. So
        // nothing is enabled, and the configuration is a terminal state unless it was visited before.
        Search.Step step = stable(List.of());
        if (step.kind() == Search.Step.Kind.TERMINAL) {
            // Main can finish in a blocked execution: answering its final request may have had to block a
            // process.
            terminalReached = true;
            terminalBlockedByKey.put(lastKey, terminalBlocked);
            search.terminal(terminalBlocked);
        } else if (step.kind() == Search.Step.Kind.DRIFT) {
            fail("mp-state: the program is not deterministic: " + step.message(), true);
        }
        // A cut or a budget needs no action: the execution is over anyway.
        searchClosed = true;
        ending = true;
    }

    /**
     * A task asks to await another. This is no decision; the task runs on when the other has ended.
     *
     * @param task the awaiting task
     * @param event the event; it names the awaited task
     */
    private void onAwaitRequest(long task, JmcRuntimeEvent event) {
        Long target = event.getParam("waitingTask");
        awaiting.put(task, target);
        // Part of the task's key: between the request and the completion nothing else tells the two
        // configurations apart when every step is a decision.
        TraceEvent request = TraceEvent.awaitRequest(target);
        traces.get(task).request(request);
        transcript.add(List.of(task, request.key(Identity.FINE)));
    }

    /**
     * Fails the iteration if this await request closes a cycle of awaits (a chain of length 0 included).
     *
     * @param task the task that asks
     * @param event its request; it names the task to await
     * @throws HaltExecutionException if the awaited task is the asking one, or awaits it through a chain of
     *     awaits
     */
    private void refuseAwaitCycle(long task, JmcRuntimeEvent event) {
        Long target = event.getParam("waitingTask");
        // Each task awaits at most one other, so there is one chain to follow. It ends, because every request
        // that would have closed a cycle was refused.
        Long t = target;
        while (t != null && t != task) {
            t = awaiting.get(t);
        }
        if (t != null) {
            fail("task " + task + " awaits task " + target + ", which (through a chain of awaits) awaits task "
                    + task + ": an await cycle", task == MAIN);
        }
    }

    /**
     * An event of a process that the strategy has halted. The code that raises it runs only because of the
     * halt (see {@link #halted}), so the event adds nothing to the execution: no message is sent, no process
     * is awaited, nothing but the end below is traced or recorded, and a failure is not reported. The
     * process counts as ended blocked. Accesses to memory and static initialisers are passed over before
     * this method, as for any task, and a new await is refused before it (see {@link #updateEvent}).
     *
     * <ul>
     *   <li>Its end: under the final request the trace gets the end of a process that ended by its halt,
     *       which is what the event would have said without that code.
     *   <li>The completion of an await begun before the halt: followed so that the tasks can end.
     *   <li>The start of a process started by such code: the new process is halted from its start.
     *   <li>Any other event (a send, a request, a choice, a creation) stops the process again.
     * </ul>
     *
     * @param task the halted process
     * @param type the type of the event
     * @param event the event
     * @throws HaltTaskException to stop the process again
     */
    private void onEventAfterHalt(long task, JmcRuntimeEvent.Type type, JmcRuntimeEvent event)
            throws HaltTaskException {
        switch (type) {
            case FINISH_EVENT ->
            {
                if (!ending) {
                    record(task, TraceEvent.finish(false));
                }
            }
            case JOIN_COMPLETE_EVENT -> awaiting.remove(task);
            // START_EVENT too: a process started by the code of a halted one is stopped before its body runs.
            default -> throw HaltTaskException.blocked(task);
        }
    }

    /**
     * Main's await of a halted process returned. In the program main would wait in it for ever, so the
     * execution ends here as one in which main is blocked. An await takes no answer that would block main,
     * and what the await is about to throw in main would be reported as main's failure; so the execution is
     * ended by the exception with which the checker ends an execution without an error.
     *
     * <p>The iteration is being ended whenever this happens, and its outcome is settled: a process that
     * main awaits is halted only then. (The answer to main's final request halts processes too, but main
     * waits at that request then, not in an await, and may not await anything afterwards.) Limitation: the
     * checker does not count an execution ended here among the iterations asked for.
     *
     * @param target the halted process that main awaited
     * @throws HaltExecutionException always: the end of the execution
     */
    private void endForMain(long target) {
        if (!searchClosed) {
            fail("mp-state: main's await of process " + target + ", which was halted, returned before the"
                    + " outcome of the execution was settled", true);
        }
        if (terminalReached && recorder != null) {
            recorder.block(MAIN);
        }
        throw HaltExecutionException.reexecutionNeeded();
    }

    /**
     * An await completed: the awaited task finished, and its past is now in the past of the awaiter.
     *
     * @param task the awaiting task
     * @param event the event; it names the awaited task
     */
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

    /**
     * A task sends a message. The message is emitted at once, or, under {@code mbox} with big steps, when the
     * search decides so.
     *
     * @param task the sender
     * @param event the event; it holds the model, the destination, the message and the visibility
     * @throws HaltExecutionException if the destination does not exist
     */
    private void onSend(long task, JmcRuntimeEvent event) {
        CommunicationModel model = event.getParam("model");
        Tid dst = event.getParam("dst");
        MpMessage value = event.getParam("value");
        if (!created.contains(dst.raw())) {
            fail("a send names task " + dst.raw() + ", which no process of this execution has", task == MAIN);
        }
        if (needsClocks(model)) {
            // The iteration is being ended for the restart, so the send is dropped. The new search emits it
            // when an execution comes to it.
            return;
        }
        // Counted when the send is requested, also if it is emitted later: the index says which send of the
        // task it is.
        long index = sendCount.merge(task, 1L, Long::sum) - 1;
        Envelope envelope = new Envelope(Tid.of(task), index, Tid.of(dst.raw()), model, value);
        // Which of two mbox sends to one destination is emitted first can be observed, so the emission is a
        // decision. When every step is a decision, the step that brought the task here already was one.
        if (model == CommunicationModel.MBOX && options.granularity() == Granularity.BIG_STEP) {
            park(task, new Waiting(WaitKind.DEFERRED_SEND, model, null, true, 0, envelope, annotationOf(event)),
                    TraceEvent.deferredSend(model, dst.raw(), ValueKey.of(value), index));
        } else {
            emit(task, envelope, annotationOf(event));
        }
    }

    /**
     * The visibility an event's call gave it.
     *
     * @param event the event
     * @return the annotation; {@link Annotation#DEFAULT} for an event without the parameter
     */
    private static Annotation annotationOf(JmcRuntimeEvent event) {
        return param(event, "annotation") instanceof Annotation a ? a : Annotation.DEFAULT;
    }

    /**
     * Emits a message: from here on it is pending and can be delivered.
     *
     * @param task the sender
     * @param e the message with its destination, model and send index
     * @param annotation the visibility of the send, for the recorded graph
     */
    private void emit(long task, Envelope e, Annotation annotation) {
        VectorClock stamp = null;
        if (clocksOn) {
            // The sender's clock advances at the emission, not at the request, so that the stamps follow the
            // order in which messages become pending.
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

    /**
     * A task raised a receive request. Besides receives, the message-passing API uses this event for three
     * requests that no message answers: the await of a process that ended blocked, a failed assume, and
     * main's final request.
     *
     * @param task the task
     * @param event the event; a parameter of its own marks each of the three
     */
    private void onRequest(long task, JmcRuntimeEvent event) {
        CommunicationModel model = event.getParam("model");
        Predicate<MpMessage> guard = event.getParam("guard");
        boolean blocking = Boolean.TRUE.equals(event.getParam("blocking"));
        Object target = param(event, "awaitOfBlocked");
        // The three marked requests come first: they carry a model and a guard like a receive, and would be
        // taken for one.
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

    /**
     * Whether this event needs clocks the run does not keep; if so the search is restarted with them. The
     * states recorded so far have no clocks in their keys, so they cannot be used together with states that
     * do.
     *
     * @param model the model of the event
     * @return {@code true} if the iteration is now being ended for the restart and the event must not be
     *     handled as usual
     */
    private boolean needsClocks(CommunicationModel model) {
        if (model != CommunicationModel.CD || clocksOn) {
            return false;
        }
        LOGGER.info("mp-state: the program uses cd; restarting the search with clocks");
        clocksOn = true;
        restart = true;
        // The search is not told: it is thrown away at the reset.
        searchClosed = true;
        ending = true;
        return true;
    }

    /**
     * Holds a task until its request is answered. The request becomes part of the task's key and of the
     * transcript.
     *
     * @param task the task
     * @param w the request, for computing its decisions and its answer
     * @param request the request as the task's trace shows it
     */
    private void park(long task, Waiting w, TraceEvent request) {
        waiting.put(task, w);
        traces.get(task).request(request);
        transcript.add(List.of(task, request.key(Identity.FINE)));
    }

    /**
     * Adds an event to a task's trace, if the task has one, and to the transcript.
     *
     * @param task the task
     * @param event the event
     */
    private void record(long task, TraceEvent event) {
        TaskTrace t = traces.get(task);
        if (t != null) {
            t.append(event);
        }
        // The finer identity, whatever the keys use: a repeated path must repeat the very sends, not only
        // equal values.
        transcript.add(List.of(task, event.key(Identity.FINE)));
    }

    // ------------------------------------------------------------------ faults

    /**
     * Writes how the search ended to the log, once per check: a test that selects the strategy by its name
     * has no other way to tell an exhausted search from one that stopped early, because the checker ends
     * both without an error.
     */
    private void logOutcome() {
        String counts = search.states() + " states, " + search.transitions() + " transitions, "
                + search.iterations() + " iterations";
        if (replay != null) {
            // A replay takes the decisions of one path only; its status says nothing about other states.
            LOGGER.info("mp-state: replay of a path ended with status {}: {}", status(), counts);
            return;
        }
        switch (status()) {
            case COMPLETE -> LOGGER.info("mp-state: search complete, every reachable state was visited: {}",
                    counts);
            case ERROR -> LOGGER.info("mp-state: search ended at an error after {}; decisions that lead to it: {}",
                    counts, counterexample());
            case BOUNDED -> LOGGER.warn(heapFull
                    ? "mp-state: search NOT complete, the heap is nearly full (" + heap.found() + "); give the JVM"
                            + " more memory (-Xmx) or bound the search: {}"
                    : endedByProgram
                    ? "mp-state: search NOT complete, the program ended the check itself: {}"
                    : "mp-state: search NOT complete, a bound of the search or its time limit was reached: {}",
                    counts);
            case DRIFT -> LOGGER.warn("mp-state: search NOT complete, the program behaved differently when an"
                    + " execution was repeated: {}", counts);
            default -> LOGGER.warn("mp-state: search NOT complete, the check ended (iterations or time ran out)"
                    + " while states were left to visit: {}", counts);
        }
    }

    /**
     * Records the iteration's error and throws it on the calling thread.
     *
     * @param message what went wrong
     * @param onMain whether the calling thread is main's; the exception then counts as delivered, because the
     *     checker gets it from main
     * @throws HaltExecutionException always: the iteration's error, which is an earlier one if there was one
     */
    private void fail(String message, boolean onMain) {
        latch(message);
        if (onMain) {
            delivered = true;
        }
        throw fault;
    }

    /**
     * Tells the search that the open iteration failed. If the search has already closed the iteration (the
     * error came up while the iteration was being ended), the search cannot take it: the strategy then keeps
     * the error and the decisions of the iteration itself, and stops the search. If the search is in a
     * drift, or the error makes it one because the path was still being repeated, the status stays {@code
     * DRIFT} and no path is kept.
     */
    private void closeSearchOnError() {
        if (!searchClosed) {
            searchClosed = true;
            try {
                search.error();
            } catch (IllegalStateException e) {
                // The search takes an error only while it waits for the next configuration. If it does not,
                // for instance because it has just found a drift itself, it is stopped; that changes nothing
                // if it is no longer running.
                search.stop();
            }
        }
        // Without a counterexample or a drift in the search, the error is a late one. A restart that is due
        // is given up: the error is one of the program, with or without clocks.
        if (search.status() != Search.Status.ERROR && search.status() != Search.Status.DRIFT) {
            search.stop();
            restart = false;
            lateError = true;
            latePath = List.copyOf(fired);
        }
    }

    /**
     * Records the iteration's error (the first one only); main receives it on its next event, or as the
     * answer to its request when the other tasks have been ended (see the class documentation for the
     * requests that do not pass it on).
     *
     * @param message what went wrong
     */
    private void latch(String message) {
        // Later errors may be consequences of the first one, or of unwinding the tasks after it.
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

    /**
     * Chooses the task that runs next, on the scheduler's thread, while all tasks are paused.
     *
     * @return the task to resume or to block, or {@code null} if no task is paused under the strategy's
     *     control
     */
    @Override
    public SchedulingChoice<?> nextTask() {
        try {
            return next();
        } catch (RuntimeException e) {
            // An exception here would end the scheduler's loop and hang the run.
            LOGGER.error("mp-state: failure while scheduling", e);
            // The two steps after latch repeat what it does itself, because it does nothing if an error is
            // recorded already.
            latch("mp-state: " + e);
            closeSearchOnError();
            ending = true;
            return endStep();
        }
    }

    /**
     * Runs the iteration up to the next task to resume. It loops because some steps resume no task: a budget
     * stop, an error, the end of the iteration, the decision to answer main's final request, or any decision
     * but {@link Decision.Kind#RUN} when every step is a decision.
     *
     * @return the choice, or {@code null} if no task is paused under the strategy's control
     */
    private SchedulingChoice<?> next() {
        while (true) {
            if (ending) {
                return endStep();
            }
            if (passingTask != null) {
                // The task paused after a read or a write of memory, which is no scheduling point: it goes
                // on before anything else is considered, in every mode. It is not a decision, it reaches no
                // new configuration, and it is not counted as an eager step (a loop over memory is bounded
                // by the program, like any computation between two events).
                long t = passingTask;
                passingTask = null;
                return SchedulingChoice.task(t);
            }
            Set<Long> runnable = runnable();
            if (draining) {
                // The tasks released while main's final request is answered run under the same budget.
                if (!runnable.isEmpty() && eagerBudgetSpent()) {
                    continue;
                }
                return drainStep(runnable);
            }
            // Big steps: as long as some task can run, the configuration is not stable and the search is not
            // asked.
            if (options.granularity() == Granularity.BIG_STEP && !runnable.isEmpty()) {
                if (eagerBudgetSpent()) {
                    continue;
                }
                // Always the lowest id: a repeated path must run the tasks in the same order, since the
                // transcripts are compared.
                long t = runnable.iterator().next();
                return resume(t);
            }
            List<Decision> decisions = decisions(runnable);
            // A guard failed while the decisions were computed.
            if (ending) {
                continue;
            }
            if (decisions.isEmpty() && runnable.isEmpty() && waiting.isEmpty()) {
                // Nothing is paused under this strategy's control (a task is inside the runtime).
                return null;
            }
            // A terminal state. The rule on processes that never start is checked here too, since main may be
            // blocked and never finish.
            if (decisions.isEmpty() && !notStarted.isEmpty()) {
                latch("process(es) " + notStarted + " were created and never started");
                continue;
            }
            decisions = narrowToReplay(decisions);
            // The path does not replay, or has ended; the iteration is being ended.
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
                    // Classified now: ending the iteration removes the waiting requests the classification
                    // reads.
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
                    // A drift. The search has stopped itself, so it is marked closed before the error is
                    // recorded.
                    searchClosed = true;
                    latch("mp-state: the program is not deterministic: " + step.message());
                }
            }
        }
    }

    /**
     * The tasks that can run now: started, not finished, not inside an await and not paused on a request. A
     * finished task is excluded explicitly, as a safeguard: the task tracker removes it at its finish event,
     * and a refused await is never registered with the tracker (see {@link #updateEvent}).
     *
     * @return a new set, lowest id first
     */
    private Set<Long> runnable() {
        Set<Long> out = new TreeSet<>(getActiveTasks());
        out.removeAll(waiting.keySet());
        out.removeAll(finished);
        return out;
    }

    /**
     * In a replay, keeps of the enabled decisions only the next one of the given path. The search then sees
     * one decision per configuration and has nothing to backtrack to, so one iteration ends it, or two if
     * the first one ended in the restart with clocks.
     *
     * @param decisions the decisions enabled now
     * @return the decisions to report, or {@code null} if the iteration is being ended: the path does not
     *     replay, or it is used up while decisions are enabled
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

    /**
     * The message for an execution that ended before the path to replay did.
     *
     * @return the message
     */
    private String replayLeftOver() {
        return "mp-state replay: the execution ended after " + replayAt + " of the path's " + replay.size()
                + " decisions";
    }

    /**
     * Reports the current configuration to the search, with the transcript since the last one, and starts a
     * new transcript.
     *
     * @param decisions the decisions enabled now
     * @return the search's answer
     */
    private Search.Step stable(List<Decision> decisions) {
        Map<Long, LocalKey> locals = new TreeMap<>();
        for (Map.Entry<Long, TaskTrace> e : traces.entrySet()) {
            locals.put(e.getKey(), e.getValue().key());
        }
        StateKey key = StateKey.of(locals, buffers, clocksOn ? clocks : null, identity);
        lastKey = key;
        // Handed over for good: the search keeps the list and compares it in later iterations. Clearing and
        // refilling the same list would change what it has recorded.
        List<Object> seen = Collections.unmodifiableList(transcript);
        transcript = new ArrayList<>();
        eagerSteps = 0;
        return search.onStable(key, decisions, seen);
    }

    /**
     * The decisions enabled now; the messages behind the deliveries are kept in {@link #candidates}. If a
     * guard throws, the iteration's error is recorded and the result is empty.
     *
     * @param runnable the tasks that can run; they give decisions only when every step is one
     * @return a new list, empty if nothing can be decided
     */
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
                        // A guard is code of the program, so whatever it throws, an Error too, is an error of
                        // the program.
                        latch("the guard of a receive of task " + task + " failed: " + ex + "; a guard reads only"
                                + " its argument and captured values and never calls the runtime");
                        return List.of();
                    }
                    for (Pending p : ps) {
                        Decision d = Decision.deliver(task, p.envelope().src().raw(), p.envelope().sendIndex());
                        out.add(d);
                        candidates.put(d, p);
                    }
                    // A non-blocking receive may read nothing even when a message could be read.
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
                    // An await of a blocked process, a failed assume: nothing answers them.
                }
            }
        }
        if (options.granularity() == Granularity.EVENT) {
            for (long t : runnable) {
                out.add(Decision.run(t));
            }
        }
        // Main's final request waits until nothing else can happen: until then the daemons run on, and their
        // steps are part of the program.
        if (drain && out.isEmpty()) {
            out.add(Decision.drain(MAIN));
        }
        return out;
    }

    /**
     * Whether the terminal configuration reached now is blocked: some task waits for what cannot come. A
     * daemon waiting for a message is the normal end of a daemon and does not count.
     *
     * @return {@code true} if it is blocked, also if answering main's final request had to block a task that
     *     may not end so
     */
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

    /**
     * Takes a decision: updates the pending messages, the clocks, the trace and the graph, and prepares the
     * task's answer.
     *
     * @param d the decision; one of those computed last
     * @return the choice that resumes the task, or {@code null} if no task is to be resumed yet: when every
     *     step is a decision, resuming the task is one of its own, and main's final request is answered only
     *     after the other tasks have been ended
     */
    private SchedulingChoice<?> apply(Decision d) {
        // Kept here too, for an error that comes up when the search has closed the iteration.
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
                    // The receiver now knows what the sender knew at the emission.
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
                // The task gets no answer: it only waited for the emission.
                emit(task, w.envelope(), w.annotation());
            }
            default ->
            {
                // Main's final request: the other tasks are ended first, one per scheduling step.
                draining = true;
                return null;
            }
        }
        return stepwise ? null : resume(task);
    }

    /**
     * Resumes a task, with its answer if one is waiting for it.
     *
     * @param task the task
     * @return the choice
     */
    private SchedulingChoice<?> resume(long task) {
        SchedulingChoiceValue answer = answers.remove(task);
        return answer != null ? SchedulingChoice.task(task, answer) : SchedulingChoice.task(task);
    }

    /**
     * Counts one resumption of a task between two stable configurations against {@link
     * Options#maxEagerSteps()}. Once the budget is spent the iteration is being ended: a task that never
     * comes to wait would otherwise run for ever. The run is then no longer complete.
     *
     * @return whether the budget is spent
     */
    private boolean eagerBudgetSpent() {
        if (++eagerSteps <= options.maxEagerSteps()) {
            return false;
        }
        search.bound();
        searchClosed = true;
        if (search.status() == Search.Status.DRIFT) {
            // The recorded path was still being repeated, and the execution that recorded it came through
            // here within the budget: the program did not repeat itself. That is an error like any other
            // drift, so that the check does not end as if it had passed.
            latch("mp-state: the program is not deterministic: " + search.driftMessage());
        }
        ending = true;
        return true;
    }

    /**
     * Answers main's final request: every other waiting task is blocked first (greatest id first), tasks
     * they release run on, and main is resumed last. The resumptions count against the budget of eager
     * steps, see {@link #eagerBudgetSpent()}.
     *
     * @param runnable the tasks that can run
     * @return the choice
     */
    private SchedulingChoice<?> drainStep(Set<Long> runnable) {
        if (!runnable.isEmpty()) {
            return resume(runnable.iterator().next());
        }
        long t = waiting.lastKey();
        if (t != MAIN) {
            Waiting w = waiting.remove(t);
            // A daemon may end waiting for a message. Any other task blocked here, or a daemon blocked
            // otherwise, makes the execution a blocked one.
            if (w.kind() != WaitKind.RECV || !daemons.contains(t)) {
                terminalBlocked = true;
            }
            if (recorder != null) {
                recorder.block(t);
            }
            // No event of the task says that it was blocked, so the transcript is told here.
            transcript.add(List.of(t, "blocked"));
            halted.add(t);
            return SchedulingChoice.blockTask(t);
        }
        // Main is the lowest id, so it comes up only when no other task waits.
        waiting.remove(MAIN);
        draining = false;
        drained = true;
        record(MAIN, TraceEvent.drain());
        // The value means nothing; main only needs to be resumed.
        return SchedulingChoice.task(MAIN, new PrimitiveValue(0));
    }

    /**
     * One step of ending the iteration (see the class documentation).
     *
     * @return the choice, or {@code null} if main is neither able to run nor paused on a request
     */
    private SchedulingChoice<?> endStep() {
        // Main last, in every form: once main has ended the scheduler is not asked again, and a process
        // still paused then would outlive the iteration.
        Set<Long> runnable = runnable();
        boolean mainRunnable = runnable.remove(MAIN);
        if (!runnable.isEmpty()) {
            // A task that was answered and not yet resumed still gets its answer.
            return resume(runnable.iterator().next());
        }
        // Taken out for a moment, so that the lookup below sees the processes only.
        Waiting mainWaiting = waiting.remove(MAIN);
        if (!waiting.isEmpty()) {
            long t = waiting.lastKey();
            waiting.remove(t);
            if (mainWaiting != null) {
                waiting.put(MAIN, mainWaiting);
            }
            // Only a terminal state gives a graph. Its waiting tasks end with a block event; an iteration
            // that was cut has no graph to complete.
            if (terminalReached && recorder != null) {
                recorder.block(t);
            }
            halted.add(t);
            return SchedulingChoice.blockTask(t);
        }
        if (mainRunnable) {
            return resume(MAIN);
        }
        if (mainWaiting == null) {
            return null;
        }
        if (fault != null && !delivered) {
            if (mainWaiting.kind() == WaitKind.CHOICE) {
                // A choice takes an index as its only answer. Main gets the first one and goes on; the error
                // is thrown at its next event, which is its end at the latest.
                return SchedulingChoice.task(MAIN, new PrimitiveValue(0));
            }
            if (mainWaiting.kind() == WaitKind.DEFERRED_SEND) {
                // A send takes no answer. Main goes on with its message not emitted; the error is thrown at
                // its next event, which is its end at the latest.
                return SchedulingChoice.task(MAIN);
            }
            // Any other request of main throws the error it is answered with.
            delivered = true;
            return SchedulingChoice.task(MAIN, new MpFaultValue(fault.getMessage()));
        }
        if (terminalReached && recorder != null) {
            recorder.block(MAIN);
        }
        return SchedulingChoice.blockTask(MAIN);
    }

    /**
     * A parameter of an event that may be absent.
     *
     * @param event the event
     * @param key the name of the parameter
     * @return its value, or {@code null} if the event has no parameters or not this one
     */
    private static Object param(JmcRuntimeEvent event, String key) {
        Map<String, Object> ps = event.getParams();
        return ps == null ? null : ps.get(key);
    }

    // ------------------------------------------------------------------ results

    /**
     * How the search stands: {@code COMPLETE} when every reachable state was visited (for a replay: when the
     * path ended in a terminal configuration), {@code BOUNDED} when a budget left some state out or the time
     * limit or a nearly full heap stopped the search, {@code ERROR} when an execution failed (see {@link
     * #errorMessage()} and {@link #counterexample()}), {@code DRIFT} when the program did not repeat itself
     * (also if the difference was a failure, or a budget that ran out), {@code RUNNING} while decisions
     * remain.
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
     * Replaces the watch of the heap, before the run.
     *
     * @param watch the watch to ask between iterations
     */
    void watchHeap(HeapWatch watch) {
        heap = Objects.requireNonNull(watch, "watch");
    }

    /**
     * Whether the search was stopped because the heap of the JVM was nearly full. The status is then {@code
     * BOUNDED}. Never true for a replay, nor for a search that an error or a drift ended.
     *
     * @return whether the heap ended the search
     */
    public boolean stoppedByHeap() {
        return heapFull;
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
     * @return the path, or {@code null} if the status is not {@code ERROR}: no error was found, or the run
     *     ended in a drift, for which there can still be an {@link #errorMessage()}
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
