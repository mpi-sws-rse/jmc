package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.StaticFields;
import org.mpi_sws.jmc.strategies.mp.DeclaredState;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.Premise;
import org.mpi_sws.jmc.mp.consistency.MpConsistency;
import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.mp.summary.MpValueEncoder;
import org.mpi_sws.jmc.mp.summary.SetIndex;
import org.mpi_sws.jmc.mp.summary.WitnessWriter;
import org.mpi_sws.jmc.mp.summary.Summary;
import org.mpi_sws.jmc.mp.summary.SummaryExporter;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.ReadValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The Must strategy ({@code "must"}): Algorithm 1 of the Must paper (optimal DPOR for
 * message-passing programs) running over JMC's runtime. It is structured like
 * {@code TrustStrategy}, and its decisions follow the Rust implementation in TraceForge
 * ({@code must.rs}). "Line n" below refers to line n of Algorithm 1.
 *
 * <p><b>One iteration = one graph.</b> {@link #initIteration} pops the exploration stack: a
 * {@link Forward} item re-points a receive to an alternative send or ⊥ (line 7), a
 * {@link Nondet} item sets a choice to another value (line 6), a {@link Backward} item is the
 * restricted graph of a backward revisit (line 13); the result is checked with
 * {@link MpConsistency#check} (line 16; an inconsistent graph is dropped) and becomes the
 * <em>guide</em>. An empty stack ends the run ({@link HaltCheckerException#ok()}).
 *
 * <p>Tasks are identified inside the graph by a <em>stable id</em> derived from the task's creation
 * path (the creator's name plus the index of the creation), so that ids agree across iterations
 * although the runtime numbers tasks afresh each time; main is task 1.
 *
 * <p><b>Replay.</b> Each task has a position in the guide; {@link #updateEvent} matches every
 * raised event against the task's next guide node (a mismatch is a nondeterministic program) and
 * answers it from the guide: a receive reading a send is answered once that send has been raised
 * in this iteration (until then the task is parked), a ⊥ receive at once, a nondet with its index.
 * Replayed nodes keep their stamps. A task past its guide runs free and <em>extends</em> the graph;
 * only free events generate alternatives.
 *
 * <p><b>Free events.</b> A send is appended and its backward revisits computed (lines 10–13 with
 * {@code RevisitCondition}, lines 17–22; a receive is maximal when it reads the least of its
 * options by {@code (tid, index)}; a nondet is maximal when it chose index 0). A receive gets its
 * options — the unread sends to it under its model that its guard accepts, so-minimal (p2p: the
 * earliest per sender; cd: the porf-minimal ones; asyn: all), by {@code (tid, index)} — plus ⊥ if non-blocking; a
 * non-blocking receive explores ⊥ first and pushes the sends (as {@code visit_rfs} in
 * {@code must.rs} does); a blocking one explores the least send and pushes the rest; a blocking
 * receive with no option is parked. A nondet explores index 0 and pushes the rest. When nothing
 * is runnable, a parked receive with options now is re-issued as a fresh receive; otherwise every
 * parked task gets a {@link MpLabel.Block} and is blocked (descending id), and the graph is a
 * blocked complete graph.
 *
 * <p><b>Scheduling.</b> Lowest-id runnable, unparked task first (FIFO). The explored set does not
 * depend on it; the seed is accepted for the factory's signature and unused. With shared memory (see
 * {@code memory}), a free event is held until every process stands at its next event, and then the first usable one
 * in id order is processed (a parked receive with a message counts): the proved search's first usable event in
 * thread order after the graph. Guide events are processed when raised.
 *
 * <p><b>Shared memory</b> (sequential consistency, with asyn, p2p and cd messages). A read gets the latest write of
 * its location in coherence order (or the initial value) and pushes its other sources; a write goes last in
 * coherence, pushes its other positions and revisits the reads of its location not porf-before it, as a send revisits
 * receives (one revisit per position of the write in the kept graph). Memory reads-from is in porf, so it orders cd
 * delivery as message reads-from does; p2p order is the sender's program order, which memory does not change.
 *
 * <p><b>Atomic operations</b> ({@code JmcAtomic*} with the agent's {@code readValues} option). An operation that may
 * write is an exclusive read and, if it writes for the value read, an exclusive write directly after it in its
 * thread, which must be the next write in coherence after the source of the read ({@link MpConsistency#memory}). The
 * exclusive write is an event of its own, so another event may come between the two in the exploration (after a
 * revisit of the read), but the scheduler adds a pending exclusive write before any other free event. Two operations
 * reading one source collide: the second write has no place, and the iteration ends without an outcome
 * ({@link #collisions()}).
 *
 * <p><b>Symbolic conditions</b> (ConDPOR, with {@link #setSolver}). A free condition asks a {@link
 * PathSolver} whether it can be true and whether it can be false under the conditions of the graph and the base
 * constraint ({@link #setBaseConstraint}). If both, the true side is explored and a {@link Branch} item pushed for the
 * other one; a condition with one possible outcome is an event too. A replayed condition asks nothing. All conditions
 * of the guide are given to the solver before the iteration starts, since a process that is past its guide can ask a
 * new one before another process has replayed its own. A backward revisit may delete conditions if each has the outcome
 * that would be explored first: true if this is possible with the conditions that the revisit keeps and the deleted
 * ones before it. This is one question for each deleted condition. No answer of the solver ends the run ({@link
 * #unknown()}).
 *
 * <p><b>At the end of an iteration</b> without a recorded error, the graph's {@code GraphCanon} is
 * counted (complete and blocked separately; under a split control it is only handed to the control, which
 * counts by outcome digest), and — when roles were given — summarised with
 * {@link SummaryExporter}: each process is given the role it was spawned with, which must be one
 * of the declared roles, and the program must have the shape described in the package
 * documentation. {@link #exhausted()} says whether the stack ran empty, i.e. the enumeration is
 * complete.
 *
 * <p><b>Online mode</b>: after {@link #checkAgainst}, every summary is also queried against the
 * specification's {@link SetIndex} ({@code covers}: a held summary of the same signature with
 * counts pointwise {@code ≤} the query's, as in TraceForge's stateful engine with its Set index).
 * Two modes. <em>Full</em> (the default): the first uncovered summary is kept ({@link #uncovered()},
 * with its iteration and the wall time since the start of the exploration) and the exploration
 * continues to exhaustion or the budget, counting every uncovered graph ({@link #uncoveredTotal()}) and
 * every distinct uncovered summary ({@link #uncoveredDistinct()}). <em>Bug-finder</em> ({@link
 * #checkAgainst(SetIndex, boolean)} with {@code stopAtFirst}): the exploration stops at the next
 * {@link #initIteration} after the first uncovered summary, as TraceForge's {@code
 * stop_at_first_report} does; {@link #exhausted()} is then true only if no work was left. Blocked
 * graphs are queried too: they are completed executions on both sides.
 *
 * <p><b>Split mode</b> ({@link #setSplitControl}): the exploration tree is cut into items for
 * separate exploration (package {@code org.mpi_sws.jmc.strategies.must.split}). The root runs as
 * above until, at the start of an iteration, the stack holds at least {@code K} entries; it then
 * snapshots the stack (index 0 at the bottom), freezes the process-name table, and explores the
 * items its {@link SplitControl} hands out, each in a fresh stack until that stack is empty, with
 * fresh distinct-graph sets and summary map per item. All transitions happen inside {@link
 * #initIteration}; the exploration itself is unchanged. In split mode a process name first met
 * after the freeze, and a payload whose {@code Tid}s cannot be normalised, are faults. The online check
 * combines with split mode in full mode only; each segment then reports its own uncovered graphs,
 * lines and first miss ({@link Online}).
 *
 * <p><b>Cutoff mode</b>: a strategy made by the package-private constructor is the engine of a {@link CutoffRun},
 * behind its {@link RunControl}. Every entry point then goes to {@link CutoffMode}; the options above are refused.
 *
 * <p>An object is for one check: its stack, counts and results are those of that check. A second one with the same
 * object is refused at its start; after that, {@link #exhausted()} is false and {@link #failureKind()} can name the
 * refusal.
 */
public class MustStrategy extends TrackActiveTasksStrategy
        implements org.mpi_sws.jmc.strategies.mp.AssertionSummariser, CutoffEngine {

    /** Whether a process's failed {@code JmcAssert.check} is summarised as its {@code err} status (off by default). */
    private boolean assertionsAsErr;

    /** The cutoff mode; {@code null} when it is off. */
    private final CutoffMode cutoff;

    /**
     * The debug checks of the cutoff mode ({@code -Djmc.must.checkCutoff=true}): on in tests, off in measurements.
     */
    private static final boolean CHECK_CUTOFF = Boolean.getBoolean("jmc.must.checkCutoff");

    /**
     * The processes (stable ids) whose {@code JmcAssert.check} failed in this iteration, with the messages, in the
     * order the failures happened. Filled only when {@link #assertionsAsErr} is on.
     */
    private final Map<Long, String> asserted = new LinkedHashMap<>();

    /**
     * Whether a receive guard is being evaluated: an assertion it raises is the guard's fault, never a process's, and a
     * symbolic condition is refused in it.
     */
    private boolean inGuard;

    /** The iterations, explored without another fault, in which at least one process's assertion failed. */
    private int assertionIterations;

    /** {@link #assertionIterations} at the start of the current segment. */
    private int segmentStartAssertions;
    /** {@link #collisions} when the current segment began. */
    private int segmentStartCollisions;

    /**
     * Turns summarising of failed assertions on or off. Off (the default), a failed {@code JmcAssert.check} in any
     * process fails the run, as any other exception. On, a failed check in a process other than main, outside a
     * receive guard, stops that process only: it gets status {@code err}, the others run on, main's await of it
     * returns, and the execution is counted in {@link #assertionIterations()}.
     *
     * @param on whether to summarise failed assertions
     */
    public void setAssertionsAsErr(boolean on) {
        refuseInCutoffMode("failed assertions as a status");
        assertionsAsErr = on;
    }

    @Override
    public boolean repeatsExecutions() {
        return true;
    }

    @Override
    public boolean knowsUpdateEvents() {
        return true;
    }

    @Override
    public boolean summarisesAssertions() {
        return collided || assertionsAsErr;
    }

    @Override
    public boolean evaluatingGuard() {
        return inGuard;
    }

    @Override
    public boolean assertionSummarised(long runtimeTask) {
        Long stable = stableOfRuntime.get(runtimeTask);
        // After a collision a check may fail because its process was cut off: that is no failure of the program.
        return collided || assertionsAsErr && stable != null && asserted.containsKey(stable);
    }

    /**
     * Whether the current iteration ended at a collision of two atomic operations: it is no execution of the program.
     *
     * @return whether it did
     */
    public boolean endedAtCollision() {
        return collided;
    }

    /**
     * The number of explored iterations, free of other faults, in which at least one process's assertion failed.
     *
     * @return the count, 0 when summarising is off
     */
    public int assertionIterations() {
        return assertionIterations;
    }


    private static final Logger LOGGER = LogManager.getLogger(MustStrategy.class);

    /** A stack item: a snapshot and the change to apply on pop. */
    private sealed interface Item permits Forward, Nondet, Branch, Backward, ForwardRead, ForwardWrite {}

    /**
     * Line 7: re-issue the receive of {@code task} on {@code g} (the snapshot before it) reading
     * {@code send} ({@code null} = ⊥); {@code hbIn} are the receive's spawn/join predecessors.
     */
    private record Forward(
            Graph g, long task, MpLabel.Recv label, Predicate<MpMessage> guard, EventKey send, Set<EventKey> hbIn)
            implements Item {}

    /**
     * Line 6: the nondet of {@code task} on {@code g} (the snapshot before it), with
     * {@code optionCount} options, taking the value {@code chosen}.
     */
    private record Nondet(Graph g, long task, int optionCount, int chosen, Set<EventKey> hbIn) implements Item {}

    /**
     * The other side of a symbolic condition: the condition of {@code task} on {@code g} (the snapshot before it) with
     * the outcome false. Pushed only if that side is satisfiable with the conditions of {@code g}.
     */
    private record Branch(Graph g, long task, SymBool formula, Set<EventKey> hbIn) implements Item {}

    /** Line 13: the restricted graph with the revisit applied. */
    private record Backward(Graph g) implements Item {}

    /**
     * A read's alternative source: re-issue the read of {@code task} on {@code g} (the snapshot before it) reading
     * {@code write} ({@code null} = the initial value of its location).
     */
    private record ForwardRead(Graph g, long task, MpLabel.Read label, EventKey write, Set<EventKey> hbIn)
            implements Item {}

    /**
     * A write's alternative coherence position: re-issue the write of {@code task} on {@code g} (the snapshot before
     * it) after {@code position} writes of its location (0 = immediately after the initial value).
     */
    private record ForwardWrite(Graph g, long task, MpLabel.Write label, int position, Set<EventKey> hbIn)
            implements Item {}

    /**
     * A parked receive (or a request parked like one). {@code waitingFor} names the send it reads
     * once the program re-raises it in this iteration (TraceForge's "stuck" state: the dependency
     * is in the graph but has not executed yet); {@code null} means a free blocking receive with
     * nothing deliverable (a blocked receive in the paper's sense, re-issued when nothing else
     * runs). {@code guided} says whether answering advances the task's guide position (a guided
     * receive's node was not yet counted as produced).
     */
    private record Parked(
            CommunicationModel model,
            Predicate<MpMessage> guard,
            boolean blocking,
            EventKey waitingFor,
            boolean guided,
            Annotation annotation) {}

    /** The exploration stack of alternatives still to explore (the top is the head). */
    private final Deque<Item> stack = new ArrayDeque<>();
    /** The current iteration's graph: the guide while replaying, then extended by free events. */
    private Graph graph = new Graph();
    /** Whether the stack ran empty, i.e. the enumeration is complete. */
    private boolean exhausted;
    /** The checks started with this object; the second one is refused. */
    private int checks;
    /** Whether main has ended the check itself: the enumeration is then not complete. */
    private boolean endedByTheProgram;
    /** The specification's index, queried at each completed graph; {@code null} for none. */
    private SetIndex spec;
    /** The first summary the specification does not cover, or {@code null}. */
    private Summary uncovered;
    /** The iteration (1-based) whose graph gave {@link #uncovered}; 0 for none. */
    private int uncoveredIteration;
    /** The index's answer for {@link #uncovered}. */
    private SetIndex.Covers uncoveredAnswer;
    /** Bug-finder mode: stop at the first uncovered summary; otherwise (full mode) continue. */
    private boolean stopAtFirst;
    /**
     * Set by the first uncovered summary in bug-finder mode, and by the {@link #iterationListener}: the next {@link
     * #initIteration} stops the run.
     */
    private boolean stopRequested;
    /** Told of each validated iteration; {@code null} for none. */
    private IterationListener iterationListener;
    /** Uncovered graphs: every summarised graph the specification does not cover. */
    private long uncoveredTotal;
    /** The distinct uncovered summaries. */
    private final Set<Summary> uncoveredSummaries = new HashSet<>();
    /** Online mode: receives each distinct uncovered execution as a witness text; {@code null} for none. */
    private WitnessSink witnessSink;
    /** Export mode: receives the graph of each distinct summary at its first occurrence; {@code null} for none. */
    private GraphSink graphSink;
    /** Time spent writing the current iteration's graph for {@link #graphSink}, kept out of the summarise time. */
    private long lastGraphNanos;
    /** Cumulative time spent walking and encoding graphs for {@link #graphSink}. */
    private long graphNanos;
    /**
     * When summaries are exported: the iteration's creations and completed joins in the order they happened,
     * for the witness text and its event-line count ({@link WitnessWriter#eventLines}).
     */
    private final List<WitnessWriter.Inserted> inserted = new ArrayList<>();
    /** Online-mode counters: queries, and their answers (no signature / found / not found). */
    private long lookups;
    private long signatureMisses;
    private long found;
    private long notFound;

    // per iteration
    /** The number of guide events of each task (stable id), i.e. the size of its replay. */
    private final Map<Long, Integer> guideLen = new HashMap<>();
    /** How many events of each task have been produced (or replayed) in this iteration. */
    private final Map<Long, Integer> pos = new HashMap<>();
    /** The actual message of each send raised in this iteration (before normalisation). */
    private final Map<EventKey, MpMessage> currentValue = new HashMap<>();
    /** The answer to hand to a task (stable id) when it is next scheduled. */
    private final Map<Long, SchedulingChoiceValue> answers = new HashMap<>();
    /** Tasks (stable id) waiting for an answer that cannot be given yet. */
    private final TreeMap<Long, Parked> parked = new TreeMap<>();
    /** The tasks that raised their start event. */
    private final Set<Long> started = new TreeSet<>();
    /** The tasks main has awaited. */
    private final Set<Long> awaited = new HashSet<>();
    /** Whether main has awaited a process (after which no process may be spawned). */
    private boolean mainAwaited;
    /** Whether a Block that counts as blocking has already been counted in this iteration. */
    private boolean iterationBlocked;
    /**
     * Set once {@link #initIteration} has produced a graph to run; the checker's reset after the
     * final {@code HaltCheckerException.ok()} finds it false and does nothing.
     */
    private boolean active;
    /** The first fault (error message) detected in this iteration, or {@code null}. */
    private String fault;
    /** The kind of the run's first fault, or {@code null} while there is none; never reset. */
    private MpFailureKind failureKind;
    /** Whether a fault of this check concerns a symbolic condition or the base constraint; reset when it starts. */
    private boolean symbolicFault;
    /** The checker's report, given at {@link #initIteration}. */
    private JmcModelCheckerReport report;
    /** Iterations that ended with a blocked graph, or at a collision ({@link #collisions}). */
    private int blockedIterations;

    /**
     * Applied backward revisits made from a graph that already held a late-stamped rf: {@link Backward} items that
     * passed the consistency check and became the guide while it holds at least two receives each reading a send with
     * a later stamp (the revisited one and one from an earlier backward revisit). Read only by tests, as evidence that
     * a nested revisit was explored.
     */
    int nestedRevisitsApplied;
    /**
     * Runtime task id to stable id (the id of the task's creation-path name), and back. The second
     * map is replaced, not cleared, at each iteration, because receive guards raised earlier keep
     * reading the map of their own iteration.
     */
    private final Map<Long, Long> stableOfRuntime = new HashMap<>();
    private Map<Long, Long> runtimeOfStable = new HashMap<>();
    /** Children started so far per stable parent: the spawn index of the next child. */
    private final Map<Long, Integer> childCount = new HashMap<>();
    /** Per stable task, the spawn/join predecessors of its next event (consumed by that event). */
    private final Map<Long, Set<EventKey>> pending = new HashMap<>();
    /** Daemon processes (stable ids), from the creation event's {@code daemon} parameter. */
    private final Set<Long> daemons = new HashSet<>();
    /** Started processes that have neither ended nor blocked: they may still have steps to take. */
    private final Set<Long> unfinished = new TreeSet<>();
    /** Tasks parked on an await of a blocked process; their Block is not a receive's. */
    private final Set<Long> awaitBlockedTasks = new HashSet<>();
    /**
     * Main is parked on its final request (raised by {@code MpProcess.runMain} as
     * {@code drainDaemons} when daemons were spawned).
     */
    private boolean mainDraining;
    /** Main raised its final request in this iteration. */
    private boolean drainRaised;
    /** Each task's role, the name it was spawned with, from its creation event; empty for none. */
    private final Map<Long, String> roleOfStable = new HashMap<>();

    /**
     * The ownership check ({@code -Djmc.must.ownership=true}, off by default): under Must a mutable object may be
     * reached by one process only, since field accesses are not events of the search. With the check on, the
     * first access by a process to a non-final field of an object (or a static field of a class) that another
     * process accessed before in the iteration is refused, naming the class, the field and both processes.
     * Construction counts as an access (the constructor's field writes are instrumented), so an object created by
     * one process and touched by another is refused too. Final fields are not instrumented and never refused: an
     * immutable value sent by message stays readable. Without the agent there are no field events and the check
     * sees nothing.
     */
    private final boolean ownership = Boolean.getBoolean("jmc.must.ownership");

    /**
     * Field reads and writes of program objects are events of the search: only with the agent's {@code readValues}
     * option, under which an instrumented read takes the value the strategy hands it (without it the read keeps the
     * value in memory, which may not be the value of the write the graph says it reads).
     */
    private final boolean agentMemory = Boolean.getBoolean("jmc.agent.readValues");

    /**
     * Shared memory ({@link #agentMemory}, or {@code -Djmc.must.memory=true} for the test-only shared-location API,
     * whose reads always take the handed value): reads and writes are events of the search, and every read takes the
     * value of the write it reads (or the initial value of its location). Without it, reads and writes are not events
     * (the ownership check, if on, still refuses objects reached by two processes). With {@link #agentMemory} the
     * value of an atomic object is a location too ({@link #ATOMIC_CLASSES}). Static fields, other fields of JMC's API
     * classes, program fields and atomics without {@link #agentMemory}, and locks stay under the ownership check,
     * which is always on for them in this mode. Messages of every supported model (asyn, p2p, cd) may be used
     * together with shared memory; cd delivery orders sends by porf, which includes memory reads-from.
     */
    private final boolean memory = memoryEnabled();

    /**
     * Test seam: when not {@code null}, every backward revisit whose guards pass is recorded here as the revisited
     * event, the revisiting event, then the deleted events in key order.
     */
    List<List<EventKey>> revisitLog;

    /** Shared memory: the value of each write raised in this iteration (as the program wrote it). */
    private final Map<EventKey, Object> writeValue = new HashMap<>();

    /**
     * Shared memory: the free events raised and not yet processed, by process (stable id). A free event is processed
     * only when every process stands at its next event (none can run), the lowest id first: the proved search's
     * scheduler, which picks the first usable next event in thread order after the whole graph. Guide events are
     * processed when raised.
     */
    private final TreeMap<Long, JmcRuntimeEvent> deferred = new TreeMap<>();

    /**
     * What an atomic operation does after its read: whether it writes for the value read, and the value it writes.
     * Carried by the operation's one read event (its {@code updateWrites} and {@code updateValue} parameters).
     */
    private record Update(Predicate<Object> writes, UnaryOperator<Object> newValue) {}

    /** The write that an atomic operation has yet to add, after its read took the value {@code read}. */
    private record PendingWrite(String location, Object value, Object read) {}

    /** Shared memory: the tasks (stable ids) whose atomic operation's read has no value yet, with the operation. */
    private final Map<Long, Update> updates = new HashMap<>();

    /**
     * Shared memory: the exclusive writes pending after their exclusive read, by process (stable id). The scheduler
     * adds the one of the lowest id before any other free event ({@link #firstUsable}), so whenever one is pending,
     * one goes next: atomic operations are explored completely only by a scheduler with this rule.
     */
    private final TreeMap<Long, PendingWrite> pendingWrites = new TreeMap<>();

    /**
     * Shared memory: the iteration ended at a collision, an exclusive write with no consistent place because
     * another atomic operation already took the source of its read. The graph is no execution of the program. The
     * processes are then blocked one by one ({@link #endCollided}), and what they still raise is ignored.
     */
    private boolean collided;

    /** After a collision: the tasks (runtime ids) that stand at an event, each to be blocked there. */
    private final Set<Long> halting = new HashSet<>();

    /** The number of iterations that ended at a collision (they are counted as blocked iterations too). */
    private int collisions;

    /** Shared memory: a held free event is being processed (it is not held again). */
    private boolean processingDeferred;

    /** Shared memory: the tasks (stable ids) parked at a read that waits for its write to be raised. */
    private final Set<Long> parkedReads = new HashSet<>();

    /** Shared memory: each object's name in this iteration (by identity), from the first process that names it. */
    private final Map<Object, String> objectNames = new IdentityHashMap<>();

    /** For each object, the values of its fields before their first events of the iteration; see {@link #noteFirstValue}. */
    private final Map<Object, Map<String, Object>> firstValues = new IdentityHashMap<>();

    /** Shared memory: the declaring class of a field reference, by the accessed object's class and the reference. */
    private final Map<String, String> declaringClass = new HashMap<>();

    /** The ownership check: the process that accessed each object first in this iteration (by identity). */
    private final Map<Object, Long> ownerOfObject = new IdentityHashMap<>();

    /** The ownership check: the process that accessed static fields of each class first in this iteration. */
    private final Map<String, Long> ownerOfClass = new HashMap<>();
    /** A process failed and the fault has not yet been handed to main. */
    private boolean failureToMain;
    /** Main ended blocked on an await of a process that itself ended blocked. */
    private boolean mainBlockedOnAwait;
    /** Main ended blocked at a failed {@code MpProcess.assume}. */
    private boolean mainBlockedOnAssume;
    /** Tasks blocked at a failed {@code MpProcess.assume}: their Block makes the execution blocked, daemons too. */
    private final Set<Long> assumeTasks = new HashSet<>();
    /**
     * The declarations of the running segments, when declared states are recorded in the graph
     * ({@link #recordDeclarations}); {@code null}, the default, when they are not.
     */
    private SegmentDeclarations segments;
    /** Processes made by {@code MpProcess.create} and not yet started (stable ids). */
    private final Set<Long> pendingNotStarted = new TreeSet<>();
    /**
     * The first task whose Block was appended in this iteration, or {@code null}: from then on no
     * message-passing operation may run (no stack item may snapshot a graph that holds a Block).
     */
    private Long firstBlocked;
    /**
     * The processes that wait for ever and that JMC has stopped so that the iteration can end. In the program none of
     * their code runs any more; what still runs here (a {@code finally} block, a handler that catches the stop) is no
     * part of the execution.
     */
    private final Set<Long> stopped = new HashSet<>();

    // across iterations
    /**
     * Creation-path names and their stable ids (kept across iterations); main is {@code "m"}, id 1,
     * and a task created by name {@code p} as its i-th creation is {@code p + "/" + i}.
     */
    private final Map<String, Long> idOfName = new HashMap<>();
    private final Map<Long, String> nameOfId = new HashMap<>();
    private long nextStableId = 2;
    /**
     * Canonical forms of the distinct complete graphs seen; not kept under a split control, where the run's
     * counts are the coordinator's union of the outcome digests (a canon per iteration was the bulk of a split
     * worker's heap).
     */
    private Set<GraphCanon> completeGraphs = new LinkedHashSet<>();
    /** Canonical forms of the distinct blocked graphs seen; not kept under a split control either. */
    private Set<GraphCanon> blockedGraphs = new LinkedHashSet<>();
    /** Summaries of the explored executions with their multiplicities. */
    private LinkedHashMap<Summary, Integer> summaries = new LinkedHashMap<>();
    /** The declared roles, or {@code null} when nothing is exported. */
    private final List<String> rolesInSpawnOrder;
    /** The roles whose events appear in the summaries; a subset of the declared roles. */
    private final List<String> visibleRoles;
    /**
     * The invisible roles a visible payload may name: declared, not visible; empty by default, and
     * {@code null} when nothing is exported.
     */
    private final List<String> payloadRoles;
    private int exportedIterations;
    private int skippedIterations;
    /** Iterations that ran. */
    private int iterations;

    // ---------------------------------------------------------------- measurements

    /** {@link System#nanoTime()} when the exploration started (iteration 0); 0 before. */
    private long exploreStartNanos;
    /** Cumulative time spent turning graphs into summaries (in {@link #export}, lookups excluded). */
    private long summariseNanos;
    /** Cumulative time spent in specification lookups. */
    private long lookupNanos;
    /** The duration of the lookup inside the current {@link #export}, subtracted from its summarise time. */
    private long lastLookupNanos;
    /**
     * Sum and maximum of the event lines per summarised graph: the lines its witness would have
     * ({@link WitnessWriter#eventLines}; counted only once the summary succeeded).
     */
    private long sumGraphEvents;
    private int maxGraphEvents;
    /** Maximum send and receive events (all threads) per summarised graph. */
    private int maxMessageEvents;
    /** Sum and maximum of the send and receive events of visible roles per summarised graph. */
    private long sumVisibleEvents;
    private int maxVisibleEvents;
    /** Graphs summarised for the visible-event counters. */
    private long summarisedGraphs;
    /** Maximum UTF-8 size of a summary line without its multiplicity. */
    private int maxSummaryBytes;
    /** The largest single order-count entry of any summary. */
    private int maxPorfCount;
    /** The largest number of non-zero order-count entries in one summary. */
    private int maxPorfPairs;
    /** Wall time, since the start of the exploration, at which the first uncovered summary was found. */
    private long firstMissNanos = -1;

    // ---------------------------------------------------------------- split mode

    /** The split run this strategy serves, or {@code null} for a plain sequential run. */
    private SplitControl split;
    /** Whether the root has passed the split boundary (items are being explored). */
    private boolean splitPassed;
    /** The stack entries at the split boundary, index 0 at the bottom; {@code null} before it. */
    private List<Item> snapshot;
    /** The index of the item being explored; -1 for none (the root, or between items). */
    private int currentItem = -1;
    /**
     * The address of the item being explored: its path of indices from the root's snapshot ({@code [j]} at depth 1,
     * {@code [j, i]} for child {@code i} of item {@code j}, ...); {@code null} for none.
     */
    private List<Integer> currentAddress;
    /**
     * Recursive splitting: the snapshots of items that split again, deepest last. Empty unless the control's
     * {@link SplitControl#resplit} says so, which it never does by default.
     */
    private final Deque<Level> levels = new ArrayDeque<>();

    /** A re-split item's snapshot: its address and its stack entries at the re-split, index 0 at the bottom. */
    private record Level(List<Integer> address, List<Item> entries) {}
    /** {@link #iterations} when the current segment began. */
    private int segmentStartIterations;
    /** {@link #blockedIterations} when the current segment began. */
    private int segmentStartBlocked;
    /** {@link #exportedIterations} when the current segment began. */
    private int segmentStartExported;
    /** The process names met in the current segment. */
    private SortedSet<String> segmentNames = new TreeSet<>();
    /** Online mode, the current segment: the distinct uncovered summaries ({@code toJson(1)}), first occurrence first. */
    private LinkedHashSet<String> segmentUncoveredLines = new LinkedHashSet<>();
    /** Online mode, the current segment: the 1-based position of its first miss, 0 for none. */
    private int segmentFirstLocal;
    /** Online mode, the current segment: the first miss's line and answer ({@code NoSig} or {@code NotFound}). */
    private String segmentWitness;
    private String segmentAnswer;
    /** Online mode, the current segment: the host wall clock (epoch ms) at its first miss, -1 for none. */
    private long segmentFirstAtMs = -1;
    /** Online mode: the cumulative counters when the current segment began. */
    private long segmentStartUncovered;
    private long segmentStartLookups;
    private long segmentStartFound;
    private long segmentStartNotFound;
    private long segmentStartNoSig;

    // ---------------------------------------------------------------- symbolic conditions

    /** The solver setting; symbolic conditions need {@link #Z3}. */
    private String solverSetting = "off";
    /** What the parameters of the program satisfy; {@code null} for no constraint. */
    private SymBool baseConstraint;
    /** Test seam: makes the solver of a check, on the check thread before the first iteration; null for the usual. */
    Supplier<PathSolver> newSolver;
    /** Test seam: called at each {@link SolverStep}, and may throw in place of the work there; null for none. */
    Consumer<SolverStep> solverHook;
    /** The solver of the running check; {@code null} without one. Set and closed by the check thread only. */
    private volatile PathSolver solver;
    /** The number of the solver's last reset, which belongs to the current iteration. */
    private volatile long solverNumber;
    /** Why the check has no verdict, or {@code null}. */
    private volatile String unknown;
    /** Whether the base constraint has no solution. */
    private boolean emptyTemplate;

    /** The one solver that {@link PathSolver} supports. */
    private static final String Z3 = "z3";
    /** {@link #unknown} and the fault with it, until the details are known: constants, so that no memory is needed. */
    private static final String UNDECIDED = "a symbolic condition or the start of the path solver failed";
    private static final String UNDECIDED_FAULT = "verdict unknown: " + UNDECIDED;
    /** The fault for a refused condition or a drift at one, until its text is built ({@link #conditionFault}). */
    private static final String CONDITION_FAULT = "a fault at a symbolic condition, whose details could not be written";

    /**
     * The steps at which {@link #solverHook} is called: one at each reset, three for each new condition, one for each
     * condition that a backward revisit would delete.
     */
    enum SolverStep {
        /** On the check thread: the solver is about to get the conditions of an iteration, also of the first one. */
        RESET,
        /** The solver has answered both questions, and at least one outcome is possible; it does not keep it yet. */
        ANSWERED,
        /** The solver keeps the condition; the graph does not have it yet. */
        KEPT,
        /** The graph has the condition too; the item of the other outcome, if any, is not on the stack yet. */
        APPENDED,
        /** A condition that a backward revisit would delete is about to be asked for. */
        DELETED
    }

    @Override
    public String premise() {
        return premise(agentMemory, ownership || memory);
    }

    /** What a strategy built now takes for granted. */
    public static String premiseNow() {
        return premise(Boolean.getBoolean("jmc.agent.readValues"),
                Boolean.getBoolean("jmc.must.ownership") || memoryEnabled());
    }

    private static String premise(boolean explores, boolean refuses) {
        // Set by the agent. With sync_points_only it reports no access.
        if (!"FULL".equals(System.getProperty("jmc.agent.instrumentationLevel"))) {
            return Premise.NOTHING_SHARED;
        }
        return explores ? Premise.REPORTED_MEMORY_SHARED
                : refuses ? Premise.NOTHING_SHARED_UNREPORTED : Premise.NOTHING_SHARED;
    }

    /** Whether a strategy built now searches with shared memory ({@link #memory}). */
    private static boolean memoryEnabled() {
        return Boolean.getBoolean("jmc.must.memory") || Boolean.getBoolean("jmc.agent.readValues");
    }

    /**
     * The strategy that explores and counts and exports nothing: with shared memory a {@link MemoryMustStrategy},
     * which the checker asks about an assertion failure of main, without it a plain {@code MustStrategy}.
     *
     * @param seed unused (FIFO scheduling)
     * @param reportPath unused
     * @return the strategy
     */
    public static MustStrategy create(Long seed, String reportPath) {
        return memoryEnabled() ? new MemoryMustStrategy(seed, reportPath) : new MustStrategy(seed, reportPath);
    }

    /**
     * As {@link #create(Long, String)}, with a solver for symbolic conditions ({@link #setSolver}).
     *
     * @param seed unused (FIFO scheduling)
     * @param reportPath unused
     * @param solver the solver setting
     * @return the strategy
     */
    public static MustStrategy create(Long seed, String reportPath, String solver) {
        MustStrategy s = create(seed, reportPath);
        s.setSolver(solver);
        return s;
    }

    /**
     * The plain constructor: explores and counts, exports nothing. A run of the checker takes {@link #create}; with
     * shared memory a strategy built here refuses atomic operations, unless its class is an
     * {@link ExecutionReportingStrategy}.
     *
     * @param seed unused (FIFO scheduling); accepted for the factory's signature
     * @param reportPath unused; accepted for the factory's signature
     */
    public MustStrategy(Long seed, String reportPath) {
        this(seed, reportPath, null, null);
    }

    /**
     * The exporting constructor: also summarises every explored execution.
     *
     * @param seed unused
     * @param reportPath unused
     * @param rolesInSpawnOrder the declared roles: the name every process main spawns is given by
     *     {@code MpProcess.spawn(role, body)}, carried on its creation event. The list is only an
     *     unordered check that each role is spawned exactly once; {@code null} for no export
     * @param visibleRoles the roles summarised; a subset of {@code rolesInSpawnOrder}
     * @throws IllegalArgumentException if the roles are refused ({@link #checkExportRoles})
     */
    public MustStrategy(
            Long seed, String reportPath, List<String> rolesInSpawnOrder, List<String> visibleRoles) {
        this(seed, reportPath, rolesInSpawnOrder, visibleRoles, rolesInSpawnOrder == null ? null : List.of());
    }

    /**
     * The exporting constructor with the invisible roles a visible payload may name.
     *
     * @param seed unused
     * @param reportPath unused
     * @param rolesInSpawnOrder the declared roles, or {@code null} for no export
     * @param visibleRoles the roles summarised; a subset of {@code rolesInSpawnOrder}
     * @param payloadRoles the invisible declared roles a visible payload may name; {@code null} exactly
     *     when {@code rolesInSpawnOrder} is
     * @throws IllegalArgumentException if the roles are refused ({@link #checkExportRoles})
     */
    public MustStrategy(Long seed, String reportPath, List<String> rolesInSpawnOrder, List<String> visibleRoles,
                        List<String> payloadRoles) {
        super(List.of(new TrackTasks()));
        idOfName.put("m", 1L);
        nameOfId.put(1L, "m");
        this.rolesInSpawnOrder = rolesInSpawnOrder == null ? null : List.copyOf(rolesInSpawnOrder);
        this.visibleRoles = visibleRoles == null ? null : List.copyOf(visibleRoles);
        this.payloadRoles = payloadRoles == null ? null : List.copyOf(payloadRoles);
        if (this.rolesInSpawnOrder != null) {
            if (this.visibleRoles == null || this.payloadRoles == null) {
                throw new IllegalArgumentException("an export needs the visible and the payload-nameable roles");
            }
            checkExportRoles(this.rolesInSpawnOrder, this.visibleRoles, this.payloadRoles);
        } else if (this.payloadRoles != null) {
            throw new IllegalArgumentException("payload-nameable roles without declared roles");
        }
        cutoff = null;
    }

    /**
     * The engine of a cutoff run (DESIGN-A 4.8), for {@link CutoffRun.EngineFactory}. Exports nothing.
     *
     * @param control the control of the run
     * @throws IllegalStateException if the search of shared memory is switched on
     */
    MustStrategy(RunControl control) {
        this(control, KeyMode.DECLARED);
    }

    /**
     * As {@link #MustStrategy(RunControl)}, with a key mode of the cutoff test; for comparisons in tests. Every run
     * for a user has {@link KeyMode#DECLARED}.
     */
    MustStrategy(RunControl control, KeyMode mode) {
        super(List.of(new TrackTasks()));
        refuseSharedMemory();
        rolesInSpawnOrder = null;
        visibleRoles = null;
        payloadRoles = null;
        segments = new SegmentDeclarations();
        cutoff = new CutoffMode(control, mode);
    }

    /**
     * Records in the graph the states that processes declare ({@link Graph.Node#after}, {@link Graph#initial}). Off by
     * default: then a declaration changes nothing. The exploration is the same with and without it, but a replayed
     * process that declares another state than before is replay drift. To be called before the first iteration.
     *
     * <p>Not with shared memory: a read or a write is an event of the graph but does not end a segment here, so a
     * declaration would be stored at the wrong event. The cutoff mode refuses the combination too.
     *
     * @throws IllegalStateException if this strategy searches shared memory ({@code jmc.must.memory} or
     *     {@code jmc.agent.readValues})
     */
    void recordDeclarations() {
        refuseInCutoffMode("recordDeclarations, which it always does");
        if (memory) {
            throw new IllegalStateException("declared states cannot be recorded with shared memory"
                    + " (jmc.must.memory, jmc.agent.readValues)");
        }
        segments = new SegmentDeclarations();
    }

    /**
     * Sets the solver for symbolic conditions ({@code api.mp.Symbolic}): {@code "z3"}. With any other setting, {@code
     * "off"} (the default) included, a check makes no solver and refuses the first condition that the program asks for;
     * a program without conditions is explored the same with every setting. To be called before the check starts.
     *
     * @param setting the solver setting; {@code null} for {@code "off"}
     */
    public void setSolver(String setting) {
        refuseInCutoffMode("a path solver");
        solverSetting = setting == null ? "off" : setting;
    }

    /**
     * Sets what the parameters of the program (the variables of its conditions) satisfy: only the executions of
     * parameters with this property are explored. If there are none, the program is not run, and the check ends with an
     * error that says that nothing was checked ({@link #emptyTemplate()}). Needs a solver ({@link #setSolver}); without
     * one the check fails. To be called before the check starts.
     *
     * @param base the constraint; {@code null} for none
     */
    public void setBaseConstraint(SymBool base) {
        refuseInCutoffMode("a base constraint");
        baseConstraint = base;
    }

    /**
     * Sets the listener that is told of each event and of each explored execution. It changes nothing in the exploration,
     * except that it can end it. To be called before the check starts.
     *
     * @param listener the listener; {@code null} for none
     */
    public void setIterationListener(IterationListener listener) {
        refuseInCutoffMode("a listener of the iterations");
        iterationListener = listener;
    }

    /**
     * Tells the listener of the iteration that has just been validated.
     *
     * @param finished its graph
     * @param blocked whether it counts as blocked
     * @return what went wrong, or {@code null}
     */
    private String tellListener(ExecutionGraph finished, boolean blocked) {
        try {
            List<MpLabel.Constraint> path = conditionsOf(graph);
            stopRequested |= !iterationListener.iterationEnded(new IterationListener.Finished(iterations - 1, finished,
                    blocked, Collections.unmodifiableList(path), Map.copyOf(roleOfStable)));
            return null;
        } catch (RuntimeException | Error e) {
            return "the listener of the iterations failed: " + describe(e);
        }
    }

    /**
     * Why the check has no verdict: the solver did not decide a condition, or failed. The check then ends with an
     * error, which is not one of the program. What else the check reports has no meaning then.
     *
     * @return the reason, or {@code null} if there was no such case
     */
    public String unknown() {
        return unknown;
    }

    /**
     * Whether the base constraint has no solution. The check then ends without an iteration and with an error, which is
     * not one of the program: nothing was checked. {@link #exhausted()} is false. Probably the constraint is a mistake.
     *
     * @return whether it has none
     */
    public boolean emptyTemplate() {
        return emptyTemplate;
    }

    /**
     * Starts the solver of a check, if it can be used, and tests the base constraint. In a mode that refuses symbolic
     * conditions none is started: {@link #updateEvent} refuses them.
     *
     * @throws HaltExecutionException if there is no verdict, or the base constraint is refused or has no solution
     */
    private void startSolver() throws HaltExecutionException {
        closeSolver();
        unknown = null;
        emptyTemplate = false;
        String mode = modeWithoutConditions();
        boolean usable = Z3.equalsIgnoreCase(solverSetting);
        if (!usable || mode != null) {
            if (baseConstraint != null) {
                symbolicFault = true;
                throw halt("a base constraint " + (mode != null ? mode : "without a path solver (solver = \"" + Z3
                        + "\" is needed, it is \"" + solverSetting + "\")") + " is not supported by must");
            }
            return;
        }
        PathSolver.Answer base = PathSolver.Answer.SAT;
        String why = null;
        try {
            solver = newSolver == null ? new PathSolver(JmcRefusal::ownThread) : newSolver.get();
            resetSolver(graph);
            if (baseConstraint != null) {
                base = solver.sat();
                why = solver.unknownReason();
            }
        } catch (RuntimeException | Error e) {
            throw noVerdict("the path solver failed at the start of the check", null, e);
        }
        if (base == PathSolver.Answer.UNKNOWN) {
            throw noVerdict("the path solver did not decide the base constraint ", baseConstraint, why);
        }
        if (base == PathSolver.Answer.UNSAT) {
            // An error, not the normal end of a check with 0 iterations, which would look like a success.
            emptyTemplate = true;
            symbolicFault = true;
            throw halt("nothing was checked: the base constraint " + baseConstraint + " has no solution (empty"
                    + " template), so the program was not run");
        }
    }

    /** Gives the solver the base constraint and all conditions of a graph, with their outcomes, in stamp order. */
    private void resetSolver(Graph g) {
        List<MpLabel.Constraint> conditions = conditionsOf(g);
        atStep(SolverStep.RESET);
        solverNumber = solver.reset(baseOrTrue(), conditions);
    }

    private SymBool baseOrTrue() {
        return baseConstraint == null ? SymBool.of(true) : baseConstraint;
    }

    /** The conditions of a graph with their outcomes, in stamp order. */
    private static List<MpLabel.Constraint> conditionsOf(Graph g) {
        List<MpLabel.Constraint> conditions = new ArrayList<>();
        for (Graph.Node n : g.nodesByStamp()) {
            if (n.label instanceof MpLabel.Constraint c) {
                conditions.add(c);
            }
        }
        return conditions;
    }

    /** Ends the solver of the check, if there is one. */
    private void closeSolver() {
        PathSolver s = solver;
        solver = null;
        if (s != null) {
            s.close();
        }
    }

    /**
     * Records that the check has no verdict, and the fault of the iteration with it. Both are recorded before anything
     * is allocated or called; the text with the details, which can fail for lack of memory or stack, replaces them.
     *
     * @param what what happened
     * @param about the formula concerned, put after {@code what}; or {@code null}
     * @param why the reason: a text or an exception
     * @return the exception for the caller to throw
     */
    private HaltExecutionException noVerdict(String what, SymBool about, Object why) {
        if (unknown == null) {
            unknown = UNDECIDED;
        }
        if (fault == null) {
            fault = UNDECIDED_FAULT;
        }
        if (failureKind == null) {
            failureKind = MpFailureKind.RULE;
        }
        try {
            String text = what + (about == null ? "" : about) + ": " + (why instanceof Throwable t ? describe(t) : why);
            String faultText = "verdict unknown: " + text;
            if (unknown == UNDECIDED) {
                unknown = text;
            }
            if (fault == UNDECIDED_FAULT) {
                fault = faultText;
            }
            LOGGER.error("must: {}", faultText);
        } catch (RuntimeException | Error noDetails) {
            // The constant texts stay.
        }
        return HaltExecutionException.error("must: " + fault);
    }

    // ---------------------------------------------------------------- iteration lifecycle

    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report) throws HaltCheckerException {
        if (cutoff != null) {
            cutoff.initIteration();
            return;
        }
        super.initIteration(iteration, report);
        this.report = report;
        clearIteration();
        if (iteration == 0 && ++checks > 1) {
            throw halt("this strategy object was used for a check before; make a new one for each check");
        }
        if (stopRequested) {
            // The first uncovered summary was found in the iteration that just ended, or the listener ends the
            // run. If no work was left anyway, the enumeration is complete all the same ("exhausted").
            exhausted = stack.isEmpty();
            LOGGER.debug("must: stopping after iteration {} (an uncovered summary, or the listener)", iterations);
            throw HaltCheckerException.ok();
        }
        if (iteration == 0) {
            graph = new Graph();
            startSolver();
            active = true;
            exploreStartNanos = System.nanoTime();
            if (split != null) {
                segmentNames.add("m");
            }
            return;
        }
        if (split != null && !splitPassed && stack.size() >= split.splitThreshold()) {
            passSplitBoundary();
        } else if (split != null && splitPassed && currentAddress != null
                && split.resplit(currentAddress, iterations - segmentStartIterations, stack.size())) {
            // The item's age is the iterations its current segment ran (its prefix so far).
            passResplit();
        }
        while (true) {
            Item item = stack.pollFirst();
            if (item == null && splitPassed && nextItem()) {
                continue;
            }
            if (item == null) {
                if (split != null && !splitPassed) {
                    // The root ran out of work before the boundary: the run is the sequential run.
                    split.segmentDone(endSegment(-1));
                }
                exhausted = true;
                LOGGER.debug("must: exploration stack empty after {} iterations", iterations);
                throw HaltCheckerException.ok();
            }
            Graph g = apply(item);
            Optional<MpConsistency.Violation> v = MpConsistency.check(g.toExecutionGraph());
            if (v.isPresent()) {
                // Not the item: it has the messages, whose text is made by code of the program.
                LOGGER.debug("must: dropping inconsistent alternative ({}): {}",
                        item.getClass().getSimpleName(), v.get());
                continue;
            }
            graph = g;
            if (item instanceof Backward && lateStampedReads(g) >= 2) {
                nestedRevisitsApplied++;
            }
            for (Map.Entry<Long, List<Graph.Node>> e : g.tasks().entrySet()) {
                guideLen.put(e.getKey(), e.getValue().size());
            }
            if (solver != null) {
                try {
                    resetSolver(g);
                } catch (RuntimeException | Error e) {
                    throw noVerdict("the path solver failed at the start of an iteration", null, e);
                }
            }
            LOGGER.debug("must: iteration {} guided by {} events", iteration, g.size());
            active = true;
            return;
        }
    }

    /** The receives of {@code g} that read a send with a later stamp, i.e. that a backward revisit made. */
    private static int lateStampedReads(Graph g) {
        int n = 0;
        for (Graph.Node x : g.nodesByStamp()) {
            if (x.isRecv() && x.rf != null && g.node(x.rf).stamp > x.stamp) {
                n++;
            }
        }
        return n;
    }

    /**
     * A snapshot entry handed to the stack. {@link #apply} uses a {@link Backward}'s graph
     * itself, which the exploration then changes; when the control may hand the same entry out again (a rebuild in
     * this JVM), the entry is given a copy of its graph. The other items copy theirs on apply.
     */
    private Item fresh(Item item) {
        if (item instanceof Backward b && split.reusesEntries()) {
            return new Backward(b.g().copy());
        }
        return item;
    }

    /**
     * The graph of a popped item. O6.3b of DESIGN-A 7: a {@link Forward}, {@link Nondet} or {@link Branch}
     * item adds its one event, with the other source, index or outcome, to a copy of the graph before that event; a
     * {@link Backward} item has its graph complete, and adds nothing.
     */
    private Graph apply(Item item) {
        if (item instanceof Backward b) {
            return b.g();
        }
        if (item instanceof Forward f) {
            Graph g = f.g().copy();
            Graph.Node r = g.append(f.task(), f.label(), f.guard(), f.hbIn());
            if (f.send() == null) {
                g.setBottom(r.key);
            } else {
                g.setRf(r.key, f.send());
            }
            return g;
        }
        if (item instanceof ForwardRead fr) {
            Graph g = fr.g().copy();
            Graph.Node r = g.append(fr.task(), fr.label(), null, fr.hbIn());
            if (fr.write() == null) {
                g.setInit(r.key);
            } else {
                g.setMrf(r.key, fr.write());
            }
            return g;
        }
        if (item instanceof ForwardWrite fw) {
            Graph g = fw.g().copy();
            Graph.Node w = g.append(fw.task(), fw.label(), null, fw.hbIn());
            g.placeCo(w.key, fw.position());
            return g;
        }
        if (item instanceof Branch b) {
            Graph g = b.g().copy();
            g.append(b.task(), new MpLabel.Constraint(b.formula(), false), null, b.hbIn());
            return g;
        }
        Nondet n = (Nondet) item;
        Graph g = n.g().copy();
        g.append(n.task(), new MpLabel.Nondet(n.optionCount(), n.chosen()), null, n.hbIn());
        return g;
    }

    @Override
    public void resetIteration(int iteration) {
        if (cutoff != null) {
            // The epoch was advanced by RunControl, which also counts how iterations end.
            cutoff.resetIteration();
            return;
        }
        // First thing, before the runtime wakes the tasks still paused: process threads left over
        // from this iteration must not report into the next one (see MpThread.newEpoch).
        MpThread.newEpoch();
        if (!active) {
            // No iteration ran (the run ended in initIteration); nothing to count or export.
            super.resetIteration(iteration);
            clearIteration();
            return;
        }
        iterations++;
        boolean errorRecorded = report != null && report.getErrorIteration() != null
                && report.getErrorIteration() == iteration;
        String problem = fault;
        try {
            super.resetIteration(iteration);
            if (problem == null && endedByTheProgram) {
                // Main has cut this execution short: it is no outcome, and what is still open in it is no fault. An
                // assertion that has failed in it has failed.
                skippedIterations++;
                if (!asserted.isEmpty()) {
                    assertionIterations++;
                }
                return;
            }
            if (problem == null && !collided && !pendingNotStarted.isEmpty()) {
                long t = pendingNotStarted.iterator().next();
                String role = roleOfStable.getOrDefault(t, "");
                Long rt = runtimeOfStable.get(t);
                problem = "process " + (role.isEmpty() ? "task " + rt : role) + " (task " + rt
                        + ") was created by create() but never started";
                fail(problem);
            }
            if (!errorRecorded && problem == null && collided) {
                // No execution: neither an outcome nor a summary.
                collisions++;
                if (!iterationBlocked) {
                    blockedIterations++;
                    if (report != null) {
                        report.setBlockedIterations(blockedIterations);
                    }
                }
            } else if (!errorRecorded && problem == null) {
                if (!parked.isEmpty()) {
                    problem = "iteration ended with parked tasks " + parked.keySet();
                } else if (!deferred.isEmpty() || !pendingWrites.isEmpty()) {
                    Set<Long> held = new TreeSet<>(deferred.keySet());
                    held.addAll(pendingWrites.keySet());
                    problem = "iteration ended with held events of processes " + held
                            + " (a process had raised an event that never ran: main returned without awaiting it)";
                } else if (unconsumedGuide() != null) {
                    problem = "replay drift: " + unconsumedGuide();
                } else {
                    ExecutionGraph finished = graph.toExecutionGraph();
                    GraphCanon canon = finished.canon();
                    boolean blockedGraph = countsAsBlocked();
                    if (rolesInSpawnOrder != null && graph.hasMemory()) {
                        // The summary format has no counts through memory reads-from yet.
                        problem = "summaries of executions with shared memory are not supported yet (export and"
                                + " the online check count over porf without memory reads-from)";
                    } else if (rolesInSpawnOrder != null) {
                        // When summarising, a graph whose summary is refused counts in no measurement: the
                        // summary comes first, the graph's outcome only after it succeeded.
                        try {
                            export(finished);
                        } catch (IllegalArgumentException e) {
                            problem = e.getMessage();
                        }
                    }
                    if (problem == null && split == null) {
                        if (blockedGraph) {
                            blockedGraphs.add(canon);
                        } else {
                            completeGraphs.add(canon);
                        }
                    }
                    if (problem == null && split != null) {
                        try {
                            split.outcome(blockedGraph, canon, nameOfId::get);
                        } catch (IllegalArgumentException e) {
                            problem = e.getMessage();
                        }
                    }
                    if (problem == null && iterationListener != null) {
                        problem = tellListener(finished, blockedGraph);
                    }
                }
            }
            if (!errorRecorded && problem == null && !collided && !asserted.isEmpty()) {
                assertionIterations++;
            }
            if (errorRecorded || problem != null) {
                skippedIterations++;
            }
        } finally {
            clearIteration();
        }
        if (problem != null && !errorRecorded) {
            if (failureKind == null) {
                failureKind = MpFailureKind.RULE;
            }
            throw HaltExecutionException.error("must: " + problem);
        }
    }

    /**
     * The split boundary: the root's segment ends, the stack is snapshotted (index 0 at the
     * bottom) and emptied, the name table is frozen, and the control decides whether items are
     * explored here.
     *
     * @throws HaltCheckerException (ok) if the control ends the run at the boundary
     */
    private void passSplitBoundary() throws HaltCheckerException {
        split.segmentDone(endSegment(-1));
        List<Item> bottomFirst = new ArrayList<>(stack);
        Collections.reverse(bottomFirst);
        SplitView view = splitView();
        snapshot = Collections.unmodifiableList(bottomFirst);
        stack.clear();
        splitPassed = true;
        if (!split.atBoundary(view)) {
            LOGGER.debug("must: run ended at the split boundary after {} iterations", iterations);
            throw HaltCheckerException.ok();
        }
    }

    /**
     * Recursive splitting: the current item splits again. Its segment so far (its prefix) ends and is
     * reported under its address; its stack is snapshotted (index 0 at the bottom) as a new level and emptied; its
     * children are then handed out by {@link SplitControl#nextChild} before any other item.
     */
    private void passResplit() {
        List<Integer> address = currentAddress;
        split.segmentDone(endSegment(currentItem, address));
        SplitView view = splitView();
        List<Item> bottomFirst = new ArrayList<>(stack);
        Collections.reverse(bottomFirst);
        stack.clear();
        List<Item> entries = Collections.unmodifiableList(bottomFirst);
        levels.addLast(new Level(address, entries));
        currentItem = -1;
        currentAddress = null;
        split.atResplit(address, view);
        split.levelValidated(new LevelSnapshot(address, entries));
    }

    /**
     * Ends the current item, if any, and starts the next one the control hands out by pushing its
     * snapshot entry on the (empty) stack.
     *
     * @return {@code true} if an item was started, {@code false} if none is left
     */
    private boolean nextItem() {
        if (currentItem >= 0) {
            split.segmentDone(endSegment(currentItem, currentAddress));
            currentItem = -1;
            currentAddress = null;
        }
        // Re-split items' children first, deepest level first; a level is left when it has none left.
        while (!levels.isEmpty()) {
            Level top = levels.peekLast();
            OptionalInt child = split.nextChild(top.address());
            if (child.isEmpty()) {
                levels.removeLast();
                continue;
            }
            startChild(top, child.getAsInt());
            return true;
        }
        OptionalInt next = split.nextItem();
        if (next.isEmpty()) {
            return false;
        }
        int j = next.getAsInt();
        if (j < 0 || j >= snapshot.size()) {
            throw new IllegalStateException("item " + j + " is outside the snapshot of " + snapshot.size());
        }
        LevelSnapshot held = split.cachedStart();
        if (held != null) {
            // A level held from an earlier assignment: the item starts below it, its prefixes not replayed. It is the
            // only level pushed, so no other child of it, nor of a level above it, is handed out.
            if (held.address().get(0) != j) {
                throw new IllegalStateException("held level " + held.address() + " is not below item " + j);
            }
            Level top = new Level(held.address(), held.entries);
            levels.addLast(top);
            OptionalInt child = split.nextChild(top.address());
            if (child.isEmpty()) {
                throw new IllegalStateException("held level " + held.address() + " hands out no child");
            }
            startChild(top, child.getAsInt());
            return true;
        }
        currentItem = j;
        currentAddress = List.of(j);
        stack.push(fresh(snapshot.get(j)));
        return true;
    }

    /** Starts child {@code i} of a re-split level: its snapshot entry (a copy, when entries are reused) is pushed. */
    private void startChild(Level top, int i) {
        if (i < 0 || i >= top.entries().size()) {
            throw new IllegalStateException("child " + i + " of " + top.address() + " is outside its snapshot of "
                    + top.entries().size());
        }
        List<Integer> a = new ArrayList<>(top.address());
        a.add(i);
        currentAddress = List.copyOf(a);
        currentItem = a.get(0);
        stack.push(fresh(top.entries().get(i)));
    }

    /**
     * Closes the current segment's accounting and opens a fresh one: new distinct-graph sets and
     * summary map, counters measured from here.
     *
     * @param index the item index, -1 for the root
     * @return the closed segment
     */
    private Segment endSegment(int index) {
        return endSegment(index, index < 0 ? List.of() : List.of(index));
    }

    /**
     * As {@link #endSegment(int)}, with the segment's address.
     *
     * @param index the top-level item index, -1 for the root
     * @param address the segment's address: empty for the root, {@code [index]} at depth 1, longer below
     * @return the closed segment
     */
    private Segment endSegment(int index, List<Integer> address) {
        Online online = spec == null ? null : new Online(uncoveredTotal - segmentStartUncovered,
                List.copyOf(segmentUncoveredLines), segmentFirstLocal, segmentWitness, segmentAnswer, segmentFirstAtMs,
                lookups - segmentStartLookups, found - segmentStartFound, notFound - segmentStartNotFound,
                signatureMisses - segmentStartNoSig);
        Segment s = new Segment(index, iterations - segmentStartIterations, blockedIterations - segmentStartBlocked,
                exportedIterations - segmentStartExported, rolesInSpawnOrder == null ? null : summaries,
                Collections.unmodifiableSortedSet(segmentNames), online, address,
                assertionIterations - segmentStartAssertions, collisions - segmentStartCollisions);
        segmentStartCollisions = collisions;
        segmentStartAssertions = assertionIterations;
        segmentUncoveredLines = new LinkedHashSet<>();
        segmentFirstLocal = 0;
        segmentWitness = null;
        segmentAnswer = null;
        segmentFirstAtMs = -1;
        segmentStartUncovered = uncoveredTotal;
        segmentStartLookups = lookups;
        segmentStartFound = found;
        segmentStartNotFound = notFound;
        segmentStartNoSig = signatureMisses;
        completeGraphs = new LinkedHashSet<>();
        blockedGraphs = new LinkedHashSet<>();
        summaries = new LinkedHashMap<>();
        segmentStartIterations = iterations;
        segmentStartBlocked = blockedIterations;
        segmentStartExported = exportedIterations;
        segmentNames = new TreeSet<>();
        segmentNames.add("m");
        return s;
    }

    private void clearIteration() {
        stableOfRuntime.clear();
        // A fresh map, not a cleared one: guards raised in this iteration keep reading it.
        runtimeOfStable = new HashMap<>();
        stableOfRuntime.put(1L, 1L);
        runtimeOfStable.put(1L, 1L);
        childCount.clear();
        pending.clear();
        roleOfStable.clear();
        ownerOfObject.clear();
        ownerOfClass.clear();
        writeValue.clear();
        updates.clear();
        pendingWrites.clear();
        collided = false;
        halting.clear();
        parkedReads.clear();
        deferred.clear();
        processingDeferred = false;
        objectNames.clear();
        firstValues.clear();
        inserted.clear();
        daemons.clear();
        unfinished.clear();
        awaitBlockedTasks.clear();
        assumeTasks.clear();
        pendingNotStarted.clear();
        asserted.clear();
        if (segments != null) {
            segments.clear();
        }
        inGuard = false;
        firstBlocked = null;
        stopped.clear();
        mainDraining = false;
        drainRaised = false;
        failureToMain = false;
        mainBlockedOnAwait = false;
        mainBlockedOnAssume = false;
        guideLen.clear();
        pos.clear();
        currentValue.clear();
        answers.clear();
        parked.clear();
        started.clear();
        awaited.clear();
        mainAwaited = false;
        iterationBlocked = false;
        active = false;
        fault = null;
    }

    @Override
    public String endedByTheProgram() {
        endedByTheProgram = true;
        return fault == null ? null : "must: " + fault;
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        try {
            if (iterationListener != null) {
                iterationListener.checkEnded();
            }
            super.teardown(report);
        } finally {
            closeSolver();
        }
        // In the cutoff mode only the (empty) tracker is cleared: the engine may have been left in any state.
        if (report != null && cutoff == null && checks <= 1) {
            report.setBlockedIterations(blockedIterations);
        }
    }

    // ---------------------------------------------------------------- events

    @Override
    public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
        if (cutoff != null) {
            cutoff.updateEvent(event);
            return;
        }
        if (iterationListener != null) {
            iterationListener.eventRaised(event);
        }
        boolean ofAStopped = !collided && !inGuard && isOfAStoppedProcess(event);
        if (!collided && (event.getType() == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT && !ofAStopped
                || isLegacySymbolic(event.getType()))) {
            // First, before anything of the iteration changes; a guard on the scheduler thread has no task either.
            // After a collision the iteration is no execution of the program, and the event is ignored like any other.
            try {
                String refusal = symbolicRefusal(event);
                if (refusal != null) {
                    throw halt(refusal);
                }
            } catch (RuntimeException | Error e) {
                // The refusal, or an error while its text was built: the program can catch both, but the fault stays.
                conditionFault();
                throw e;
            }
        }
        if (event.getType() == JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT) {
            if (!collided && !ofAStopped) {
                onAssertFailed(event);
            }
            return;
        }
        if (failureToMain && event.getTaskId() == 1L) {
            // A process failed: the iteration's error reaches main on its next event (a failure in
            // any process is an error of the iteration).
            failureToMain = false;
            throw HaltExecutionException.error("must: " + fault);
        }
        if (ofAStopped) {
            ofAStoppedProcess(event);
            return;
        }
        refuseAfterFinalRequest(event);
        super.updateEvent(event);
        long runtimeTask = event.getTaskId();
        Long stable = stableOfRuntime.get(runtimeTask);
        if (stable == null && event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
            // A task not created by MpThread (e.g. a JmcThread): outside the Must API, so the
            // iteration is an error. It is still named here, at START, so that it is scheduled and
            // the iteration runs to its end and reports the fault instead of hanging.
            fail("task " + runtimeTask + " was not created by MpThread; the Must-API spawns only MpThreads");
            Long by = event.getParam("startedBy");
            Long creator = by == null ? null : stableOfRuntime.get(by);
            name(runtimeTask, creator == null ? 1L : creator);
            stable = stableOfRuntime.get(runtimeTask);
        }
        if (stable == null) {
            fail("task " + runtimeTask + " raised " + event.getType() + " but was never created by MpThread");
            return;
        }
        long task = stable;
        boolean access = event.getType() == JmcRuntimeEvent.Type.READ_EVENT
                || event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT;
        if (collided && event.getType() != JmcRuntimeEvent.Type.TASK_CREATED_EVENT) {
            switch (event.getType()) {
                case START_EVENT, FINISH_EVENT, JOIN_REQUEST_EVENT, JOIN_COMPLETE_EVENT -> { }
                default -> halting.add(runtimeTask);
            }
            return;
        }
        if (access && (memory ? !isProgramLocation(event) : ownership)) {
            checkOwnership(event, task);
            return;
        }
        if (access) {
            noteFirstValue(event);
        }
        if ((ownership || memory) && LOCK_EVENTS.contains(event.getType())) {
            checkLockOwnership(event, task);
            return;
        }
        if (asserted.containsKey(task) && event.getType() != JmcRuntimeEvent.Type.FINISH_EVENT) {
            // The process stops at its failed check: its word is its events before it. An event raised after it (e.g.
            // by a finally block) would add to that word, so it is refused.
            if (event.getType() == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT) {
                conditionFault();
            }
            throw halt("process " + nameOfId.get(task) + " (task " + runtimeTask + ") raised " + event.getType()
                    + " after its failed assertion; a process must raise no event after a failed JmcAssert.check");
        }
        if (firstBlocked != null && (createsItems(event) || memory && access)) {
            // A modeled operation after a Block: refused before it can snapshot a graph holding the Block
            // (a stack item replaying it would drift).
            if (event.getType() == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT) {
                conditionFault();
            }
            throw halt(afterBlock(task, event.getType()));
        }
        if (event.getType() == JmcRuntimeEvent.Type.TASK_CREATED_EVENT) {
            // Raised by MpThread's constructor, on the creator's thread: name the new task now, so
            // that every Tid the program can hold has its name before any event uses it.
            Long created = optParam(event, "createdTask") instanceof Long c ? c : null;
            if (created == null) {
                fail("TASK_CREATED_EVENT of task " + runtimeTask + " without createdTask");
            } else {
                name(created, task);
                roleOfStable.put(stableOfRuntime.get(created),
                        optParam(event, "role") instanceof String r ? r : "");
                if (rolesInSpawnOrder != null) {
                    inserted.add(new WitnessWriter.Creation(task, pos.getOrDefault(task, 0),
                            stableOfRuntime.get(created)));
                }
                if (Boolean.TRUE.equals(optParam(event, "daemon"))) {
                    daemons.add(stableOfRuntime.get(created));
                }
                if (Boolean.TRUE.equals(optParam(event, "pending"))) {
                    pendingNotStarted.add(stableOfRuntime.get(created));
                }
            }
            return;
        }
        if (event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
            pendingNotStarted.remove(task);
        }
        if (event.getType() == JmcRuntimeEvent.Type.START_EVENT && runtimeTask != 1L) {
            inheritSpawnFrontier(task, event.getParam("startedBy"));
        }
        if (segments != null && task != 1L) {
            trackSegment(task, event);
        }
        if (memory && !processingDeferred && !replaying(task) && (createsItems(event) || access)) {
            // A free event waits until every process stands at its next event (firstUsable).
            deferred.put(task, event);
            return;
        }
        switch (event.getType()) {
            case START_EVENT ->
            {
                started.add(task);
                unfinished.add(task);
                Long parent = event.getParam("startedBy");
                // A daemon may be started by any process, also after main's first await.
                boolean daemon = daemons.contains(task);
                if (task != 1L && !daemon && parent != null && parent != 1L) {
                    shape("process " + task + " was spawned by process " + parent);
                }
                if (task != 1L && !daemon && mainAwaited) {
                    shape("process " + task + " was spawned after main's first await");
                }
            }
            case JOIN_REQUEST_EVENT ->
            {
                if (task != 1L) {
                    shape("process " + task + " awaits another process");
                }
            }
            case JOIN_COMPLETE_EVENT ->
            {
                Long joinedRuntime = event.getParam("joinedTask");
                Long joined = joinedRuntime == null ? null : stableOfRuntime.get(joinedRuntime);
                if (task == 1L) {
                    mainAwaited = true;
                    if (joined != null) {
                        awaited.add(joined);
                    }
                }
                if (joined != null && rolesInSpawnOrder != null) {
                    // A completed join is a witness line (TJOIN) of the joiner.
                    inserted.add(new WitnessWriter.Join(task, pos.getOrDefault(task, 0), joined));
                }
                if (joined != null) {
                    // The join edge: the joined task's last event, plus the joins (or inherited
                    // spawn frontier) pending on it since, as TraceForge's End event carries.
                    EventKey last = lastProduced(joined);
                    Set<EventKey> into = pending.computeIfAbsent(task, t -> new HashSet<>());
                    if (last != null) {
                        into.add(last);
                    }
                    into.addAll(pending.getOrDefault(joined, Set.of()));
                }
            }
            case MP_SEND_EVENT -> onSend(task, event);
            case MP_RECV_REQUEST_EVENT -> onRecv(task, event);
            case ND_EVENT -> onNondet(task, event);
            case MP_CONSTRAINT_EVENT -> onConstraint(task, event);
            case REACTIVE_EVENT_RANDOM_VALUE ->
            {
                if (!JmcRuntime.isToldToStop()) {
                    // Refused here and not in the API, so that it is no failure of the process.
                    JmcUnsupportedEventException refusal = new JmcUnsupportedEventException(
                            event.getType(), "the strategy must (Nondet explores a choice)");
                    fail(refusal.getMessage());
                    throw JmcRefusal.recorded(refusal);
                }
            }
            case READ_EVENT ->
            {
                if (memory) {
                    onRead(task, event);
                }
            }
            case WRITE_EVENT ->
            {
                if (memory) {
                    onWrite(task, event);
                }
            }
            case FINISH_EVENT ->
            {
                unfinished.remove(task);
                if (task == 1L && !daemons.isEmpty() && !drainRaised) {
                    // Main returned normally without runMain's final request, so daemons would
                    // outlive the iteration. A main that ended blocked raises no FINISH (the
                    // checker catches the block), and no daemon outlives it.
                    fail("daemon(s) were spawned but main did not end through MpProcess.runMain;"
                            + " daemons would outlive the iteration");
                }
                if (task == 1L) {
                    // The iteration ends with main, and what these processes would still do, a
                    // failure for example, would never be run. With an export, the summary refuses
                    // every process that main has not awaited, but not a daemon, and not if main was
                    // blocked; main is here after a block only if it caught the exception that ends it.
                    Set<Long> tasks = new TreeSet<>(unfinished);
                    if (rolesInSpawnOrder != null && !mainBlockedOnAwait && !mainBlockedOnAssume) {
                        tasks.retainAll(daemons);
                    }
                    requireFinished(tasks);
                }
                boolean summarised = asserted.containsKey(task)
                        && (Boolean.TRUE.equals(optParam(event, "assertion"))
                                || Boolean.TRUE.equals(optParam(event, "caughtAssertion")));
                if (task != 1L && Boolean.TRUE.equals(optParam(event, "failed")) && !summarised) {
                    // A process failure is an error of the iteration when it happens, awaited or
                    // not (TraceForge ends the exploration on a panic in any thread). Latched
                    // here, on the failing thread; handed to main next.
                    boolean first = fault == null;
                    fail("process " + nameOfId.get(task) + " (task " + runtimeTask + ") failed: "
                            + optParam(event, "failure"), MpFailureKind.PROCESS);
                    failureToMain |= first;
                }
                if (replaying(task)) {
                    // The guide has events this task never raised (TraceForge validates the end
                    // event the same way): the graph would contain events that did not execute.
                    symbolicFault |= conditionLeft();
                    fail("replay drift: task " + task + " finished at guide position "
                            + pos.getOrDefault(task, 0) + " of " + guideLen.get(task));
                }
            }
            default ->
            {
            }
        }
    }

    /**
     * Fails the iteration if main returns while a process can still take steps.
     *
     * @param tasks the started processes that have neither ended nor blocked
     */
    private void requireFinished(Set<Long> tasks) {
        List<String> names = new ArrayList<>();
        for (long t : tasks) {
            names.add(nameOfId.get(t) + (daemons.contains(t) ? " (a daemon)" : ""));
        }
        if (!names.isEmpty()) {
            fail("main returned while process(es) " + names + " had not ended; every process must be awaited or have"
                    + " ended before main returns, and MpProcess.runMain waits only for the daemons created before it"
                    + " returns");
        }
    }

    /**
     * Whether a type is one of the events of the symbolic values of {@code org.mpi_sws.jmc.api.symbolic}, which only
     * the strategy {@code trust} answers. They are not the constraint events of {@code api.mp.Symbolic}.
     *
     * @param type the type of an event
     * @return whether it is a legacy symbolic event
     */
    public static boolean isLegacySymbolic(JmcRuntimeEvent.Type type) {
        return switch (type) {
            case SYMBOLIC_EVENT, SYMB_ASSERT_EVENT, SYMB_ASSUME_EVENT, SYMB_ARTH_EVENT -> true;
            default -> false;
        };
    }

    /**
     * Why a symbolic event is refused, or {@code null} if it is not. A place or a mode that excludes symbolic
     * conditions is named first. Whether a program has such conditions is not known before it raises one, so the modes
     * cannot refuse it earlier.
     */
    private String symbolicRefusal(JmcRuntimeEvent event) {
        if (isLegacySymbolic(event.getType())) {
            return "the legacy symbolic event " + event.getType() + " (package org.mpi_sws.jmc.api.symbolic) is not"
                    + " supported by must";
        }
        String where = inGuard ? "inside a receive guard"
                : Long.valueOf(1L).equals(event.getTaskId()) ? "evaluated by main"
                : modeWithoutConditions();
        if (where == null && solver != null) {
            return null;
        }
        return "a symbolic condition (" + event.getType() + ") "
                + (where != null ? where + " is not supported by must"
                        : "is not supported yet by must without a path solver: solver = \"" + Z3
                                + "\" is needed, it is \"" + solverSetting + "\"");
    }

    /** The mode of this strategy that excludes symbolic conditions, for a message; {@code null} if there is none. */
    private String modeWithoutConditions() {
        return split != null ? "in a split run"
                : witnessSink != null ? "in a run that writes witnesses"
                : graphSink != null ? "in a run that writes the graph store"
                : spec != null ? "in a run with the online check"
                : rolesInSpawnOrder != null ? "in an export"
                : memory ? "with shared memory (jmc.must.memory, jmc.agent.readValues)"
                : ownership ? "with the ownership check (jmc.must.ownership)"
                : segments != null ? "with recorded declared states"
                : null;
    }

    /**
     * Keeps the declarations of a process up to date: a declaration is recorded for the running segment; the next
     * request or the end of the process completes the segment, and its result goes to the graph. Not called for main:
     * if main has events, what it declares stays unknown, and so does every key that needs it. Whatever is thrown here,
     * by a key operation for instance, is a fault of the iteration and does not reach the process.
     */
    private void trackSegment(long task, JmcRuntimeEvent event) throws HaltExecutionException {
        boolean same = true;
        try {
            if (event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
                graph.addProcess(task);
            } else if (event.getType() == JmcRuntimeEvent.Type.MP_CHECKPOINT_EVENT) {
                DeclaredState declared = event.getParam("state");
                segments.declare(task, declared.state());
            } else if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT
                    && Boolean.TRUE.equals(optParam(event, "failed"))) {
                segments.fail(task);
            } else if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT || isRequest(event)) {
                same = segments.complete(graph, task, pos.getOrDefault(task, 0));
            }
        } catch (Throwable e) {
            fail("recording the declared state of process " + nameOfId.get(task) + " failed: " + describe(e));
        }
        if (!same) {
            throw halt("replay drift: task " + task + " declared another state after its event "
                    + lastProduced(task) + " than in an earlier iteration");
        }
    }

    /**
     * The ownership check on one field access: the first process to access an object owns it for the iteration;
     * an access by another process is refused. The static fields that a class declares have
     * one owner, whichever subclass an access names. The instrumentation omits reads of final fields only within the
     * class that declares them; a final field of another class read directly is checked like any field (finality is
     * not looked up here).
     *
     * @param event the read or write event
     * @param task the accessing process's stable id
     */
    private void checkOwnership(JmcRuntimeEvent event, long task) {
        Object instance = optParam(event, "instance");
        String name = String.valueOf(optParam(event, "name"));
        String owner = String.valueOf(optParam(event, "owner"));
        if (instance == null) {
            owner = StaticFields.declaringClass(owner, name, String.valueOf(optParam(event, "descriptor")));
        }
        owner = owner.replace('/', '.');
        String field = owner + "." + name;
        Long first = instance == null ? ownerOfClass.putIfAbsent(owner, task)
                : ownerOfObject.putIfAbsent(instance, task);
        if (first == null || first == task) {
            return;
        }
        String what = instance == null ? "static field " + field
                : "field " + field + " of an object of class " + instance.getClass().getName();
        String kind = event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT ? "wrote" : "read";
        throw halt("ownership: process " + processName(task) + " " + kind + " " + what + ", which process "
                + processName(first) + " accessed first; under Must a mutable object may be reached by one process"
                + " only (send an immutable value instead, or make the field final; a final field read directly from"
                + " another class counts as an access too, so read it through a method of its own class, as a record's"
                + " accessor does)");
    }

    /**
     * The lock events of the ownership check: acquiring a monitor ({@code synchronized}, rewritten by the agent to a
     * lock kept per object) or a {@code ReentrantLock}, blocking or not, and asking whether it is held. Must does
     * not model locks, so a lock reached by two processes would otherwise pass silently.
     */
    private static final Set<JmcRuntimeEvent.Type> LOCK_EVENTS = Set.of(
            JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT,
            JmcRuntimeEvent.Type.UNFAIR_BLOCKING_LOCK_ACQUIRE_EVENT,
            JmcRuntimeEvent.Type.FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT,
            JmcRuntimeEvent.Type.UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT,
            JmcRuntimeEvent.Type.IS_LOCKED_EVENT,
            JmcRuntimeEvent.Type.IS_LOCK_OWNER_EVENT);

    /**
     * The ownership check on a lock event: the first process to take a lock owns it for the iteration; another
     * process taking it, or asking about it, is refused. The event carries the lock, not the object a
     * {@code synchronized} block names, so that object's class cannot be named here.
     *
     * @param event the lock event
     * @param task the process's stable id
     */
    private void checkLockOwnership(JmcRuntimeEvent event, long task) {
        Object lock = optParam(event, "instance");
        if (lock == null) {
            throw halt("ownership: process " + processName(task) + " raised " + event.getType() + " without a lock");
        }
        Long first = ownerOfObject.putIfAbsent(lock, task);
        if (first == null || first == task) {
            return;
        }
        // A synchronized block or method locks a JmcReentrantLock whose instance is the object's hash key.
        String which = lock instanceof Integer key ? "the monitor of an object, key " + key
                : lock.getClass().getSimpleName() + "@" + Integer.toHexString(System.identityHashCode(lock));
        throw halt("ownership: process " + processName(task) + " took a monitor or lock (" + which + ", "
                + event.getType() + ") which process " + processName(first) + " took first; Must does not model"
                + " locks, so under Must a lock may be used by one process only");
    }

    /** A process's name for a message: its role when it has one, else its creation path. */
    private String processName(long task) {
        if (task == 1L) {
            return "main";
        }
        String role = roleOfStable.getOrDefault(task, "");
        return role.isEmpty() ? nameOfId.get(task) : role + " (" + nameOfId.get(task) + ")";
    }

    /**
     * A task whose guide is not fully consumed at the end of the iteration, or {@code null}. The fault concerns a
     * symbolic condition if one is left in the guide of any task.
     */
    private String unconsumedGuide() {
        for (Map.Entry<Long, Integer> e : guideLen.entrySet()) {
            int at = pos.getOrDefault(e.getKey(), 0);
            if (at < e.getValue()) {
                symbolicFault |= conditionLeft();
                return "task " + e.getKey() + " ended at guide position " + at + " of " + e.getValue();
            }
        }
        return null;
    }

    /** Whether the guide of any task has a symbolic condition that was not replayed. */
    private boolean conditionLeft() {
        for (Map.Entry<Long, Integer> e : guideLen.entrySet()) {
            for (int at = pos.getOrDefault(e.getKey(), 0); at < e.getValue(); at++) {
                if (graph.task(e.getKey()).get(at).label instanceof MpLabel.Constraint) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Names a created task by its creation path (as TraceForge names a thread at its spawn): the
     * creator's name and the index of this creation among the creator's creations in this
     * iteration. Registers the stable id both ways; the same path gets the same id in every
     * iteration.
     *
     * @param runtimeTask the new task's runtime id
     * @param creator the creator's stable id
     */
    private void name(long runtimeTask, long creator) {
        int index = childCount.merge(creator, 1, Integer::sum) - 1;
        String name = nameOfId.get(creator) + "/" + index;
        Long id = idOfName.get(name);
        if (id == null && splitPassed) {
            throw halt("process " + name + " was first created after the split boundary; run sequentially"
                    + " or raise the split threshold");
        }
        if (split != null) {
            segmentNames.add(name);
        }
        if (id == null) {
            id = nextStableId++;
            idOfName.put(name, id);
            nameOfId.put(id, name);
        }
        if (runtimeOfStable.containsKey(id) || stableOfRuntime.containsKey(runtimeTask)) {
            fail("two tasks named " + name + " in one iteration");
        }
        stableOfRuntime.put(runtimeTask, id);
        runtimeOfStable.put(id, runtimeTask);
    }

    /**
     * A started task's first event comes after the starter's spawn frontier: the starter's last
     * event and the joins it completed since. That set becomes the task's {@code pending}
     * predecessors.
     *
     * @param task the started task (stable id)
     * @param startedByRuntime the runtime id of the starter; {@code null} means main
     */
    private void inheritSpawnFrontier(long task, Long startedByRuntime) {
        Long parent = startedByRuntime == null ? Long.valueOf(1L) : stableOfRuntime.get(startedByRuntime);
        if (parent == null) {
            fail("task " + nameOfId.get(task) + " was started by task " + startedByRuntime + ", which has no name");
            return;
        }
        Set<EventKey> frontier = new HashSet<>(pending.getOrDefault(parent, Set.of()));
        EventKey last = lastProduced(parent);
        if (last != null) {
            frontier.add(last);
        }
        pending.put(task, frontier);
    }

    /** The last event a task has produced in this iteration, or {@code null}. */
    private EventKey lastProduced(long task) {
        int at = pos.getOrDefault(task, 0);
        return at > 0 ? new EventKey(task, at - 1) : null;
    }

    /** The spawn/join predecessors of a task's next event; they are consumed by that event. */
    private Set<EventKey> takePending(long task) {
        Set<EventKey> p = pending.remove(task);
        return p == null ? Set.of() : Set.copyOf(p);
    }

    /** A replayed node must have the spawn/join predecessors the replay computes. */
    private void checkPending(long task, Graph.Node n) throws HaltExecutionException {
        Set<EventKey> now = takePending(task);
        if (!now.equals(n.hbIn)) {
            throw drift(task, n, "an event whose spawn/join predecessors are " + now + ", not " + n.hbIn);
        }
    }

    /**
     * A runtime {@code Tid} as the graph names it: its stable id (every MpThread is named at
     * creation). An unnamed task is a fault and maps to a negative id.
     */
    private Tid stableTid(Tid runtime) {
        Long id = stableOfRuntime.get(runtime.raw());
        if (id == null) {
            fail("a send names task " + runtime.raw() + ", which no process of this execution has; use the Tid of a"
                    + " Pending or Handle (MpProcess.create/spawn)");
            return Tid.of(-runtime.raw());
        }
        return Tid.of(id);
    }

    /**
     * A stored {@code Tid} as an iteration numbered it at runtime, through that iteration's map
     * {@code ids}; a task that iteration did not have maps to a negative id no task has. The role is kept:
     * a guard can read it.
     */
    private static Tid runtimeTid(Tid stored, Map<Long, Long> ids) {
        Long rt = ids.get(stored.raw());
        return Tid.of(rt != null ? rt : -stored.raw(), stored.role());
    }

    /**
     * The program's guard, made to test stored (normalised) values: the program compares
     * payload {@code Tid}s with the runtime ids of the iteration that raised the receive, so a
     * stored value is mapped back through that iteration's ids before the guard sees it. The map is
     * the iteration's own (a fresh one per iteration): a guard raised earlier is still evaluated in
     * later iterations, by the consistency check of a popped alternative and by revisits.
     */
    private Predicate<MpMessage> onStored(Predicate<MpMessage> guard) {
        Map<Long, Long> ids = runtimeOfStable;
        return m -> guard.test((MpMessage) mapTids(m, t -> runtimeTid(t, ids), false));
    }

    /**
     * A message value with every {@code Tid} inside a record, list, set or optional replaced by its
     * stable id, so that values compare and export independently of runtime numbering. Each {@code Tid}
     * keeps the role it has in the message, which need not be the role of the process. A value
     * that cannot be rebuilt is returned as is.
     */
    private Object normalize(Object v) {
        UnaryOperator<Tid> stable = t -> stableTid(t).withRole(t.role());
        if (split != null) {
            try {
                return mapTids(v, stable, true);
            } catch (IllegalStateException e) {
                throw halt(e.getMessage());
            }
        }
        return mapTids(v, stable, false);
    }

    /**
     * The record components of each record class, looked up once per class instead of once per value
     * (the per-value {@code getRecordComponents} was most of {@link #mapTids}'s cost). The components
     * are immutable metadata; everything {@code mapTids} does with them on a value (opening and calling
     * each accessor, finding and calling the canonical constructor) still happens at the same point
     * of the walk as before, so access checks and their failures are unchanged. Used only without a
     * security manager ({@link #recordComponents}).
     */
    private static final ClassValue<RecordComponent[]> RECORD_COMPONENTS = new ClassValue<>() {
        @Override
        protected RecordComponent[] computeValue(Class<?> type) {
            return type.getRecordComponents();
        }
    };

    /**
     * A record class's components: from {@link #RECORD_COMPONENTS} when no security manager is
     * installed, else looked up afresh, since {@link Class#getRecordComponents} then performs a security
     * check on every call, which a cached result would skip.
     */
    @SuppressWarnings("removal")
    private static RecordComponent[] recordComponents(Class<?> type) {
        return System.getSecurityManager() == null ? RECORD_COMPONENTS.get(type) : type.getRecordComponents();
    }

    /**
     * {@code v} with {@code f} applied to every {@code Tid} in a record, list, set or optional.
     *
     * @param strict whether a record that cannot be rebuilt is an error ({@link
     *     IllegalStateException}) rather than returned unconverted
     */
    private static Object mapTids(Object v, java.util.function.UnaryOperator<Tid> f, boolean strict) {
        if (v instanceof Tid t) {
            return f.apply(t);
        }
        if (v instanceof Record r) {
            RecordComponent[] cs = recordComponents(r.getClass());
            Object[] args = new Object[cs.length];
            Class<?>[] types = new Class<?>[cs.length];
            boolean changed = false;
            try {
                for (int i = 0; i < cs.length; i++) {
                    cs[i].getAccessor().setAccessible(true);
                    Object x = cs[i].getAccessor().invoke(r);
                    Object y = mapTids(x, f, strict);
                    changed |= y != x;
                    args[i] = y;
                    types[i] = cs[i].getType();
                }
                if (!changed) {
                    return v;
                }
                Constructor<?> c = r.getClass().getDeclaredConstructor(types);
                c.setAccessible(true);
                return c.newInstance(args);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                if (strict) {
                    throw new IllegalStateException("cannot normalise the thread ids in " + r.getClass().getName()
                            + ": " + ex, ex);
                }
                return v;
            }
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            boolean changed = false;
            for (Object x : l) {
                Object y = mapTids(x, f, strict);
                changed |= y != x;
                out.add(y);
            }
            return changed ? Collections.unmodifiableList(out) : v;
        }
        if (v instanceof Set<?> set) {
            Set<Object> out = new LinkedHashSet<>();
            boolean changed = false;
            for (Object x : set) {
                Object y = mapTids(x, f, strict);
                changed |= y != x;
                out.add(y);
            }
            return changed ? Collections.unmodifiableSet(out) : v;
        }
        if (v instanceof Optional<?> o && o.isPresent()) {
            Object y = mapTids(o.get(), f, strict);
            return y != o.get() ? Optional.of(y) : v;
        }
        return v;
    }

    /**
     * Only the p2p, asyn and cd delivery rules are implemented ({@link #deliverable}); an event of
     * the mailbox model is refused rather than explored under the wrong rule.
     *
     * @throws HaltExecutionException if the model is unsupported
     */
    private void refuseUnsupported(long task, CommunicationModel model) throws HaltExecutionException {
        if (model == CommunicationModel.MBOX) {
            throw halt("task " + task + " uses model " + model
                    + ", which must does not support (p2p, asyn and cd only)");
        }
    }

    // ---------------------------------------------------------------- shared memory

    /**
     * Whether a read or write event names a location of the search: a field of an object of a program class, or a
     * location of the test-only shared-location API (an event with a {@code location} parameter), or the value of an
     * atomic object ({@link #ATOMIC_CLASSES}). Static fields and the other fields of JMC's API classes
     * ({@code org.mpi_sws.jmc.api}: locks, futures, which raise their own events and are not modelled yet) are not:
     * they stay under the ownership check.
     */
    private boolean isProgramLocation(JmcRuntimeEvent event) {
        if (optParam(event, "location") instanceof String) {
            return true;
        }
        Object owner = optParam(event, "owner");
        return agentMemory && optParam(event, "instance") != null && owner instanceof String o
                && (!o.startsWith("org/mpi_sws/jmc/api/")
                        || ATOMIC_CLASSES.contains(o) && "value".equals(optParam(event, "name")));
    }

    /**
     * The atomic classes whose {@code value} field is a location of the search: with the agent's {@code readValues}
     * option they report a read-modify-write operation as one read event that carries the operation ({@link Update})
     * and take the value read from the strategy. Operations then do not take the internal lock; its creation in the
     * constructor still raises events, which stay under the ownership check.
     */
    private static final Set<String> ATOMIC_CLASSES = Set.of(
            "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
            "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
            "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
            "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference");

    /** The atomic operation a read event carries, or {@code null} for a plain read. */
    @SuppressWarnings("unchecked")
    private static Update updateOf(JmcRuntimeEvent event) {
        return optParam(event, "updateWrites") instanceof Predicate<?> w
                && optParam(event, "updateValue") instanceof UnaryOperator<?> v
                ? new Update((Predicate<Object>) w, (UnaryOperator<Object>) v) : null;
    }

    /**
     * The location an access names: the test API's name, or the accessed object's name, a colon, the field's
     * declaring class (resolved from the field reference, which may name a subclass) and the field's name.
     *
     * <p>Object names. A replayed access takes the object's name from its guide node, so an object keeps the name the
     * graph gave it however the replay orders the processes; a free access to an object without a name gives it a
     * fresh one: its class, the accessing process's creation path and a count above every count of that class and
     * process already in the graph or in this iteration. An object first met by a replayed access whose guide names
     * a different location, or one already named differently, is detected as drift (the labels differ).
     *
     * @param guide the task's guide node if it is replaying, else {@code null}
     */
    private String locationOf(JmcRuntimeEvent event, long task, Graph.Node guide) {
        if (optParam(event, "location") instanceof String l) {
            return l;
        }
        Object o = optParam(event, "instance");
        String field = fieldOf(event, o);
        String n = objectNames.get(o);
        if (n == null) {
            String g = guide == null ? null : guide.location();
            int colon = g == null ? -1 : g.indexOf(':');
            String guided = colon > 0 && g.substring(colon + 1).equals(field) ? g.substring(0, colon) : null;
            if (guided != null && !objectNames.containsValue(guided)) {
                n = guided;
            } else {
                n = freshObjectName(o.getClass().getName() + "#" + nameOfId.get(task) + ".");
            }
            objectNames.put(o, n);
        }
        return n + ":" + field;
    }

    /** {@code prefix} and a count above every count of names with that prefix in the graph and this iteration. */
    private String freshObjectName(String prefix) {
        int max = 0;
        List<String> used = new ArrayList<>(objectNames.values());
        for (Graph.Node x : graph.nodesByStamp()) {
            String l = x.location();
            if (l != null && l.indexOf(':') > 0) {
                used.add(l.substring(0, l.indexOf(':')));
            }
        }
        for (String u : used) {
            if (u.startsWith(prefix)) {
                try {
                    max = Math.max(max, Integer.parseInt(u.substring(prefix.length())));
                } catch (NumberFormatException e) {
                    // another class whose name extends the prefix
                }
            }
        }
        return prefix + (max + 1);
    }

    /**
     * The class declaring the instance field a reference names: from the object's class, the class the reference
     * names ({@code owner}, which may be a subclass of the declaring class), then its superclasses, the first with a
     * field of that name and type descriptor. The reference's own class if none is found.
     */
    private String declaringClassOf(Object o, String owner, String name, String descriptor) {
        String key = o.getClass().getName() + " " + owner + " " + name + " " + descriptor;
        String d = declaringClass.get(key);
        if (d != null) {
            return d;
        }
        d = owner.replace('/', '.');
        Class<?> c = o.getClass();
        while (c != null && !c.getName().replace('.', '/').equals(owner)) {
            c = c.getSuperclass();
        }
        for (; c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                if (descriptorOf(f.getType()).equals(descriptor)) {
                    d = c.getName();
                    break;
                }
            } catch (NoSuchFieldException e) {
                // look in the superclass
            }
        }
        declaringClass.put(key, d);
        return d;
    }

    /** The JVM type descriptor of a class. */
    private static String descriptorOf(Class<?> t) {
        if (t.isArray()) {
            return "[" + descriptorOf(t.getComponentType());
        }
        if (t.isPrimitive()) {
            return switch (t.getName()) {
                case "boolean" -> "Z";
                case "byte" -> "B";
                case "char" -> "C";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float" -> "F";
                case "double" -> "D";
                default -> "V";
            };
        }
        return "L" + t.getName().replace('.', '/') + ";";
    }

    /**
     * Whether reads and writes of the program's fields are part of the search ({@link #agentMemory}).
     *
     * @return whether they are
     */
    public final boolean exploresFields() {
        return agentMemory;
    }

    /**
     * Notes the value that a location of the program has before its first event of this iteration. Usually it is
     * the default value of the type, since the constructor's writes are events. But some writes raise none: those
     * of final fields that nobody can read early, those before the superclass's constructor, and all in classes
     * that the agent does not instrument. An event is raised before its access, so the memory still holds the value
     * when the first one is raised; when that event is processed, a deferred write can have changed it. Limit: a
     * write without an event that comes after the first event of its location is not seen.
     */
    private void noteFirstValue(JmcRuntimeEvent event) {
        if (!hasFirstValue(event)) {
            return;
        }
        Object o = optParam(event, "instance");
        Map<String, Object> ofObject = firstValues.computeIfAbsent(o, k -> new HashMap<>());
        String field = fieldOf(event, o);
        if (!ofObject.containsKey(field)) {
            ofObject.put(field, valueInMemory(o, field, event));
        }
    }

    /** Whether the location is a field of the program or of the JDK, or an element of an array. */
    private boolean hasFirstValue(JmcRuntimeEvent event) {
        return agentMemory
                && optParam(event, "instance") != null
                && !(optParam(event, "location") instanceof String)
                && !String.valueOf(optParam(event, "owner")).startsWith("org/mpi_sws/jmc/api/");
    }

    /** The field that an access names: its declaring class, a dot and its name. */
    private String fieldOf(JmcRuntimeEvent event, Object o) {
        String name = String.valueOf(optParam(event, "name"));
        return declaringClassOf(o, String.valueOf(optParam(event, "owner")), name,
                String.valueOf(optParam(event, "descriptor"))) + "." + name;
    }

    /** The value of a location before every write, or {@link #UNREADABLE}; see {@link #noteFirstValue}. */
    private Object initialValue(JmcRuntimeEvent event) {
        if (!hasFirstValue(event)) {
            return defaultValue(event);
        }
        Object o = optParam(event, "instance");
        return firstValues.get(o).get(fieldOf(event, o));
    }

    /** Stands for the value of a field that reflection cannot read. A read of it ends the check. */
    private static final Object UNREADABLE = new Object();

    /** The value of a field, given by its declaring class, a dot and its name, or of an element of an array. */
    private static Object valueInMemory(Object o, String field, JmcRuntimeEvent event) {
        String declaring = field.substring(0, field.lastIndexOf('.'));
        String name = field.substring(field.lastIndexOf('.') + 1);
        if (o.getClass().isArray()) {
            return java.lang.reflect.Array.get(o, Integer.parseInt(name));
        }
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().equals(declaring)) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(name);
                    f.trySetAccessible();
                    return f.get(o);
                } catch (NoSuchFieldException | IllegalAccessException e) {
                    return UNREADABLE;
                }
            }
        }
        return defaultValue(event);
    }

    /**
     * The value of a location before every write: the test API's {@code initial} parameter, else the default
     * value of the field's type.
     */
    private static Object defaultValue(JmcRuntimeEvent event) {
        Map<String, Object> ps = event.getParams();
        if (ps != null && ps.containsKey("initial")) {
            return ps.get("initial");
        }
        String d = String.valueOf(optParam(event, "descriptor"));
        return switch (d) {
            case "Z" -> Boolean.FALSE;
            case "B" -> (byte) 0;
            case "C" -> (char) 0;
            case "S" -> (short) 0;
            case "I" -> 0;
            case "J" -> 0L;
            case "F" -> 0f;
            case "D" -> 0d;
            default -> null;
        };
    }

    /** Whether the graph is consistent ({@link MpConsistency#check}). */
    private static boolean consistent(Graph g) {
        return MpConsistency.check(g.toExecutionGraph()).isEmpty();
    }

    /**
     * A read. While replaying it must match the guide node and takes the value of the guide's source: the initial
     * value at once, a write once that write has been raised in this iteration (until then the task is parked). A
     * free read is appended reading the latest write of its location in coherence order (the initial value if
     * none), which keeps a consistent graph consistent; a {@link ForwardRead} is pushed for each other source,
     * dropped on pop if inconsistent. The read of an atomic operation is an exclusive read, explored like a plain
     * one; once it has its value the operation goes on in {@link #answerRead}.
     */
    private void onRead(long task, JmcRuntimeEvent event) throws HaltExecutionException {
        String x = locationOf(event, task, replaying(task) ? guideNode(task) : null);
        Object init = initialValue(event);
        Update update = updateOf(event);
        if (update != null && rolesInSpawnOrder == null && !(this instanceof ExecutionReportingStrategy)) {
            // After a collision the checker must ask the strategy about a failed check of main.
            throw halt("an atomic operation needs the strategy built by MustStrategy.create");
        }
        MpLabel.Read label = new MpLabel.Read(x, update != null);
        if (replaying(task)) {
            Graph.Node n = guideNode(task);
            if (!n.label.equals(label)) {
                throw drift(task, n, (update != null ? "exclusive read(" : "read(") + x + ")");
            }
            checkPending(task, n);
            if (update != null) {
                updates.put(task, update);
            }
            if (n.bottom) {
                advance(task);
                answerRead(task, x, init);
            } else if (writeValue.containsKey(n.rf)) {
                advance(task);
                answerRead(task, x, writeValue.get(n.rf));
            } else {
                parkRead(task, n.rf, true);
            }
            return;
        }
        if (update != null) {
            updates.put(task, update);
        }
        Graph before = graph.copy();
        Set<EventKey> hbIn = takePending(task);
        List<EventKey> sources = new ArrayList<>(graph.co(x));
        Collections.reverse(sources);
        sources.add(null);
        Graph.Node r = graph.append(task, label, null, hbIn);
        EventKey chosen = sources.get(0);
        if (chosen == null) {
            graph.setInit(r.key);
        } else {
            graph.setMrf(r.key, chosen);
        }
        if (Graph.CHECK && !consistent(graph)) {
            throw new IllegalStateException("a read of the latest write made the graph inconsistent: " + graph);
        }
        advance(task);
        for (int i = sources.size() - 1; i >= 1; i--) {
            stack.push(new ForwardRead(before, task, label, sources.get(i), hbIn));
        }
        if (chosen == null) {
            answerRead(task, x, init);
        } else if (writeValue.containsKey(chosen)) {
            answerRead(task, x, writeValue.get(chosen));
        } else {
            // The write is in the graph (from the guide) but its task has not raised it again in this iteration.
            parkRead(task, chosen, false);
        }
    }

    /**
     * A read has its value (the task is past the read). A plain read, or an atomic operation that does not write for
     * this value, returns it to the task. Otherwise the operation's exclusive write comes next: replayed at once if
     * the guide has it, else left pending for the scheduler ({@link #pendingWrites}); the task gets the value read
     * only after the write.
     */
    private void answerRead(long task, String x, Object value) throws HaltExecutionException {
        if (value == UNREADABLE) {
            throw halt("process " + nameOfId.get(task) + " reads " + x.substring(x.indexOf(':') + 1)
                    + ", which JMC has not seen written and cannot read by reflection");
        }
        Update update = updates.remove(task);
        if (update != null && update.writes().test(value)) {
            Object written = update.newValue().apply(value);
            if (!replaying(task)) {
                pendingWrites.put(task, new PendingWrite(x, written, value));
                return;
            }
            write(task, x, written, true);
        }
        answers.put(task, new ReadValue(value));
    }

    /** Parks a read until the write it reads is raised; {@code guided}: answering advances the task. */
    private void parkRead(long task, EventKey write, boolean guided) {
        parked.put(task, new Parked(null, null, true, write, guided, Annotation.DEFAULT));
        parkedReads.add(task);
    }

    /**
     * A write. While replaying it must match the guide node (location and rendered value); it wakes the reads
     * waiting for it. A free write is appended last in the coherence order of its location (which keeps a
     * consistent graph consistent), a {@link ForwardWrite} is pushed for each other position, and its backward
     * revisits of reads are computed ({@link #writeRevisits}).
     */
    private void onWrite(long task, JmcRuntimeEvent event) throws HaltExecutionException {
        String x = locationOf(event, task, replaying(task) ? guideNode(task) : null);
        Map<String, Object> ps = event.getParams();
        Object value = ps == null ? null : ps.containsKey("value") ? ps.get("value") : ps.get("newValue");
        write(task, x, value, false);
    }

    /**
     * A write of {@code value} to {@code x}: see {@link #onWrite}. An exclusive write, which follows its operation's
     * read, has one position only, directly after the source of that read. Its revisits are computed first, with the
     * write last in coherence as for any write (that graph need not be consistent; each revisited graph is checked on
     * pop). If its position is inconsistent, because another operation's write already follows that source, the
     * iteration ends at a collision ({@link #collided}).
     */
    private void write(long task, String x, Object value, boolean exclusive) throws HaltExecutionException {
        MpLabel.Write label = new MpLabel.Write(x, MpLabel.Write.render(value), exclusive);
        if (replaying(task)) {
            Graph.Node n = guideNode(task);
            if (!n.label.equals(label)) {
                throw drift(task, n, (exclusive ? "exclusive write(" : "write(") + x + ", " + label.value() + ")");
            }
            checkPending(task, n);
            writeValue.put(n.key, value);
            advance(task);
            retryParkedReads(n.key);
            return;
        }
        Graph before = exclusive ? null : graph.copy();
        Set<EventKey> hbIn = takePending(task);
        int writes = graph.co(x).size();
        Graph.Node w = graph.append(task, label, null, hbIn);
        graph.placeCo(w.key, writes);
        if (exclusive) {
            writeValue.put(w.key, value);
            advance(task);
            writeRevisits(w);
            EventKey source = graph.node(new EventKey(task, w.key.idx() - 1)).rf;
            graph.placeCo(w.key, source == null ? 0 : graph.co(x).indexOf(source) + 1);
            collided = !consistent(graph);
            return;
        }
        if (Graph.CHECK && !consistent(graph)) {
            throw new IllegalStateException("a write placed last in coherence made the graph inconsistent: " + graph);
        }
        writeValue.put(w.key, value);
        advance(task);
        for (int i = writes - 1; i >= 0; i--) {
            stack.push(new ForwardWrite(before, task, label, i, hbIn));
        }
        writeRevisits(w);
    }

    /** A write was raised: answer the reads that were waiting for it. */
    private void retryParkedReads(EventKey write) throws HaltExecutionException {
        List<Long> ready = new ArrayList<>();
        parked.forEach((t, p) -> {
            if (parkedReads.contains(t) && write.equals(p.waitingFor())) {
                ready.add(t);
            }
        });
        for (long t : ready) {
            Parked p = parked.remove(t);
            parkedReads.remove(t);
            if (p.guided()) {
                advance(t);
            }
            answerRead(t, graph.node(write).location(), writeValue.get(write));
        }
    }

    /**
     * The backward revisits of a freshly added write {@code w}, placed last in coherence (the graph may then be
     * inconsistent if {@code w} is exclusive): every read {@code r} of
     * its location that is not porf-before {@code w} is a candidate. The events inserted after {@code r} that are not
     * porf-before {@code w} (other than {@code w}) are deleted; if {@code r} and every deleted event satisfy the
     * revisit condition, then for each position of {@code w} in the coherence order of the kept graph, the kept graph
     * with {@code w} there and {@code r} reading {@code w} is pushed as a {@link Backward} item (dropped on pop if
     * inconsistent).
     */
    private void writeRevisits(Graph.Node w) {
        String x = w.location();
        List<Graph.Node> candidates = new ArrayList<>();
        for (Graph.Node r : graph.nodesByStamp()) {
            if (r.isRead() && x.equals(r.location()) && !w.inPrefix(r.key)) {
                candidates.add(r);
            }
        }
        for (Graph.Node r : candidates) {
            Set<EventKey> deleted = new HashSet<>();
            for (Graph.Node e : graph.nodesByStamp()) {
                if (e.stamp > r.stamp && e != w && !w.inPrefix(e.key)) {
                    deleted.add(e.key);
                }
            }
            if (!revisitConditions(r, deleted, w)) {
                continue;
            }
            Set<EventKey> keep = new HashSet<>();
            for (Graph.Node e : graph.nodesByStamp()) {
                if (!deleted.contains(e.key)) {
                    keep.add(e.key);
                }
            }
            logRevisit(r.key, w.key, deleted);
            Graph kept = graph.restrictTo(keep);
            int positions = kept.co(x).size() - 1;
            for (int pos = positions; pos >= 0; pos--) {
                Graph g = kept.copy();
                g.placeCo(w.key, pos);
                g.setMrf(r.key, w.key);
                stack.push(new Backward(g));
            }
            LOGGER.debug("must: write revisit {} <- {}", r.key, w.key);
        }
    }

    private void logRevisit(EventKey r, EventKey e, Set<EventKey> deleted) {
        if (revisitLog != null) {
            List<EventKey> l = new ArrayList<>(List.of(r, e));
            l.addAll(new TreeSet<>(deleted));
            revisitLog.add(l);
        }
    }

    /** Whether the task still has guide events to replay. */
    private boolean replaying(long task) {
        return pos.getOrDefault(task, 0) < guideLen.getOrDefault(task, 0);
    }

    /** The next guide node of a replaying task. */
    private Graph.Node guideNode(long task) {
        return graph.task(task).get(pos.getOrDefault(task, 0));
    }

    /** Counts one more event of the task as produced. */
    private void advance(long task) {
        pos.merge(task, 1, Integer::sum);
    }

    /**
     * A send event. While replaying it must match the guide node (else the program is
     * nondeterministic and the iteration fails) and wakes the receives waiting for it; a free send
     * is appended to the graph and its backward revisits are computed.
     */
    private void onSend(long task, JmcRuntimeEvent event) throws HaltExecutionException {
        CommunicationModel model = event.getParam("model");
        Tid dst = event.getParam("dst");
        MpMessage value = event.getParam("value");
        Annotation annotation = annotationOf(event);
        if (task == 1L) {
            shape("main performs a send");
        }
        checkAnnotation(task, annotation);
        refuseUnsupported(task, model);
        Tid dstStable = stableTid(dst);
        MpMessage stored = (MpMessage) normalize(value);
        if (replaying(task)) {
            Graph.Node n = guideNode(task);
            if (!(n.label instanceof MpLabel.Send s) || s.model() != model || !s.dst().equals(dstStable)
                    || !s.value().equals(stored)) {
                throw drift(task, n, "send(" + model + ", " + dst + ", " + value + ")");
            }
            if (s.annotation() != annotation) {
                throw drift(task, n, "a send annotated " + annotation + " (recorded: " + s.annotation() + ")");
            }
            checkPending(task, n);
            currentValue.put(n.key, value);
            advance(task);
            retryGuidedParked(n.key);
            return;
        }
        Graph.Node s = graph.append(task, new MpLabel.Send(model, dstStable, stored, annotation), null,
                takePending(task));
        currentValue.put(s.key, value);
        advance(task);
        backwardRevisits(s);
    }

    /**
     * A receive request (or a request that is parked like one: an await of a blocked process, or
     * main's final request). While replaying, a receive is answered from the guide node: ⊥ at
     * once, a send once that send has been raised in this iteration, else parked. A free receive
     * goes to {@link #issueReceive}.
     */
    private void onRecv(long task, JmcRuntimeEvent event) throws HaltExecutionException {
        CommunicationModel model = event.getParam("model");
        Predicate<MpMessage> guard = inGuardContext(task, event.getParam("guard"));
        Predicate<MpMessage> storedGuard = onStored(guard);
        boolean blocking = Boolean.TRUE.equals(event.getParam("blocking"));
        Annotation annotation = annotationOf(event);
        if (optParam(event, "awaitOfBlocked") != null) {
            // MpThread.join1 awaiting a process that ended blocked. Nothing can answer it, so
            // awaiting a blocked process blocks the caller: it is parked like a free blocking
            // receive with nothing to read and blocked when nothing else runs. Not a message
            // event of main.
            if (replaying(task)) {
                throw drift(task, guideNode(task), "an await of a blocked process");
            }
            if (task == 1L) {
                mainBlockedOnAwait = true;
            }
            awaitBlockedTasks.add(task);
            parked.put(task, new Parked(model, guard, true, null, false, Annotation.DEFAULT));
            return;
        }
        if (Boolean.TRUE.equals(optParam(event, "assume"))) {
            // MpProcess.assume(false): the caller blocks. Its Block makes the execution blocked even for a
            // daemon (as TraceForge's Block(Assume)). A process other than main takes the plain receive path
            // below (a guard that accepts nothing parks it, exactly as the unmatched-receive workaround);
            // main, for which a receive is not allowed in export mode, is parked as at an await of a blocked
            // process: not a message event of main.
            assumeTasks.add(task);
            if (task == 1L) {
                if (replaying(task)) {
                    throw drift(task, guideNode(task), "a failed assume of main");
                }
                mainBlockedOnAssume = true;
                parked.put(task, new Parked(model, guard, true, null, false, Annotation.DEFAULT));
                return;
            }
        }
        if (optParam(event, "drainDaemons") != null) {
            // Main's final request after its body (MpProcess.runMain, raised only when daemons
            // were spawned). Not a message event; answered when no other task can move.
            if (task != 1L) {
                throw halt("task " + task + " raised main's final request (drainDaemons)");
            }
            mainDraining = true;
            drainRaised = true;
            parked.put(task, new Parked(model, guard, true, null, false, Annotation.DEFAULT));
            return;
        }
        if (task == 1L) {
            shape("main performs a receive");
        }
        checkAnnotation(task, annotation);
        refuseUnsupported(task, model);
        if (replaying(task)) {
            Graph.Node n = guideNode(task);
            if (!(n.label instanceof MpLabel.Recv r) || r.model() != model || r.blocking() != blocking) {
                throw drift(task, n, "recv(" + model + ", blocking=" + blocking + ")");
            }
            if (r.annotation() != annotation) {
                throw drift(task, n, "a receive annotated " + annotation + " (recorded: " + r.annotation() + ")");
            }
            checkPending(task, n);
            if (n.bottom) {
                answers.put(task, MpDeliveryValue.bottom());
                advance(task);
            } else if (n.rf != null && currentValue.containsKey(n.rf)) {
                // The committed message must still match: the guard raised now is the program's,
                // the one in the snapshot was the earlier iteration's.
                if (!guard.test(currentValue.get(n.rf))) {
                    throw drift(task, n, "recv whose guard rejects the committed message " + currentValue.get(n.rf));
                }
                answers.put(task, delivery(n.rf));
                advance(task);
            } else {
                parked.put(task, new Parked(model, storedGuard, blocking, n.rf, true, annotation));
            }
            return;
        }
        issueReceive(task, model, storedGuard, blocking, annotation);
    }

    /**
     * A free receive (line 7). Computes the receive's options ({@link #deliverable}); a
     * non-blocking receive explores ⊥ and pushes a {@link Forward} item per option; a blocking
     * receive explores the least option and pushes the others, or is parked if it has none.
     */
    private void issueReceive(long task, CommunicationModel model, Predicate<MpMessage> guard, boolean blocking,
            Annotation annotation) {
        // On the scheduler thread (a held receive), a throwing guard is tagged, as for a re-issued one.
        issueReceive(task, model, guard, processingDeferred ? tagged(guard) : guard, blocking, annotation);
    }

    /**
     * As {@link #issueReceive(long, CommunicationModel, Predicate, boolean, Annotation)}, where the options are
     * computed with {@code evaluated} and {@code guard} is the one stored in the graph, the stack
     * and the parked set. The two differ only for a wrapper that tags the guard's own throw
     * ({@link #tagged}).
     */
    private void issueReceive(long task, CommunicationModel model, Predicate<MpMessage> guard,
            Predicate<MpMessage> evaluated, boolean blocking, Annotation annotation) {
        List<EventKey> options = deliverable(graph, task, model, evaluated, null);
        MpLabel.Recv label = new MpLabel.Recv(model, blocking, annotation);
        if (!blocking) {
            Graph before = graph.copy();
            Set<EventKey> hbIn = takePending(task);
            Graph.Node r = graph.append(task, label, guard, hbIn);
            graph.setBottom(r.key);
            answers.put(task, MpDeliveryValue.bottom());
            advance(task);
            for (int i = options.size() - 1; i >= 0; i--) {
                stack.push(new Forward(before, task, label, guard, options.get(i), hbIn));
            }
            return;
        }
        if (options.isEmpty()) {
            parked.put(task, new Parked(model, guard, true, null, false, annotation));
            return;
        }
        Graph before = graph.copy();
        Set<EventKey> hbIn = takePending(task);
        Graph.Node r = graph.append(task, label, guard, hbIn);
        EventKey chosen = options.get(0);
        graph.setRf(r.key, chosen);
        advance(task);
        for (int i = options.size() - 1; i >= 1; i--) {
            stack.push(new Forward(before, task, label, guard, options.get(i), hbIn));
        }
        if (currentValue.containsKey(chosen)) {
            answers.put(task, delivery(chosen));
        } else {
            // The chosen send is in the graph (from the guide) but its task has not re-raised it
            // yet in this iteration: the rf is committed, the message arrives with the send
            // (TraceForge parks the task as "stuck").
            parked.put(task, new Parked(model, guard, true, chosen, false, annotation));
        }
    }

    /**
     * A nondeterministic choice (line 6). Replayed from the guide, or free: it explores index 0
     * and pushes a {@link Nondet} item for each other index.
     */
    private void onNondet(long task, JmcRuntimeEvent event) throws HaltExecutionException {
        Integer optionCount = event.getParam("optionCount");
        if (replaying(task)) {
            Graph.Node n = guideNode(task);
            if (!(n.label instanceof MpLabel.Nondet nd) || nd.optionCount() != optionCount) {
                throw drift(task, n, "nondet(" + optionCount + ")");
            }
            checkPending(task, n);
            answers.put(task, new PrimitiveValue(nd.chosen()));
            advance(task);
            return;
        }
        Graph before = graph.copy();
        Set<EventKey> hbIn = takePending(task);
        graph.append(task, new MpLabel.Nondet(optionCount, 0), null, hbIn);
        answers.put(task, new PrimitiveValue(0));
        advance(task);
        for (int v = optionCount - 1; v >= 1; v--) {
            stack.push(new Nondet(before, task, optionCount, v, hbIn));
        }
    }

    /**
     * A symbolic condition. Replayed from the guide, whose conditions the solver has already; or free: the solver says
     * which outcomes are possible with the conditions of the graph. If both are, the true side is explored and a {@link
     * Branch} item is pushed for the other one.
     */
    private void onConstraint(long task, JmcRuntimeEvent event) throws HaltExecutionException {
        SymBool formula = event.getParam("formula");
        if (replaying(task)) {
            Graph.Node n = guideNode(task);
            if (!(n.label instanceof MpLabel.Constraint c) || !c.formula().equals(formula)) {
                conditionFault();
                throw drift(task, n, "a symbolic condition " + formula);
            }
            checkPending(task, n);
            answers.put(task, new PrimitiveValue(c.taken()));
            advance(task);
            return;
        }
        branch(task, formula);
    }

    /**
     * A new condition: asks the solver for its possible outcomes, gives it the condition with the outcome to be
     * explored, true if possible, and adds the event and the item. Runs on the thread of the process and can take
     * long, so the iteration can end meanwhile. Then the thread ends here, by the runtime's exit, and changes nothing:
     * the number of the solver's reset is read before the test for that, so it is the one of the thread's own
     * iteration.
     *
     * <p>Whatever is thrown between the first question and the push, the check has no verdict: the program can catch
     * it, and the solver may keep a condition that the graph does not have.
     *
     * @throws HaltExecutionException if there is no answer; what the solver throws never reaches the program
     */
    private void branch(long task, SymBool formula) throws HaltExecutionException {
        long number = solverNumber;
        PathSolver s = solver;
        Generation.exitIfLeftover();
        if (unknown != null) {
            // The program has caught the exception that ended the run.
            throw halt("verdict unknown: " + unknown);
        }
        HaltExecutionException recorded = null;
        boolean kept = false;
        try {
            PathSolver.Branches possible = s.branches(number, formula);
            String why = s.unknownReason();
            Generation.exitIfLeftover();
            if (possible.whenTrue() == PathSolver.Answer.UNKNOWN || possible.whenFalse() == PathSolver.Answer.UNKNOWN) {
                recorded = noVerdict("the path solver did not decide the symbolic condition ", formula, why);
                throw recorded;
            }
            boolean taken = possible.whenTrue() == PathSolver.Answer.SAT;
            boolean other = possible.whenFalse() == PathSolver.Answer.SAT;
            if (!taken && !other) {
                symbolicFault = true;
                recorded = halt("internal error: the conditions before the symbolic condition " + formula
                        + " have no common solution");
                throw recorded;
            }
            atStep(SolverStep.ANSWERED);
            s.assertBranch(number, formula, taken);
            kept = true;
            Generation.exitIfLeftover();
            atStep(SolverStep.KEPT);
            Graph before = taken && other ? graph.copy() : null;
            Set<EventKey> hbIn = takePending(task);
            graph.append(task, new MpLabel.Constraint(formula, taken), null, hbIn);
            atStep(SolverStep.APPENDED);
            advance(task);
            if (before != null) {
                stack.push(new Branch(before, task, formula, hbIn));
            }
            answers.put(task, new PrimitiveValue(taken));
        } catch (RuntimeException | Error e) {
            if (e == recorded) {
                throw e;
            }
            boolean leftover = false;
            try {
                leftover = Generation.isLeftover();
            } catch (Error noStack) {
                // Taken for a thread of this iteration: at worst "unknown" without need.
            }
            if (leftover) {
                Generation.exitIfLeftover();
            }
            // Here and not only in noVerdict: after a stack overflow the call itself can fail.
            if (unknown == null) {
                unknown = UNDECIDED;
            }
            if (fault == null) {
                fault = UNDECIDED_FAULT;
            }
            throw noVerdict(kept ? "a failure while the outcome was recorded of the symbolic condition "
                    : "the path solver failed at the symbolic condition ", formula, e);
        }
    }

    private void atStep(SolverStep step) {
        if (solverHook != null) {
            solverHook.accept(step);
        }
    }

    /** The answer that delivers a send's message to a receive, in the runtime's numbering. */
    private MpDeliveryValue delivery(EventKey send) {
        return MpDeliveryValue.of(
                Tid.of(runtimeOfStable.get(send.tid())), graph.sendIndexOf(send), currentValue.get(send));
    }

    /** A replayed send arrived: answer the receives that were waiting for it. */
    private void retryGuidedParked(EventKey send) {
        List<Long> ready = new ArrayList<>();
        parked.forEach((t, p) -> {
            if (send.equals(p.waitingFor())) {
                ready.add(t);
            }
        });
        for (long t : ready) {
            Parked p = parked.remove(t);
            if (!p.guard().test(((MpLabel.Send) graph.node(send).label).value())) {
                fail("replay drift: task " + t + " waited for " + send + ", whose message "
                        + currentValue.get(send) + " its guard rejects");
                answers.put(t, new MpFaultValue("must: " + fault));
                continue;
            }
            answers.put(t, delivery(send));
            if (p.guided()) {
                advance(t);
            }
        }
    }

    // ---------------------------------------------------------------- rf options and revisits

    /**
     * The sends a receive of {@code task} may read (the paper's consistent rf options, TraceForge's
     * {@code rfs}): unread (within {@code within}, if given), to {@code task}, under {@code model},
     * accepted by {@code guard}, so-minimal (p2p: the earliest per sender; cd: the porf-minimal ones,
     * {@link #porfMinimal}; asyn: all), sorted by {@code (tid, index)}.
     *
     * @param g the graph
     * @param task the receiving task
     * @param model the communication model of the receive
     * @param guard the receive's predicate on messages
     * @param within the events to consider and the receives whose reads count, or {@code null} for
     *     the whole graph
     * @return the readable sends, in order
     */
    private static List<EventKey> deliverable(
            Graph g, long task, CommunicationModel model, Predicate<MpMessage> guard, Set<EventKey> within) {
        return deliverable(g, task, model, guard, within, null);
    }

    /**
     * As {@link #deliverable(Graph, long, CommunicationModel, Predicate, Set)}, where in addition
     * the read of the receive {@code self} (possibly {@code null}) does not count as a read.
     */
    private static List<EventKey> deliverable(
            Graph g, long task, CommunicationModel model, Predicate<MpMessage> guard,
            Set<EventKey> within, EventKey self) {
        Map<Long, EventKey> earliestPerSender = new TreeMap<>();
        List<EventKey> all = new ArrayList<>();
        for (Graph.Node n : g.nodesByStamp()) {
            if (!(n.label instanceof MpLabel.Send s) || s.dst().raw() != task || s.model() != model) {
                continue;
            }
            if (within != null && !within.contains(n.key)) {
                continue;
            }
            EventKey reader = g.readerOf(n.key);
            boolean read = reader != null && !reader.equals(self) && (within == null || within.contains(reader));
            if (read || !guard.test(s.value())) {
                continue;
            }
            all.add(n.key);
            earliestPerSender.merge(n.key.tid(), n.key, (a, b) -> a.idx() <= b.idx() ? a : b);
        }
        List<EventKey> out = model == CommunicationModel.P2P ? new ArrayList<>(earliestPerSender.values())
                : model == CommunicationModel.CD ? porfMinimal(g, all) : all;
        out.sort(Comparator.naturalOrder());
        return out;
    }

    /**
     * The causal-delivery options among the available sends {@code available} (Definition 3.6, {@code so = porf}
     * between sends to one destination): those with no other available send porf-before them. Only available sends
     * exclude: a send the guard rejects, or one already read, excludes nothing, as in the forced pairs of
     * {@link MpConsistency#forcedPairs}.
     *
     * <p>The porf test reads the clocks of {@code g} even when the caller restricts the candidates to a previous set:
     * every porf ancestor of a send has a smaller stamp (a node is appended with a fresh stamp, and a receive's rf
     * changes only while it has no porf successor), so the previous set holds each candidate's whole prefix and the
     * two porfs agree on the candidates.
     *
     * @param g the graph
     * @param available the available sends
     * @return the porf-minimal ones, in the order of {@code available}
     */
    private static List<EventKey> porfMinimal(Graph g, List<EventKey> available) {
        List<EventKey> out = new ArrayList<>(available.size());
        for (EventKey s : available) {
            Graph.Node n = g.node(s);
            boolean minimal = true;
            for (EventKey other : available) {
                if (!other.equals(s) && n.inPrefix(other)) {
                    minimal = false;
                    break;
                }
            }
            if (minimal) {
                out.add(s);
            }
        }
        return out;
    }

    /**
     * Lines 10–13 for a freshly added send {@code s}: every receive that could read it (same
     * destination and model, accepted by its guard, not porf-before {@code s}) is a candidate.
     * For a candidate {@code r}, the events inserted after {@code r} that are not in the porf
     * prefix of {@code s} are deleted; if {@code r} and every deleted event satisfy the revisit
     * condition ({@link #revisitCondition}), the graph restricted to the remaining events, with
     * {@code r} reading {@code s}, is pushed as a {@link Backward} item.
     */
    private void backwardRevisits(Graph.Node s) {
        backwardRevisits(s, stack::push);
    }

    /**
     * As {@link #backwardRevisits(Graph.Node)}, where each item goes to {@code found}, the last one to be explored
     * first.
     *
     * <p>O6.3a of DESIGN-A 7: the kept events are those not later than {@code r}, {@code s}, and the porf prefix of
     * {@code s}. The set is porf-closed, with {@code s} as the source of {@code r}: the prefix of {@code s} is closed;
     * the predecessor in program order of an event not later than {@code r} is earlier; and if such an event reads a
     * send later than {@code r} that is not in the prefix of {@code s}, that send would be deleted, but a deleted send
     * that an earlier event reads fails the revisit condition, so nothing is queued. {@code r} is the last event of its
     * process in the set, since later ones have a later stamp and none is porf-before {@code s}. {@code restrictTo}
     * copies the nodes; {@code setRf} replaces the source of {@code r} and makes its declaration and key unknown, and
     * those of no other event.
     */
    private void backwardRevisits(Graph.Node s, Consumer<? super Backward> found) {
        MpLabel.Send sl = (MpLabel.Send) s.label;
        List<Graph.Node> candidates = new ArrayList<>();
        for (Graph.Node r : graph.nodesByStamp()) {
            if (!(r.label instanceof MpLabel.Recv rl) || r.key.tid() != sl.dst().raw() || rl.model() != sl.model()) {
                continue;
            }
            if (r == s || !guardOf(r).test(sl.value()) || s.inPrefix(r.key)) {
                continue;
            }
            candidates.add(r);
        }
        for (Graph.Node r : candidates) {
            Set<EventKey> deleted = new HashSet<>();
            for (Graph.Node e : graph.nodesByStamp()) {
                if (e.stamp > r.stamp && e != s && !s.inPrefix(e.key)) {
                    deleted.add(e.key);
                }
            }
            if (!revisitConditions(r, deleted, s)) {
                continue;
            }
            Set<EventKey> keep = new HashSet<>();
            for (Graph.Node e : graph.nodesByStamp()) {
                if (!deleted.contains(e.key)) {
                    keep.add(e.key);
                }
            }
            Graph restricted = graph.restrictTo(keep);
            restricted.setRf(r.key, s.key);
            found.accept(new Backward(restricted));
            logRevisit(r.key, s.key, deleted);
            LOGGER.debug("must: backward revisit {} <- {}", r.key, s.key);
        }
    }

    /**
     * Whether {@code r} and every event of {@code deleted} satisfy the revisit condition for {@code s}. The constraints
     * among them come last, together ({@link #firstOutcomes}): nothing is asked about a revisit that another event
     * rules out.
     */
    private boolean revisitConditions(Graph.Node r, Set<EventKey> deleted, Graph.Node s) {
        if (!revisitCondition(r, s)) {
            return false;
        }
        List<Graph.Node> constraints = new ArrayList<>();
        for (Graph.Node e : graph.nodesByStamp()) {
            if (!deleted.contains(e.key)) {
                continue;
            }
            if (e.label instanceof MpLabel.Constraint) {
                constraints.add(e);
            } else if (!revisitCondition(e, s)) {
                return false;
            }
        }
        return constraints.isEmpty() || firstOutcomes(constraints, deleted);
    }

    /**
     * The revisit condition for the constraints that a backward revisit would delete: whether each has the outcome that
     * the exploration would try first if it added the deleted events to the kept ones, in stamp order. That is true if
     * the formula can be true together with the base constraint, all constraints of the kept events (also those with a
     * later stamp, in the prefix of the revisiting event), and the deleted constraints before it; else false. If the
     * formula cannot be true, its negation is possible, since all these constraints are among those of the current
     * graph, which have a common solution. So there is one question for each deleted constraint, up to the first one
     * with another outcome. The questions are asked in a context of their own; the conditions that the solver keeps for
     * the current graph do not change.
     *
     * <p>As {@link #branch}, this runs on the thread of the process and can take long: a thread that is left over ends
     * here, before the graph is changed. Whatever is thrown between the first question and the decision, the check has
     * no verdict, since a revisit may be missing.
     *
     * @param constraints the deleted constraints, in stamp order
     * @param deleted all deleted events
     * @return whether the revisit is to be made
     * @throws HaltExecutionException if there is no answer
     */
    private boolean firstOutcomes(List<Graph.Node> constraints, Set<EventKey> deleted) throws HaltExecutionException {
        PathSolver s = solver;
        Generation.exitIfLeftover();
        if (s == null) {
            throw deletesACondition(constraints.get(0));
        }
        if (unknown != null) {
            // The program has caught the exception that ended the run.
            throw halt("verdict unknown: " + unknown);
        }
        HaltExecutionException recorded = null;
        SymBool formula = ((MpLabel.Constraint) constraints.get(0).label).formula();
        try {
            List<MpLabel.Constraint> kept = new ArrayList<>();
            for (Graph.Node n : graph.nodesByStamp()) {
                if (n.label instanceof MpLabel.Constraint c && !deleted.contains(n.key)) {
                    kept.add(c);
                }
            }
            try (PathSolver context = s.newContext(baseOrTrue(), kept)) {
                for (Graph.Node e : constraints) {
                    MpLabel.Constraint c = (MpLabel.Constraint) e.label;
                    formula = c.formula();
                    atStep(SolverStep.DELETED);
                    PathSolver.Answer canBeTrue = context.sat(formula);
                    String why = context.unknownReason();
                    Generation.exitIfLeftover();
                    if (canBeTrue == PathSolver.Answer.UNKNOWN) {
                        recorded = noVerdict("the path solver did not decide, for a backward revisit, the deleted"
                                + " symbolic condition ", formula, why);
                        throw recorded;
                    }
                    boolean first = canBeTrue == PathSolver.Answer.SAT;
                    if (c.taken() && !first) {
                        // Not a revisit to leave out: the current graph would have no solution.
                        conditionFault();
                        recorded = halt("internal error: the symbolic condition " + formula + " (event " + e.key
                                + ") is true in an execution where it cannot be");
                        throw recorded;
                    }
                    if (c.taken() != first) {
                        return false;
                    }
                    context.assertBranch(formula, c.taken());
                }
            }
            return true;
        } catch (RuntimeException | Error e) {
            if (e == recorded) {
                throw e;
            }
            boolean leftover = false;
            try {
                leftover = Generation.isLeftover();
            } catch (Error noStack) {
                // As in branch.
            }
            if (leftover) {
                Generation.exitIfLeftover();
            }
            // Here and not only in noVerdict: after a stack overflow the call itself can fail.
            if (unknown == null) {
                unknown = UNDECIDED;
            }
            if (fault == null) {
                fault = UNDECIDED_FAULT;
            }
            throw noVerdict("the path solver failed, for a backward revisit, at the deleted symbolic condition ",
                    formula, e);
        }
    }

    /** The refusal of a revisit whose deleted constraint cannot be decided on: either answer could be wrong. */
    private HaltExecutionException deletesACondition(Graph.Node constraint) {
        conditionFault();
        return halt("a backward revisit that deletes a symbolic condition (event " + constraint.key + ") is not"
                + " supported by must without a path solver");
    }

    /**
     * Lines 17–22 for {@code e} and the revisiting send {@code s}, on the current graph: whether
     * {@code e} is maximal, i.e. exploring it differently now would not duplicate another
     * execution. A non-blocking receive must read ⊥, a nondet must have chosen index 0, a send
     * must not be read by an event kept in the previous graph, and a blocking receive must read
     * the least of its options among the events inserted no later than it or in the prefix of
     * {@code s}. Whether a constraint is maximal depends on the constraints before it and is not decided here but in
     * {@link #firstOutcomes}; for one given to this method the run ends.
     */
    private boolean revisitCondition(Graph.Node e, Graph.Node s) {
        if (e.label instanceof MpLabel.Constraint) {
            throw deletesACondition(e);
        }
        if (e.label instanceof MpLabel.Recv r && !r.blocking()) {
            return e.bottom;
        }
        if (e.label instanceof MpLabel.Nondet nd) {
            return nd.chosen() == 0;
        }
        Set<EventKey> previous = new HashSet<>();
        for (Graph.Node x : graph.nodesByStamp()) {
            if (x.stamp <= e.stamp || s.inPrefix(x.key)) {
                previous.add(x.key);
            }
        }
        if (e.isRead()) {
            // The read reads the latest write of its location among Previous without itself (or the initial value).
            EventKey latest = null;
            for (EventKey y : graph.co(e.location())) {
                if (previous.contains(y) && !y.equals(e.key)) {
                    latest = y;
                }
            }
            return latest == null ? e.bottom : latest.equals(e.rf);
        }
        if (e.isWrite()) {
            // No read of Previous reads it, and it is the latest of the writes of Previous in coherence.
            for (Graph.Node q : graph.nodesByStamp()) {
                if (q.isRead() && e.key.equals(q.rf) && previous.contains(q.key)) {
                    return false;
                }
            }
            List<EventKey> c = graph.co(e.location());
            for (int i = c.indexOf(e.key) + 1; i < c.size(); i++) {
                if (previous.contains(c.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (!e.isRecv()) {
            if (!e.isSend()) {
                return true;
            }
            EventKey reader = graph.readerOf(e.key);
            return reader == null || !previous.contains(reader);
        }
        MpLabel.Recv r = (MpLabel.Recv) e.label;
        List<EventKey> options = deliverable(graph, e.key.tid(), r.model(), guardOf(e), previous, e.key);
        if (memory && graph.hasMemory()) {
            return e.rf != null && e.rf.equals(consistentTie(graph, e, previous, options));
        }
        return !options.isEmpty() && options.get(0).equals(e.rf);
    }

    /**
     * The tie of a blocking receive {@code e} among the {@code previous} events with shared memory: the least of
     * {@code options} whose reading by {@code e} gives a consistent graph of {@code previous} (the proved search's tie,
     * least selection over the sends that give a consistent graph), or {@code null} if none does. If an event of
     * {@code previous} other than {@code e} reads from, or is spawned or joined after, an event outside
     * {@code previous} (a read whose write was inserted later), that graph is not well formed and no option
     * qualifies; this is tested first so that {@link Graph#restrictTo} is only given a set that keeps every porf
     * ancestor of its events, as its contract requires (the consistency check would also refuse the read without a
     * source). Graphs without memory keep the least option unfiltered ({@link #revisitCondition}), so that runs
     * without memory events explore as before.
     *
     * @param g the graph
     * @param e the blocking receive
     * @param previous the events inserted no later than {@code e} or porf-before the revisiting event
     * @param options the deliverable sends of {@code e} within {@code previous}, in order
     * @return the tie, or {@code null} (also when {@code e}'s current source is outside {@code previous}: then it is
     *     no option, and {@code e}'s prefix runs through an event the restriction drops)
     */
    static EventKey consistentTie(Graph g, Graph.Node e, Set<EventKey> previous, List<EventKey> options) {
        if (e.rf == null || !previous.contains(e.rf)) {
            // Its source (moved by an earlier revisit, with a later stamp) is not among the options, so it is not the
            // tie; the restriction would also keep e's prefix through that source.
            return null;
        }
        for (Graph.Node x : g.nodesByStamp()) {
            if (!previous.contains(x.key) || x.key.equals(e.key)) {
                continue;
            }
            if (x.rf != null && !previous.contains(x.rf)) {
                return null;
            }
            for (EventKey h : x.hbIn) {
                if (!previous.contains(h)) {
                    return null;
                }
            }
        }
        Graph ctx = g.restrictTo(previous);
        for (EventKey o : options) {
            Graph c = ctx.copy();
            c.setRf(e.key, o);
            if (consistent(c)) {
                return o;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- scheduling

    /**
     * Picks the next task: the lowest-id runnable, unparked task, handed its pending answer. When
     * none is runnable it resumes main with the fault if a process failed, re-issues parked
     * receives that now have a message, and otherwise blocks the parked task of the highest id (or
     * releases main's final request). Returns {@code null} when no task is left.
     */
    @Override
    public SchedulingChoice<?> nextTask() {
        if (cutoff != null) {
            return cutoff.nextTask();
        }
        if (collided) {
            return endCollided();
        }
        // The least stable id among the runnable, unparked tasks (a scan; it was the first of a
        // TreeSet built per call).
        Long least = null;
        for (Long rt : getActiveTasks()) {
            Long st = stableOfRuntime.get(rt);
            if (st != null && !parked.containsKey(st) && !deferred.containsKey(st) && !pendingWrites.containsKey(st)
                    && (least == null || st < least)) {
                least = st;
            }
        }
        if (least != null) {
            long t = least;
            SchedulingChoiceValue a = answers.remove(t);
            long rt = runtimeOfStable.get(t);
            return a != null ? SchedulingChoice.task(rt, a) : SchedulingChoice.task(rt);
        }
        if (memory) {
            // Every process stands at its next event (or has ended): the first usable one in id order goes, as in the
            // proved search. A held free event is processed now; a parked free receive is re-tested.
            SchedulingChoice<?> c = firstUsable();
            if (c != null) {
                return c;
            }
        }
        if (parked.isEmpty()) {
            return null;
        }
        if (failureToMain && parked.containsKey(1L)) {
            // Main is parked on a receive and a process has failed: resume main with the fault
            // rather than block it. An await of a blocked process gets the fault earlier,
            // at main's await event (updateEvent).
            parked.remove(1L);
            failureToMain = false;
            return SchedulingChoice.task(1L, new MpFaultValue("must: " + fault));
        }
        // Nothing runs: re-issue parked free receives that have a message now.
        // A re-issued receive may itself have to wait for its send to be re-raised, so loop until
        // one is answerable or none is left to re-issue.
        boolean progress = true;
        while (progress) {
            progress = false;
            for (Map.Entry<Long, Parked> e : new ArrayList<>(parked.entrySet())) {
                Parked p = e.getValue();
                long t = e.getKey();
                if (p.waitingFor() != null) {
                    continue;
                }
                int before = parked.size();
                SchedulingChoice<?> c = reissue(t, p);
                if (c != null) {
                    return c;
                }
                progress |= parked.size() != before || !parked.containsKey(t) || parked.get(t) != p;
            }
        }
        // Otherwise block: a receive still waiting for a send that nobody can raise any more is
        // replay drift (or a nondeterministic program); a free one with nothing to read becomes a
        // Block event of the graph.
        long t = parked.lastKey();
        Parked p = parked.remove(t);
        if (t == 1L && mainDraining) {
            // Every other task has finished or blocked; main's final request is answered
            // (main is the lowest id, so it is reached last). No Block for main.
            mainDraining = false;
            return SchedulingChoice.task(1L, new PrimitiveValue(0));
        }
        if (p.waitingFor() != null) {
            fail("replay drift: task " + t + " waits for " + p.waitingFor() + ", which this iteration never raised");
            return SchedulingChoice.task(runtimeOfStable.get(t), new MpFaultValue("must: " + fault));
        }
        graph.append(t, new MpLabel.Block(), null, takePending(t));
        unfinished.remove(t);
        advance(t);
        if (firstBlocked == null) {
            firstBlocked = t;
        }
        stopped.add(t);
        if (!iterationBlocked && countsBlocking(t)) {
            iterationBlocked = true;
            blockedIterations++;
            if (report != null) {
                report.setBlockedIterations(blockedIterations);
            }
        }
        return SchedulingChoice.blockTask(runtimeOfStable.get(t));
    }

    /**
     * Shared memory: every process stands at its next event or has ended. If an exclusive write is pending, the one of
     * the lowest process id is added. (No atomic operation waits for its read's value here: the write a read takes its
     * value from belongs to a process that has replayed it by then.) Otherwise takes the processes in id order that
     * have a held free event or are parked at a free receive, and returns the choice resuming the first usable one: a
     * held event is processed (a blocking receive with no message, or a read waiting for its write, parks its process and
     * the next one is tried); a parked receive is re-issued if it has a message now. {@code null} if none is usable.
     */
    private SchedulingChoice<?> firstUsable() {
        boolean progress = true;
        while (progress) {
            progress = false;
            if (!pendingWrites.isEmpty()) {
                return processPendingWrite(pendingWrites.firstKey());
            }
            TreeSet<Long> ids = new TreeSet<>(deferred.keySet());
            parked.forEach((t, p) -> {
                if (reissuable(t, p)) {
                    ids.add(t);
                }
            });
            for (long t : ids) {
                if (deferred.containsKey(t)) {
                    SchedulingChoice<?> c = processDeferred(t);
                    if (c != null) {
                        return c;
                    }
                    progress = true;
                    break;
                }
                Parked p = parked.get(t);
                SchedulingChoice<?> c = reissue(t, p);
                if (c != null) {
                    return c;
                }
                if (parked.get(t) != p) {
                    progress = true;
                    break;
                }
            }
        }
        return null;
    }

    /**
     * Processes a held free event on the scheduler thread. Receive guards are evaluated tagged ({@link #tagged},
     * {@link #guardOf}); any fault (a refusal, a guard's throw, naming the receiver, any other throw, an {@code Error}
     * too) is recorded and stops the
     * execution, so that no process runs on past an event whose fault it would not see; the iteration then fails.
     *
     * @return the choice resuming the process, or {@code null} if processing parked it or left it an exclusive write
     */
    private SchedulingChoice<?> processDeferred(long t) {
        JmcRuntimeEvent ev = deferred.remove(t);
        long rt = runtimeOfStable.get(t);
        processingDeferred = true;
        try {
            switch (ev.getType()) {
                case MP_SEND_EVENT -> onSend(t, ev);
                case ND_EVENT -> onNondet(t, ev);
                case MP_RECV_REQUEST_EVENT -> onRecv(t, ev);
                case READ_EVENT -> onRead(t, ev);
                case WRITE_EVENT -> onWrite(t, ev);
                default -> throw new IllegalStateException("held event " + ev.getType());
            }
        } catch (HaltExecutionException e) {
            // The fault is recorded; the execution stops here, since the held event's caller (a send, a read, a write)
            // would not unwrap a delivered fault and would run on.
            return SchedulingChoice.blockExecution();
        } catch (GuardThrew g) {
            long receiver = g.receiver >= 0 ? g.receiver : t;
            fail("the receive guard of process " + nameOfId.get(receiver) + " (task " + runtimeOfStable.get(receiver)
                    + ") threw " + describe(g.getCause()) + "; a guard must not throw or call the JMC API",
                    MpFailureKind.PROCESS);
            return SchedulingChoice.blockExecution();
        } catch (Throwable e) {
            // Anything else, an Error too (a payload nested deeply enough to overflow the scheduler's stack): the
            // scheduler thread must not die with the processes suspended.
            fail("processing a held event of process " + nameOfId.get(t) + " failed: " + describe(e));
            return SchedulingChoice.blockExecution();
        } finally {
            processingDeferred = false;
        }
        if (parked.containsKey(t) || pendingWrites.containsKey(t)) {
            return null;
        }
        SchedulingChoiceValue a = answers.remove(t);
        return a != null ? SchedulingChoice.task(rt, a) : SchedulingChoice.task(rt);
    }

    /**
     * Adds the pending exclusive write of process {@code t} and resumes the process with the value its operation read.
     * At a collision the processes are blocked instead ({@link #endCollided}); if the write fails, the execution stops,
     * as in {@link #processDeferred}.
     */
    private SchedulingChoice<?> processPendingWrite(long t) {
        PendingWrite p = pendingWrites.remove(t);
        try {
            write(t, p.location(), p.value(), true);
        } catch (HaltExecutionException e) {
            return SchedulingChoice.blockExecution();
        } catch (Throwable e) {
            fail("processing the exclusive write of process " + nameOfId.get(t) + " failed: " + describe(e));
            return SchedulingChoice.blockExecution();
        }
        if (collided) {
            // Every task that is not waiting for another one stands at its next event.
            halting.addAll(getActiveTasks());
            return endCollided();
        }
        return SchedulingChoice.task(runtimeOfStable.get(t), new ReadValue(p.read()));
    }

    /**
     * After a collision: ends the iteration as a blocked one ends, its processes blocked one by one, main last. A task
     * that stands at an event other than its start or an await is blocked there; any other runs on to its next event.
     * The execution is not stopped with {@link SchedulingChoice#blockExecution()}, since the exploration goes on after
     * this iteration.
     */
    private SchedulingChoice<?> endCollided() {
        Long last = null;
        for (Long rt : getActiveTasks()) {
            if (last == null || rt > last) {
                last = rt;
            }
        }
        if (last == null) {
            return null;
        }
        return halting.remove(last) ? SchedulingChoice.blockTask(last) : SchedulingChoice.task(last);
    }

    /**
     * Whether a parked task is a free receive that the step-by-step re-test may re-issue before lower-priority
     * tasks run: not a receive waiting for a re-raised send or a read waiting for its write, not an await of a
     * blocked process, not a failed assume, and not main's final request. These others keep their place at the end
     * of {@link #nextTask}.
     */
    private boolean reissuable(long t, Parked p) {
        return p.waitingFor() == null && !parkedReads.contains(t) && !awaitBlockedTasks.contains(t)
                && !assumeTasks.contains(t) && !(t == 1L && (mainDraining || mainBlockedOnAssume));
    }

    /**
     * Re-issues a parked free receive if it has a message now. Returns the choice that resumes it (its answer, a
     * guard fault, or a refusal after a Block), or {@code null} if it has no option, or if it was re-issued reading
     * a send its task has not raised again yet (it is then parked again, waiting for that send).
     */
    private SchedulingChoice<?> reissue(long t, Parked p) {
        // This runs on the scheduler thread, where a throwing guard would end the scheduler and hang the check: the
        // guard is evaluated through a wrapper that tags its own throw, which is reported on the receiver's thread
        // instead.
        Predicate<MpMessage> evaluated = tagged(p.guard());
        List<EventKey> options;
        try {
            options = deliverable(graph, t, p.model(), evaluated, null);
        } catch (GuardThrew g) {
            parked.remove(t);
            return guardFault(t, g.getCause());
        }
        if (options.isEmpty()) {
            return null;
        }
        parked.remove(t);
        if (firstBlocked != null) {
            // A parked receive that gained options after a Block (an impure guard): refused before issueReceive could
            // snapshot the graph; delivered on the receiver's thread, as replay drift is (an exception here would end
            // the scheduler loop).
            fail(afterBlock(t, JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT));
            return SchedulingChoice.task(runtimeOfStable.get(t), new MpFaultValue("must: " + fault));
        }
        try {
            issueReceive(t, p.model(), p.guard(), evaluated, true, p.annotation());
        } catch (GuardThrew g) {
            return guardFault(t, g.getCause());
        }
        SchedulingChoiceValue a = answers.remove(t);
        return a != null ? SchedulingChoice.task(runtimeOfStable.get(t), a) : null;
    }

    // ---------------------------------------------------------------- faults and export

    /** The halt for a replay that diverges from the guide (the program is nondeterministic). */
    private HaltExecutionException drift(long task, Graph.Node expected, String got) {
        if (expected.label instanceof MpLabel.Constraint || conditionLeft()) {
            conditionFault();
        }
        return halt("replay drift: task " + task + " raised " + got + " where the guide expected " + expected);
    }

    /**
     * A fault detected on the raising task's own thread: recorded, and thrown to that thread so
     * that the checker's error is this diagnosis (otherwise an unanswered receive would fail
     * with the runtime's message instead). A fault detected elsewhere while a task waits for an
     * answer is delivered to that task as an {@link MpFaultValue} with the same effect. The first
     * fault of an iteration is the one kept.
     *
     * @return the exception for the caller to throw
     */
    private HaltExecutionException halt(String why) {
        fail(why);
        return HaltExecutionException.error("must: " + fault);
    }

    /**
     * Refuses what main does through the message-passing API after its final request was answered: that
     * request ends the program's processes. Main's end is accepted, and so is a further final request, which
     * a program that calls {@code MpProcess.runMain} itself raises under a launcher that calls it too. Main
     * waits from the request to its answer, so an event of main after the request comes after the answer.
     */
    private void refuseAfterFinalRequest(JmcRuntimeEvent event) throws HaltExecutionException {
        if (!drainRaised || collided) {
            return;
        }
        JmcRuntimeEvent.Type type = event.getType();
        String why = "main used the message-passing API after its final request was answered (" + type
                + " after MpProcess.runMain returned); that request ends the program's processes, so the whole"
                + " program must run inside runMain";
        if (type == JmcRuntimeEvent.Type.START_EVENT && Long.valueOf(1L).equals(event.getParam("startedBy"))) {
            // Raised on the new thread, which main waits for: noted here, and the iteration fails with it.
            fail(why);
            return;
        }
        if (event.getTaskId() != 1L || optParam(event, "drainDaemons") != null) {
            return;
        }
        switch (type) {
            case TASK_CREATED_EVENT, JOIN_REQUEST_EVENT, JOIN_COMPLETE_EVENT, MP_SEND_EVENT, MP_RECV_REQUEST_EVENT,
                    ND_EVENT -> throw halt(why);
            // Its end, and what is no part of that API: its memory, a lock that only main uses, a static initialiser.
            default -> { }
        }
    }

    /**
     * Whether an event may create a stack item (a send, a receive request, a nondet, a condition); the requests that
     * only park are not: an await of a blocked process, main's drain, and a failed assume.
     */
    private static boolean createsItems(JmcRuntimeEvent event) {
        JmcRuntimeEvent.Type ty = event.getType();
        if (ty == JmcRuntimeEvent.Type.MP_SEND_EVENT || ty == JmcRuntimeEvent.Type.ND_EVENT
                || ty == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT) {
            return true;
        }
        return ty == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT && optParam(event, "awaitOfBlocked") == null
                && optParam(event, "drainDaemons") == null && !Boolean.TRUE.equals(optParam(event, "assume"));
    }

    /**
     * Whether an event is a request of a process, which ends its local segment: a send, a choice, a condition, or a
     * receive, a failed assume included; not an await of a blocked process and not main's drain.
     */
    private static boolean isRequest(JmcRuntimeEvent event) {
        return createsItems(event) || event.getType() == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT
                && Boolean.TRUE.equals(optParam(event, "assume"));
    }

    /** Whether an event comes from a process of {@link #stopped}, or is the start of a process by one. */
    private boolean isOfAStoppedProcess(JmcRuntimeEvent event) {
        if (stopped.isEmpty()) {
            return false;
        }
        Long by = event.getType() == JmcRuntimeEvent.Type.START_EVENT ? event.getParam("startedBy") : event.getTaskId();
        return by != null && stopped.contains(stableOfRuntime.get(by));
    }

    /**
     * Takes an event of a stopped process, or the start of a process by one. Nothing is added to the graph.
     *
     * @throws HaltExecutionException for a write to a static field that another process uses
     * @throws HaltTaskException if the event needs an answer or would be seen by another process: the process is
     *     stopped again, or the new one before its code runs
     */
    private void ofAStoppedProcess(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
        long runtimeTask = event.getTaskId();
        switch (event.getType()) {
            case START_EVENT -> {
                super.updateEvent(event);
                Long task = stableOfRuntime.get(runtimeTask);
                if (task != null) {
                    // In the program it is never started, and is reported so if it was only created.
                    stopped.add(task);
                }
                throw HaltTaskException.blocked(runtimeTask);
            }
            case READ_EVENT, WRITE_EVENT -> {
                // The event of a write to a static field follows the write, so that is in memory already.
                if (event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT && optParam(event, "instance") == null
                        && (memory ? !isProgramLocation(event) : ownership)) {
                    checkOwnership(event, stableOfRuntime.get(runtimeTask));
                }
                if (!inAStaticInitializer()) {
                    throw HaltTaskException.blocked(runtimeTask);
                }
                // A stop there would leave the class failed for the rest of the JVM.
                super.updateEvent(event);
            }
            case MP_SEND_EVENT, MP_RECV_REQUEST_EVENT, ND_EVENT, MP_CONSTRAINT_EVENT, TASK_CREATED_EVENT,
                    REACTIVE_EVENT_RANDOM_VALUE -> throw HaltTaskException.blocked(runtimeTask);
            case FINISH_EVENT -> {
                super.updateEvent(event);
                unfinished.remove(stableOfRuntime.get(runtimeTask));
            }
            default -> super.updateEvent(event);
        }
    }

    /** Whether the calling thread runs a static initializer: for the JVM, or a copy that the agent has made of it. */
    private static boolean inAStaticInitializer() {
        return StackWalker.getInstance().walk(frames -> frames.map(StackWalker.StackFrame::getMethodName)
                .anyMatch(m -> m.equals("<clinit>") || m.startsWith("$staticInit") || m.startsWith("$jmc$staticInit")));
    }

    /** The fault of a message-passing operation, or of an access to shared memory, after the iteration's first Block. */
    private String afterBlock(long task, JmcRuntimeEvent.Type type) {
        String what = switch (type) {
            case MP_SEND_EVENT -> "a send";
            case ND_EVENT -> "a nondet";
            case MP_CONSTRAINT_EVENT -> "a symbolic condition";
            case READ_EVENT -> "a read of shared memory";
            case WRITE_EVENT -> "a write to shared memory";
            default -> "a receive";
        };
        String operation = memory ? "message-passing operation or access to shared memory" : "message-passing operation";
        return "task " + nameOfId.get(task) + " raised " + what + " after process " + nameOfId.get(firstBlocked)
                + " was blocked; no " + operation + " may run once a process is blocked (a modeled operation"
                + " in a finally block, a suppressed JMC control-flow exception, a thread started from a blocked"
                + " process's cleanup, or runMain called by the program)";
    }

    /** Records a fault if summaries are exported and the program breaks the required shape. */
    private void shape(String why) {
        if (rolesInSpawnOrder != null) {
            fail(why + "; the format requires main to spawn first, await all, and perform no message-passing event");
        }
    }

    /**
     * Records a failed {@code JmcAssert.check} of a process, when summarising is on. Ignored when off, on main, and
     * inside a receive guard (where the guard's throw is a guard fault).
     */
    private void onAssertFailed(JmcRuntimeEvent event) throws HaltExecutionException {
        if (!assertionsAsErr || inGuard || event.getTaskId() == null || event.getTaskId() == 1L) {
            return;
        }
        Long stable = stableOfRuntime.get(event.getTaskId());
        if (stable == null || stable == 1L) {
            return;
        }
        if (asserted.containsKey(stable)) {
            throw halt("process " + nameOfId.get(stable) + " (task " + event.getTaskId() + ") failed a second"
                    + " JmcAssert.check after its failed assertion; a process must raise no event after it");
        }
        Object message = optParam(event, "message");
        asserted.putIfAbsent(stable, message == null ? "" : message.toString());
    }

    /**
     * The receiver's guard, evaluated in a guard context wherever it is evaluated (on a process thread or the
     * scheduler's), so that a symbolic condition in it is refused as such. When failed assertions are summarised, an
     * assertion it raises is not a process's failed assertion, and anything it throws is recorded as the receiver's
     * guard fault before it propagates. Without summarising, a throw is not recorded here.
     */
    private Predicate<MpMessage> inGuardContext(long receiver, Predicate<MpMessage> guard) {
        if (guard == null) {
            return null;
        }
        return m -> {
            boolean outer = inGuard;
            inGuard = true;
            try {
                return guard.test(m);
            } catch (Throwable t) {
                if (assertionsAsErr) {
                    fail("the receive guard of process " + nameOfId.get(receiver) + " (task "
                            + runtimeOfStable.get(receiver) + ") threw " + describe(t)
                            + "; a guard must not throw or call the JMC API", MpFailureKind.PROCESS);
                }
                throw t;
            } finally {
                inGuard = outer;
            }
        };
    }

    /** A throw of a receive guard, tagged by {@link #tagged} to tell it from the strategy's own throws. */
    private static final class GuardThrew extends RuntimeException {
        /** The receiving process (stable id) whose guard threw, or -1 if the caller knows it. */
        final long receiver;

        GuardThrew(Throwable cause) {
            this(cause, -1);
        }

        GuardThrew(Throwable cause, long receiver) {
            // Not super(cause): that would call the cause's toString(), which the program may override to throw.
            super(null, cause, false, false);
            this.receiver = receiver;
        }
    }

    /** A throwable's text for a diagnostic: its {@code toString()}, or its class name if that throws. */
    private static String describe(Throwable t) {
        try {
            return String.valueOf(t);
        } catch (Throwable x) {
            return t.getClass().getName() + " (whose toString() threw)";
        }
    }

    /**
     * The guard of a receive node, as evaluated by a revisit: on the scheduler thread (a held event being processed)
     * any throw is wrapped in {@link GuardThrew} naming the receiver. In the cutoff mode it is evaluated by {@link
     * RunControl#holds}, and ends the callback once a verdict is seen.
     */
    private Predicate<MpMessage> guardOf(Graph.Node r) {
        if (cutoff != null) {
            return m -> cutoff.accepts(r.guard, m);
        }
        if (!processingDeferred) {
            return r.guard;
        }
        Predicate<MpMessage> g = r.guard;
        long receiver = r.key.tid();
        return m -> {
            try {
                return g.test(m);
            } catch (GuardThrew t) {
                throw t;
            } catch (Throwable t) {
                throw new GuardThrew(t, receiver);
            }
        };
    }

    /** {@code guard}, with any throw of its evaluation (an {@code Error} too) wrapped in {@link GuardThrew}. */
    private static Predicate<MpMessage> tagged(Predicate<MpMessage> guard) {
        return m -> {
            try {
                return guard.test(m);
            } catch (Throwable t) {
                throw new GuardThrew(t);
            }
        };
    }

    /**
     * Records the fault of a receive guard that threw while evaluated on the scheduler thread, and
     * answers the receiver with it, so that the receiver fails on its own thread.
     */
    private SchedulingChoice<?> guardFault(long task, Throwable thrown) {
        fail("the receive guard of process " + nameOfId.get(task) + " (task " + runtimeOfStable.get(task)
                + ") threw " + describe(thrown) + "; a guard must not throw or call the JMC API",
                MpFailureKind.PROCESS);
        return SchedulingChoice.task(runtimeOfStable.get(task), new MpFaultValue("must: " + fault));
    }

    /** Records a fault of kind {@link MpFailureKind#RULE} (the first one is kept) and logs it. */
    private void fail(String why) {
        fail(why, MpFailureKind.RULE);
    }

    /**
     * Notes that the fault which is about to be recorded concerns a symbolic condition. Called before its text is
     * built: if that fails with an error, which the program can catch, the fault is there with a constant text. A
     * fault recorded earlier stays.
     */
    private void conditionFault() {
        symbolicFault = true;
        if (fault == null) {
            fault = CONDITION_FAULT;
        }
    }

    /** Records a fault (the first one of the iteration is kept, and the first kind of the run) and logs it. */
    private void fail(String why, MpFailureKind kind) {
        if (fault == null || fault == CONDITION_FAULT) {
            fault = why;
            if (failureKind == null) {
                failureKind = kind;
            }
        }
        LOGGER.error("must: {}", why);
    }

    /**
     * The kind of the run's first fault: {@link MpFailureKind#PROCESS} when a process failed or its receive guard
     * threw, {@link MpFailureKind#RULE} when the program broke a rule (an unsupported model, an export shape rule,
     * a value that cannot be summarised, another misuse of the API). A failure of main itself, a failed assertion
     * or an exception in main's body, is no fault of this strategy and leaves it {@code null}.
     *
     * @return the kind, or {@code null} if no fault was recorded
     */
    public MpFailureKind failureKind() {
        return failureKind;
    }

    /**
     * Whether a Block of {@code task} makes the graph blocked (as TraceForge's
     * {@code check_blocked}): it does not if it is a daemon's blocked receive. The reason comes
     * from the parked request, not the label ({@code MpLabel.Block} has none).
     */
    private boolean countsBlocking(long task) {
        return !daemons.contains(task) || awaitBlockedTasks.contains(task) || assumeTasks.contains(task);
    }

    /** Whether some Block of the graph makes it blocked ({@link #countsBlocking}). */
    private boolean countsAsBlocked() {
        for (Graph.Node n : graph.nodesByStamp()) {
            if (n.label instanceof MpLabel.Block && countsBlocking(n.key.tid())) {
                return true;
            }
        }
        return false;
    }

    /**
     * A declared role may not be an internal name: {@code "main"} is main, and names starting with
     * {@code "~"} are the exporter's internal aliases for daemons, so neither can become visible
     * or satisfy the never-spawned check. A role is ASCII, as the summary format requires.
     *
     * @param role the declared role
     * @throws IllegalArgumentException if the role is empty, {@code "main"}, starts with {@code "~"},
     *     or holds a character outside ASCII
     */
    public static void checkDeclaredRole(String role) {
        if (role.isEmpty() || role.equals("main") || role.startsWith("~")) {
            throw new IllegalArgumentException("role \"" + role + "\" is reserved: a declared role is"
                    + " non-empty, not \"main\", and does not start with \"~\"");
        }
        for (int i = 0; i < role.length(); i++) {
            if (role.charAt(i) > 0x7f) {
                throw new IllegalArgumentException("role \"" + role + "\" is not ASCII: the summary format"
                        + " requires ASCII role names");
            }
        }
    }

    /**
     * The roles of an export: every declared role passes {@link #checkDeclaredRole} and is declared once;
     * the visible roles are declared and listed once; the payload-nameable roles are declared,
     * not visible, and listed once.
     *
     * @param declared the declared roles
     * @param visible the visible roles
     * @param payload the invisible roles a visible payload may name
     * @throws IllegalArgumentException naming the first rule broken
     */
    public static void checkExportRoles(List<String> declared, List<String> visible, List<String> payload) {
        if (new HashSet<>(declared).size() != declared.size()) {
            // As the recorder: an invisible role may still name a task inside a visible payload.
            throw new IllegalArgumentException("roles are not distinct: " + declared);
        }
        for (String r : declared) {
            checkDeclaredRole(r);
        }
        if (!declared.containsAll(visible)) {
            throw new IllegalArgumentException("visible roles must be among the spawned roles");
        }
        if (new HashSet<>(visible).size() != visible.size()) {
            throw new IllegalArgumentException("visible roles are not distinct: " + visible);
        }
        if (new HashSet<>(payload).size() != payload.size()) {
            throw new IllegalArgumentException("payload-nameable roles are not distinct: " + payload);
        }
        for (String r : payload) {
            if (!declared.contains(r)) {
                throw new IllegalArgumentException("payload-nameable role " + r + " is not declared " + declared);
            }
            if (visible.contains(r)) {
                throw new IllegalArgumentException("payload-nameable role " + r + " is visible; only an invisible"
                        + " role is declared payload-nameable (a visible role may always be named)");
            }
        }
    }

    /**
     * The name a visible payload gives a process: main as {@code "main"}, a visible role, or a
     * declared payload-nameable role; any other role is refused.
     *
     * @param role the process's role ({@code "main"} for main)
     * @param visible the visible roles
     * @param payload the payload-nameable roles
     * @return {@code role}
     * @throws IllegalArgumentException if {@code role} is none of these
     */
    public static String payloadName(String role, List<String> visible, List<String> payload) {
        if (role.equals("main") || visible.contains(role) || payload.contains(role)) {
            return role;
        }
        throw new IllegalArgumentException("payload names process " + role + ", an invisible role that is not"
                + " declared payload-nameable (MpProgram.payloadNameableRoles)");
    }

    /**
     * The header's {@code roles}: the visible roles and the payload-nameable roles, sorted.
     *
     * @param visible the visible roles
     * @param payload the payload-nameable roles
     * @return the sorted roles
     */
    public static List<String> headerRoles(List<String> visible, List<String> payload) {
        List<String> all = new ArrayList<>(visible);
        all.addAll(payload);
        return MpValueEncoder.sortedRoles(all);
    }

    /**
     * Summarises the iteration's graph and adds it to {@link #summaries}; in online mode also
     * queries the specification. Roles come from the creation events, checked against the declared
     * roles; daemons get internal names and are never visible.
     *
     * @param finished the iteration's graph, built once in {@link #resetIteration}
     * @throws IllegalArgumentException if the program does not fit the export format (an
     *     un-awaited process, an undeclared, missing or repeated role, a payload naming a daemon)
     */
    private void export(ExecutionGraph finished) {
        long summariseStart = System.nanoTime();
        try {
            summariseAndLookUp(withAssertionErrors(finished));
        } finally {
            summariseNanos += System.nanoTime() - summariseStart - lastLookupNanos - lastGraphNanos;
            lastLookupNanos = 0;
            lastGraphNanos = 0;
        }
    }

    /**
     * The graph the outputs see (summary, witness, graph store): {@code g} with an {@code Error} event, carrying the
     * message, after the last event of each process that stopped at a failed assertion. The exploration's own graph,
     * its canonical form and fingerprints, never has these events. The assertion's outcome is therefore a function of
     * the explored graph only when every choice of the program is in the graph (a deterministic message-passing
     * program): with other Java state, time or randomness, two executions with the same graph may differ in whether or
     * where a process fails its check, and neither the distinct-graph counts nor the fingerprints would show it.
     */
    private ExecutionGraph withAssertionErrors(ExecutionGraph g) {
        if (asserted.isEmpty()) {
            return g;
        }
        ExecutionGraph.Builder b = new ExecutionGraph.Builder(g);
        for (Map.Entry<Long, String> e : asserted.entrySet()) {
            EventKey key = new EventKey(e.getKey(), g.thread(e.getKey()).size());
            b.add(GraphEvent.of(key, new MpLabel.Error(e.getValue())));
        }
        return b.build();
    }

    /** {@link #export}'s body; the summarise time excludes the lookup, which is timed separately. */
    private void summariseAndLookUp(ExecutionGraph finished) {
        Set<Long> notAwaited = new TreeSet<>(started);
        notAwaited.remove(1L);
        notAwaited.removeAll(awaited);
        notAwaited.removeAll(daemons);
        if (!notAwaited.isEmpty() && !mainBlockedOnAwait && !mainBlockedOnAssume) {
            throw new IllegalArgumentException("process(es) " + notAwaited + " were never awaited by main");
        }
        Map<Long, String> roleOfTask = new HashMap<>();
        // The declared roles are checked against named non-daemon processes only.
        Set<String> spawnedRoles = new HashSet<>();
        for (long t : started) {
            if (t == 1L) {
                roleOfTask.put(t, "main");
                continue;
            }
            if (daemons.contains(t)) {
                // A daemon has no role and is never visible; this name is internal, outside every
                // declared role, and never encoded (see the encoder).
                roleOfTask.put(t, "~daemon " + nameOfId.get(t));
                continue;
            }
            // The role is the name the process was spawned with, as TraceForge identifies visible
            // threads by declared name; the declared list is only a check.
            String name = nameOfId.get(t);
            String role = roleOfStable.getOrDefault(t, "");
            if (role.isEmpty()) {
                throw new IllegalArgumentException("process " + name + " has no role; an exported program"
                        + " spawns every process with MpProcess.spawn(role, body)");
            }
            if (!rolesInSpawnOrder.contains(role)) {
                throw new IllegalArgumentException("process " + name + " has role " + role
                        + ", which is not declared " + rolesInSpawnOrder);
            }
            if (spawnedRoles.contains(role)) {
                throw new IllegalArgumentException("role " + role + " is spawned more than once");
            }
            spawnedRoles.add(role);
            roleOfTask.put(t, role);
        }
        for (String r : rolesInSpawnOrder) {
            if (!spawnedRoles.contains(r)) {
                throw new IllegalArgumentException("declared role " + r + " was never spawned");
            }
        }
        java.util.function.Function<Tid, String> identity = tid -> {
            if (daemons.contains(tid.raw())) {
                throw new IllegalArgumentException("payload names daemon " + nameOfId.get(tid.raw())
                        + "; a thread id is encoded as a role name and a daemon has none");
            }
            String r = roleOfTask.get(tid.raw());
            if (r == null) {
                throw new IllegalArgumentException("payload names task " + tid + ", which never started");
            }
            return r;
        };
        // The summary encodes visible payloads only, where an invisible role must be declared payload-nameable;
        // the witness also prints invisible threads' sends, which may name any role.
        MpValueEncoder encoder = new MpValueEncoder(
                tid -> payloadName(identity.apply(tid), visibleRoles, payloadRoles));
        MpValueEncoder witnessEncoder = new MpValueEncoder(identity);
        Summary s = SummaryExporter.summarize(finished, roleOfTask, visibleRoles, encoder, asserted.keySet());
        boolean firstOccurrence = summaries.merge(s, 1, Integer::sum) == 1;
        exportedIterations++;
        // The visible words' events (SPEC §9): hidden events and receives of ⊥ are not in the words.
        int visibleEvents = 0;
        for (List<String> word : s.words().values()) {
            visibleEvents += word.size();
        }
        summarisedGraphs++;
        sumVisibleEvents += visibleEvents;
        maxVisibleEvents = Math.max(maxVisibleEvents, visibleEvents);
        // The graph's event lines (as its witness has them) and its message events, per summarised graph.
        int lines = WitnessWriter.eventLines(finished, inserted);
        sumGraphEvents += lines;
        maxGraphEvents = Math.max(maxGraphEvents, lines);
        int messages = 0;
        for (List<Graph.Node> nodes : graph.tasks().values()) {
            messages += messageEvents(nodes);
        }
        maxMessageEvents = Math.max(maxMessageEvents, messages);
        String line = s.toJson(0);
        // The canonical line without the multiplicity: drop the trailing ,"n":0 before the closing brace.
        String withoutN = line.substring(0, line.length() - ",\"n\":0}".length()) + "}";
        maxSummaryBytes = Math.max(maxSummaryBytes, withoutN.getBytes(StandardCharsets.UTF_8).length);
        if (firstOccurrence && graphSink != null && graphSink.wants()) {
            long graphStart = System.nanoTime();
            try {
                Set<Long> visibleTasks = new HashSet<>();
                roleOfTask.forEach((task, role) -> {
                    if (visibleRoles.contains(role)) {
                        visibleTasks.add(task);
                    }
                });
                String threads;
                try {
                    threads = org.mpi_sws.jmc.mp.summary.GraphJson.threads(finished, inserted, graphNames(), daemons,
                            visibleTasks, witnessEncoder);
                } catch (IllegalArgumentException e) {
                    graphSink.refused(withoutN, e.getMessage());
                    threads = null;
                }
                if (threads != null) {
                    // The iteration within the current segment: the run's iteration outside a split run.
                    graphSink.graph(iterations - segmentStartIterations, withoutN, threads);
                }
            } finally {
                lastGraphNanos = System.nanoTime() - graphStart;
                graphNanos += lastGraphNanos;
            }
        }
        int nonZero = 0;
        for (int c : s.counts()) {
            maxPorfCount = Math.max(maxPorfCount, c);
            if (c != 0) {
                nonZero++;
            }
        }
        maxPorfPairs = Math.max(maxPorfPairs, nonZero);
        if (spec != null) {
            // As TraceForge's completion sink: covered, continue; uncovered, count it, keep the first
            // report, and stop only in bug-finder mode.
            lookups++;
            long lookupStart = System.nanoTime();
            SetIndex.Covers answer;
            try {
                answer = spec.covers(s);
            } finally {
                lastLookupNanos = System.nanoTime() - lookupStart;
                lookupNanos += lastLookupNanos;
            }
            if (answer instanceof SetIndex.Covers.Found) {
                found++;
            } else {
                if (answer instanceof SetIndex.Covers.NoSig) {
                    signatureMisses++;
                } else {
                    notFound++;
                }
                uncoveredTotal++;
                boolean distinct = uncoveredSummaries.add(s);
                if (uncovered == null) {
                    uncovered = s;
                    uncoveredIteration = iterations;
                    firstMissNanos = System.nanoTime() - exploreStartNanos;
                    uncoveredAnswer = answer;
                    stopRequested = stopAtFirst;
                }
                if (split != null) {
                    // The segment's own view: its distinct lines and its first miss.
                    String uncoveredLine = s.toJson(1);
                    segmentUncoveredLines.add(uncoveredLine);
                    if (segmentFirstLocal == 0) {
                        segmentFirstLocal = iterations - segmentStartIterations;
                        segmentWitness = uncoveredLine;
                        segmentAnswer = answer instanceof SetIndex.Covers.NoSig ? "NoSig" : "NotFound";
                        segmentFirstAtMs = System.currentTimeMillis();
                    }
                }
                if (distinct && witnessSink != null) {
                    // After the check's results are latched: a witness that cannot be written loses none of them.
                    String uncoveredLine = s.toJson(1);
                    String text;
                    try {
                        text = WitnessWriter.write(iterations, uncoveredLine, finished, inserted, witnessNames(),
                                daemons, witnessEncoder);
                    } catch (IllegalArgumentException e) {
                        witnessSink.refused(iterations, uncoveredLine, e.getMessage());
                        return;
                    }
                    witnessSink.uncovered(iterations, uncoveredLine, text);
                }
            }
        }
    }

    /** The send and receive events among {@code nodes}. */
    private static int messageEvents(List<Graph.Node> nodes) {
        int n = 0;
        for (Graph.Node node : nodes) {
            if (node.isSend() || node.isRecv()) {
                n++;
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- results

    /**
     * Whether the enumeration is complete: the exploration stack ran empty, or the run stopped (e.g. at
     * the iteration budget) after an iteration with no work left — the stack empty and no iteration
     * in progress. A budget that is reached while work remains is not exhaustion. In split mode
     * only the first holds: the run is exhausted when the last item has been explored. False after a check without a
     * verdict ({@link #unknown()}), and after one with a refusal or another fault that concerns a symbolic
     * condition or the base constraint, or with a second check that was refused, and after a run that the program has
     * ended itself. After any other fault it still only says that no work was left.
     *
     * @return whether the enumeration is complete
     */
    public boolean exhausted() {
        if (cutoff != null) {
            return exhausted;
        }
        if (checks > 1) {
            return false;
        }
        if (endedByTheProgram) {
            return false;
        }
        if (split != null) {
            // A split run empties the stack at the boundary and hands its entries to items, so an
            // empty stack says nothing there; the flag is set when the last item is done.
            return exhausted;
        }
        return unknown == null && !symbolicFault && (exhausted || (iterations > 0 && !active && stack.isEmpty()));
    }

    /**
     * {@inheritDoc}
     *
     * <p>The stack can hold alternatives that are no executions, such as a write placed before an earlier one of the
     * same task. Those on top are dropped here, as {@link #initIteration} does, so {@link #exhausted()} is true
     * afterwards if no other is left.
     */
    @Override
    public boolean hasUnexplored() {
        if (split == null && !endedByTheProgram) {
            // Only looked at: apply changes no entry.
            while (!stack.isEmpty()
                    && MpConsistency.check(apply(stack.peekFirst()).toExecutionGraph()).isPresent()) {
                stack.pollFirst();
            }
        }
        return !exhausted();
    }

    /**
     * Enables the online mode in full mode: queries {@code spec} with every summary, keeps the first
     * uncovered one, and continues, counting every uncovered graph.
     *
     * @param spec the specification's index
     * @throws IllegalStateException if the strategy was built without roles
     */
    public void checkAgainst(SetIndex spec) {
        checkAgainst(spec, false);
    }

    /**
     * Enables the online mode. Needs the exporting constructor (the roles).
     *
     * @param spec the specification's index
     * @param stopAtFirst {@code true} for the bug-finder mode (stop at the first uncovered summary),
     *     {@code false} for the full mode (continue and count)
     * @throws IllegalStateException if the strategy was built without roles
     */
    public void checkAgainst(SetIndex spec, boolean stopAtFirst) {
        refuseInCutoffMode("the online check");
        if (rolesInSpawnOrder == null) {
            throw new IllegalStateException("the online check needs the exporting constructor (roles)");
        }
        if (stopAtFirst && split != null) {
            throw new IllegalStateException("split mode runs the online check in full mode only, not --stop-at-first");
        }
        this.spec = Objects.requireNonNull(spec);
        this.stopAtFirst = stopAtFirst;
    }

    /**
     * Receives the witnesses of the online check: the text of an uncovered execution
     * ({@link WitnessWriter}), once per distinct uncovered summary, at its first occurrence.
     */
    public interface WitnessSink {
        /**
         * One distinct uncovered summary, at its first occurrence. Called on the scheduler thread at
         * the end of the iteration; must not throw.
         *
         * @param iteration the 1-based iteration whose graph gave it
         * @param summaryLine the summary as a format line ({@code toJson(1)}, as {@link #uncovered()}
         *     is reported)
         * @param witness the execution as witness text
         */
        void uncovered(int iteration, String summaryLine, String witness);

        /**
         * A distinct uncovered summary whose execution cannot be written as a witness (a value the
         * encoder refuses, e.g. one sent by an invisible process, which the summary never encodes).
         * The online check's results are unaffected. Must not throw.
         *
         * @param iteration the 1-based iteration whose graph gave it
         * @param summaryLine the summary as a format line
         * @param why the reason
         */
        void refused(int iteration, String summaryLine, String why);
    }

    /**
     * Receives the graph of each distinct summary of an export, at its first occurrence (the graph
     * store of witness format 1). Called on the scheduler thread at the end of the iteration; the
     * methods must not throw.
     */
    public interface GraphSink {
        /**
         * Whether a further graph is wanted (a store's limit); when not, no graph is walked.
         *
         * @return true to receive the next first occurrence
         */
        boolean wants();

        /**
         * The graph of a summary at its first occurrence.
         *
         * @param iteration the 1-based iteration whose graph gave it, counted within the current segment of a
         *     split run (the run's iteration otherwise)
         * @param line the summary line in normal form (without {@code n})
         * @param threads the graph's {@code threads} array ({@link org.mpi_sws.jmc.mp.summary.GraphJson})
         */
        void graph(int iteration, String line, String threads);

        /**
         * A summary whose graph cannot be written (a name or a visible value the format cannot hold).
         *
         * @param line the summary line in normal form
         * @param why the reason
         */
        void refused(String line, String why);
    }

    /**
     * Hands the graph of each distinct exported summary to {@code sink}, at its first occurrence.
     * Without a sink nothing is walked. Export mode only (the summarising constructor).
     *
     * @param sink the receiver
     * @throws IllegalStateException if this strategy does not summarise
     */
    public void writeGraphs(GraphSink sink) {
        refuseInCutoffMode("the graph store");
        if (rolesInSpawnOrder == null) {
            throw new IllegalStateException("graphs need an exporting strategy (declared roles)");
        }
        this.graphSink = Objects.requireNonNull(sink);
    }

    /**
     * Time spent walking and encoding graphs for the graph store, in nanoseconds.
     *
     * @return the time
     */
    public long graphNanos() {
        return graphNanos;
    }

    /**
     * Hands each distinct uncovered execution of the online check to {@code sink} (the witness
     * option). Without a sink nothing is recorded. Not for split mode: a segment's iterations are
     * not the run's, so the launcher refuses the combination.
     *
     * @param sink the receiver
     * @throws IllegalStateException if the online check is not enabled
     */
    public void writeWitnesses(WitnessSink sink) {
        refuseInCutoffMode("witnesses of the online check");
        if (spec == null) {
            throw new IllegalStateException("witnesses need the online check (checkAgainst)");
        }
        this.witnessSink = Objects.requireNonNull(sink);
    }

    /** The names a witness prints: {@code main}, else the role a process was spawned with, else its path. */
    private Map<Long, String> witnessNames() {
        Map<Long, String> names = new HashMap<>();
        for (long t : started) {
            String role = roleOfStable.getOrDefault(t, "");
            names.put(t, t == 1L ? "main" : role.isEmpty() ? nameOfId.get(t) : role);
        }
        for (WitnessWriter.Inserted i : inserted) {
            if (i instanceof WitnessWriter.Creation c) {
                String role = roleOfStable.getOrDefault(c.child(), "");
                names.putIfAbsent(c.child(), role.isEmpty() ? nameOfId.get(c.child()) : role);
            }
        }
        names.put(1L, "main");
        return names;
    }

    /**
     * The names a graph file gives its threads: {@code main}, else the role a process was spawned with; a process
     * spawned without a role (a daemon) has none and is absent from the map.
     */
    private Map<Long, String> graphNames() {
        Map<Long, String> names = new HashMap<>();
        for (long t : started) {
            String role = roleOfStable.getOrDefault(t, "");
            if (!role.isEmpty()) {
                names.put(t, role);
            }
        }
        for (WitnessWriter.Inserted i : inserted) {
            if (i instanceof WitnessWriter.Creation c) {
                String role = roleOfStable.getOrDefault(c.child(), "");
                if (!role.isEmpty()) {
                    names.putIfAbsent(c.child(), role);
                }
            }
        }
        names.put(1L, "main");
        return names;
    }

    /**
     * Whether the online check runs in bug-finder mode (stop at the first uncovered summary).
     *
     * @return whether the online check stops at the first uncovered summary
     */
    public boolean stopsAtFirst() {
        return stopAtFirst;
    }

    /**
     * Uncovered graphs: summarised graphs the specification does not cover (with repetitions).
     *
     * @return the number of uncovered graphs so far
     */
    public long uncoveredTotal() {
        return uncoveredTotal;
    }

    /**
     * Distinct uncovered summaries.
     *
     * @return the number of distinct uncovered summaries so far
     */
    public int uncoveredDistinct() {
        return uncoveredSummaries.size();
    }

    /**
     * The first uncovered summary, if the online check found one.
     *
     * @return the first uncovered summary, or empty if none was found
     */
    public Optional<Summary> uncovered() {
        return Optional.ofNullable(uncovered);
    }

    /**
     * The (1-based) iteration whose graph gave {@link #uncovered()}; 0 for none.
     *
     * @return the 1-based iteration of the first uncovered summary, or 0 for none
     */
    public int uncoveredIteration() {
        return uncoveredIteration;
    }

    /**
     * The index's answer for {@link #uncovered()} ({@code NoSig} or {@code NotFound}).
     *
     * @return the answer for the first uncovered summary, or empty if none was found
     */
    public Optional<SetIndex.Covers> uncoveredAnswer() {
        return Optional.ofNullable(uncoveredAnswer);
    }

    /**
     * Queries made against the specification (TraceForge's {@code lookups}).
     *
     * @return the number of queries so far
     */
    public long lookups() {
        return lookups;
    }

    /**
     * Queries answered {@code NoSig}: no held summary has the signature (TraceForge's
     * {@code lookups_signature_miss}).
     *
     * @return the number of {@code NoSig} answers so far
     */
    public long signatureMisses() {
        return signatureMisses;
    }

    /**
     * Queries answered {@code Found} ({@code lookups_succeeded}).
     *
     * @return the number of {@code Found} answers so far
     */
    public long found() {
        return found;
    }

    /**
     * Queries answered {@code NotFound}: the signature exists but no held summary is covered
     * (TraceForge's {@code lookups_failed_after_tests}).
     *
     * @return the number of {@code NotFound} answers so far
     */
    public long notFound() {
        return notFound;
    }

    /**
     * Distinct complete (non-blocked) graphs so far, by {@code GraphCanon}.
     *
     * @return the count
     * @throws IllegalStateException in the cutoff mode if they are not kept ({@link #setKeepGraphs}); under a split
     *     control ({@link #setSplitControl}), from its installation on: the graphs are not kept there, and the run's
     *     count is the coordinator's union of the outcome digests
     */
    public int distinctCompleteGraphs() {
        requireNoSplit();
        if (cutoff != null) {
            return cutoff.ends(false).size();
        }
        return completeGraphs.size();
    }

    /**
     * The iterations so far that ended at a collision of two atomic operations: both read one source, so the write
     * of the second has no place. Such a graph is no execution of the program: it is in no graph count, outcome or
     * export; the iteration counts as a blocked one (it did not complete).
     *
     * @return the count
     */
    public int collisions() {
        return collisions;
    }

    /**
     * Distinct blocked graphs so far.
     *
     * @return the count
     * @throws IllegalStateException under a split control, as {@link #distinctCompleteGraphs()}
     */
    public int distinctBlockedGraphs() {
        requireNoSplit();
        if (cutoff != null) {
            return cutoff.ends(true).size();
        }
        return blockedGraphs.size();
    }

    /** Refuses a graph count under a split control, where the graphs are not kept. */
    private void requireNoSplit() {
        if (split != null) {
            throw new IllegalStateException("distinct graphs are not kept under --split: the run's counts are the"
                    + " coordinator's union of the outcome digests");
        }
    }

    /**
     * Iterations that ran (consistent alternatives explored).
     *
     * @return the number of iterations so far
     */
    public int iterations() {
        return iterations;
    }

    /**
     * Summaries with multiplicities (exporting constructor only).
     *
     * @return an unmodifiable view of the summaries, each mapped to its multiplicity
     */
    public Map<Summary, Integer> summaries() {
        return Collections.unmodifiableMap(summaries);
    }

    /**
     * Iterations summarised.
     *
     * @return the number of iterations whose graph was summarised
     */
    public int exportedIterations() {
        return exportedIterations;
    }

    /**
     * Iterations not summarised.
     *
     * @return the number of iterations whose graph was not summarised
     */
    public int skippedIterations() {
        return skippedIterations;
    }

    /**
     * The strategy's measurements: phase times and graph-shape counters over the summarised graphs
     * (a graph counts only once its summary succeeded; without export nothing is summarised and
     * the launcher prints these counters empty). Times are cumulative wall-clock on the checker's
     * thread, in nanoseconds.
     *
     * @param summariseNanos time turning graphs into summaries, failed attempts included
     * @param lookupNanos time in specification lookups
     * @param maxGraphEvents the most event lines in one summarised graph's witness
     *     ({@link WitnessWriter#eventLines}: BEGIN, TCREATE, SEND, RECV, NONDET, TJOIN, BLK, ERROR, END)
     * @param meanGraphEvents the mean of those per summarised graph
     * @param maxMessageEvents the most send and receive events (all threads) in one summarised graph
     * @param maxVisibleEvents the most send and receive events of visible roles in one summarised
     *     graph (0 without export)
     * @param meanVisibleEvents the mean of those per summarised graph
     * @param maxSummaryBytes the largest summary line without its multiplicity, in UTF-8 bytes (0
     *     without export)
     * @param maxPorfCount the largest single order-count entry of any summary (0 without export)
     * @param maxPorfPairs the largest number of non-zero order-count entries in one summary
     * @param firstMissWallMs wall time from the start of the exploration to the first uncovered
     *     summary, or -1 for none
     * @param summarisedGraphs the graphs whose summary succeeded
     */
    public record Measurements(long summariseNanos, long lookupNanos, int maxGraphEvents, double meanGraphEvents,
                               int maxMessageEvents, int maxVisibleEvents, double meanVisibleEvents,
                               int maxSummaryBytes, int maxPorfCount, int maxPorfPairs, long firstMissWallMs,
                               long summarisedGraphs) {}

    /**
     * The measurements so far.
     *
     * @return a snapshot of the current measurements
     */
    public Measurements measurements() {
        return new Measurements(summariseNanos, lookupNanos, maxGraphEvents,
                summarisedGraphs == 0 ? 0.0 : (double) sumGraphEvents / summarisedGraphs, maxMessageEvents,
                maxVisibleEvents, summarisedGraphs == 0 ? 0.0 : (double) sumVisibleEvents / summarisedGraphs,
                maxSummaryBytes, maxPorfCount, maxPorfPairs, firstMissNanos < 0 ? -1 : firstMissNanos / 1_000_000,
                summarisedGraphs);
    }

    /**
     * The current graph as an {@code ExecutionGraph} — for tests.
     *
     * @return the current graph converted to an {@code ExecutionGraph}
     */
    public ExecutionGraph currentGraph() {
        return graph.toExecutionGraph();
    }

    // ---------------------------------------------------------------- split mode: API

    /**
     * Puts the strategy in split mode, served by {@code control}. Call before the run starts; the
     * online check ({@link #checkAgainst}) combines with it in full mode only: each segment then
     * reports its own uncovered graphs and first miss ({@link Segment#online()}).
     *
     * @param control the split run's control
     * @throws IllegalStateException if the online check runs in bug-finder mode
     */
    public void setSplitControl(SplitControl control) {
        refuseInCutoffMode("a split run");
        if (spec != null && stopAtFirst) {
            throw new IllegalStateException("split mode runs the online check in full mode only, not --stop-at-first");
        }
        this.split = Objects.requireNonNull(control);
    }

    /**
     * What a split run plugs into the strategy. The strategy calls it on the checker's thread, from
     * {@link #initIteration} (boundary, segment ends, next item) and {@link #resetIteration}
     * (outcomes).
     */
    public interface SplitControl {

        /**
         * The split threshold {@code K}: the root stops at the first iteration boundary at which
         * the exploration stack holds at least this many entries.
         *
         * @return {@code K}, at least 1
         */
        int splitThreshold();

        /**
         * A finished iteration's graph was counted, in the order the iterations ran.
         *
         * @param blocked whether the graph is blocked
         * @param canon the graph's canonical form
         * @param names the process-name table: stable id to creation-path name
         * @throws IllegalArgumentException if the graph holds a value split mode refuses; the
         *     strategy makes it the iteration's fault
         */
        void outcome(boolean blocked, GraphCanon canon, LongFunction<String> names);

        /**
         * The root reached the split boundary; its segment has already been reported.
         *
         * @param view the strategy's state at the boundary
         * @return {@code true} to explore items in this run, {@code false} to end the run here
         */
        boolean atBoundary(SplitView view);

        /**
         * A segment ended: the root (at the boundary, or when its stack ran empty first) or an item
         * (when its stack ran empty).
         *
         * @param segment the segment's accounting
         */
        void segmentDone(Segment segment);

        /**
         * The next item to explore.
         *
         * @return its index in the snapshot (0 at the bottom of the stack), or empty when none is left
         */
        OptionalInt nextItem();

        /**
         * Recursive splitting: whether the item at {@code address} splits again now. Asked at each of its
         * iteration boundaries; the default never splits.
         *
         * @param address the item's address
         * @param age the iterations the item has run so far
         * @param stackSize the entries on its exploration stack, its children if it splits
         * @return {@code true} to split it now
         */
        default boolean resplit(List<Integer> address, int age, int stackSize) {
            return false;
        }

        /**
         * Whether a snapshot entry may be handed out more than once in this JVM (rebuilds), so that each
         * hand-out needs its own copy of the entry's graph; the default (depth 1) never.
         *
         * @return {@code true} to copy entries when they are handed out
         */
        default boolean reusesEntries() {
            return false;
        }

        /**
         * The item at {@code address} split again; its prefix segment has already been reported.
         *
         * @param address the item's address
         * @param view the strategy's state at the re-split: its stack (the children, top first), the name table,
         *     and in {@link SplitView#finishedIterations()} the run's iterations so far
         */
        default void atResplit(List<Integer> address, SplitView view) {
        }

        /**
         * The next child of the re-split item at {@code address} to explore.
         *
         * @param address the re-split item's address
         * @return the child's index in that item's snapshot (0 at the bottom), or empty when none is left
         */
        default OptionalInt nextChild(List<Integer> address) {
            return OptionalInt.empty();
        }

        /**
         * The re-split at {@code level}'s address passed {@link #atResplit} (it returned normally): its children's
         * snapshot, which this JVM may keep to start a later assignment below it without replaying its prefix. The
         * default keeps nothing.
         *
         * @param level the re-split item's snapshot
         */
        default void levelValidated(LevelSnapshot level) {
        }

        /**
         * Asked right after {@link #nextItem} handed out an item: a level held from an earlier assignment to start
         * from instead of the item's snapshot entry, or {@code null} to start from that entry. A held level's address
         * begins with the item; the strategy then asks {@link #nextChild} for it before anything else. The default
         * holds nothing.
         *
         * @return the level to start from, or {@code null}
         */
        default LevelSnapshot cachedStart() {
            return null;
        }
    }

    /**
     * A re-split item's snapshot, kept by a split control across assignments: its address and its stack entries at the
     * re-split (index 0 at the bottom). Opaque outside the strategy; its entries are only ever handed out through
     * copies (see {@link SplitControl#reusesEntries}), so exploration never changes them.
     */
    public static final class LevelSnapshot {
        private final List<Integer> address;
        private final List<Item> entries;

        private LevelSnapshot(List<Integer> address, List<Item> entries) {
            this.address = List.copyOf(address);
            this.entries = entries;
        }

        /**
         * The re-split item's address.
         *
         * @return the address
         */
        public List<Integer> address() {
            return address;
        }

        /**
         * The number of entries, its children.
         *
         * @return the entry count
         */
        public int size() {
            return entries.size();
        }

        /**
         * The kinds of its entries, bottom first, one letter each: {@code F} (a re-issued receive), {@code N} (a
         * nondet), {@code R} (a re-issued read), {@code W} (a re-issued write), {@code B} (a revisited graph).
         *
         * @return the kinds
         */
        public String variants() {
            StringBuilder b = new StringBuilder();
            for (Item e : entries) {
                refuseBranch(e);
                b.append(e instanceof Forward ? 'F' : e instanceof Nondet ? 'N' : e instanceof ForwardRead ? 'R'
                        : e instanceof ForwardWrite ? 'W' : 'B');
            }
            return b.toString();
        }

        /**
         * Test seam: this snapshot without its top entry, under the same address (contents that no longer match the
         * snapshot's record).
         *
         * @return the shortened snapshot
         */
        public LevelSnapshot withoutTop() {
            return new LevelSnapshot(address, entries.subList(0, entries.size() - 1));
        }
    }

    /**
     * The accounting of one segment of a split run.
     *
     * @param index the item index, -1 for the root
     * @param iterations iterations that ran in the segment
     * @param blockedIterations of those, iterations whose graph is blocked, or that ended at a collision
     * @param exportedIterations of those, iterations summarised
     * @param summaries the segment's summaries with multiplicities, in first-occurrence order;
     *     {@code null} without export
     * @param names the process names met in the segment, {@code "m"} included
     * @param online the segment's online check, {@code null} without one
     * @param address the segment's address: empty for the root, {@code [index]} for an item, longer for a re-split
     *     item's child; a re-split item's own segment is its prefix
     * @param assertionIterations of those, iterations in which a failed assertion was summarised
     * @param collisions of those, iterations that ended at a collision, which have no outcome ({@link
     *     MustStrategy#collisions()})
     */
    public record Segment(int index, int iterations, int blockedIterations, int exportedIterations,
                          Map<Summary, Integer> summaries, SortedSet<String> names, Online online,
                          List<Integer> address, int assertionIterations, int collisions) {}

    /**
     * One segment's online check (full mode). Without a miss: {@code uncovered} 0, {@code lines} empty,
     * {@code firstLocal} 0, {@code witness} and {@code answer} {@code null}, {@code firstAtMs} -1.
     *
     * @param uncovered the segment's graphs the specification does not cover
     * @param lines the distinct uncovered summaries as {@code toJson(1)} lines, first occurrence first
     * @param firstLocal the 1-based position of the first miss within the segment, 0 for none
     * @param witness the first miss's line
     * @param answer the index's answer for it, {@code NoSig} or {@code NotFound}
     * @param firstAtMs the host wall clock (epoch ms) at the first miss, -1 for none
     * @param lookups the segment's queries
     * @param found of those, covered
     * @param notFound of those, signature held but not covered
     * @param noSig of those, no summary with the signature
     */
    public record Online(long uncovered, List<String> lines, int firstLocal, String witness, String answer,
                         long firstAtMs, long lookups, long found, long notFound, long noSig) {}

    /**
     * The strategy's state at the split boundary, for the replay-state fingerprint.
     *
     * @param finishedIterations {@code R}, the iterations the root finished
     * @param stackTopFirst the stack entries, top first
     * @param names the process-name table, name to stable id
     * @param nextId the id the next new name would get
     */
    public record SplitView(int finishedIterations, List<EntryView> stackTopFirst,
                            SortedMap<String, Long> names, long nextId) {}

    /**
     * One exploration-stack entry, field by field as the strategy defines it. {@code variant} is
     * {@code "Forward"} (re-issue the receive of {@code task} on {@code g} reading {@code send},
     * {@code null} for {@code ⊥}), {@code "Nondet"} (the nondet of {@code task} on {@code g} taking
     * {@code chosen} of {@code optionCount}), {@code "ForwardRead"} (re-issue the read {@code label} of
     * {@code task} on {@code g} reading the write {@code send}, {@code null} for the initial value),
     * {@code "ForwardWrite"} (re-issue the write {@code label} of {@code task} on {@code g} after {@code chosen}
     * writes of its location in coherence order) or {@code "Backward"} (the restricted graph {@code g});
     * fields a variant does not have are {@code null} or -1. The receive guard is not part of it.
     *
     * @param variant the entry's kind
     * @param g the entry's graph
     * @param task the task (stable id), -1 for Backward
     * @param label the receive label (Forward), else {@code null}
     * @param send the send read (Forward), {@code null} for {@code ⊥} or another variant
     * @param optionCount the nondet's option count (Nondet), else -1
     * @param chosen the nondet's value (Nondet), else -1
     * @param hbIn the spawn/join predecessors of the re-issued event, sorted; empty for Backward
     */
    public record EntryView(String variant, GraphView g, long task, MpLabel label, EventKey send, int optionCount,
                            int chosen, SortedSet<EventKey> hbIn) {}

    /**
     * A graph's structure without guards and without the derived reader map.
     *
     * @param nodesByStamp the nodes in stamp order
     * @param nextStamp the stamp the next added event would get
     * @param co per location, its writes in coherence order (empty without shared memory)
     */
    public record GraphView(List<NodeView> nodesByStamp, int nextStamp, SortedMap<String, List<EventKey>> co) {

        /**
         * A graph without shared memory.
         *
         * @param nodesByStamp the nodes in stamp order
         * @param nextStamp the stamp the next added event would get
         */
        public GraphView(List<NodeView> nodesByStamp, int nextStamp) {
            this(nodesByStamp, nextStamp, Collections.emptySortedMap());
        }
    }

    /**
     * One event of a graph.
     *
     * @param key the event
     * @param label its label
     * @param stamp its insertion stamp
     * @param rf the send it reads (a receive) or the write it reads (a read), or {@code null}
     * @param bottom whether it reads {@code ⊥} (a receive) or the initial value (a read)
     * @param hbIn its spawn/join predecessors, sorted
     * @param prefix its {@code porf}-prefix, sorted
     */
    public record NodeView(EventKey key, MpLabel label, int stamp, EventKey rf, boolean bottom,
                           SortedSet<EventKey> hbIn, SortedSet<EventKey> prefix) {}

    /** The state at the split boundary (the stack is still in place). */
    private SplitView splitView() {
        return splitView(stack);
    }

    /** Split runs refuse symbolic conditions, so that none of their entries is a {@link Branch}. */
    private static void refuseBranch(Item item) {
        if (item instanceof Branch) {
            throw new IllegalStateException("a symbolic condition among the entries of a split run");
        }
    }

    /** The view of the given entries, top first, with the name table. */
    private SplitView splitView(Iterable<Item> topFirst) {
        List<EntryView> entries = new ArrayList<>();
        for (Item item : topFirst) {
            refuseBranch(item);
            if (item instanceof Forward f) {
                entries.add(new EntryView("Forward", graphView(f.g()), f.task(), f.label(), f.send(), -1, -1,
                        new TreeSet<>(f.hbIn())));
            } else if (item instanceof Nondet n) {
                entries.add(new EntryView("Nondet", graphView(n.g()), n.task(), null, null, n.optionCount(),
                        n.chosen(), new TreeSet<>(n.hbIn())));
            } else if (item instanceof ForwardRead fr) {
                entries.add(new EntryView("ForwardRead", graphView(fr.g()), fr.task(), fr.label(), fr.write(), -1,
                        -1, new TreeSet<>(fr.hbIn())));
            } else if (item instanceof ForwardWrite fw) {
                entries.add(new EntryView("ForwardWrite", graphView(fw.g()), fw.task(), fw.label(), null, -1,
                        fw.position(), new TreeSet<>(fw.hbIn())));
            } else {
                entries.add(new EntryView("Backward", graphView(((Backward) item).g()), -1, null, null, -1, -1,
                        new TreeSet<>()));
            }
        }
        return new SplitView(iterations, Collections.unmodifiableList(entries),
                Collections.unmodifiableSortedMap(new TreeMap<>(idOfName)), nextStableId);
    }

    /**
     * The view of a held level, as {@link SplitControl#atResplit} saw it when the level split: its entries top first,
     * the name table (frozen since the root's boundary) and its next id; {@link SplitView#finishedIterations()} is this
     * run's iterations so far.
     *
     * @param level a level this strategy handed to {@link SplitControl#levelValidated}
     * @return its view
     */
    public SplitView viewOf(LevelSnapshot level) {
        List<Item> topFirst = new ArrayList<>(level.entries);
        Collections.reverse(topFirst);
        return splitView(topFirst);
    }

    /** A graph's view. */
    private static GraphView graphView(Graph g) {
        List<NodeView> nodes = new ArrayList<>();
        for (Graph.Node n : g.nodesByStamp()) {
            nodes.add(new NodeView(n.key, n.label, n.stamp, n.rf, n.bottom, new TreeSet<>(n.hbIn),
                    new TreeSet<>(n.prefix())));
        }
        return new GraphView(Collections.unmodifiableList(nodes), g.nextStamp(), g.coLists());
    }

    /** The visibility a send or receive event carries; {@link Annotation#DEFAULT} for one built without it. */
    private static Annotation annotationOf(JmcRuntimeEvent event) {
        return optParam(event, "annotation") instanceof Annotation a ? a : Annotation.DEFAULT;
    }

    /**
     * When summaries are produced (export or the online check: {@code visibleRoles} known), an event marked
     * {@link Annotation#VISIBLE} must be issued by a declared visible role, as TraceForge's
     * {@code check_annotation_at} checks under conformance; a fault of kind {@link MpFailureKind#RULE} otherwise.
     * Counting mode has no roles and does not check.
     */
    private void checkAnnotation(long task, Annotation annotation) {
        if (annotation != Annotation.VISIBLE || visibleRoles == null) {
            return;
        }
        String role = task == 1L || daemons.contains(task) ? null : roleOfStable.get(task);
        if (role == null || !visibleRoles.contains(role)) {
            fail("process " + nameOfId.get(task) + " marks an event visible but is not a declared visible role"
                    + " (MpProgram.visibleRoles)");
        }
    }

    /** A parameter that an event may lack entirely (events built without parameters have none). */
    private static Object optParam(JmcRuntimeEvent event, String key) {
        Map<String, Object> ps = event.getParams();
        return ps == null ? null : ps.get(key);
    }

    // ---------------------------------------------------------------- cutoff mode

    /**
     * The engine of a cutoff run (DESIGN-A 4.8): the search of {@code must} under the contract of {@link RunControl},
     * with the causal cutoff: at a settled state a process whose last event is a cutoff ({@link PrefixKey}) is
     * <em>cut</em>, that is, not resumed in this iteration; what it sent stays readable. It uses the graph, the
     * worklist, the replay positions and the revisits of the enclosing strategy, and none of its fault, export, naming
     * or scheduling paths.
     *
     * <p><b>Differences to the other modes.</b> Task ids are used as they are: only the initialiser creates processes,
     * so an id is the same in every iteration (checked by {@link RunControl}). Labels, guards and deliveries hold the
     * program's own objects (section 5). A free request is held until every process is held or has ended (4.1). Main,
     * task 1, is no process and is left out everywhere. All code of the program runs in {@link #accepts} or {@link
     * #evaluated}, which end the callback by {@link Stopped} once a verdict is seen, so nothing is changed after that.
     *
     * <p><b>Premise on guards</b> (P). A guard is a pure function of the message: it reads no state that the process
     * changes after the receive. Guards are kept in the graph and in the worklist and evaluated again at later sends,
     * revisits and pops, also in later iterations; "its guard accepts the message" below means one answer for all these
     * times. Without the premise either verdict can be wrong. SAFE: a revisit can be missed and an execution lost.
     * UNSAFE: under p2p, a stored guard can reject an earlier message of the same sender that the guard raised in the
     * re-execution accepts; the order axiom is then not applied to that message, and the process gets a later one, and
     * fails, in an execution that the program does not have. O2 and O11 below hold under the premise only. {@link
     * #checkGuards} finds some violations only: passing it does not establish purity or stable captures.
     *
     * <p><b>O2: the status of a process is a function of the graph.</b> By induction on the steps of the engine, for a
     * fixed inventory. At a settled state each process has raised exactly the events the graph has of it, with the
     * answers in the graph: replayed events were compared with it ({@link #replay}), free ones were appended when they
     * were processed. A process is a function of its answers (A-det), so its next request, or its end, is a function
     * of its events in the graph. Whether a request is enabled is computed from the graph alone, by the
     * premise on guards ({@link #receive}).
     * Whether a held process is cut is a function of the prefix {@code [e]} of its last event and the declarations in
     * it, which are the graph's.
     * The selection takes the least id not cut and reads neither positions nor answers nor the order of raising.
     *
     * <p><b>O7.3: no event of a guide has a cutoff as {@code po}-predecessor.</b> A free event is appended only after
     * the test of all held processes, to one that is not cut, so the event before it is no cutoff in the graph
     * then. A queued graph keeps, for each of its events with a {@code po}-successor, the prefix and the declarations:
     * the kept set of a revisit is porf-closed, and the revisited receive, whose source changes, has no successor. The
     * inventory is fixed. So the answer stays. The last event of a guide may be a cutoff; its process is then cut again
     * after the replay, since the test is made anew in every iteration.
     *
     * <p><b>O11: every published graph is an execution of the program up to the identity of messages</b>, with raw
     * answers of this iteration for its events up to the replay positions. By induction on the steps of the engine:
     * <ul>
     *   <li><em>Root.</em> The empty graph.
     *   <li><em>Free extension.</em> The event is the held request of its process, so its next action (O2). A send and
     *       a choice need no source, and the index is below the bound. A receive reads an unread send to it, of its
     *       model, whose raw message its guard accepts, the first such one of its sender under p2p ({@code
     *       deliverable}); ⊥ is given to a non-blocking receive only.
     *   <li><em>Alternative that is pushed.</em> The same event on a copy of the graph before it, with another index or
     *       another source of the same list.
     *   <li><em>Restriction and revisit.</em> The kept set is porf-closed, so each kept event is still the next action
     *       of its process after the kept ones before it. The revisited receive is the last event of its process there,
     *       and its guard accepted the raw message of the new send. That the order of the model holds is not known, and
     *       is asked at the pop.
     *   <li><em>Popped graph.</em> It becomes the live graph only if {@code MpConsistency.check} finds no violation;
     *       that covers sources, guards, readers and the order of the model.
     *   <li><em>Reconstruction, also partial.</em> A replayed event counts in {@code pos} only after its label was
     *       compared, its source was raised in this iteration, its guard accepted the raw message, and its answer was
     *       prepared from the graph. So at every moment the first {@code pos(q)} events of each {@code q} are those it
     *       raised, and their set is porf-closed.
     * </ul>
     * What was compared, evaluated and answered is recorded as {@link Evidence}, which {@link #confirmFailure} reads.
     *
     * <p><b>The declaration check</b> (DESIGN-A 4.6). If {@link RunControl#bound} is positive this is the engine of the
     * bounded next-action consistency check. Three things differ, and nothing else: no cutoff test is made, and a held
     * process with as many events as the bound is not resumed ({@link #holdAtBound}); each segment that completes after
     * the guide of its process is compared with the {@link SegmentTable} ({@link #compare}); and a confirmed failure
     * ends its process only ({@link #failed}). The debug checks on prefix keys and cutoffs are then left out, and the
     * key mode is not used. A segment inside a guide was compared in the execution that raised the event after it.
     */
    @JmcIgnoreInstrumentation
    private final class CutoffMode {

        /** Where a process stands. A process without an entry was not created in this iteration. */
        private enum Standing { CREATED, WAITING, RUNNING, HELD, ENDED }

        /** An answer that is ready for a held process; {@code value} is {@code null} for a send. */
        private record Answer(SchedulingChoiceValue value) {}

        /**
         * What was established when an event was produced or matched in this iteration: its label was compared or is
         * the request itself; the guard of a receive with a source accepted the raw message; and the answer prepared.
         *
         * @param iteration the iteration, so that nothing counts from an earlier one
         * @param node the event as stored in the live graph, by identity
         * @param source the send read; {@code null} for none
         * @param message for a send, the raw message of this iteration; else {@code null}
         * @param answer the answer object; {@code null} for a send
         */
        private record Evidence(int iteration, Graph.Node node, EventKey source, MpMessage message,
                                SchedulingChoiceValue answer) {}

        private final RunControl control;
        /** The key of the cutoff test. */
        private final KeyMode mode;
        /** The tables of a declaration check; {@code null} in a cutoff run. */
        private final SegmentTable table;
        /** In a declaration check, the last declaration of a failed segment until {@link #failed} takes it. */
        private final Map<Long, Declaration> confirmed = new HashMap<>();
        /** The authenticated failed processes of this iteration; in a declaration check only. */
        private final Set<Long> failed = new HashSet<>();
        /**
         * Held by every callback. The process threads, the scheduler and the check thread take turns anyway; the lock
         * makes that independent of the runtime, as at the start of the processes.
         */
        private final Object lock = new Object();
        /** The number of iterations begun. */
        private int number;
        private final TreeMap<Long, Standing> standing = new TreeMap<>();
        /** The free requests raised and not processed, by process; a failed assume stays here. */
        private final TreeMap<Long, JmcRuntimeEvent> requests = new TreeMap<>();
        /** The processes at a guided receive whose source was not raised yet, with the guard they raised. */
        private final Map<Long, Predicate<MpMessage>> waiting = new TreeMap<>();
        private final Map<Long, Answer> ready = new HashMap<>();
        /** The guards raised in this iteration by replayed receives with a source; the graph has the earlier ones. */
        private final Map<EventKey, Predicate<MpMessage>> raised = new HashMap<>();
        private final Map<EventKey, Evidence> evidence = new HashMap<>();
        /** The processes cut in this iteration; they stay held. */
        private final Set<Long> cut = new TreeSet<>();
        /** The events for which the cutoff test was made in this iteration. */
        private final Set<EventKey> tested = new HashSet<>();
        /** The end of this iteration was asked for. */
        private boolean over;
        /** An iteration has begun and was not reset yet. */
        private boolean begun;
        /** Whether the end graphs are kept; only for tests, since their number is that of the executions. */
        private boolean keepGraphs;
        /** The distinct end graphs, by hash code, so that storing one runs no code of the program. */
        private final Map<Integer, List<GraphCanon>> completeEnds = new HashMap<>();
        private final Map<Integer, List<GraphCanon>> blockedEnds = new HashMap<>();
        private final Map<Integer, List<GraphCanon>> cutEnds = new HashMap<>();
        /** Debug check of O6.2: the contents of each queued graph at its push. */
        private final Map<Item, List<Object>> pushed = new IdentityHashMap<>();
        /** Debug check of O6.6: the end graphs of all iterations so far, by hash code. */
        private final Map<Integer, List<List<List<Object>>>> finished = new HashMap<>();

        CutoffMode(RunControl control, KeyMode mode) {
            this.control = Objects.requireNonNull(control, "control");
            this.mode = Objects.requireNonNull(mode, "mode");
            this.table = control.bound() > 0 ? new SegmentTable() : null;
        }

        void keepGraphs(boolean keep) {
            synchronized (lock) {
                if (number > 0) {
                    throw new IllegalStateException("the run has begun");
                }
                keepGraphs = keep;
            }
        }

        // ------------------------------------------------------------ program code (4.8 (9))

        /** Whether a guard accepts a raw message. */
        private boolean accepts(Predicate<MpMessage> guard, MpMessage message) {
            boolean accepted = control.holds(guard, message);
            stopIfLatched();
            return accepted;
        }

        /** The value of a computation that runs code of the program and changes nothing. */
        private <T> T evaluated(Supplier<T> computation) {
            T value = control.evaluate(computation, null);
            stopIfLatched();
            return value;
        }

        private void stopIfLatched() {
            if (control.latched()) {
                throw new Stopped();
            }
        }

        /** Latches a drift; the caller throws the result. */
        private Stopped drift(long process, String what) {
            control.drift(process, what);
            return new Stopped();
        }

        /** Latches a refusal; the caller throws the result. */
        private Stopped refusal(String what) {
            control.refuse(what);
            return new Stopped();
        }

        // ------------------------------------------------------------ iterations

        /**
         * Takes the next graph to explore (4.8 (5)). Open work is the stack and the item in progress, which {@link
         * RunControl} holds from {@code itemTaken}, called right after the pop and before anything is done with the
         * item, until the iteration is counted or the item is dropped (O6.5).
         *
         * <p>An item is dropped only for a violation that {@code MpConsistency.check} returned with nothing latched.
         * The check states the axioms of the model, which also hold of every prefix, so no execution extends the graph
         * (O6.4). An exception in the check, or a verdict seen after it, ends the callback instead. That a guard
         * rejects the source of its receive is no reason to drop: it accepted it before, so {@link #checkGuards}
         * reports it.
         */
        void initIteration() {
            synchronized (lock) {
                try {
                    clear();
                    number++;
                    if (number == 1) {
                        graph = new Graph();
                        begun = true;
                        return;
                    }
                    graph = nextGraph();
                    begun = true;
                    graph.tasks().forEach((t, nodes) -> guideLen.put(t, nodes.size()));
                } catch (Stopped s) {
                    // RunControl sees the verdict.
                }
            }
        }

        private Graph nextGraph() {
            while (true) {
                Item item = stack.pollFirst();
                if (item == null) {
                    HaltCheckerException end = control.exhausted();
                    exhausted = true;
                    throw end;
                }
                control.itemTaken(item);
                stopIfLatched();
                List<Object> contents = pushed.remove(item);
                if (contents != null && !contents.equals(graphOf(item).fingerprint())) {
                    throw new IllegalStateException("a queued graph was changed");
                }
                Graph g = apply(item);
                if (g.size() > control.maxEvents()) {
                    // An item adds one event only after the test of the budget, and a revisit adds none.
                    throw new IllegalStateException("a queued graph is larger than the event budget");
                }
                checkGuards(g);
                if (violation(g).isPresent()) {
                    control.itemDropped();
                    continue;
                }
                if (item instanceof Backward && lateStampedReads(g) >= 2) {
                    nestedRevisitsApplied++;
                }
                return g;
            }
        }

        /** The graph of an item. None is a {@link Branch}: a cutoff run refuses symbolic conditions. */
        private static Graph graphOf(Item item) {
            return item instanceof Forward f ? f.g() : item instanceof Nondet n ? n.g() : ((Backward) item).g();
        }

        /**
         * Tests every guard of a graph again on the message its receive reads. The guard accepted this message when
         * the source was chosen, so a rejection shows that it is no fixed function of the message: DRIFT, as the
         * process breaks A-det or (P).
         *
         * <p>Made in every run, before an iteration ends and before a popped graph is checked. It finds only guards
         * that changed their answer on their own source. A guard that now rejects another message, or accepts one it
         * rejected, or whose receive read ⊥, is not found; so (P) stays an assumption.
         */
        private void checkGuards(Graph g) {
            for (Graph.Node n : g.nodesByStamp()) {
                if (n.isRecv() && n.rf != null
                        && !accepts(n.guard, ((MpLabel.Send) g.node(n.rf).label).value())) {
                    throw changedGuard(n);
                }
            }
        }

        private Stopped changedGuard(Graph.Node receive) {
            return drift(receive.key.tid(), "a guard rejects the message that its receive read: its answer has"
                    + " changed");
        }

        /** {@link #checkGuards} for the live graph and for the guards that the replayed receives raised now. */
        private void checkLiveGuards() {
            checkGuards(graph);
            raised.forEach((e, guard) -> {
                Graph.Node n = graph.node(e);
                if (!accepts(guard, currentValue.get(n.rf))) {
                    throw changedGuard(n);
                }
            });
        }

        /** The axiom that a graph violates; its guards are tested by {@link #accepts}. */
        private Optional<MpConsistency.Violation> violation(Graph g) {
            ExecutionGraph eg = g.toExecutionGraph(guard -> m -> accepts(guard, m));
            return evaluated(() -> MpConsistency.check(eg));
        }

        /**
         * Queues an alternative. O6.2: its graph is not changed until it is popped. A {@code Backward} has a graph of
         * its own, made by {@code restrictTo}, which copies the nodes and the map of initial declarations. The {@code
         * Forward} and {@code Nondet} items of one step share the copy made before the step, which nothing changes:
         * {@code apply} copies it again. What copies share (labels, guards, clocks, declarations, keys) is immutable
         * or never written.
         */
        private void push(Item item) {
            stack.push(item);
            if (CHECK_CUTOFF) {
                pushed.put(item, graphOf(item).fingerprint());
            }
        }

        /**
         * Ends an iteration that ended normally, and clears it. Its graph is kept only if that was asked for ({@link
         * #keepGraphs}); no count and no verdict depends on it. The checker resets also after {@code initIteration} has
         * declared exhaustion; no iteration has run then, and nothing is done: no code of the program runs once the
         * work is declared finished (4.8 (5), (9)).
         */
        void resetIteration() {
            synchronized (lock) {
                if (!begun) {
                    return;
                }
                try {
                    if (CHECK_CUTOFF) {
                        checkNotRepeated();
                    }
                    if (keepGraphs) {
                        keepGraph();
                    }
                    iterations++;
                    clear();
                } catch (Stopped s) {
                    // RunControl sees the verdict and does not count the iteration.
                }
            }
        }

        /**
         * The debug check of O6.6: no two iterations, cut, blocked or complete, end with the same graph. Otherwise
         * the counts are wrong, though not the verdict: ENGINE. Graphs are equal if each process has the same events,
         * with the same messages by {@link ValueKey} (O-val, so also with the same roles), sources and choices. That is
         * finer than the {@link GraphCanon} of {@link #keepGraph}. {@code Block} events are for the reports only and
         * are left out.
         */
        private void checkNotRepeated() {
            List<List<Object>> end = new ArrayList<>();
            for (long task : graph.processes()) {
                List<Object> events = new ArrayList<>();
                for (Graph.Node n : graph.task(task)) {
                    if (n.label instanceof MpLabel.Send s) {
                        events.add(Arrays.asList(s.model(), s.dst().raw(), s.annotation(),
                                Objects.requireNonNull(n.messageKey(), "message key")));
                    } else if (n.label instanceof MpLabel.Recv) {
                        events.add(Arrays.asList(n.label, n.rf, n.bottom));
                    } else if (!(n.label instanceof MpLabel.Block)) {
                        events.add(n.label);
                    }
                }
                end.add(events);
            }
            int hash = evaluated(end::hashCode);
            List<List<List<Object>>> before = finished.getOrDefault(hash, List.of());
            boolean repeated = evaluated(() -> before.contains(end));
            if (repeated) {
                throw new IllegalStateException("two iterations ended with the same graph");
            }
            finished.computeIfAbsent(hash, h -> new ArrayList<>()).add(end);
        }

        private void keepGraph() {
            Map<Integer, List<GraphCanon>> ends = !cut.isEmpty() ? cutEnds
                    : graph.hasBlock() ? blockedEnds : completeEnds;
            GraphCanon canon = graph.toExecutionGraph().canon();
            int hash = evaluated(canon::hashCode);
            List<GraphCanon> candidates = ends.getOrDefault(hash, List.of());
            boolean known = evaluated(() -> candidates.contains(canon));
            if (!known) {
                ends.computeIfAbsent(hash, h -> new ArrayList<>()).add(canon);
            }
        }

        /** Clears the data of the iteration, not the worklist. */
        private void clear() {
            clearIteration();
            standing.clear();
            requests.clear();
            waiting.clear();
            ready.clear();
            raised.clear();
            evidence.clear();
            cut.clear();
            tested.clear();
            confirmed.clear();
            failed.clear();
            over = false;
            begun = false;
        }

        List<GraphCanon> ends(boolean blocked) {
            return kept(blocked ? blockedEnds : completeEnds);
        }

        List<GraphCanon> cutEnds() {
            return kept(cutEnds);
        }

        private List<GraphCanon> kept(Map<Integer, List<GraphCanon>> ends) {
            synchronized (lock) {
                if (!keepGraphs) {
                    throw new IllegalStateException("the end graphs are not kept");
                }
                List<GraphCanon> out = new ArrayList<>();
                ends.values().forEach(out::addAll);
                return out;
            }
        }

        // ------------------------------------------------------------ events

        /** Handles an event; {@link RunControl} has made its tests before, and calls this with nothing latched. */
        void updateEvent(JmcRuntimeEvent event) {
            synchronized (lock) {
                try {
                    handle(event);
                } catch (Stopped s) {
                    // RunControl sees the verdict at the next choice.
                }
            }
        }

        private void handle(JmcRuntimeEvent event) {
            if (event.getType() == JmcRuntimeEvent.Type.TASK_CREATED_EVENT) {
                Long created = event.getParam("createdTask");
                standing.put(created, Standing.CREATED);
                graph.addProcess(created);
                return;
            }
            long task = event.getTaskId();
            if (task == 1L) {
                return;
            }
            switch (event.getType()) {
                case START_EVENT -> moved(task, Standing.CREATED, Standing.WAITING);
                case MP_CHECKPOINT_EVENT -> {
                    DeclaredState declared = event.getParam("state");
                    ValueKey key = evaluated(() -> ValueKey.of(declared.state()));
                    segments.declared(task, Declaration.of(key));
                }
                case MP_SEND_EVENT, MP_RECV_REQUEST_EVENT, ND_EVENT -> request(task, event);
                case FINISH_EVENT -> finish(task);
                default -> {
                    // Reaches the engine in isolation runs only, which give no conclusive verdict.
                }
            }
        }

        private void moved(long task, Standing from, Standing to) {
            if (standing.get(task) != from) {
                throw new IllegalStateException("process " + task + " is " + standing.get(task) + ", not " + from);
            }
            standing.put(task, to);
        }

        /** A request ends the running segment, once; it is then answered from the guide, or held (4.1). */
        private void request(long task, JmcRuntimeEvent event) {
            moved(task, Standing.RUNNING, Standing.HELD);
            if (event.getType() == JmcRuntimeEvent.Type.MP_SEND_EVENT) {
                checkNames(event);
            }
            if (table != null) {
                control.segmentCompleted(task);
            }
            Declaration declared = segments.running(task);
            completeSegment(task);
            if (replaying(task)) {
                replay(task, event);
            } else {
                if (table != null) {
                    compare(task, declared, endOf(event));
                }
                requests.put(task, event);
            }
        }

        /** The normal end of a process: it must have used up its guide (4.8 (8)); its last segment is complete. */
        private void finish(long task) {
            moved(task, Standing.RUNNING, Standing.ENDED);
            if (table != null) {
                control.segmentCompleted(task);
            }
            if (pos.getOrDefault(task, 0) != graph.task(task).size()) {
                throw drift(task, "a process ended where it raised an event before");
            }
            Declaration declared = segments.running(task);
            completeSegment(task);
            if (table != null) {
                compare(task, declared, DeclarationCheck.End.finished());
            }
        }

        // ------------------------------------------------------------ declaration check (4.6)

        /**
         * A failure that {@link #confirmFailure} has just confirmed, in a declaration check: from now on the process
         * is an authenticated failed one, and its segment makes an entry with the declaration it made. In the graph
         * the declaration stays unknown (2.2). The process has no later event, so no raw key reads it.
         */
        void failed(long process) {
            synchronized (lock) {
                try {
                    stopIfLatched();
                    Declaration declared = confirmed.remove(process);
                    if (declared == null) {
                        throw new IllegalStateException("a failure of process " + process + " was not confirmed");
                    }
                    failed.add(process);
                    compare(process, declared, DeclarationCheck.End.failed());
                } catch (Stopped s) {
                    // RunControl sees the verdict at the next choice.
                }
            }
        }

        /** The end of a segment that ends at a request. */
        private DeclarationCheck.End endOf(JmcRuntimeEvent event) {
            if (Boolean.TRUE.equals(optParam(event, "assume"))) {
                return DeclarationCheck.End.assumeFalse();
            }
            return switch (event.getType()) {
                case MP_SEND_EVENT -> {
                    MpMessage value = event.getParam("value");
                    ValueKey key = evaluated(() -> ValueKey.of(value));
                    yield DeclarationCheck.End.send(event.getParam("model"), event.<Tid>getParam("dst").raw(), key);
                }
                case ND_EVENT -> DeclarationCheck.End.choice(event.<Integer>getParam("optionCount"));
                default -> DeclarationCheck.End.receive(event.getParam("model"),
                        Boolean.TRUE.equals(optParam(event, "blocking")));
            };
        }

        /**
         * Completes and compares the segment after all events that the graph has of a process, and stores it if it is
         * new. A difference ends the check. The tables change only after the test of the verdict (4.8 (9)).
         */
        private void compare(long task, Declaration declared, DeclarationCheck.End end) {
            if (pos.getOrDefault(task, 0) != graph.task(task).size()) {
                throw new IllegalStateException("process " + task + " has events left in its guide");
            }
            SegmentTable.Segment segment = new SegmentTable.Segment(task, control.role(task),
                    PrefixKey.rawKey(graph, task), PrefixKey.answers(graph, task, 0), declared, end,
                    () -> trace(task, declared, end));
            SegmentTable.Comparison comparison = evaluated(() -> table.compare(segment));
            control.segmentCompared();
            if (comparison.inconsistency() != null) {
                control.inconsistentSegments(comparison.inconsistency());
                throw new Stopped();
            }
            table.install(segment, comparison);
            control.tables(table.keys(), table.declarations());
        }

        /** The trace of a process for a report, with the segment after it. */
        private DeclarationCheck.Trace trace(long task, Declaration declared, DeclarationCheck.End end) {
            FailureRecord.Segment last = FailureRecord.Segment.of(declared);
            List<Graph.Node> nodes = graph.task(task);
            List<FailureRecord.Event> events = new ArrayList<>();
            List<ValueKey> messages = new ArrayList<>();
            for (Graph.Node n : nodes) {
                messages.add(n.label instanceof MpLabel.Send ? n.messageKey()
                        : n.rf != null ? graph.node(n.rf).messageKey() : null);
                events.add(new FailureRecord.Event(n.key, n.label, n.rf, n.bottom,
                        events.size() == nodes.size() - 1 ? last : FailureRecord.Segment.of(n.after)));
            }
            return new DeclarationCheck.Trace(number, nodes.isEmpty() ? last
                    : FailureRecord.Segment.of(graph.initial(task)), events, messages, last, end);
        }

        /** Holds each process that has as many events as the bound, whatever it requests. */
        private void holdAtBound() {
            for (long task : requests.keySet()) {
                int events = graph.task(task).size();
                if (events > control.bound()) {
                    throw new IllegalStateException("process " + task + " has more events than the bound");
                }
                if (events == control.bound()) {
                    cut.add(task);
                }
            }
        }

        /**
         * Completes the running segment of a process: compares its result with the one the graph knows, or stores it
         * if the graph knows none. A known result is never overwritten (O7.1, O8).
         */
        private void completeSegment(long task) {
            int produced = pos.getOrDefault(task, 0);
            EventKey last = produced == 0 ? null : new EventKey(task, produced - 1);
            Declaration result = segments.running(task);
            Declaration known = graph.declaration(task, last);
            if (known == Declaration.UNKNOWN) {
                segments.end(task);
                graph.installDeclaration(task, last, result);
                return;
            }
            boolean same = evaluated(() -> known.equals(result));
            if (!same) {
                throw drift(task, "a process declared another state than before");
            }
            segments.end(task);
        }

        /**
         * Refuses a send that names a task which is no process of this run: as the destination, or by a {@code Tid}
         * inside the message, where main may be named too. So a {@code Tid} that stands for "nobody" is refused.
         *
         * <p><em>Boundary of the search.</em> It goes into what {@link ValueKey} takes apart: record components,
         * collections, maps and their entries, optionals and arrays. A {@code Tid} in a field of any other class is not
         * found. This loses no soundness: such an object stays the program's own, {@code ValueKey} compares it by its
         * {@code equals} (O-val), and a {@code Tid} matters to the search only as the destination of a send, where it
         * is tested.
         */
        private void checkNames(JmcRuntimeEvent send) {
            Tid dst = send.getParam("dst");
            MpMessage value = send.getParam("value");
            if (!standing.containsKey(dst.raw())) {
                throw refusal("a send to a task that is no process");
            }
            boolean named = evaluated(() -> namesProcesses(value));
            if (!named) {
                throw refusal("a message names a task that does not exist");
            }
        }

        /** Whether every {@code Tid} found in a value names main or a process; runs code of the program. */
        private boolean namesProcesses(Object v) {
            if (v instanceof Tid t) {
                return t.raw() == 1L || standing.containsKey(t.raw());
            }
            if (v instanceof Record r) {
                for (RecordComponent c : r.getClass().getRecordComponents()) {
                    try {
                        Field field = r.getClass().getDeclaredField(c.getName());
                        field.setAccessible(true);
                        if (!namesProcesses(field.get(r))) {
                            return false;
                        }
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalArgumentException("cannot read a component of " + r.getClass().getName(), e);
                    }
                }
                return true;
            }
            if (v instanceof Collection<?> c) {
                for (Object x : c) {
                    if (!namesProcesses(x)) {
                        return false;
                    }
                }
                return true;
            }
            if (v instanceof Map<?, ?> m) {
                return namesProcesses(m.entrySet());
            }
            if (v instanceof Map.Entry<?, ?> e) {
                return namesProcesses(e.getKey()) && namesProcesses(e.getValue());
            }
            if (v instanceof Optional<?> o) {
                return o.isEmpty() || namesProcesses(o.get());
            }
            if (v instanceof Object[] a) {
                return namesProcesses(Arrays.asList(a));
            }
            return true;
        }

        // ------------------------------------------------------------ replay

        /**
         * Matches a request with the next event of its process in the guide.
         *
         * <p>O7.1, by induction on the guide in an order that extends porf: a request is matched only if it has the
         * label of the guide's event; its answer is made from the source that the graph has, once that send was raised
         * in this iteration; and the segment before it was compared or completed ({@link #completeSegment}). So a
         * settled state after the guide has the events, order, answers and sources of the popped graph, which replay
         * does not change apart from completing unknown declarations. O7.2: every other way out is a drift here, in
         * {@link #finish}, {@link #checkSettled}, {@link #checkGuards} or {@link #confirmFailure}, a refusal, a
         * failure, or a limit.
         *
         * <p><em>Limit of O7.2.</em> A change is found inside the guide: an event left out, or replaced, or one added
         * before a guided one. After its guide a process is free: the graph is a prefix and does not say that a process
         * had ended there, so an event added then is a free extension and no drift. Such a program breaks A-det, on
         * which both verdicts rest.
         */
        private void replay(long task, JmcRuntimeEvent event) {
            Graph.Node n = guideNode(task);
            if (Boolean.TRUE.equals(optParam(event, "assume"))) {
                throw drift(task, "a failed assume in place of an earlier event");
            }
            switch (event.getType()) {
                case MP_SEND_EVENT -> replaySend(task, n, event);
                case ND_EVENT -> {
                    int options = event.<Integer>getParam("optionCount");
                    if (!(n.label instanceof MpLabel.Nondet nd) || nd.optionCount() != options) {
                        throw drift(task, "a choice in place of another event");
                    }
                    answer(task, n, null, new PrimitiveValue(nd.chosen()));
                }
                default -> {
                    boolean blocking = Boolean.TRUE.equals(optParam(event, "blocking"));
                    if (!(n.label instanceof MpLabel.Recv r) || r.model() != event.getParam("model")
                            || r.blocking() != blocking || r.annotation() != annotationOf(event)) {
                        throw drift(task, "a receive in place of another event");
                    }
                    if (n.rf != null) {
                        waiting.put(task, event.getParam("guard"));
                        if (currentValue.containsKey(n.rf)) {
                            deliver(task);
                        }
                    } else if (n.bottom && !blocking) {
                        answer(task, n, null, MpDeliveryValue.bottom());
                    } else {
                        throw new IllegalStateException("the guide has no possible answer for " + n.key);
                    }
                }
            }
        }

        /** Messages are compared by {@link ValueKey}, which also sees roles; the graph keeps the message it has. */
        private void replaySend(long task, Graph.Node n, JmcRuntimeEvent event) {
            Tid dst = event.getParam("dst");
            MpMessage value = event.getParam("value");
            if (!(n.label instanceof MpLabel.Send s) || s.model() != event.getParam("model")
                    || s.dst().raw() != dst.raw() || s.annotation() != annotationOf(event)) {
                throw drift(task, "a send in place of another event");
            }
            ValueKey before = Objects.requireNonNull(n.messageKey(), "message key");
            boolean same = evaluated(() -> before.equals(ValueKey.of(value)));
            if (!same) {
                throw drift(task, "a send of another message than before");
            }
            answer(task, n, value, null);
            EventKey reader = graph.readerOf(n.key);
            if (reader != null && waiting.containsKey(reader.tid()) && guideNode(reader.tid()).key.equals(reader)) {
                deliver(reader.tid());
            }
        }

        /** Answers a waiting guided receive, whose source was raised; the guard raised now is tested. */
        private void deliver(long task) {
            Graph.Node n = guideNode(task);
            if (!accepts(waiting.get(task), currentValue.get(n.rf))) {
                throw drift(task, "a receive whose guard rejects the message it accepted before");
            }
            if (((MpLabel.Recv) n.label).model() == CommunicationModel.P2P) {
                checkOvertaken(task, n);
            }
            raised.put(n.key, waiting.remove(task));
            answer(task, n, null, delivery(n.rf));
        }

        /**
         * Tests, under p2p, the guard that a guided receive raised now on each earlier message of the same sender to
         * this process that no receive before it has read (DESIGN-A 10.3, commit 6, item 1). It must reject each: the
         * popped graph was found consistent, so the stored guard did. The sends are {@code po}-before the source, so
         * they were raised in this iteration.
         */
        private void checkOvertaken(long task, Graph.Node n) {
            for (Graph.Node s : graph.task(n.rf.tid()).subList(0, (int) n.rf.idx())) {
                if (!(s.label instanceof MpLabel.Send m) || m.dst().raw() != task) {
                    continue;
                }
                EventKey reader = graph.readerOf(s.key);
                if (reader != null && reader.tid() == task && reader.idx() < n.key.idx()) {
                    continue;
                }
                if (accepts(waiting.get(task), currentValue.get(s.key))) {
                    throw drift(task, "a guard accepts an earlier message of the sender that it rejected before");
                }
            }
        }

        /** Counts a matched event of the guide as produced and prepares its answer. */
        private void answer(long task, Graph.Node n, MpMessage message, SchedulingChoiceValue value) {
            produced(task, n, message, value);
            ready.put(task, new Answer(value));
        }

        /** Records an event as produced in this iteration, with what is known of it (O11). */
        private void produced(long task, Graph.Node n, MpMessage message, SchedulingChoiceValue value) {
            if (message != null) {
                currentValue.put(n.key, message);
            }
            evidence.put(n.key, new Evidence(number, n, n.rf, message, value));
            advance(task);
        }

        /** The answer that delivers a send's raw message of this iteration; ids need no translation. */
        private MpDeliveryValue delivery(EventKey send) {
            return MpDeliveryValue.of(Tid.of(send.tid()), graph.sendIndexOf(send), currentValue.get(send));
        }

        // ------------------------------------------------------------ choices

        /** The next choice (4.8 (2)): never {@code null}, a fault, or a choice that resumes main. */
        SchedulingChoice<?> nextTask() {
            synchronized (lock) {
                try {
                    return choose();
                } catch (Stopped s) {
                    return SchedulingChoice.blockTask(1L);
                }
            }
        }

        /**
         * First resumes, least id first, the processes that wait at their start or have a guided answer. If there is
         * none, every process must be settled; then the cutoff test is made ({@link #cutProcesses}), and the least
         * process that is not cut and whose request is enabled in the graph extends it (4.1). A process at a failed
         * assume is never resumed, one at a receive without a message only later, if a send enables it. If nothing is
         * enabled the iteration ends. The processes cut are then named to {@link RunControl#cut}, and the graph gets no
         * {@code Block} events if there are any (4.8 (12)).
         */
        private SchedulingChoice<?> choose() {
            if (over) {
                return SchedulingChoice.blockTask(1L);
            }
            for (Map.Entry<Long, Standing> e : standing.entrySet()) {
                // A running process yields without a request in isolation runs only.
                if (e.getValue() == Standing.WAITING || e.getValue() == Standing.RUNNING) {
                    return resume(e.getKey(), new Answer(null));
                }
                Answer a = ready.remove(e.getKey());
                if (a != null) {
                    return resume(e.getKey(), a);
                }
            }
            checkSettled();
            if (CHECK_CUTOFF) {
                checkState();
            }
            if (table == null) {
                cutProcesses();
            } else {
                holdAtBound();
            }
            for (long task : List.copyOf(requests.keySet())) {
                if (cut.contains(task)) {
                    continue;
                }
                JmcRuntimeEvent event = requests.get(task);
                Answer a = switch (event.getType()) {
                    case MP_SEND_EVENT -> send(task, event);
                    case ND_EVENT -> choice(task, event);
                    default -> Boolean.TRUE.equals(optParam(event, "assume")) ? null : receive(task, event);
                };
                if (a != null) {
                    return resume(task, a);
                }
            }
            checkLiveGuards();
            control.cut(cut);
            stopIfLatched();
            if (cut.isEmpty()) {
                // For the reports only, as the other modes do; no process is unwound.
                for (long task : requests.descendingKeySet()) {
                    graph.append(task, new MpLabel.Block(), null);
                }
            }
            over = true;
            return SchedulingChoice.blockTask(1L);
        }

        /**
         * The cutoff test (DESIGN-A 4.1, step 2; 4.8 (9)), in every run: made at a settled state, once per iteration
         * for the last event of each held process, also after a replay. A process that ended or has no event is not
         * tested. Keys are stored only after the test of the verdict; an inconsistent declaration ends the run, and
         * then no key of that test is stored.
         */
        private void cutProcesses() {
            for (long task : requests.keySet()) {
                List<Graph.Node> events = graph.task(task);
                if (events.isEmpty()) {
                    continue;
                }
                Graph.Node last = events.get(events.size() - 1);
                if (tested.contains(last.key)) {
                    continue;
                }
                PrefixKey.validate(graph, last);
                PrefixKey.install(evaluated(() -> PrefixKey.messageKeys(graph, Graph.cutOf(last))));
                PrefixKey.CutoffTest test = cutoffTest(last);
                test.install();
                tested.add(last.key);
                if (test.cutoff()) {
                    cut.add(task);
                }
            }
        }

        /** The cutoff test of an event whose message keys are installed; stores nothing. */
        private PrefixKey.CutoffTest cutoffTest(Graph.Node e) {
            PrefixKey.CutoffTest test = evaluated(() -> PrefixKey.test(graph, e, mode));
            if (test.inconsistent() != null) {
                control.inconsistentDeclaration(e.key.tid());
                throw new Stopped();
            }
            return test;
        }

        /**
         * Tests the event budget before an enabled request of a process that is not cut adds an event (4.8 (13)). An
         * execution that ends with exactly as many events as allowed is accepted.
         */
        private void checkBudget(long task) {
            if (graph.size() >= control.maxEvents()) {
                control.budgetPassed(task);
                throw new Stopped();
            }
        }

        private SchedulingChoice<?> resume(long task, Answer a) {
            standing.put(task, Standing.RUNNING);
            if (table != null) {
                control.segmentChosen(task, pos.getOrDefault(task, 0));
            }
            return a.value() != null ? SchedulingChoice.task(task, a.value()) : SchedulingChoice.task(task);
        }

        /**
         * Checks that the state is settled (4.1, step 1): every guide is used up, every process has ended or is held at
         * a free request, and the segments that ended last, or the initial ones, have a result.
         */
        private void checkSettled() {
            for (Map.Entry<Long, Standing> e : standing.entrySet()) {
                long task = e.getKey();
                if (waiting.containsKey(task)) {
                    throw drift(task, "a receive waits for a message that was not sent again");
                }
                if (replaying(task)) {
                    throw drift(task, "a process did not raise all its earlier events");
                }
                if (e.getValue() != Standing.ENDED
                        && !(e.getValue() == Standing.HELD && requests.containsKey(task))) {
                    throw new IllegalStateException("process " + task + " is not settled: " + e.getValue());
                }
                List<Graph.Node> events = graph.task(task);
                // Only the last segment of a failed process has no result in the graph (2.2; 4.6, step 5).
                boolean initialMissing = graph.initial(task) == Declaration.UNKNOWN
                        && !(events.isEmpty() && failed.contains(task));
                if (initialMissing || !events.isEmpty() && !failed.contains(task)
                        && events.get(events.size() - 1).after == Declaration.UNKNOWN) {
                    throw new IllegalStateException("a segment of process " + task + " has no result");
                }
            }
        }

        /**
         * Appends a held send, and queues the revisits it allows. O6.1: a send has no alternative of its own; its
         * revisits are those of lines 10 to 13, computed by the method the other modes use, over all receives of the
         * graph. They are collected first, since the guards tested on the way may latch.
         */
        private Answer send(long task, JmcRuntimeEvent event) {
            checkBudget(task);
            MpMessage value = event.getParam("value");
            ValueKey key = evaluated(() -> ValueKey.of(value));
            requests.remove(task);
            Graph.Node s = graph.append(task,
                    new MpLabel.Send(event.getParam("model"), event.getParam("dst"), value, annotationOf(event)), null);
            s.installMessageKey(key);
            produced(task, s, value, null);
            List<Backward> revisits = new ArrayList<>();
            backwardRevisits(s, revisits::add);
            revisits.forEach(this::push);
            return new Answer(null);
        }

        /** Appends a held choice with index 0. O6.1: every other index below the bound is queued. */
        private Answer choice(long task, JmcRuntimeEvent event) {
            checkBudget(task);
            int options = event.<Integer>getParam("optionCount");
            requests.remove(task);
            Graph before = graph.copy();
            Graph.Node n = graph.append(task, new MpLabel.Nondet(options, 0), null);
            PrimitiveValue value = new PrimitiveValue(0);
            produced(task, n, null, value);
            for (int v = options - 1; v >= 1; v--) {
                push(new Nondet(before, task, options, v, Set.of()));
            }
            return new Answer(value);
        }

        /**
         * Appends a held receive if it is enabled: a non-blocking one always, a blocking one iff a message can be
         * delivered now. O6.1: {@code deliverable} gives all sends it may read. A non-blocking receive takes ⊥ and all
         * of them are queued; a blocking one takes the least and the others are queued.
         *
         * @return the answer, or {@code null} if the receive is not enabled; then nothing has changed
         */
        private Answer receive(long task, JmcRuntimeEvent event) {
            CommunicationModel model = event.getParam("model");
            Predicate<MpMessage> guard = event.getParam("guard");
            boolean blocking = Boolean.TRUE.equals(optParam(event, "blocking"));
            List<EventKey> sources = deliverable(graph, task, model, m -> accepts(guard, m), null);
            if (blocking && sources.isEmpty()) {
                return null;
            }
            checkBudget(task);
            requests.remove(task);
            MpLabel.Recv label = new MpLabel.Recv(model, blocking, annotationOf(event));
            Graph before = graph.copy();
            Graph.Node r = graph.append(task, label, guard);
            MpDeliveryValue value;
            if (blocking) {
                graph.setRf(r.key, sources.get(0));
                value = delivery(sources.get(0));
            } else {
                graph.setBottom(r.key);
                value = MpDeliveryValue.bottom();
            }
            produced(task, r, null, value);
            for (int i = sources.size() - 1; i >= (blocking ? 1 : 0); i--) {
                push(new Forward(before, task, label, guard, sources.get(i), Set.of()));
            }
            return new Answer(value);
        }

        // ------------------------------------------------------------ failures (4.8 (8))

        /**
         * Tests that a failed process has raised exactly its events of the graph, with no answer or request left (H),
         * and that every event of its causal prefix was raised in this iteration and has valid evidence. A process
         * without events has the empty prefix. If all holds, the prefix is handed over for the failure record (e).
         * Runs no code of the program, also not with the debug checks on. In a declaration check the declaration of the
         * failed segment is handed on to {@link #failed}.
         */
        boolean confirmFailure(long process) {
            synchronized (lock) {
                List<Graph.Node> own = graph.task(process);
                int produced = pos.getOrDefault(process, 0);
                if (replaying(process) || produced != own.size() || ready.containsKey(process)
                        || waiting.containsKey(process) || requests.containsKey(process)) {
                    return false;
                }
                int[] prefix = produced == 0 ? new int[0] : Graph.cutOf(own.get(produced - 1));
                if (produced > 0) {
                    for (Map.Entry<Long, List<Graph.Node>> t : graph.tasks().entrySet()) {
                        int events = graph.eventsIn(prefix, t.getKey());
                        if (events > pos.getOrDefault(t.getKey(), 0)) {
                            return false;
                        }
                        for (Graph.Node n : t.getValue().subList(0, events)) {
                            if (!isEvident(n)) {
                                return false;
                            }
                        }
                    }
                }
                control.failurePrefix(failurePrefix(process, prefix));
                if (table != null) {
                    confirmed.put(process, segments.running(process));
                }
                segments.fail(process);
                standing.put(process, Standing.ENDED);
                return true;
            }
        }

        /**
         * The engine's part of the failure record (4.5; 4.8 (8) (e)): for every process its events in the given
         * prefix, which were all raised in this iteration.
         */
        private FailureRecord.Prefix failurePrefix(long process, int[] prefix) {
            Map<Long, FailureRecord.Trace> traces = new TreeMap<>();
            standing.forEach((task, stands) -> {
                int events = graph.eventsIn(prefix, task);
                List<FailureRecord.Event> recorded = new ArrayList<>();
                for (Graph.Node n : graph.task(task).subList(0, events)) {
                    recorded.add(new FailureRecord.Event(n.key, n.label, n.rf, n.bottom,
                            segment(task, recorded.size() + 1, n.after)));
                }
                FailureRecord.Status status = task == process ? FailureRecord.Status.FAILING
                        : stands == Standing.ENDED && events == graph.task(task).size() ? FailureRecord.Status.ENDED
                        : FailureRecord.Status.OPEN;
                traces.put(task, new FailureRecord.Trace(status, segment(task, 0, graph.initial(task)), recorded));
            });
            return new FailureRecord.Prefix(mode, graph.eventsIn(prefix, process), traces);
        }

        /**
         * The result of the segment after the first {@code index} events of a process, if the segment was completed in
         * this iteration. If not, it is unknown for the record, also if the guide has a result from before.
         */
        private FailureRecord.Segment segment(long task, int index, Declaration result) {
            int produced = pos.getOrDefault(task, 0);
            boolean completed = index < produced || index == produced && (standing.get(task) == Standing.ENDED
                    || waiting.containsKey(task) || requests.containsKey(task));
            return completed ? FailureRecord.Segment.of(result) : FailureRecord.Segment.UNKNOWN;
        }

        /** Whether the evidence of an event is of this iteration and fits the event, its source and its answer. */
        private boolean isEvident(Graph.Node n) {
            Evidence v = evidence.get(n.key);
            if (v == null || v.iteration() != number || v.node() != n || !Objects.equals(v.source(), n.rf)) {
                return false;
            }
            if (n.label instanceof MpLabel.Send) {
                return v.message() != null && v.message() == currentValue.get(n.key);
            }
            if (n.label instanceof MpLabel.Nondet nd) {
                return v.answer() instanceof PrimitiveValue p && p.asInteger() == nd.chosen()
                        && nd.chosen() < nd.optionCount();
            }
            if (!(n.label instanceof MpLabel.Recv r) || !(v.answer() instanceof MpDeliveryValue d)) {
                return false;
            }
            if (n.rf == null) {
                return n.bottom && !r.blocking() && d.isBottom();
            }
            return !n.bottom && !d.isBottom() && d.src().raw() == n.rf.tid()
                    && d.sendIndex() == graph.sendIndexOf(n.rf) && d.value() == currentValue.get(n.rf);
        }

        // ------------------------------------------------------------ debug checks

        /**
         * The debug checks of DESIGN-A 7 at a settled state (O7.1, O8, O11): every event was produced in this
         * iteration and has valid evidence; guards accept the raw messages again; the graph is consistent; the stored
         * prefix keys are those computed anew; and no event with a {@code po}-successor is a cutoff (O7.3). At the
         * first settled state of an iteration this covers the guide. No key made for the last check is stored.
         */
        private void checkState() {
            for (Graph.Node n : graph.nodesByStamp()) {
                if (n.key.idx() >= pos.getOrDefault(n.key.tid(), 0) || !isEvident(n)) {
                    throw new IllegalStateException("no evidence for " + n.key);
                }
            }
            checkLiveGuards();
            if (violation(graph).isPresent()) {
                throw new IllegalStateException("the graph is inconsistent");
            }
            if (table != null) {
                // No prefix key is used, a failed segment has none, and any event may have a successor.
                return;
            }
            for (Graph.Node n : graph.nodesByStamp()) {
                PrefixKey.validate(graph, n);
                PrefixKey.install(evaluated(() -> PrefixKey.messageKeys(graph, Graph.cutOf(n))));
                boolean right = evaluated(() -> PrefixKey.keptIsRight(graph, n));
                if (!right) {
                    throw new IllegalStateException("the key kept at " + n.key + " is not its key");
                }
            }
            for (List<Graph.Node> events : graph.tasks().values()) {
                for (Graph.Node n : events.subList(0, events.size() - 1)) {
                    if (cutoffTest(n).cutoff()) {
                        throw new IllegalStateException("the cutoff " + n.key + " has a successor");
                    }
                }
            }
        }
    }

    /** Ends a callback of the cutoff mode after a verdict was seen; never leaves the engine. */
    private static final class Stopped extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stopped() {
            super(null, null, false, false);
        }
    }

    @Override
    public boolean confirmFailure(long process) {
        if (cutoff == null) {
            throw new IllegalStateException("not in the cutoff mode");
        }
        return cutoff.confirmFailure(process);
    }

    @Override
    public void failed(long process) {
        if (cutoff == null || cutoff.table == null) {
            throw new IllegalStateException("not in a declaration check");
        }
        cutoff.failed(process);
    }

    /**
     * The canonical forms of the distinct end graphs of a cutoff run, for tests. They compare messages by the program's
     * {@code equals}, as in the other modes, not by {@link ValueKey}: graphs that differ in the role of a {@code Tid}
     * only count once here, so there can be fewer than iterations. No verdict uses them, and {@link RunControl} counts
     * iterations. An iteration with a process cut is in neither ({@link #cutEndGraphs}).
     *
     * @param blocked whether to give the blocked ones, with their {@code Block} events, or the complete ones
     * @throws IllegalStateException if they are not kept ({@link #setKeepGraphs})
     */
    List<GraphCanon> endGraphs(boolean blocked) {
        if (cutoff == null) {
            throw new IllegalStateException("not in the cutoff mode");
        }
        return cutoff.ends(blocked);
    }

    /** As {@link #endGraphs}, for the iterations with a process cut; without {@code Block} events. */
    List<GraphCanon> cutEndGraphs() {
        if (cutoff == null) {
            throw new IllegalStateException("not in the cutoff mode");
        }
        return cutoff.cutEnds();
    }

    /**
     * Whether a cutoff run keeps its distinct end graphs (DESIGN-A 4.3). Off by default: their number grows with that
     * of the executions, and no count and no verdict depends on them. For tests, before the first iteration.
     *
     * @throws IllegalStateException if this is no engine of a cutoff run, or the run has begun
     */
    void setKeepGraphs(boolean keep) {
        if (cutoff == null) {
            throw new IllegalStateException("not in the cutoff mode");
        }
        cutoff.keepGraphs(keep);
    }

    /**
     * Refuses the search of shared memory, which the cutoff mode does not support (DESIGN-A 6).
     *
     * @throws IllegalStateException if {@code jmc.must.memory} or {@code jmc.agent.readValues} is set
     */
    static void refuseSharedMemory() {
        if (Boolean.getBoolean("jmc.must.memory") || Boolean.getBoolean("jmc.agent.readValues")) {
            throw new IllegalStateException("a cutoff run does not support shared memory"
                    + " (jmc.must.memory, jmc.agent.readValues)");
        }
    }

    /** Refuses an option that the cutoff mode does not have (DESIGN-A 6). */
    private void refuseInCutoffMode(String option) {
        if (cutoff != null) {
            throw new IllegalStateException("not in the cutoff mode: " + option);
        }
    }
}
