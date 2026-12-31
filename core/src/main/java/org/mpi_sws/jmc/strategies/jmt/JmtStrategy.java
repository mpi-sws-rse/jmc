package org.mpi_sws.jmc.strategies.jmt;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.ReadValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackExecutors;
import org.mpi_sws.jmc.strategies.tracker.TrackStaticInit;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.SynchronousQueue;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Explores the executions of a program that the Java memory model allows (JLS §17.4): the
 * happens-before model of §17.4.5 with the causality requirements of §17.4.8.
 *
 * <p>These executions include some that no interleaving of the threads produces: a read of a
 * field that is not volatile may read a write that does not happen before it. The strategy
 * therefore supplies the value of every field read itself, which requires the agent option
 * {@code readValues}.
 *
 * <p>The strategy has two modes.
 *
 * <ul>
 *   <li><b>Well-behaved executions only.</b> Every read reads a write that happens before it.
 *       Each iteration is one such execution and none is explored twice.
 *   <li><b>All valid executions.</b> A {@link JmtExplorer} decides which executions are valid
 *       and asks the strategy for runs of the program; an iteration is one such run. The
 *       explored executions are the ones the explorer reports, each once. An assertion failure
 *       ends the checking only if its execution is one of the program: when the explorer
 *       reports the execution, or before that if the run is one whose executions are all
 *       well-behaved.
 * </ul>
 *
 * <p>A run is determined by the order of the accesses to volatile fields (the synchronization
 * order) and by the write each read of a non-volatile field reads; a {@link ChoiceTrail}
 * enumerates these choices over the runs of one {@link RunRequest}:
 *
 * <ul>
 *   <li>a task runs without interruption up to its next access to a volatile field;
 *   <li>when every task stands before such an access, has finished, or waits at a join, the
 *       strategy chooses which access comes next; a volatile read reads the last volatile write
 *       of its field;
 *   <li>a read of a non-volatile field reads a write that happens before it and is not
 *       followed, in happens-before, by another such write, or it is <em>pinned</em>: it reads
 *       the value the request names for it, and the end of the run checks that the write of
 *       the pin occurred with this value.
 * </ul>
 *
 * <p>Supported are reads and writes of instance and static fields, thread start and join,
 * {@code synchronized} methods and blocks and the blocking {@code lock} and {@code unlock} of
 * a lock. The lock of a monitor is ordered with the accesses to volatile fields; the unlock of
 * a monitor happens before every later lock of it. A lock of a monitor by the task that holds
 * it, and the matching unlock, are events too; this lock is not ordered. A run that cannot go
 * on because every task that has not finished waits for a monitor or at a join gives an
 * execution like every other run: the waiting tasks have no event for the lock or the join
 * they wait at. Such an execution can be a stage in the justification of another execution.
 * If it is valid, it is a deadlock and reported as an error, unless the strategy was created
 * to count such executions. The value of an atomic object is a
 * volatile field. An operation of an atomic object that reads the value and writes it is
 * one action, an update; a compare-and-set that does not see the expected value is a read.
 * {@code tryLock} without a timeout locks the monitor if no other task holds it and fails
 * otherwise; a failed attempt is an event that adds no happens-before edge.
 * {@code wait} unlocks the monitor as often as its task has locked it and, after a
 * notification, locks it again as often; the first of these locks is ordered like every lock
 * of a monitor. {@code notify} and {@code notifyAll} are events that add no happens-before
 * edge and are not ordered. Which notification ends which wait is not part of an execution:
 * a task can lock the monitor again after a wait if the notifications of the run can have
 * ended its wait and the waits that ended before. A wait ends only by a notification; a wait
 * with a timeout is treated like one without. A task that is not notified, or whose monitor
 * is never unlocked, waits without end.
 * The two events around a static initialiser are accepted if the first says that the
 * initialiser runs in every run (parameter {@code inEveryRun}) and names its class. They are
 * no events of an execution, and what the initialiser does is events of its task like
 * everything else the task does. Such an initialiser is accepted only if it begins while
 * every other task that has started has finished: the threads started later are ordered
 * after it by their start, as Java orders every use of a class after its initialisation.
 * One that begins while another task has not finished is rejected: nothing would order it
 * before a use of the class by that task, which task initialises would be no choice of the
 * exploration, and the other tasks are kept waiting until it ends, which Java does not do.
 * The start of a thread from inside an initialiser is rejected, as that thread would wait
 * for its end.
 * Every other static initialiser is rejected: it runs once, in whichever task uses the
 * class first, and is repeated by the main task before the program in a later run, so the
 * runs would not agree on it.
 * An object that is not created again in every run, such as an object that the test creates
 * before the check, keeps what a run writes to its fields and elements. (For a field of an
 * enum constant that can change the check ends after its first run, with the refusal of
 * that field, so no later run comes this far.)
 * The first access of a later run to a field or an element of an object that an earlier run
 * has written is rejected, as memory may not hold the initial value. This is decided for the
 * object and not for the single field or element, and also if that first access is a write:
 * a program that assigns such an object anew at the start of every run is rejected too, and
 * has to create the object in the run instead. Only writes that report an event are known,
 * and only those of the runs of one check. A write that reports no event is not noticed,
 * and a later run then starts from changed memory without an error: a write in code that
 * is not instrumented, which is the code of a class with a finalizer, of an enum, of a
 * class marked as ignored, and of the classes of the Java library, such as a
 * collection that is created outside the test method and changed by every run. The same
 * holds for an element that is set in, or a call that only reads, a {@code Vector} or a
 * {@code Stack}: under this strategy only the lock of such a call is an event.
 * Every event the strategy has no case for is rejected with {@link
 * JmcUnsupportedEventException}: {@code tryLock} with a timeout, futures, executors, message
 * passing and parking among them, and also the join of a thread that is not started. The
 * check then ends with an error, in whichever thread the event occurred. Where the strategy
 * makes the report, the error names the event, unless an earlier run has shown a failure of
 * the program, which is reported instead. A symbolic condition of message passing ({@code
 * MP_CONSTRAINT_EVENT}) is an exception: its refusal is also in the checker's own record, which
 * comes first, so it is reported in place of such a failure. The checker makes the report itself, with the
 * exception it sees, if the exception of the refusal leaves the main thread, and at the end
 * of the iteration if the exception leaves another thread or the program catches it: an
 * earlier failure of the program that the strategy holds is then not the one reported.
 *
 * <p>The checker offers the strategy the assertion failure of a thread other than the main
 * thread when the iteration has ended, and what leaves the main thread if it is not a halt
 * of the runtime or of the checker that reaches the checker unwrapped. The strategy reports
 * an offered failure if the run is an execution of the program and the strategy has no error
 * of its own for the run (the deadlock under {@code jmt-well-behaved}, for example: the check
 * then ends with that error). The failure of a thread other than main that was thrown after
 * the thread was told to stop is not offered; that of the main thread is offered and
 * dropped. Limits: a failure of a run that is not decided when the iteration budget or the
 * time ends the check is not reported (a warning counts such runs); the failure is passed on
 * as the cause of the error as it is, also if its causes form a cycle.
 *
 * <p>An element of an array is a non-volatile location, for accesses in instrumented code; an
 * array that was written in an earlier run is rejected as every such object, see above. Every
 * started thread has to be joined before the test method returns. A pinned read of a field of
 * reference type can only take the object written in the current run: its task waits until the
 * write has been executed. If the write cannot be executed while the task waits, the run is
 * abandoned and counted ({@link #unsupportedPins}).
 * A check in which a read had to wait may miss executions also if no run is abandoned, and
 * its report says that it is incomplete ({@link #WAITING_READS}), unless it ends with an error.
 * When the exploration is complete, or the number of iterations or the time ends the check
 * before that, the check warns with the number of such runs, and with one line for every state
 * in which a run was abandoned: what each task waited for, and the number of runs. A check
 * that ends with an error prints them only if the error is one that the exploration reports.
 *
 * <p>A limit that the report does not show: an object is named, in a run, by the task that
 * accesses it first and by the number of objects that this task has accessed first before it,
 * and a monitor by the number of monitors requested before it. A run that is to extend an
 * execution has to give the same names to the objects and monitors of the reads and writes that
 * it keeps. If a read that takes another value changes which objects its task accesses first,
 * or in which order, the names differ, the run is dropped without a note, and an execution can
 * be missing from a check that ends as completed. A program in which every shared object is
 * accessed by the main task before the threads start does not have this limit for objects.
 *
 * <p>A run has to end. One case is bounded: after an assertion failure of the main task that the
 * strategy has taken over, the other tasks go on, and if they raise more events than the bound
 * of {@link #EVENTS_AFTER_FAILURE_PROPERTY} without finishing, the check ends with an error that
 * names the failure; if an earlier run has shown a failure of the program for certain, the check
 * ends with that one. The bound counts the events of the runtime except the finish of a thread,
 * and the locks and unlocks a wait adds for a monitor locked more than once; it does not tell a
 * run that would end later from one that would not. The run is stopped at an access to a field
 * or to an element of an array, or at a request for a lock, where the stop reaches the task. Not
 * covered:
 *
 * <ul>
 *   <li>a task that loops without such an access and without a request for a lock;
 *   <li>a run that does not end while the main task has not failed, for example a join of a
 *       thread that does not terminate;
 *   <li>a task that does not end when it is stopped: the program catches the exception that
 *       stops it, for example by a catch of {@code RuntimeException}, and goes on, or a
 *       {@code finally} block on its way out waits or loops;
 *   <li>memory: the strategy keeps for every action of a run which actions precede it, and a
 *       long run can exhaust the heap before or below the bound.
 * </ul>
 *
 * <p>Such a run does not end, or ends with an error of the virtual machine, and the check with
 * it.
 */
public class JmtStrategy extends TrackActiveTasksStrategy implements ExecutionReportingStrategy {

    private static final Logger LOGGER = LogManager.getLogger(JmtStrategy.class);

    /**
     * The system property the agent sets to {@code true} when it instruments field reads to
     * take their values from the strategy.
     */
    public static final String READ_VALUES_PROPERTY = "jmc.agent.readValues";

    /** The system property the agent sets to the name of its instrumentation level. */
    public static final String LEVEL_PROPERTY = "jmc.agent.instrumentationLevel";

    /**
     * The system property with the number of events the other tasks may raise after an assertion
     * failure of the main task that the strategy has taken over. With more, the run is taken as
     * one that does not end, and the check ends with an error. The default is {@link
     * #DEFAULT_EVENTS_AFTER_FAILURE}; 0 or a negative number switches the bound off.
     */
    public static final String EVENTS_AFTER_FAILURE_PROPERTY = "jmc.jmt.eventsAfterFailure";

    /**
     * The default of {@link #EVENTS_AFTER_FAILURE_PROPERTY}. The strategy keeps, for every event
     * of a run, which events precede it, so the memory and the time of a run grow faster than
     * its length. Measured: a thread that loops on a volatile field or on a synchronized block
     * reaches 10000 events in about a second, and exhausts the default heap of a test before
     * 100000; a thread that loops on a field that is not volatile needs about a minute for
     * 10000 events.
     */
    public static final int DEFAULT_EVENTS_AFTER_FAILURE = 10_000;

    private enum Status {
        /** May run; the strategy has no choice to make for it. */
        FREE,
        /** Stands before an access to a volatile field. */
        AT_VOLATILE_ACCESS,
        /** Stands before the lock of a monitor. */
        AT_LOCK,
        /** Waits at a join for a task that has not finished. */
        AT_JOIN,
        /** Waits at a pinned read for the write that produces the object to read. */
        AT_PINNED_READ,
        /**
         * The main task after an assertion failure the strategy has taken over: it has no further
         * action and waits until no other task can go on.
         */
        FAILED,
        FINISHED
    }

    /** What the explorer thread hands to the strategy: a run to perform, or its end. */
    private static final class Message {
        final RunRequest request;
        final ChoiceTrail trail;
        final String error;
        final Throwable cause;

        Message(RunRequest request, ChoiceTrail trail, String error, Throwable cause) {
            this.request = request;
            this.trail = trail;
            this.error = error;
            this.cause = cause;
        }
    }

    /** Whether only the well-behaved executions are explored. */
    private final boolean wellBehavedOnly;

    private JmtExplorer explorer;
    private Thread explorerThread;
    private final SynchronousQueue<Message> fromExplorer = new SynchronousQueue<>();
    private final SynchronousQueue<Optional<KeyedExecution>> toExplorer = new SynchronousQueue<>();

    /** Whether the explorer waits for the execution of the last run. */
    private boolean resultOwed;

    /** The execution of the last run, or {@code null} if the run did not satisfy its request. */
    private KeyedExecution result;

    private RunRequest request = new RunRequest(new TreeMap<>(), null, Set.of());
    private ChoiceTrail trail = new ChoiceTrail();
    private JmtExecution execution = new JmtExecution();

    private final Map<Long, Status> status = new HashMap<>();

    /** For a task before an access to a volatile field: the event of the access. */
    private final Map<Long, JmcRuntimeEvent> pendingAccess = new HashMap<>();

    /** For a task that has read a field: the value the read takes when the task resumes. */
    private final Map<Long, ReadValue> pendingValue = new HashMap<>();

    /** For a task that has attempted to lock a monitor: whether it holds the monitor now. */
    private final Map<Long, Boolean> pendingAttempt = new HashMap<>();

    /** The tasks before the lock of a monitor that do not wait if another task holds it. */
    private final Set<Long> attempting = new HashSet<>();

    /** For a task waiting at a pinned read: the read. */
    private final Map<Long, PendingRead> pendingRead = new HashMap<>();

    /** The static fields written in the current run. */
    private final Set<String> staticsWritten = new HashSet<>();

    /**
     * The static fields written in earlier runs. Static fields keep their values between
     * runs, so the value such a field holds at the start of a run is not its initial value.
     */
    private final Set<String> staticsWrittenBefore = new HashSet<>();

    /** The objects of which the current run has written an instance field or an element. */
    private final Map<Object, Boolean> objectsWritten = new IdentityHashMap<>();

    /**
     * The objects of which an earlier run has written an instance field or an element and
     * that still exist, by their identity hash codes. An object that a run creates is not
     * among them in that run. One that is among them was not created again by this run, so
     * its fields may hold what the earlier run has left there and not their initial values.
     */
    private final Map<Integer, List<WrittenObject>> objectsWrittenBefore = new HashMap<>();

    /** The references of {@link #objectsWrittenBefore} whose objects no longer exist. */
    private final ReferenceQueue<Object> objectsGone = new ReferenceQueue<>();

    /** A weak reference to an object that a run has written, with its identity hash code. */
    private static final class WrittenObject extends WeakReference<Object> {
        final int hash;

        WrittenObject(Object object, ReferenceQueue<Object> queue) {
            super(object, queue);
            this.hash = System.identityHashCode(object);
        }
    }

    private boolean writtenBefore(Object object) {
        List<WrittenObject> sameHash = objectsWrittenBefore.get(System.identityHashCode(object));
        if (sameHash != null) {
            for (WrittenObject reference : sameHash) {
                if (reference.get() == object) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Called between two runs: what the last run has written is written before the next. */
    private void keepObjectsWritten() {
        for (Reference<?> gone = objectsGone.poll(); gone != null; gone = objectsGone.poll()) {
            List<WrittenObject> sameHash = objectsWrittenBefore.get(((WrittenObject) gone).hash);
            if (sameHash != null) {
                sameHash.remove(gone);
                if (sameHash.isEmpty()) {
                    objectsWrittenBefore.remove(((WrittenObject) gone).hash);
                }
            }
        }
        for (Object object : objectsWritten.keySet()) {
            if (!writtenBefore(object)) {
                objectsWrittenBefore
                        .computeIfAbsent(System.identityHashCode(object), k -> new ArrayList<>())
                        .add(new WrittenObject(object, objectsGone));
            }
        }
        objectsWritten.clear();
    }

    /**
     * Rejects the first access of a run to a field or an element of an object that an earlier
     * run has written: memory may not hold its initial value. Reported when the iteration is
     * over, as an exception thrown here would end only the task that accesses.
     */
    private void rejectIfWrittenBefore(FieldLocation location) {
        Object object = location.isStatic() ? null : location.instance();
        if (object == null || !writtenBefore(object)) {
            return;
        }
        if (failure == null) {
            failure =
                    "the strategy jmt cannot tell the initial value of the field "
                            + location
                            + ": its object is not created again in every execution, and an"
                            + " earlier run of the check has written it. The object is"
                            + " reached from outside the execution. This is not supported:"
                            + " create the object in the test method, so that every"
                            + " execution has its own.";
            staleMemory = true;
        }
        abandoned = true;
    }

    /** For a task inside a static initialiser: how many static initialisers it is inside. */
    private final Map<Long, Integer> initialising = new HashMap<>();

    /** For a task waiting at a join: the task it waits for. */
    private final Map<Long, Long> joining = new HashMap<>();

    /** For a task before the lock of a monitor: the monitor. */
    private final Map<Long, Object> pendingLock = new HashMap<>();

    /** For each monitor that is held: the task that holds it. */
    private final Map<Object, Long> holder = new IdentityHashMap<>();

    /** For each monitor that is held: how often its holder has locked it again. */
    private final Map<Object, Integer> depth = new IdentityHashMap<>();

    /**
     * For a task that has called {@code wait} and does not hold the monitor again: how often it
     * has to lock the monitor again after its first lock.
     */
    private final Map<Long, Integer> relocking = new HashMap<>();

    /** For a task that has called {@code wait} and does not hold the monitor again: its wait. */
    private final Map<Long, Integer> waitOf = new HashMap<>();

    /**
     * For each monitor, in the order of this run: the waits that have unlocked it, the
     * notifications, and the waits that have locked it again. An entry is a kind ({@link
     * #WAITED}, {@link #NOTIFIED}, {@link #NOTIFIED_ALL}, {@link #LOCKED_AGAIN}) and, for a
     * wait, its number.
     */
    private final Map<Object, List<int[]>> waitLog = new IdentityHashMap<>();

    private static final int WAITED = 0;
    private static final int NOTIFIED = 1;
    private static final int NOTIFIED_ALL = 2;
    private static final int LOCKED_AGAIN = 3;

    /** The number of waits of the current run. */
    private int waits;

    /** The number of runs with pinned reads dropped because tasks waited for monitors. */
    private int blockedRuns;

    /** Whether a valid execution in which tasks wait without end is reported as an error. */
    private final boolean deadlockIsError;

    /** Whether the current run has ended with tasks that wait without end. */
    private boolean blocked;

    /** The error of a valid execution in which tasks wait without end. */
    static final class Deadlock extends RuntimeException {
        Deadlock() {
            super(
                    "Deadlock: every task that has not finished waits for a monitor, for a"
                            + " notification or at a join");
        }
    }

    /** The tasks started by another task; the main task is not among them. */
    private final Set<Long> startedByAnother = new HashSet<>();

    /** For a finished task that was started by another task: its last action. */
    private final Map<Long, Integer> lastAction = new HashMap<>();

    /** The number of reads of the current run pinned by choice of the strategy. */
    private int chosenPins;

    /** Whether the current run cannot satisfy its request any more. */
    private boolean abandoned;

    /** Whether the last iteration of the budget left executions unexplored. */
    private boolean unexplored;

    /**
     * Whether the main task has ended the check itself in the current run, with a halt of the
     * checker. It has no finish event then, and has not failed.
     */
    private boolean endedByTheProgram;

    /**
     * The first refusal of an event, if there is one. It is what the check ends with: an error
     * the strategy records later in the same run (the task of a refused lock attempt that
     * unlocks, for example) is a consequence of the refusal.
     */
    private String refused;

    /**
     * A class whose static initializer had an event or made a task in this run, although the JVM runs that initializer
     * only once, if there is one. Only the first execution that uses the class has such events, so no other run can
     * repeat it: the explorer would follow no other execution and report a complete exploration.
     */
    private String initializedOnce;

    /**
     * Whether the strategy has ended the current run. A task that is stopped can still pass
     * through code of the program on its way out: the exit of a synchronized block, a {@code
     * finally} block. That code is not code of the execution, so its events and its assertion
     * failures, of whichever task, are not events and failures of the execution. They are
     * ignored, and a task that asks to go on is stopped again. One effect is kept: a write
     * reaches memory, and later runs must know that the static field, or the object of the
     * field or element, has been written.
     */
    private boolean over;

    /** The failure of the current run, if the strategy has taken it over. */
    private Throwable deferred;

    /**
     * A failure of the strategy itself, reported when the next iteration starts or when the
     * checker ends after this one.
     */
    private String failure;

    /**
     * Whether {@link #failure} says that memory may not hold an initial value, as an earlier
     * run has written it. Every run before that one started from the initial memory, so a
     * failure of the program that such a run has shown for certain is not put in doubt.
     */
    private boolean staleMemory;

    /**
     * The failure of the main task that was held back in the run the bound of {@link
     * #EVENTS_AFTER_FAILURE_PROPERTY} has stopped; {@link #failure} is then the error for it.
     */
    private Throwable undecided;

    /** The main task, while it waits after a failure the strategy has taken over. */
    private Long failedMain;

    /**
     * The number of events the other tasks have raised since the main task failed, with the
     * locks and unlocks that a wait adds for a monitor its task has locked more than once.
     */
    private long eventsAfterFailure;

    /** The bound of {@link #EVENTS_AFTER_FAILURE_PROPERTY} for the current run. */
    private int eventsAfterFailureBound;

    /**
     * The first failure of an execution that is valid for certain: an execution from a run of
     * the request without pins and without a base, whose executions have no unjustified reads
     * and are all reported. The explorer looks at the failures of a request only when it has
     * all its runs, so the checking can end before it reports this one.
     */
    private Throwable certainFailure;

    /** The number of other runs that ended with a failure; some may be of the same execution. */
    private int failedRuns;

    /**
     * What the report of a check says if a read that was to take a write of an object had to
     * wait until the run had executed that write. The check then may not have explored every
     * execution, and ends as incomplete unless it ends with an error: the wait puts every
     * action before the write in front of every action after the read, and an execution with
     * accesses of a volatile field or with locks in the other order is never run; a run in
     * which the write cannot be executed at all is abandoned.
     */
    public static final String WAITING_READS =
            "the strategy jmt made a read wait for an object that the run had not yet written,"
                    + " so executions may be missing";

    /** The number of runs abandoned because a pin needed an object of another run. */
    private int unsupportedPins;

    /**
     * The runs counted by {@link #unsupportedPins}, by what their tasks waited for when the run
     * was abandoned ({@link #waitingTasks()}), with the number of runs of each kind.
     */
    private final Map<String, Integer> unsupportedPinRuns = new TreeMap<>();

    /** Whether {@link #warnOfUnsupportedPins()} has printed its lines. */
    private boolean unsupportedPinsWarned;

    private int wellBehavedExecutions;

    /** Whether a run is in progress: its iteration was initialized and not yet reset. */
    private boolean running;

    /**
     * Creates the strategy.
     *
     * @param wellBehavedOnly whether only the executions in which every read reads a write
     *     that happens before it are explored
     */
    public JmtStrategy(boolean wellBehavedOnly) {
        this(wellBehavedOnly, true);
    }

    /**
     * Creates the strategy.
     *
     * @param wellBehavedOnly whether only the executions in which every read reads a write
     *     that happens before it are explored
     * @param deadlockIsError whether a valid execution in which tasks wait without end is
     *     reported as an error; otherwise it is counted like every other valid execution
     */
    public JmtStrategy(boolean wellBehavedOnly, boolean deadlockIsError) {
        // Without the tracker of locks: this strategy decides itself which task gets a monitor.
        super(List.of(new TrackTasks(), new TrackStaticInit(), new TrackExecutors()));
        this.wellBehavedOnly = wellBehavedOnly;
        this.deadlockIsError = deadlockIsError;
    }

    @Override
    public boolean repeatsExecutions() {
        return true;
    }

    @Override
    public boolean knowsUpdateEvents() {
        return true;
    }

    /** In a well-behaved execution a thread that has got the object has the write of the field before its read. */
    @Override
    public boolean missesDefaultsOfFinalFields() {
        return !wellBehavedOnly;
    }

    @Override
    public synchronized void initIteration(int iteration, JmcModelCheckerReport report)
            throws HaltCheckerException {
        super.initIteration(iteration, report);
        initializedOnce = null;
        if (!Boolean.getBoolean(READ_VALUES_PROPERTY)) {
            throw HaltCheckerException.error(
                    "the strategy jmt needs the agent option readValues=true");
        }
        if ("sync_points_only".equalsIgnoreCase(System.getProperty(LEVEL_PROPERTY))) {
            // The fields of the program give no events at this level, only its locks do:
            // nothing the strategy explores would be an execution of the program.
            throw HaltCheckerException.error(
                    "the strategy jmt needs the events of fields: not supported with the agent"
                            + " option instrumentationLevel=sync_points_only");
        }
        if (failure != null) {
            throw ownFailure();
        }
        if (wellBehavedOnly) {
            if (iteration > 0 && !trail.advance()) {
                throw HaltCheckerException.ok();
            }
        } else {
            nextRequest();
        }
        execution = new JmtExecution();
        status.clear();
        pendingAccess.clear();
        pendingRead.clear();
        pendingValue.clear();
        pendingAttempt.clear();
        attempting.clear();
        joining.clear();
        pendingLock.clear();
        holder.clear();
        depth.clear();
        relocking.clear();
        waitOf.clear();
        waitLog.clear();
        waits = 0;
        initialising.clear();
        lastAction.clear();
        startedByAnother.clear();
        staticsWrittenBefore.addAll(staticsWritten);
        keepObjectsWritten();
        staticsWritten.clear();
        chosenPins = 0;
        failedMain = null;
        eventsAfterFailure = 0;
        eventsAfterFailureBound =
                Integer.getInteger(EVENTS_AFTER_FAILURE_PROPERTY, DEFAULT_EVENTS_AFTER_FAILURE);
        abandoned = false;
        endedByTheProgram = false;
        blocked = false;
        over = false;
        deferred = null;
        result = null;
        running = true;
    }

    /** Hands the last execution to the explorer and takes the next run from it. */
    private void nextRequest() throws HaltCheckerException {
        try {
            if (explorerThread == null) {
                explorer = new JmtExplorer(this::run);
                explorerThread = new Thread(this::explore, "jmt-explorer");
                explorerThread.setDaemon(true);
                explorerThread.start();
            } else if (resultOwed) {
                toExplorer.put(Optional.ofNullable(result));
                resultOwed = false;
            }
            Message next = fromExplorer.take();
            if (next.request == null) {
                warnOfUnsupportedPins();
                if (blockedRuns > 0) {
                    LOGGER.warn(
                            "The strategy jmt dropped {} runs with pinned reads in which tasks"
                                    + " waited for monitors without end",
                            blockedRuns);
                }
                if (next.error != null) {
                    throw HaltCheckerException.error(next.error, next.cause);
                }
                throw HaltCheckerException.ok();
            }
            request = next.request;
            trail = next.trail;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw HaltCheckerException.error("the strategy jmt was interrupted");
        }
    }

    /**
     * Warns once of the runs abandoned because a pin needed an object of another run: their
     * number, and for every state in which one was abandoned the number of runs.
     */
    private void warnOfUnsupportedPins() {
        if (unsupportedPins == 0 || unsupportedPinsWarned) {
            return;
        }
        unsupportedPinsWarned = true;
        LOGGER.warn(
                "The strategy jmt abandoned {} runs in which a pinned read needed an"
                        + " object of another run; executions may be missing",
                unsupportedPins);
        for (Map.Entry<String, Integer> runs : unsupportedPinRuns.entrySet()) {
            LOGGER.warn(
                    "The strategy jmt abandoned {} of these runs in this state: {}",
                    runs.getValue(),
                    runs.getKey());
        }
    }

    /** The body of the explorer thread. */
    private void explore() {
        Message end;
        try {
            explorer.explore();
            end = new Message(null, null, null, null);
        } catch (JmtExplorer.FailureReported e) {
            end = endWith(e.getCause());
        } catch (InterruptedException e) {
            return;
        } catch (Throwable e) {
            // Also an error: the checker waits for the message.
            end = new Message(null, null, "the strategy jmt failed: " + e, e);
        }
        try {
            fromExplorer.put(end);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The numbers of the tasks made after it are others in a run without it. */
    @Override
    public synchronized void newTask(Long taskId) {
        if (running && !over) {
            noteAnInitializerThatRunsOnce();
        }
    }

    private void noteAnInitializerThatRunsOnce() {
        if (initializedOnce == null && !abandoned) {
            initializedOnce = JmcRuntime.initializerThatRunsOnce();
        }
    }

    /** The error that ends the checking with a failure of the strategy itself. */
    private HaltCheckerException ownFailure() {
        if (certainFailure != null && (undecided != null || refused != null || staleMemory)) {
            // A failure of the program from an earlier run, which a run that did not end,
            // that met an event the strategy refuses, or that found memory changed by an
            // earlier run does not put in doubt.
            Message end = endWith(certainFailure);
            return HaltCheckerException.error(end.error, end.cause);
        }
        if (refused != null) {
            return HaltCheckerException.error(refused);
        }
        if (undecided == null) {
            return HaltCheckerException.error(failure);
        }
        // The failure is passed on inside an exception that is not an assertion failure, so
        // that nothing that looks at the cause takes it for a failure of the program.
        return HaltCheckerException.error(
                failure,
                new Exception("the failure of the main thread that was not decided", undecided));
    }

    /**
     * The failure inside the wrappers of a reflective call of the test method. The cause of a
     * failure is a method a class can override; causes are therefore followed only through
     * classes named {@code java.*}, which return a stored cause. This finds an assertion
     * failure inside wrappers; it is not the throwable to name otherwise, see {@link
     * #named(Throwable)}. An error of the virtual machine is not looked into either. Stored
     * causes can form a
     * cycle (two exceptions, each the cause of the other), so at most {@link #MAX_CAUSES} of
     * them are followed.
     */
    private static Throwable inner(Throwable failure) {
        Throwable inner = failure;
        for (int followed = 0;
                followed < MAX_CAUSES
                        && !(inner instanceof AssertionError)
                        && !(inner instanceof VirtualMachineError)
                        && inner.getClass().getName().startsWith("java.")
                        && inner.getCause() != null;
                followed++) {
            inner = inner.getCause();
        }
        return inner;
    }

    /**
     * The throwable that a report names for a failure: the assertion failure inside it if
     * there is one, and otherwise the failure without the two wrappers of a reflective call
     * of the test method (a {@code RuntimeException} around an {@code
     * InvocationTargetException}). An exception of the program is otherwise named itself, not
     * its cause.
     */
    private static Throwable named(Throwable failure) {
        Throwable inner = inner(failure);
        if (inner instanceof AssertionError) {
            return inner;
        }
        Throwable named = failure;
        if (named.getClass() == RuntimeException.class
                && named.getCause() != null
                && named.getCause().getClass() == InvocationTargetException.class) {
            named = named.getCause();
        }
        if (named.getClass() == InvocationTargetException.class && named.getCause() != null) {
            named = named.getCause();
        }
        return named;
    }

    /** The number of causes of a failure that {@link #inner(Throwable)} follows at most. */
    private static final int MAX_CAUSES = 16;

    /**
     * Whether the text of a failure is a stored string. The text of a failure of any other
     * class can be code of the program: a class of the program overrides it, and a failure
     * that holds other failures asks them for theirs. Such code can read fields and take locks,
     * which must not happen inside the strategy.
     */
    private static boolean hasStoredText(Throwable failure) {
        return failure.getClass() == AssertionError.class
                || failure.getClass() == Deadlock.class
                || failure.getClass().getName().equals("org.opentest4j.AssertionFailedError");
    }

    /**
     * The message of a failure, without running code of the program: the message itself if it
     * is a stored string, and the class of the failure otherwise. The failure itself is passed
     * on with the error that names it.
     */
    private static String messageOf(Throwable failure) {
        return hasStoredText(failure)
                ? failure.getMessage()
                : failure.getClass().getName() + " (its text is not shown)";
    }

    /** As {@link #messageOf(Throwable)}, with the class of the failure in every case. */
    private static String describe(Throwable failure) {
        Throwable named = named(failure);
        return hasStoredText(named) ? named.toString() : messageOf(named);
    }

    /** The message that ends the exploration with the failure of a valid execution. */
    private static Message endWith(Throwable failure) {
        Throwable assertion = named(failure);
        return assertion instanceof Deadlock
                ? new Message(null, null, assertion.getMessage(), null)
                : new Message(
                        null,
                        null,
                        (assertion instanceof AssertionError ? "Assertion error: " : "Exception: ")
                                + messageOf(assertion),
                        failure);
    }

    /** Called by the explorer thread: performs one run in the next iteration. */
    private KeyedExecution run(RunRequest request, ChoiceTrail trail) throws InterruptedException {
        fromExplorer.put(new Message(request, trail, null, null));
        return toExplorer.take().orElse(null);
    }

    @Override
    public synchronized void resetIteration(int iteration) {
        if (!running) {
            // The checker also resets after an iteration that did not start.
            super.resetIteration(iteration);
            return;
        }
        running = false;
        result = null;
        if (endedByTheProgram) {
            cutByTheProgram();
        }
        boolean finished = true;
        for (Map.Entry<Long, Status> task : status.entrySet()) {
            // The main task has no finish event if it ended with an assertion failure.
            finished &=
                    task.getValue() == Status.FINISHED
                            || deferred != null && !startedByAnother.contains(task.getKey());
        }
        if (blocked) {
            // No task can go on: the events of the run are an execution.
            finished = true;
        }
        if (!abandoned && failure == null && !finished) {
            // The run is over although a task has not finished: its execution is incomplete.
            failure =
                    "the strategy jmt requires every started thread to be joined before the"
                            + " test method returns";
        }
        if (!abandoned && failure == null && finished) {
            KeyedExecution e = execution.complete();
            if (e != null
                    && execution.pinnedReads() == request.pins.size() + chosenPins
                    && (request.base == null || chosenPins > 0)) {
                e.setFailure(
                        deferred != null || !blocked || !deadlockIsError ? deferred : new Deadlock());
                result = e;
                if (e.failure() != null && !wellBehavedOnly) {
                    boolean certain =
                            request.base == null
                                    && request.pins.isEmpty()
                                    && e.unjustified.isEmpty();
                    if (!certain) {
                        failedRuns++;
                    } else if (certainFailure == null) {
                        certainFailure = e.failure();
                    }
                }
                wellBehavedExecutions++;
            }
        }
        if (initializedOnce != null && failure == null) {
            if (certainFailure == null
                    && result != null
                    && request.base == null
                    && request.pins.isEmpty()
                    && result.unjustified.isEmpty()) {
                // In the well-behaved mode too: the explorer does not get this run.
                certainFailure = result.failure();
            }
            refused =
                    "not supported: accesses to shared memory, new threads or other events in the static"
                            + " initializer of "
                            + initializedOnce
                            + ", which the JVM runs only once";
            failure = refused;
        }
        resultOwed = true;
        super.resetIteration(iteration);
    }

    @Override
    public synchronized void reportLastIteration() throws HaltCheckerException {
        if (failure != null) {
            throw ownFailure();
        }
        if (certainFailure != null) {
            // What the explorer would say to the last execution cannot change this.
            Message end = endWith(certainFailure);
            throw HaltCheckerException.error(end.error, end.cause);
        }
        if (wellBehavedOnly) {
            warnOfUnsupportedPins();
            unexplored = trail != null && trail.hasNext();
            warnOfUnexplored();
            return;
        }
        if (!resultOwed) {
            // The last iteration gave the explorer nothing, so its answer is not known: the
            // exploration is not known to be complete.
            warnOfUnsupportedPins();
            unexplored = true;
            warnOfUnexplored();
            return;
        }
        try {
            // The explorer gets the last execution, and reports a failure if it can decide now.
            nextRequest();
        } catch (HaltCheckerException e) {
            if (!e.isOkay()) {
                throw e;
            }
            return;
        }
        // The explorer asks for another run, which is not performed.
        unexplored = true;
        warnOfUnsupportedPins();
        warnOfUnexplored();
        if (failedRuns > 0) {
            LOGGER.warn(
                    "The checking ended before the exploration of the strategy jmt was complete;"
                            + " {} runs ended with a failure (an assertion failure, another"
                            + " throwable of the program or a deadlock)"
                            + " that was not reported: their executions were not decided yet, or"
                            + " are not executions of the program",
                    failedRuns);
        }
    }

    private void warnOfUnexplored() {
        if (unexplored) {
            LOGGER.warn(
                    "The checking ended before the exploration of the strategy jmt was complete:"
                            + " {} executions were reported so far.{}",
                    exploredExecutions(),
                    wellBehavedOnly
                            ? ""
                            : " The strategy first runs every execution without an unjustified"
                                    + " read and reports executions afterwards, so the number"
                                    + " can be 0 after many runs.");
        }
    }

    /**
     * Whether the checking ended, at its last iteration, before the exploration was complete.
     * Known after {@link #reportLastIteration}.
     */
    @Override
    public synchronized boolean hasUnexplored() {
        return unexplored;
    }

    @Override
    public synchronized void teardown(JmcModelCheckerReport report) {
        if (explorerThread != null) {
            explorerThread.interrupt();
        }
        super.teardown(report);
    }

    /**
     * A throwable of the main task that is not an assertion failure is decided as an assertion
     * failure is: the program has thrown it in a run, and whether the run is an execution of
     * the program is not known before its end. An exception that a stopped thread throws from a
     * {@code finally} block after the strategy has ended the run is dropped, for example.
     *
     * <p>Not taken over: an error of the virtual machine (no memory, no stack), also inside
     * wrappers of classes named {@code java.*}; it says nothing about the program. Limit: a
     * throwable from the code of the checker that leaves the test method is taken for one of
     * the program, and is dropped with the run if the run is no execution.
     */
    @Override
    public boolean deferOtherFailure(Throwable failure) {
        return !(inner(failure) instanceof VirtualMachineError) && deferFailure(failure);
    }

    @Override
    public boolean deferFailure(Throwable failure) {
        synchronized (this) {
            Boolean decided = failureOfCompleteRun(failure);
            if (decided != null) {
                return decided;
            }
        }
        // Not under the lock of the strategy, which the scheduler needs to go on.
        try {
            JmcRuntime.yield();
        } catch (HaltExecutionException e) {
            if (e.isReexecutionNeeded()) {
                // The strategy has ended the run.
                LOGGER.debug("The run ended while its failed main task waited");
            } else {
                LOGGER.error("The failed main task could not wait: {}", e.getMessage());
            }
        } catch (HaltTaskException e) {
            LOGGER.error("The failed main task could not wait: {}", e.getMessage());
        }
        return true;
    }

    /**
     * Decides what happens to an assertion failure of the main task, if that can be decided now.
     * The same holds for the assertion failure of another task that a checker offers after the
     * main task has ended, except that then nobody waits: where the main task would wait, the
     * strategy takes the failure over at once.
     *
     * <p>If a task that another task has started has not finished, the events of the run are not
     * an execution yet. A run of a request without pins and without a base has well-behaved
     * executions only, and the failure has occurred in all of them that begin like this run: the
     * checker reports it. In every other run a read may have taken a value that no write of an
     * execution gives it, which only the end of the run and the explorer can tell. The strategy
     * then takes the failure over and the main task waits ({@link Status#FAILED}) while the
     * other tasks go on: the failed main thread of a program does not stop its other threads.
     *
     * @return whether the strategy takes the failure over, or {@code null} if it does and the
     *     main task, which has not ended, has to wait for the other tasks first
     */
    private Boolean failureOfCompleteRun(Throwable failure) {
        if (over && this.failure == null && recordedByATask(failure)) {
            // The failure of a task that the runtime recorded: the task threw it before it
            // was told to stop, so in the run. If the run is an execution (no task can go
            // on, for example), the failure is one of that execution.
            if (deferred == null) {
                deferred = failure;
            }
            return true;
        }
        if (over) {
            // The strategy ended the run, and the stopped task passed through code of the
            // program on its way out (a finally block, for example). A failure from there is
            // not a failure of the execution: it is dropped. What the strategy has to report
            // for this run (a deadlock, an error of its own) it reports when the next
            // iteration starts, or when the checker ends after this one.
            LOGGER.debug("Failure after the end of the run dropped: {}", describe(failure));
            return true;
        }
        if (this.failure != null) {
            // The strategy has an error of its own to report for this run, a refused event for
            // example, and the run is no execution. The program may fail because of it (it
            // caught the exception of the refusal and went on): that failure is dropped, and
            // the check ends with the error of the strategy.
            LOGGER.debug("Failure after an error of the strategy dropped: {}", describe(failure));
            return true;
        }
        if (wellBehavedOnly) {
            return false;
        }
        if (othersFinished()) {
            if (deferred == null) {
                deferred = failure;
            }
            return true;
        }
        if (request.base == null && request.pins.isEmpty()) {
            return false;
        }
        if (mainFinished() || endedByTheProgram) {
            // The failure of another task, offered after the main task has ended (also by
            // ending the check itself, which leaves it without a finish event): no task can
            // wait for the others here. The strategy takes the failure over; whether the run
            // is an execution is decided at its end, as for a failure of the main task.
            if (deferred == null) {
                deferred = failure;
            }
            return true;
        }
        deferred = failure;
        failedMain = JmcRuntime.currentTask();
        status.put(failedMain, Status.FAILED);
        return null;
    }

    /** Whether a failure is the one the runtime recorded for a task of this iteration. */
    private static boolean recordedByATask(Throwable failure) {
        JmcRuntime.TaskFailure recorded = JmcRuntime.taskFailure();
        return recorded != null && recorded.error() == failure;
    }

    /** Whether the main task, the one task that no other task has started, has finished. */
    private boolean mainFinished() {
        for (Map.Entry<Long, Status> task : status.entrySet()) {
            if (!startedByAnother.contains(task.getKey()) && task.getValue() == Status.FINISHED) {
                return true;
            }
        }
        return false;
    }

    /** Whether every task that another task has started has finished. */
    private boolean othersFinished() {
        for (Map.Entry<Long, Status> task : status.entrySet()) {
            if (startedByAnother.contains(task.getKey()) && task.getValue() != Status.FINISHED) {
                return false;
            }
        }
        return true;
    }

    @Override
    public synchronized int exploredExecutions() {
        return wellBehavedOnly ? wellBehavedExecutions : explorer == null ? 0 : explorer.reported();
    }

    /**
     * The main task has ended the check itself. The checker calls this before it offers the
     * failure of another task, which the decision on such an offer relies on: the main task has
     * no finish event, and the offer must not be taken for a failure of the main task. What the
     * end means for the run is decided when the iteration is reset ({@link #resetIteration}),
     * after that offer.
     *
     * @return always {@code null}: what the strategy holds is reported by {@link
     *     #reportLastIteration}, with its cause
     */
    @Override
    public synchronized String endedByTheProgram() {
        endedByTheProgram = true;
        return null;
    }

    /**
     * The end of a run that the main task has cut short by ending the check itself. The events
     * so far are no execution, so the run is not judged and not given to the explorer, and that
     * a started thread was not joined is no error of it. An error of the strategy for this run
     * and a failure of the program that an earlier run has shown for certain are reported as at
     * the end of the budget ({@link #reportLastIteration}), unless the checker reports the
     * failure of a task of this run itself, which it does before.
     *
     * <p>A failure of the cut run that the strategy has taken over is kept, for that report, if
     * the run has no pinned read and no base: each of its reads has read a write that happens
     * before it or the initial value, so the failure has occurred in every execution that
     * begins like this run. In every other run a read may have taken a value that no execution
     * gives it, which only the end of the run and the explorer could tell: the failure is
     * dropped with a warning. The check then ends as incomplete, unless it ends with an error.
     *
     * <p>Not cut: a run that the strategy had ended before because no task could go on. Its
     * events are an execution, and what the stopped main task throws on its way out is not
     * code of the execution; the run is judged like every other.
     */
    private void cutByTheProgram() {
        if (over && blocked) {
            return;
        }
        if (deferred != null && !abandoned && failure == null) {
            if (request.base == null && request.pins.isEmpty() && chosenPins == 0) {
                if (certainFailure == null) {
                    certainFailure = deferred;
                }
            } else {
                LOGGER.warn(
                        "The strategy jmt did not judge a failure of the run in which the"
                                + " program ended the check: {}",
                        describe(deferred));
            }
        }
        abandoned = true;
    }

    /**
     * The scheduler calls this for the tasks that it stops before main. The event is a write,
     * or an update of an atomic object, which stores without a write event; such an update
     * counts also if it then does not store, as the value that decides this is not known here.
     */
    @Override
    public synchronized void writtenAfterTheEnd(JmcRuntimeEvent event) {
        FieldLocation location = location(event);
        if (location.isStatic()) {
            if (event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT) {
                // The event of a write of a static field follows the write.
                staticsWritten.add(location.toString());
            }
        } else if (location.instance() != null) {
            // The write of a field or an element reaches memory as well.
            objectsWritten.put(location.instance(), Boolean.TRUE);
        }
    }

    private static boolean writesOrUpdates(JmcRuntimeEvent event) {
        return event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT
                || (event.getType() == JmcRuntimeEvent.Type.READ_EVENT
                        && event.getParam("updateWrites") != null);
    }

    @Override
    public synchronized void updateEvent(JmcRuntimeEvent event)
            throws HaltTaskException, HaltExecutionException {
        if (over) {
            // Not an event of the execution; see the field.
            if (writesOrUpdates(event)) {
                writtenAfterTheEnd(event);
            }
            return;
        }
        noteAnInitializerThatRunsOnce();
        Long task = event.getTaskId();
        // Every beginning is counted here, also one that is rejected below and one of a run
        // the bound has stopped, so that every end finds its beginning. An end without one is
        // rejected before the trackers get it: theirs of the initialisers expects a beginning.
        if (event.getType() == JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT) {
            initialising.merge(task, 1, Integer::sum);
        } else if (event.getType() == JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT) {
            if (!initialising.containsKey(task)) {
                if (undecided != null) {
                    // The run is stopped; see below.
                    return;
                }
                throw refusal(event.getType(), "the strategy jmt");
            }
            // An end is that of the initialiser begun last.
            initialising.computeIfPresent(task, (t, in) -> in == 1 ? null : in - 1);
        }
        super.updateEvent(event);
        if (undecided != null) {
            // The bound has stopped the run; what its tasks do until they are stopped is no
            // event of it, and must not replace the error.
            return;
        }
        if (failedMain != null
                && !failedMain.equals(task)
                && !abandoned
                && eventsAfterFailureBound > 0
                && event.getType() != JmcRuntimeEvent.Type.FINISH_EVENT
                && ++eventsAfterFailure > eventsAfterFailureBound
                && stopReachesTaskAt(event.getType())) {
            // Taken as a run that does not end. It is stopped when its task asks to go on.
            if (failure == null) {
                failure =
                        "the strategy jmt stopped a run that did not end: after the main thread"
                                + " failed with "
                                + describe(deferred)
                                + ", the other threads performed more than "
                                + eventsAfterFailureBound
                                + " further events without finishing. It was not decided"
                                + " whether this run is an execution of the program; the failure"
                                + " of the main thread is therefore not reported as a failure of"
                                + " the program.";
                undecided = deferred;
                LOGGER.error(failure);
            }
            abandoned = true;
            return;
        }
        if (!abandoned && event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
            Long starter = event.getParam("startedBy");
            if (starter != null && !starter.equals(task) && initialising.containsKey(starter)) {
                // The thread could not run before the initialiser ends.
                throw refusal(event.getType(), "the strategy jmt inside a static initialiser");
            }
        }
        switch (event.getType()) {
            case START_EVENT:
                Long startedBy = event.getParam("startedBy");
                if (!task.equals(startedBy)) {
                    execution.start(startedBy, task);
                    startedByAnother.add(task);
                }
                status.put(task, Status.FREE);
                break;
            case FINISH_EVENT:
                finish(task);
                break;
            case JOIN_REQUEST_EVENT:
                join(task, event.getParam("waitingTask"));
                break;
            case JOIN_COMPLETE_EVENT:
            case LOCK_ACQUIRED_EVENT:
                break;
            case FAIR_BLOCKING_LOCK_ACQUIRE_EVENT:
            case UNFAIR_BLOCKING_LOCK_ACQUIRE_EVENT:
                lockRequested(task, event.getParam("instance"));
                break;
            case UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT:
                lockAttempted(task, event.getParam("instance"));
                break;
            case LOCK_RELEASE_EVENT:
                unlock(task, event.getParam("instance"));
                break;
            case WAIT_EVENT:
                waitCalled(task, event.getParam("object"));
                break;
            case WAKEUP_EVENT:
                // The task has locked the monitor again; the lock was the scheduled step.
                break;
            case NOTIFY_EVENT:
            case NOTIFY_ALL_EVENT:
                notified(
                        task,
                        event.getParam("object"),
                        event.getType() == JmcRuntimeEvent.Type.NOTIFY_ALL_EVENT);
                break;
            case READ_EVENT:
            case WRITE_EVENT:
                try {
                    if (event.getType() == JmcRuntimeEvent.Type.READ_EVENT) {
                        read(task, event);
                    } else {
                        write(task, event);
                    }
                } catch (IllegalStateException e) {
                    // An exception would end only the task of the access; the failure is
                    // reported when the iteration is over.
                    LOGGER.error("The strategy jmt stops the execution: {}", e.getMessage());
                    failure = e.getMessage();
                    abandoned = true;
                }
                break;
            case START_STATIC_INIT_EVENT:
                // The trackers have the event and keep the other tasks waiting until the
                // initialiser ends.
                if (!runsInEveryRun(event)) {
                    throw refusal(event.getType(), "the strategy jmt");
                }
                if (!isAlone(task)) {
                    throw refusal(
                            event.getType(),
                            "the strategy jmt while another thread has not finished");
                }
                break;
            case END_STATIC_INIT_EVENT:
                break;
            case HALT_EVENT:
                // A task that ends with an error of the program that nothing in it catches (an
                // assertion failure, for example) says so before it finishes. Nothing is
                // refused: the task goes on to its end, and what the error means is not
                // decided here.
                break;
            case MP_CONSTRAINT_EVENT:
                // Also recorded for the check, which then ends after this iteration: the error of the strategy alone
                // is reported at the start of the next one, and not at all in a replay.
                throw JmcRefusal.recorded(refusal(event.getType(), "the strategy jmt"));
            default:
                throw refusal(event.getType(), "the strategy jmt");
        }
    }

    /**
     * Whether the beginning of a static initialiser says that the initialiser runs at the
     * first use of its class in every run, and names the class.
     */
    private static boolean runsInEveryRun(JmcRuntimeEvent event) {
        return event.getParams() != null
                && event.getParam("class") != null
                && Boolean.TRUE.equals(event.getParam("inEveryRun"));
    }

    /** Whether every other task that has started has finished. */
    private boolean isAlone(Long task) {
        for (Map.Entry<Long, Status> other : status.entrySet()) {
            if (!other.getKey().equals(task) && other.getValue() != Status.FINISHED) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a task that is stopped at the yield of an event of this type ends. At a
     * notification the runtime drops the exception that stops the task, and after the event
     * that a lock was acquired the task does not yield; a wait passes the stop on as an
     * interrupt, which programs catch in a loop.
     */
    private static boolean stopReachesTaskAt(JmcRuntimeEvent.Type type) {
        switch (type) {
            case READ_EVENT:
            case WRITE_EVENT:
            case FAIR_BLOCKING_LOCK_ACQUIRE_EVENT:
            case UNFAIR_BLOCKING_LOCK_ACQUIRE_EVENT:
            case UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT:
                return true;
            default:
                return false;
        }
    }

    private void finish(Long task) {
        status.put(task, Status.FINISHED);
        if (!startedByAnother.contains(task)) {
            return;
        }
        int last = execution.finish(task);
        lastAction.put(task, last);
        for (Map.Entry<Long, Long> waiting : new ArrayList<>(joining.entrySet())) {
            if (waiting.getValue().equals(task)) {
                execution.join(waiting.getKey(), task, last);
                status.put(waiting.getKey(), Status.FREE);
                joining.remove(waiting.getKey());
            }
        }
    }

    private void lockRequested(Long task, Object monitor) {
        if (task.equals(holder.get(monitor))) {
            depth.merge(monitor, 1, Integer::sum);
            execution.lockAgain(task, execution.monitorName(monitor));
            return;
        }
        // The monitor gets its name now, not when the lock is scheduled.
        execution.monitorName(monitor);
        pendingLock.put(task, monitor);
        status.put(task, Status.AT_LOCK);
    }

    /**
     * A lock that does not wait ({@code tryLock}). The task that holds the monitor locks it
     * again. Any other task stands before a scheduled step, which locks the monitor if no task
     * holds it then, or fails in a period in which another task holds the monitor. Unlocks are
     * not scheduled, so such a period may have ended in this run already; the attempt can
     * fail in it as long as nothing orders the end of the period before the attempt.
     */
    private void lockAttempted(Long task, Object monitor) {
        if (task.equals(holder.get(monitor))) {
            depth.merge(monitor, 1, Integer::sum);
            execution.lockAgain(task, execution.monitorName(monitor));
            pendingAttempt.put(task, true);
            return;
        }
        execution.monitorName(monitor);
        pendingLock.put(task, monitor);
        attempting.add(task);
        status.put(task, Status.AT_LOCK);
    }

    /** Whether the attempt a task stands before can lock the monitor now. */
    private boolean canLock(Long task) {
        return !holder.containsKey(pendingLock.get(task)) && !waitsForCommitted(task);
    }

    /** The periods in which the attempt a task stands before can fail. */
    private List<Integer> periodsAround(Long task) {
        return execution.periodsAround(task, execution.monitorName(pendingLock.get(task)));
    }

    private void unlock(Long task, Object monitor) {
        if (!task.equals(holder.get(monitor))) {
            failure = "the strategy jmt: a task unlocks a monitor it does not hold";
            abandoned = true;
        } else if (depth.getOrDefault(monitor, 0) > 0) {
            depth.merge(monitor, -1, Integer::sum);
            execution.unlock(task, execution.monitorName(monitor));
        } else {
            holder.remove(monitor);
            execution.unlock(task, execution.monitorName(monitor));
        }
    }

    /**
     * A call of {@code wait}: the task unlocks the monitor as often as it has locked it. It
     * then stands before the lock of the monitor, a scheduled step that is possible when no
     * task holds the monitor and the task has been notified (see {@link #canLockAgain}). A wait
     * ends only by a notification: there is no wake-up without one, no timeout and no
     * interrupt.
     */
    private void waitCalled(Long task, Object monitor) {
        if (!task.equals(holder.get(monitor))) {
            failure = "the strategy jmt: a task waits on a monitor it does not hold";
            abandoned = true;
            return;
        }
        int again = depth.getOrDefault(monitor, 0);
        for (int i = 0; i <= again; i++) {
            execution.unlock(task, execution.monitorName(monitor));
        }
        holder.remove(monitor);
        depth.remove(monitor);
        relocking.put(task, again);
        if (failedMain != null) {
            // The unlocks above and the locks after the wait, beyond the event of the wait.
            eventsAfterFailure += 2L * again;
        }
        waitOf.put(task, waits);
        waitLog.computeIfAbsent(monitor, m -> new ArrayList<>()).add(new int[] {WAITED, waits});
        waits++;
    }

    /** A call of {@code notify} or {@code notifyAll} by the task that holds the monitor. */
    private void notified(Long task, Object monitor, boolean all) {
        if (!task.equals(holder.get(monitor))) {
            failure = "the strategy jmt: a task notifies on a monitor it does not hold";
            abandoned = true;
            return;
        }
        execution.notification(task, execution.monitorName(monitor), all);
        waitLog.computeIfAbsent(monitor, m -> new ArrayList<>())
                .add(new int[] {all ? NOTIFIED_ALL : NOTIFIED, -1});
    }

    /**
     * Whether a task that has called {@code wait} can have been notified: whether the
     * notifications of this run can have removed from the wait set of the monitor, each in
     * time, all waits that have locked the monitor again and the wait of this task. Which
     * notification removes which wait is not recorded and not chosen; the test is made again
     * at every lock after a wait. A notification of one task removes, of the waits in question
     * that are in the wait set, the one that locks the monitor again first; if all can be
     * removed in time, this rule removes them in time.
     */
    private boolean canLockAgain(Long task) {
        List<int[]> log = waitLog.get(pendingLock.get(task));
        int own = waitOf.get(task);
        Map<Integer, Integer> lockedAgainAt = new HashMap<>();
        for (int i = 0; i < log.size(); i++) {
            if (log.get(i)[0] == LOCKED_AGAIN) {
                lockedAgainAt.put(log.get(i)[1], i);
            }
        }
        lockedAgainAt.put(own, Integer.MAX_VALUE);
        Set<Integer> waiting = new HashSet<>();
        for (int[] entry : log) {
            if (entry[0] == WAITED) {
                if (lockedAgainAt.containsKey(entry[1])) {
                    waiting.add(entry[1]);
                }
            } else if (entry[0] == NOTIFIED_ALL) {
                waiting.clear();
            } else if (entry[0] == NOTIFIED) {
                Integer first = null;
                for (Integer wait : waiting) {
                    if (first == null || lockedAgainAt.get(wait) < lockedAgainAt.get(first)) {
                        first = wait;
                    }
                }
                waiting.remove(first);
            } else if (waiting.contains(entry[1])) {
                return false;
            }
        }
        return !waiting.contains(own);
    }

    /**
     * Refuses an event the strategy does not support. The refusal is an error of the strategy
     * for the check, reported when the iteration is over, and the run is abandoned; the
     * returned exception is for the task of the event. The exception alone is not enough: thrown
     * to a task other than the main task it only ends that task, and a program can catch it.
     *
     * <p>The check ends with this error also if the run is one the strategy made to answer a
     * question of its exploration and is no execution of the program.
     */
    private JmcUnsupportedEventException refusal(JmcRuntimeEvent.Type type, String by) {
        JmcUnsupportedEventException exception = new JmcUnsupportedEventException(type, by);
        if (refused == null) {
            refused = exception.getMessage();
            LOGGER.error("The strategy jmt stops the execution: {}", refused);
        }
        if (failure == null) {
            failure = refused;
        }
        abandoned = true;
        return exception;
    }

    private void join(Long task, Long joined) {
        Integer last = lastAction.get(joined);
        if (last != null) {
            execution.join(task, joined, last);
        } else if (status.containsKey(joined)) {
            joining.put(task, joined);
            status.put(task, Status.AT_JOIN);
        } else {
            throw refusal(
                    JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT,
                    "the strategy jmt: the joined thread is not started");
        }
    }

    private static FieldLocation location(JmcRuntimeEvent event) {
        return new FieldLocation(
                event.getParam("instance"), event.getParam("owner"), event.getParam("name"));
    }

    /** One way a read of a non-volatile field can get its value. */
    private static final class ReadOption {
        /** The write read if it happens before the read; unused for a pin. */
        final JmtExecution.Write justified;

        /** The pin, or {@code null} for a read of a write that happens before it. */
        final RunRequest.Pin pin;

        /** Whether the pin is chosen by the strategy, not given by the request. */
        final boolean chosen;

        ReadOption(JmtExecution.Write justified, RunRequest.Pin pin, boolean chosen) {
            this.justified = justified;
            this.pin = pin;
            this.chosen = chosen;
        }
    }

    private void read(Long task, JmcRuntimeEvent event) {
        FieldLocation location = location(event);
        if (!execution.isKnown(location)) {
            rejectIfWrittenBefore(location);
            if (location.isStatic() && staticsWrittenBefore.contains(location.toString())) {
                // Reported when the iteration is over: an exception thrown here would end
                // only the task that reads.
                if (failure == null) {
                    failure =
                            "the strategy jmt cannot tell the initial value of the static"
                                    + " field "
                                    + location
                                    + ": an earlier run has written it, and static fields"
                                    + " keep their values between runs. Assign the field at"
                                    + " the start of the test method.";
                    staleMemory = true;
                }
                abandoned = true;
            }
            // No write of this run has reached memory yet: memory holds the initial value.
            execution.register(location, task, location.instance(), true, location.load());
        }
        if (location.isVolatile()) {
            pendingAccess.put(task, event);
            status.put(task, Status.AT_VOLATILE_ACCESS);
            return;
        }
        ActionKey key = execution.nextKey(task, ActionKey.Kind.READ, execution.name(location));
        List<ReadOption> options = new ArrayList<>();
        RunRequest.Pin given = request.pins.get(key);
        if (given != null) {
            options.add(new ReadOption(null, given, false));
        } else {
            for (JmtExecution.Write w : execution.plainReadOptions(task, location)) {
                options.add(new ReadOption(w, null, false));
            }
            if (request.base != null
                    && request.base.reads.contains(key)
                    && !request.committed.contains(key)) {
                // An extension: the read may become unjustified by reading a write of the
                // base execution with the value it has there.
                for (ActionKey w : request.base.writes) {
                    // A write that already happens before this read cannot be the source of
                    // an unjustified read: the end of the run would reject the pin.
                    if (w.kind == ActionKey.Kind.WRITE
                            && w.location.equals(key.location)
                            && !execution.precedesNext(task, w)) {
                        RunRequest.Pin pin =
                                new RunRequest.Pin(
                                        w,
                                        request.base.valueWritten.get(w),
                                        request.base.valueName.get(w));
                        options.add(new ReadOption(null, pin, true));
                    }
                }
            }
        }
        ReadOption option = options.get(trail.choose(options.size()));
        if (option.pin == null) {
            Object value = execution.plainRead(task, location, option.justified);
            pendingValue.put(task, new ReadValue(value));
            return;
        }
        if (option.chosen) {
            chosenPins++;
        }
        pendingRead.put(task, new PendingRead(location, option.pin));
        status.put(task, Status.AT_PINNED_READ);
        if (!completePinnedRead(task)) {
            // The wait excludes orders of the other tasks' actions, and can end in a run that
            // is abandoned. The log is not the verdict: the report of the check has to say it.
            JmcRuntime.noteEndedByALimit(WAITING_READS);
        }
    }

    /** A pinned read whose task waits for the object to read. */
    private static final class PendingRead {
        final FieldLocation location;
        final RunRequest.Pin pin;

        PendingRead(FieldLocation location, RunRequest.Pin pin) {
            this.location = location;
            this.pin = pin;
        }
    }

    /**
     * Performs the pinned read a task waits at, if the value of its pin can be read in this
     * run by now.
     *
     * @return whether the read was performed
     */
    private boolean completePinnedRead(Long task) {
        PendingRead read = pendingRead.get(task);
        RunRequest.Pin usable = inThisRun(read.pin);
        if (usable == null) {
            return false;
        }
        pendingRead.remove(task);
        execution.pinnedRead(task, read.location, usable);
        pendingValue.put(task, new ReadValue(usable.value));
        status.put(task, Status.FREE);
        return true;
    }

    /**
     * The state of every task that has not finished, in the order of the tasks: for a task at a
     * pinned read the field, the write that the read has to take, and the state of the task of
     * that write. A field is named by its class and its name, a write by its key in the run, and
     * a monitor by its number in the run; a key can contain the task that used the object first
     * in the run, so two runs abandoned in the same state can have different texts.
     */
    private String waitingTasks() {
        StringBuilder text = new StringBuilder();
        for (Long task : new TreeSet<>(status.keySet())) {
            Status state = status.get(task);
            if (state == Status.FINISHED) {
                continue;
            }
            if (text.length() > 0) {
                text.append("; ");
            }
            text.append("task ").append(task).append(' ');
            PendingRead read = pendingRead.get(task);
            if (state == Status.AT_PINNED_READ && read != null) {
                long writer = read.pin.source.task;
                text.append("waits to read ")
                        .append(read.location)
                        .append(" from the write ")
                        .append(read.pin.source)
                        .append(" of task ")
                        .append(writer)
                        .append(", which ")
                        .append(stateText(writer));
            } else {
                text.append(stateText(task));
            }
        }
        return text.toString();
    }

    /** The state of a task, with the monitor or the task that it waits for. */
    private String stateText(Long task) {
        Status state = status.get(task);
        if (state == null) {
            return "has not started";
        }
        switch (state) {
            case FREE:
                return "may run";
            case AT_VOLATILE_ACCESS:
                return "stands before a volatile access";
            case AT_LOCK:
                Object monitor = pendingLock.get(task);
                String name = execution.monitorName(monitor);
                if (relocking.containsKey(task) && !canLockAgain(task)) {
                    return "waits for a notification on " + name;
                }
                Long holding = holder.get(monitor);
                return holding == null
                        ? "stands before the lock of " + name
                        : "waits for " + name + ", which task " + holding + " holds";
            case AT_JOIN:
                return "waits at a join of task " + joining.get(task);
            case AT_PINNED_READ:
                return "waits at a pinned read";
            case FAILED:
                return "has ended with a failure";
            default:
                return "has finished";
        }
    }

    /**
     * A pin with a value that can be read in this run: the pin itself if its value means the
     * same in every run; otherwise a pin with the object its write has written in this run, or
     * {@code null} if that write has not been executed yet.
     */
    private RunRequest.Pin inThisRun(RunRequest.Pin pin) {
        if (KeyedExecution.isPlainValue(pin.value)) {
            return pin;
        }
        JmtExecution.Write written = execution.writeOf(pin.source);
        return written == null ? null : new RunRequest.Pin(pin.source, written.value, pin.name);
    }

    private void write(Long task, JmcRuntimeEvent event) {
        FieldLocation location = location(event);
        if (location.isStatic()) {
            staticsWritten.add(location.toString());
        }
        if (!location.isStatic() && location.instance() != null) {
            objectsWritten.put(location.instance(), Boolean.TRUE);
        }
        if (!execution.isKnown(location)) {
            rejectIfWrittenBefore(location);
            // The event of a write of an instance field precedes the write; the event of a
            // write of a static field follows it, so the initial value is lost.
            boolean before = !location.isStatic();
            execution.register(
                    location, task, location.instance(), before, before ? location.load() : null);
        }
        if (location.isVolatile()) {
            pendingAccess.put(task, event);
            status.put(task, Status.AT_VOLATILE_ACCESS);
        } else {
            Object value = event.getParam("newValue");
            written(execution.plainWrite(task, location, value), value);
        }
    }

    /** In a search for extensions, a committed write has to keep its value of the base. */
    private void written(ActionKey key, Object value) {
        if (request.base != null
                && request.committed.contains(key)
                && (!request.base.actions.contains(key)
                        || !request.base.valueName.get(key).equals(execution.valueName(value)))) {
            abandoned = true;
        }
    }

    @Override
    public synchronized SchedulingChoice<?> nextTask() {
        if (over || abandoned) {
            return endRun();
        }
        Set<Long> active = getActiveTasks();
        List<Long> atAccess = new ArrayList<>();
        boolean waiting = false;
        boolean atRead = false;
        boolean atHeldMonitor = false;
        for (Long task : new TreeSet<>(status.keySet())) {
            if (!active.contains(task)) {
                continue;
            }
            if (status.get(task) == Status.AT_PINNED_READ && !completePinnedRead(task)) {
                atRead = true;
            }
            if (status.get(task) == Status.FREE) {
                return resume(task);
            }
            if (status.get(task) == Status.AT_VOLATILE_ACCESS && !waitsForCommitted(task)) {
                waiting = true;
                atAccess.add(task);
            } else if (status.get(task) == Status.AT_VOLATILE_ACCESS) {
                waiting = true;
            } else if (status.get(task) == Status.AT_LOCK) {
                if (attempting.contains(task)) {
                    waiting = true;
                    if (canLock(task) || !periodsAround(task).isEmpty()) {
                        atAccess.add(task);
                    }
                } else if (holder.containsKey(pendingLock.get(task))
                        || (relocking.containsKey(task) && !canLockAgain(task))) {
                    // The task waits for a monitor that is held, or for a notification.
                    atHeldMonitor = true;
                } else {
                    waiting = true;
                    if (!waitsForCommitted(task)) {
                        atAccess.add(task);
                    }
                }
            }
        }
        if (atAccess.isEmpty()) {
            if (atRead && !waiting) {
                // A pinned read waits for an object that no task can write any more.
                unsupportedPins++;
                unsupportedPinRuns.merge(waitingTasks(), 1, Integer::sum);
                abandoned = true;
                return endRun();
            }
            if (waiting) {
                // Every access that could be next has to follow a committed access of the
                // base that this run cannot perform: the run is not an extension.
                abandoned = true;
                return endRun();
            }
            if (atHeldMonitor && !wellBehavedOnly) {
                // Every task that has not finished waits for a monitor, for a notification
                // or at a join.
                blocked = true;
                return endRun();
            }
            if (atHeldMonitor) {
                if (request.base == null && request.pins.isEmpty()) {
                    failure =
                            "Deadlock: every task that has not finished waits for a monitor"
                                    + " or for a notification";
                    LOGGER.error(failure);
                } else {
                    blockedRuns++;
                }
                abandoned = true;
                return endRun();
            }
            for (Long task : active) {
                if (status.get(task) == Status.FAILED) {
                    if (!othersFinished()) {
                        // What is left waits at joins that cannot end: no task can go on, and
                        // the events of the run are an execution, for the explorer to decide.
                        blocked = true;
                        return endRun();
                    }
                    // The run is complete: the main task goes on, out of the test method.
                    return SchedulingChoice.task(task);
                }
            }
            return null;
        }
        try {
            Long task = atAccess.get(trail.choose(atAccess.size()));
            if (status.get(task) == Status.AT_LOCK) {
                boolean attempt = attempting.contains(task);
                // An attempt locks the monitor or fails in one of the periods in which
                // another task holds the monitor.
                List<Integer> periods = attempt ? periodsAround(task) : List.of();
                int locks = !attempt || canLock(task) ? 1 : 0;
                int choice = trail.choose(locks + periods.size());
                Object monitor = pendingLock.remove(task);
                attempting.remove(task);
                if (choice < locks) {
                    execution.lock(task, execution.monitorName(monitor));
                    holder.put(monitor, task);
                    Integer again = relocking.remove(task);
                    if (again != null) {
                        // The lock after a wait: the task locks the monitor as often as it
                        // had locked it before the wait.
                        for (int i = 0; i < again; i++) {
                            execution.lockAgain(task, execution.monitorName(monitor));
                        }
                        if (again > 0) {
                            depth.put(monitor, again);
                        }
                        waitLog.get(monitor).add(new int[] {LOCKED_AGAIN, waitOf.remove(task)});
                    }
                    if (attempt) {
                        pendingAttempt.put(task, true);
                    }
                } else {
                    execution.fail(
                            task, execution.monitorName(monitor), periods.get(choice - locks));
                    pendingAttempt.put(task, false);
                }
                status.put(task, Status.FREE);
                return resume(task);
            }
            JmcRuntimeEvent access = pendingAccess.remove(task);
            FieldLocation location = location(access);
            if (access.getType() == JmcRuntimeEvent.Type.WRITE_EVENT) {
                Object value = access.getParam("newValue");
                written(execution.volatileWrite(task, location, value), value);
            } else if (updates(access, location)) {
                Object old = execution.volatileValue(location);
                UnaryOperator<Object> newValue = access.getParam("updateValue");
                Object value = newValue.apply(old);
                if (!location.isStatic() && location.instance() != null) {
                    // An update that succeeds stores without a write event.
                    objectsWritten.put(location.instance(), Boolean.TRUE);
                }
                written(execution.volatileUpdate(task, location, value), value);
                pendingValue.put(task, new ReadValue(old));
            } else {
                pendingValue.put(task, new ReadValue(execution.volatileRead(task, location)));
            }
            status.put(task, Status.FREE);
            return resume(task);
        } catch (IllegalStateException e) {
            // An exception would end the scheduler thread; stop the execution instead.
            LOGGER.error("The strategy jmt stops the execution: {}", e.getMessage());
            failure = e.getMessage();
            return endRun();
        }
    }

    /**
     * In a search for extensions, the committed accesses to volatile fields and the committed
     * locks of monitors keep the order they have in the base. Whether the pending access or
     * lock of a task is committed and a committed one that precedes it in the base has not
     * been performed in this run.
     */
    private boolean waitsForCommitted(Long task) {
        if (request.base == null) {
            return false;
        }
        ActionKey key;
        if (status.get(task) == Status.AT_LOCK) {
            String monitor = execution.monitorName(pendingLock.get(task));
            key = execution.nextKey(task, ActionKey.Kind.LOCK, monitor);
        } else {
            JmcRuntimeEvent access = pendingAccess.get(task);
            ActionKey.Kind kind =
                    access.getType() == JmcRuntimeEvent.Type.WRITE_EVENT
                            ? ActionKey.Kind.WRITE
                            : updates(access, location(access))
                                    ? ActionKey.Kind.UPDATE
                                    : ActionKey.Kind.READ;
            key = execution.nextKey(task, kind, execution.name(location(access)));
        }
        Integer own = request.base.position.get(key);
        if (own == null || !request.committed.contains(key)) {
            return false;
        }
        for (ActionKey other : request.committed) {
            Integer position = request.base.position.get(other);
            if (position != null && position < own && !execution.has(other)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the pending access of a task to a volatile field is an update if it is performed
     * now: the event says for the value it would read that the operation writes the field.
     */
    private boolean updates(JmcRuntimeEvent access, FieldLocation location) {
        Predicate<Object> writes = access.getParam("updateWrites");
        return writes != null && writes.test(execution.volatileValue(location));
    }

    private SchedulingChoice<?> resume(Long task) {
        Boolean locked = pendingAttempt.remove(task);
        if (locked != null) {
            return SchedulingChoice.task(task, new PrimitiveValue(locked));
        }
        ReadValue value = pendingValue.remove(task);
        return value == null ? SchedulingChoice.task(task) : SchedulingChoice.task(task, value);
    }

    /**
     * Ends the run: all tasks are stopped. From here on the events of the run are fixed; see
     * {@link #over}.
     */
    private SchedulingChoice<?> endRun() {
        over = true;
        return SchedulingChoice.blockExecution();
    }
}
