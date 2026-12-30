package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.MpHarnessAccess;
import org.mpi_sws.jmc.api.mp.MpHarnessAccess.BodyEnd;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.CallMarks;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The strategy that the runtime sees in a {@link CutoffRun}. It holds the lifecycle of the run (the verdict, the
 * phases, the gate, the processes and their threads, the answers given to them) and asks an <em>engine</em>, another
 * strategy, which process goes on with which answer. The engine for {@code must} is {@link MustStrategy}, made by its
 * constructor for this mode; the contract between the two is DESIGN-A 4.8.
 *
 * <p><b>What an engine must do.</b> It is entered only through an open gate and if nothing was latched just before.
 * The caller of the run can latch at any time (a time limit), so also while the engine is inside, or between its choice
 * and the commit of the answer; the engine must not rely on the absence of a later commit. That the first verdict is
 * never replaced is what holds.
 * <ul>
 *   <li>{@code initIteration}: for each iteration but the first, take the next piece of work and call {@link
 *       #itemTaken} as soon as it is off the worklist; {@link #itemDropped} if it needs no iteration; if there is
 *       none, {@code throw control.exhausted()}. The first iteration is the root item, noted here.
 *   <li>{@code updateEvent}: it gets main's start, creations, starts, requests, checkpoints and the ends of processes.
 *       The program's guards are to be tested by {@link #holds}, and all other code of the program is to be run by
 *       {@link #evaluate}; after each, {@link #latched} is to be tested before the value is used.
 *   <li>{@code confirmFailure}, for a {@link CutoffEngine}: asked before a failure of the program becomes the verdict.
 *       If it confirms, it hands over the causal prefix by {@link #failurePrefix} first.
 *   <li>{@code failed}, for a {@link CutoffEngine} in a declaration check ({@link #bound} positive): a confirmed
 *       failure ends its process only, and this call takes the place of the end event.
 *   <li>{@code nextTask}: asked only after the initialiser has returned. It returns a process with an open request, or
 *       one at its start, with the answer; or {@code SchedulingChoice.blockTask(1L)} to end the iteration, only if
 *       every process stands at a request or has ended. If some are not continued because of a cutoff, it names them by
 *       {@link #cut} just before. It never resumes task 1 and never returns {@code null}.
 * </ul>
 * Whatever an engine throws makes the run inconclusive.
 */
@JmcIgnoreInstrumentation
final class RunControl implements SchedulingStrategy, TrustedFailures {

    private static final long MAIN = 1L;

    // ---------------------------------------------------------------- phases

    /** The parts of a check that have a limit each. After the check the caller waits under a deadline of its own. */
    enum PhaseKind { SETUP, ITERATION, TEARDOWN }

    /** A phase and when it began ({@code System.nanoTime}). */
    private record Phase(PhaseKind kind, long since) {}

    private volatile Phase phase;

    // ---------------------------------------------------------------- the run

    private final CutoffRun.Options options;
    /**
     * For the bounded next-action consistency check (DESIGN-A 4.6), the number of events of its own after which a
     * process is held; 0 for a cutoff run.
     */
    private final int bound;
    /** Whether a Java agent is present: then the run gives no conclusive verdict. */
    private final boolean isolation;
    /**
     * The verdict; the first one wins and is never replaced (R7). The verdict of the {@link CutoffRun.Result} is that
     * of {@link #lastVerdict}, which differs in one case: this field stays SAFE if a plain thread calls JMC after SAFE
     * was decided, and the result says CALLER.
     */
    private final AtomicReference<Verdict> verdict = new AtomicReference<>();
    /** Whether a thread that is no process has called JMC, also after a verdict was latched. */
    private volatile boolean called;
    /** Admission of callbacks (R7). */
    private final CallbackGate gate = new CallbackGate();
    /** Set on the check thread when the checker makes its strategy. */
    private volatile SchedulingStrategy engine;
    private volatile Thread checkThread;
    /** Finds plain threads of the program; {@code null} if this control is driven without a {@link CutoffRun}. */
    private volatile PlainThreads plainThreads;

    /** How often the calling thread is inside an evaluation of program code. */
    private final ThreadLocal<int[]> evaluating = ThreadLocal.withInitial(() -> new int[1]);

    // ---------------------------------------------------------------- the certificate's fields

    // Each is written by the check thread only, at one place: initialisedOnce in initialised(); itemInProgress in
    // itemTaken/itemDropped (engine), at the first iteration, and after the count in resetIteration; exhausted in
    // exhausted() (engine), cleared after a normal return of the engine's initIteration; allNoted in drainPrevious. The
    // caller of the run adds the rest.
    /** The item of the first iteration. */
    private static final Object ROOT = new Object();
    private volatile boolean initialisedOnce;
    private volatile Object itemInProgress;
    private volatile boolean exhausted;
    /** Whether the engine's {@code initIteration} runs: the only time at which it may declare exhaustion. */
    private volatile boolean askingForWork;
    private volatile boolean allNoted;

    // ---------------------------------------------------------------- the iteration

    /** The current iteration, from 1; 0 before the first. */
    private volatile long iteration;
    /** The last iteration whose end was decided; written before {@code nextTask} returns that decision (R6). */
    private volatile long endedIteration;
    /** Whether the initialiser of this iteration has returned. From then on task 1 is never resumed (R10). */
    private volatile boolean initialised;
    /** Whether an iteration began and was not yet counted. Check thread only. */
    private boolean running;
    /** Whether the check is between a normal return of {@code initIteration} and the reset after it. */
    private volatile boolean iterationOpen;
    /** The marks of main in this iteration (R2); check thread only. */
    private CallMarks mainMarks = new CallMarks();
    private long complete;
    private long blocked;
    /** Those of {@link #blocked} in which every process that has not ended is at a failed assume (DESIGN-A 4.3). */
    private long assumeOnly;
    /** Iterations that ended with a process cut (DESIGN-A 4.8 (12)). */
    private long cutIterations;

    /**
     * Where a process stands. Created, then waiting (started, before its body), then running and at a request in turn,
     * then ended.
     */
    private enum Status { CREATED, WAITING, RUNNING, HELD, ENDED }

    /** A process of the current iteration; guarded by {@link #processes}. */
    private static final class Proc {
        final String role;
        Status status = Status.CREATED;
        /** The thread that raised the start event; written once. */
        Thread thread;
        /** The requests raised so far; 0 stands for the wait before the body. */
        long requests;
        /** The answer given and not yet confirmed: whether there is one, to which request, and the object. */
        boolean committed;
        long committedRequest;
        Object committedAnswer;
        /** Whether the last request is a failed assume; it is never answered. */
        boolean assume;

        Proc(String role) {
            this.role = role;
        }
    }

    /** The processes of the current iteration by task id; its own lock. */
    private final TreeMap<Long, Proc> processes = new TreeMap<>();
    /** The roles of the processes of the first iteration, in the order of creation; check thread only. */
    private List<String> inventory;
    /** The processes that the engine named as cut in this iteration; guarded by {@link #processes}. */
    private Set<Long> cut = Set.of();
    /** The engine's part of the failure record. Set and used within one callback, on the thread of the process. */
    private FailureRecord.Prefix prefix;
    /** The record of the last confirmed failure; written before the verdict. It counts only if that is UNSAFE. */
    private volatile FailureRecord failure;
    /** The one model of the program's messages; guarded by {@link #processes}. */
    private CommunicationModel model;

    /** A process thread that raised a start event. Compared by identity. */
    private static final class Noted {
        final long iteration;
        final long process;
        final Thread thread;

        Noted(long iteration, long process, Thread thread) {
            this.iteration = iteration;
            this.process = process;
            this.thread = thread;
        }
    }

    /** The process threads not yet seen to have ended. */
    private final Queue<Noted> noted = new ConcurrentLinkedQueue<>();

    /** In place of an answer: no answer is committed. Returned by {@link #commitForTesting} only. */
    static final Object NO_COMMIT = new Object();

    /** Maps the committed answer, for tests of the confirmation (R13); {@code null} outside tests. */
    static volatile UnaryOperator<Object> commitForTesting;

    RunControl(CutoffRun.Options options, boolean isolation) {
        this(options, isolation, 0);
    }

    /** The control of a declaration check if {@code bound} is positive, of a cutoff run if it is 0. */
    RunControl(CutoffRun.Options options, boolean isolation, int bound) {
        this.options = options;
        this.isolation = isolation;
        this.bound = bound;
    }

    /** Sets the engine; called once, on the check thread, by the checker's strategy constructor. */
    void engine(SchedulingStrategy e) {
        engine = e;
    }

    // ---------------------------------------------------------------- the declaration check (DESIGN-A 4.6)

    /** The segments that have begun and are not complete, by process. The caller may read any time. */
    private final Map<Long, DeclarationCheck.Truncated> open = new ConcurrentSkipListMap<>();
    /** The segment that begins if the engine's choice is committed. In a scheduling step only: no two run at once. */
    private DeclarationCheck.Truncated next;
    /** The failures seen; guarded by itself. */
    private final Map<DeclarationCheck.Failure, Long> failuresSeen = new LinkedHashMap<>();
    /** Written before the verdict; it counts only if that has the reason DECLARATION. */
    private volatile DeclarationCheck.Inconsistency inconsistency;
    // Written under the engine's lock only.
    private volatile long segments;
    private volatile long keys;
    private volatile long declarations;

    /** The bound of a declaration check; 0 in a cutoff run. */
    int bound() {
        return bound;
    }

    /** The role of a process of this iteration. */
    String role(long task) {
        synchronized (processes) {
            return processes.get(task).role;
        }
    }

    /**
     * The engine is about to choose a process, whose next segment comes after {@code events} events of its own. It has
     * begun once the answer is committed ({@link #commit}).
     */
    void segmentChosen(long process, int events) {
        next = new DeclarationCheck.Truncated(process, iteration, events);
    }

    /** The segment of a process is complete: its last declaration and its end are known. */
    void segmentCompleted(long process) {
        open.remove(process);
    }

    /** A complete segment was compared with the tables. */
    void segmentCompared() {
        segments = segments + 1;
    }

    /** The sizes of the two tables. */
    void tables(long keyEntries, long declarationEntries) {
        keys = keyEntries;
        declarations = declarationEntries;
    }

    /** Records a confirmed failure of the program, which does not end the check. */
    private void failureSeen(long process, String failureClass, int events) {
        synchronized (failuresSeen) {
            failuresSeen.merge(new DeclarationCheck.Failure(process, failureClass, events, 0), 1L, Long::sum);
        }
    }

    /**
     * Ends the check: two segments under one key differ. The latch only stops the run; {@link
     * CutoffRun#checkDeclarations} gives the result. With an agent the difference cannot be attributed, and neither can
     * it if JMC has a refusal on record.
     */
    void inconsistentSegments(DeclarationCheck.Inconsistency i) {
        if (isolation) {
            // Only if nothing came before: an earlier limit or refusal stays the reason.
            latch(Verdict.unknown(Verdict.Reason.ISOLATION_RUN, i.process(), null,
                    "two segments differ in a run with a Java agent"));
            return;
        }
        String refused = JmcRefusal.refused();
        if (refused != null) {
            latch(Verdict.Reason.REFUSED, refused);
            return;
        }
        inconsistency = i;
        latch(Verdict.unknown(Verdict.Reason.DECLARATION, i.process(), null, "two segments under one key differ"));
    }

    DeclarationCheck.Inconsistency inconsistency() {
        return inconsistency;
    }

    List<DeclarationCheck.Truncated> truncated() {
        return List.copyOf(open.values());
    }

    List<DeclarationCheck.Failure> failuresSeen() {
        synchronized (failuresSeen) {
            List<DeclarationCheck.Failure> all = new ArrayList<>();
            failuresSeen.forEach((f, n) ->
                    all.add(new DeclarationCheck.Failure(f.process(), f.failureClass(), f.events(), n)));
            return all;
        }
    }

    long segments() {
        return segments;
    }

    long keys() {
        return keys;
    }

    long declarations() {
        return declarations;
    }

    // ---------------------------------------------------------------- verdict and phases

    /**
     * Records a verdict if there is none yet. With an agent a failure is recorded as inconclusive: calls that the
     * agent inserts are not marked, so it cannot be told from a failure of JMC.
     *
     * @return whether it was recorded
     */
    boolean latch(Verdict v) {
        Verdict effective = v;
        if (isolation && v.kind() != Verdict.Kind.UNKNOWN) {
            effective = Verdict.unknown(Verdict.Reason.ISOLATION_RUN, v.process(), v.failureClass(),
                    v.kind() == Verdict.Kind.UNSAFE ? "a process failed in a run with a Java agent"
                            : "exhausted in a run with a Java agent; no isolation check is made yet");
        }
        return verdict.compareAndSet(null, effective);
    }

    private void latch(Verdict.Reason reason, String detail) {
        latch(Verdict.unknown(reason, detail));
    }

    private void engineFault(String where, Throwable t) {
        latch(Verdict.unknown(Verdict.Reason.ENGINE, 0, t.getClass().getName(), where));
    }

    Verdict verdict() {
        return verdict.get();
    }

    boolean latched() {
        return verdict.get() != null;
    }

    /** Begins a phase. The set-up is begun by the caller of the run, the others by the check thread. */
    void phase(PhaseKind kind) {
        phase = new Phase(kind, System.nanoTime());
    }

    /** The phase whose limit has passed, or {@code null} (R8). */
    PhaseKind overdue() {
        Phase p = phase;
        long limit = switch (p.kind()) {
            case SETUP -> options.setupMillis();
            case ITERATION -> options.iterationMillis();
            case TEARDOWN -> options.drainMillis();
        };
        return System.nanoTime() - p.since() >= TimeUnit.MILLISECONDS.toNanos(limit) ? p.kind() : null;
    }

    // ---------------------------------------------------------------- for the engine

    /** An item was taken off the worklist: from now on it is open work, until its iteration was counted. */
    void itemTaken(Object item) {
        if (itemInProgress != null) {
            latch(Verdict.Reason.ENGINE, "an item was taken while another was in progress");
            return;
        }
        itemInProgress = item;
    }

    /** The item in progress needs no iteration. */
    void itemDropped() {
        itemInProgress = null;
    }

    /**
     * The worklist is empty; to be thrown by the engine from {@code initIteration}, and only then. A declaration at any
     * other time, e.g. in {@code teardown}, or without the throw makes the run inconclusive.
     */
    HaltCheckerException exhausted() {
        if (askingForWork) {
            exhausted = true;
        } else {
            latch(Verdict.Reason.ENGINE, "exhaustion declared outside initIteration");
        }
        return HaltCheckerException.ok();
    }

    /** Makes the run inconclusive because of something in the program that is not supported. The caller returns. */
    void refuse(String what) {
        latch(Verdict.Reason.REFUSED, what);
    }

    /**
     * Makes the run inconclusive because a cutoff test found equal keys with different actions: a declared state does
     * not determine the behaviour (DESIGN-A 3.1, 4.8 (9)). The caller returns.
     */
    void inconsistentDeclaration(long process) {
        latch(Verdict.unknown(Verdict.Reason.DECLARATION, process, null,
                "declaration inconsistent: equal states and answers, different actions"));
    }

    /** Makes the run inconclusive because a process did not repeat what it did before. The caller returns. */
    void drift(long process, String what) {
        latch(Verdict.unknown(Verdict.Reason.DRIFT, process, null, what));
    }

    /** The event budget of the options, for the engine's test before it adds an event (DESIGN-A 4.8 (13)). */
    long maxEvents() {
        return options.maxEvents();
    }

    /**
     * Makes the run inconclusive because an enabled request would add an event beyond the budget (DESIGN-A 4.8 (13)).
     * The work in progress stays open. The caller returns.
     */
    void budgetPassed(long process) {
        latch(Verdict.unknown(Verdict.Reason.BUDGET, process, null,
                "event budget of " + options.maxEvents() + " used up"));
    }

    /**
     * Names the processes that are not continued in this iteration because their last event is a cutoff; called by the
     * engine right before it ends the iteration (DESIGN-A 4.8 (12)); in a declaration check, because they have as many
     * events as the bound. The set is copied, and kept until the iteration is
     * counted. That each stands at a request is tested; that its last event is a cutoff is not, and cannot be here.
     */
    void cut(Set<Long> named) {
        synchronized (processes) {
            cut = Set.copyOf(named);
            for (long task : cut) {
                Proc p = processes.get(task);
                if (p == null || p.status != Status.HELD) {
                    latch(Verdict.unknown(Verdict.Reason.ENGINE, task, null, "a process was cut that is not held"));
                }
            }
        }
    }

    /** Takes the engine's part of the failure record, from {@code confirmFailure} only (DESIGN-A 4.8 (8) (e)). */
    void failurePrefix(FailureRecord.Prefix p) {
        prefix = p;
    }

    /**
     * Runs a computation that calls code of the program other than a guard, such as {@code equals} or {@code hashCode}
     * of a message (DESIGN-A 4.8 (9)). Whatever it throws, or a call of JMC in it, makes the run inconclusive.
     *
     * <p>The computation may only compute and return a value; it must not change the engine's state. If {@link
     * #latched} is true afterwards, the value returned is no result.
     *
     * @param computation the computation
     * @param onFailure the value to return if it throws
     */
    <T> T evaluate(Supplier<T> computation, T onFailure) {
        int[] depth = evaluating.get();
        depth[0]++;
        try {
            return computation.get();
        } catch (Throwable t) {
            latch(Verdict.unknown(Verdict.Reason.EVALUATION, 0, t.getClass().getName(),
                    "code of the program that JMC evaluates threw"));
            return onFailure;
        } finally {
            depth[0]--;
        }
    }

    /**
     * Tests a guard of the program. A guard that throws or calls JMC makes the run inconclusive; it is then taken as
     * not satisfied.
     */
    boolean holds(Predicate<MpMessage> guard, MpMessage message) {
        int[] depth = evaluating.get();
        depth[0]++;
        try {
            return guard.test(message);
        } catch (Throwable t) {
            latch(Verdict.unknown(Verdict.Reason.EVALUATION, 0, t.getClass().getName(), "a guard threw"));
            return false;
        } finally {
            depth[0]--;
        }
    }

    // ---------------------------------------------------------------- TrustedFailures

    @Override
    public boolean active() {
        return gate.isOpen();
    }

    @Override
    public boolean usesCheckpoints() {
        return gate.isOpen();
    }

    @Override
    public boolean refuseCallInEvaluation() {
        if (evaluating.get()[0] == 0) {
            return false;
        }
        latch(Verdict.Reason.EVALUATION, "a guard, equals or hashCode called JMC");
        return true;
    }

    /**
     * Latches CALLER for a plain thread of the program, with the gate open or closed. The checks come from the thread
     * itself: not from the runtime's current task, which may be another one or none.
     */
    @Override
    public void noteCaller() {
        if (evaluating.get()[0] == 0 && MpHarnessAccess.current() == null && mainMarks() == null) {
            called = true;
            latch(Verdict.Reason.CALLER, "a call of JMC by a thread that is no process");
        }
    }

    /**
     * The verdict to be given. A thread that is no process may have called JMC after SAFE was decided: until this last
     * look, SAFE is not given then, although {@link #verdict()} stays SAFE.
     */
    Verdict lastVerdict() {
        Verdict v = verdict();
        return called && v.kind() == Verdict.Kind.SAFE
                ? Verdict.unknown(Verdict.Reason.CALLER, "a call of JMC by a thread that is no process") : v;
    }

    /**
     * Latches REFUSED with the text of the runtime. The checker looks at its record only after the iteration, when a
     * failure of a process is latched, and the failure can come from the refusal: the program got an exception that it
     * does not get in Java, or went on without its event.
     *
     * <p>Takes no lock, since the caller can be any thread, also one in a scheduling step.
     *
     * <p>A refusal that comes here after the verdict was latched, or after the result was made, changes nothing. For
     * UNSAFE the failure came first (R7). For SAFE every process had ended, so the refused thread is a plain one, and
     * what it does then is in no execution. If it was refused in an execution, or before the check ended, it was
     * running at the look before the latch ({@link JmcRefusal#plainThreadLeft}), which either waits until it has come
     * here or refuses the run.
     */
    @Override
    public void noteRefusal(String refusal) {
        // One volatile read after the first verdict: JMC calls this for every event of a thread that it refuses.
        if (!latched()) {
            latch(Verdict.Reason.REFUSED, refusal);
        }
    }

    @Override
    public long iteration() {
        return iteration;
    }

    @Override
    public CallMarks mainMarks() {
        return Thread.currentThread() == checkThread && iterationOpen && !initialised ? mainMarks : null;
    }

    /**
     * R4: true iff the caller is the registered, running process, an answer was committed for its last request and not
     * confirmed before, and {@code answer} is that very object. The commit was written under the same lock by the
     * thread of the step before it completed the future of the process.
     *
     * <p>A refusal is latched here, under that lock, and not only by the {@link #toolFault} that follows: so no {@link
     * #commit} comes after a refused confirmation. Otherwise the scheduler could answer this process although the wait
     * is over, and end because it cannot resume it. This holds for refusals only: other verdicts are latched without
     * the lock, so a commit, and a confirmation of it, can still follow them; they change no verdict.
     */
    @Override
    public boolean confirm(Object answer) {
        MpHarnessAccess.Snapshot caller = MpHarnessAccess.current();
        if (caller == null || !gate.isOpen()) {
            return false;
        }
        synchronized (processes) {
            Proc p = processes.get(caller.taskId());
            if (p == null || caller.iteration() != iteration || p.thread != Thread.currentThread()
                    || p.status != Status.RUNNING || !p.committed || p.committedRequest != p.requests
                    || p.committedAnswer != answer) {
                latch(Verdict.unknown(Verdict.Reason.DELIVERY, caller.taskId(), null, ""));
                return false;
            }
            p.committed = false;
            p.committedAnswer = null;
            return true;
        }
    }

    /** R6: the evidence for a silent exit. */
    @Override
    public boolean iterationEnded(long i) {
        return i <= endedIteration || i < iteration;
    }

    @Override
    public void toolFault(Fault fault) {
        Verdict.Reason reason = switch (fault) {
            case DELIVERY -> Verdict.Reason.DELIVERY;
            case HARNESS -> Verdict.Reason.HARNESS;
            case DIRECT_ENTRY -> Verdict.Reason.DIRECT_ENTRY;
            case LEFTOVER -> Verdict.Reason.LEFTOVER;
            case CALLER -> Verdict.Reason.CALLER;
            case FAILED_CALL -> Verdict.Reason.TOOL;
        };
        MpHarnessAccess.Snapshot caller = MpHarnessAccess.current();
        latch(Verdict.unknown(reason, caller == null ? 0 : caller.taskId(), null, ""));
    }

    // ---------------------------------------------------------------- iterations, on the check thread

    @Override
    public void initIteration(int number, JmcModelCheckerReport report) throws HaltCheckerException {
        phase(PhaseKind.ITERATION);
        try {
            if (iteration == 0) {
                checkThread = Thread.currentThread();
                gate.open();
                itemInProgress = ROOT;
            } else {
                // The threads of the iteration before must end first; also after the last one, since the engine
                // finds out only below that there is no more work.
                drainPrevious();
            }
            if (JmcRuntime.strategy() != this) {
                latch(Verdict.Reason.FOREIGN_CHECK, "");
            }
            if (!latched() && gate.isOpen()) {
                synchronized (processes) {
                    processes.clear();
                    cut = Set.of();
                }
                open.clear();
                initialised = false;
                iteration = iteration + 1;
                mainMarks = new CallMarks();
                askingForWork = true;
                try {
                    engine.initIteration(number, report);
                } finally {
                    askingForWork = false;
                }
                if (exhausted) {
                    exhausted = false;
                    latch(Verdict.Reason.ENGINE, "exhaustion declared, but an iteration begun");
                }
                if (itemInProgress == null) {
                    latch(Verdict.Reason.ENGINE, "an iteration without an item");
                }
                if (!latched() && gate.isOpen()) {
                    running = true;
                    iterationOpen = true;
                    return;
                }
            }
        } catch (Throwable t) {
            if (t instanceof HaltCheckerException h && h.isOkay() && !latched()) {
                // The expected end. The certificate asks whether the engine declared exhaustion.
                phase(PhaseKind.TEARDOWN);
                throw h;
            }
            engineFault("initIteration", t);
        }
        phase(PhaseKind.TEARDOWN);
        throw HaltCheckerException.error("the cutoff run has ended");
    }

    /** Waits for the process threads of earlier iterations, all under one deadline, and compares them (R9). */
    private void drainPrevious() {
        if (latched()) {
            return;
        }
        List<Noted> threads = List.copyOf(noted);
        Set<Long> started = new HashSet<>();
        threads.forEach(n -> started.add(n.process));
        synchronized (processes) {
            allNoted = threads.size() == started.size() && started.equals(processes.keySet())
                    && threads.stream().allMatch(n -> n.iteration == iteration
                            && processes.get(n.process).thread == n.thread);
        }
        if (!allNoted) {
            latch(Verdict.Reason.ENGINE, "the threads seen are not those of the processes created");
        }
        if (!drain(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.drainMillis()))) {
            latch(Verdict.Reason.CLEANUP, "a process did not end after its iteration");
        }
        PlainThreads census = plainThreads;
        if (census != null && !latched()) {
            refusePlainThread(census.findByIds());
        }
    }

    /** Begins to look for plain threads; to be called before the check thread is started. */
    void watchPlainThreads(Thread check) {
        PlainThreads census = new PlainThreads();
        census.ofTheTool(check);
        plainThreads = census;
    }

    /**
     * An engine names here each thread that it makes, before it starts it. Otherwise the thread counts as a plain
     * thread of the program, and the run is refused. The checker leaves it out as well ({@link
     * JmcRefusal#ownThread}), so it must never run code of the program.
     */
    void threadOfTheTool(Thread t) {
        JmcRefusal.ownThread(t);
        PlainThreads census = plainThreads;
        if (census != null) {
            census.ofTheTool(t);
        }
    }

    /**
     * Refuses a run in which a plain thread of the program lives; to be called by the caller of the run when the gate
     * is closed and the threads of the check and of the processes have ended, and before the verdict is decided.
     *
     * <p>It finds threads that call nothing. A call needs no comparison: an operation of {@code api.mp} or {@code
     * JmcAssert.check} latches CALLER itself, before it does anything ({@link #noteCaller}), and so does an event
     * ({@link #updateEvent}; LATE_CALLBACK if the reset comes first). So no such call is lost that comes to its mark
     * before the last look ({@link #lastVerdict}), whatever the schedule: after SAFE was decided, {@link #verdict()}
     * stays SAFE and the result says CALLER.
     *
     * <p>Not found here are a thread that lived before the run and one that began during the comparison. If SAFE would
     * be the verdict, {@link CutoffRun} asks for them afterwards ({@link JmcRefusal#plainThreadLeft}).
     *
     * <p>Limit: a call that comes to its mark after the last look changes nothing, so the run can be SAFE. Only a
     * thread that {@code plainThreadLeft} takes to be at rest, or leaves out, can make such a call.
     *
     * <p>Lost are calls outside (B) that reach neither method: those of {@code JmcRuntime} without an event ({@code
     * terminate}, {@code pause}, {@code yield}, {@code join}, {@code addNewTask}), of which some change nothing that
     * the run sees, and operations of the API for shared memory that fail before their event because the runtime has no
     * current task. So are the constructors and accessors of values, such as {@code Tid} and messages, a call of
     * {@code api.mp.sync} that fails on a {@code null} argument, and the forms of {@code recv} and {@code tryRecv} that
     * take a message class and no guard, if that class is {@code null}.
     */
    void refusePlainThreads() {
        refusePlainThread(plainThreads.find());
    }

    private void refusePlainThread(Thread t) {
        if (t != null) {
            latch(Verdict.Reason.REFUSED, "a plain thread of the program: " + t.getName());
        }
    }

    /**
     * Waits until every noted process thread has ended.
     *
     * @param deadline the common deadline ({@code System.nanoTime})
     * @return whether all have ended
     */
    boolean drain(long deadline) {
        for (Noted n : List.copyOf(noted)) {
            if (!awaitEnd(n.thread, deadline)) {
                return false;
            }
            noted.remove(n);
        }
        return true;
    }

    /**
     * Waits for the end of a thread. Not by {@code Thread.join}, which needs the monitor of a platform thread: a
     * program thread that holds its own monitor would make that wait unbounded (R8). That {@code isAlive} is false
     * gives the same ordering of memory as a join.
     */
    static boolean awaitEnd(Thread t, long deadline) {
        for (int tries = 0; t.isAlive(); tries++) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                return false;
            }
            if (tries < 200) {
                Thread.yield();
            } else {
                LockSupport.parkNanos(Math.min(left, 100_000));
            }
        }
        return true;
    }

    /**
     * The initialiser has returned: no call of the API may have failed in it, also if it swallowed the exception, since
     * it may then have done something else than the program; every process that was created must have been started, and
     * they must be those of the first iteration. From here on task 1 is not resumed. No body has run yet.
     */
    void initialised() {
        if (mainMarks.isOpen() || mainMarks.hasFailed()) {
            latch(Verdict.unknown(Verdict.Reason.TOOL, MAIN, null, "a call of the API failed in the initialiser"));
        }
        synchronized (processes) {
            List<String> roles = new ArrayList<>();
            for (Map.Entry<Long, Proc> e : processes.entrySet()) {
                roles.add(e.getValue().role);
                if (e.getValue().status == Status.CREATED) {
                    latch(Verdict.unknown(Verdict.Reason.REFUSED, e.getKey(), null, "created and not started"));
                }
            }
            if (inventory == null) {
                inventory = roles;
            } else if (!inventory.equals(roles)) {
                latch(Verdict.Reason.REFUSED, "the initialiser created other processes than in the first iteration");
            }
        }
        initialised = true;
        if (!latched()) {
            initialisedOnce = true;
        }
    }

    @Override
    public void resetIteration(int number) {
        // Read before iterationOpen is cleared, since it is false after that.
        boolean lost = schedulerLost();
        // On every path: schedulerLost reads it.
        iterationOpen = false;
        try {
            // First, before the runtime wakes the tasks still paused; see MpThread.newEpoch.
            MpThread.newEpoch();
            if (gate.inside() != 0) {
                // Something may still change the state, so nothing is counted, cleared or used again.
                latch(Verdict.Reason.LATE_CALLBACK, "at the reset");
                gate.close();
                return;
            }
            if (latched() || !gate.isOpen()) {
                return;
            }
            if (!running) {
                // The checker resets also when initIteration has ended the check: no iteration has run.
                return;
            }
            if (lost) {
                // Before the test below: if main was woken because of the failed step, that is not the engine's fault.
                // The caller of the run latches the same, but only at its next poll.
                latch(Verdict.Reason.SCHEDULER, "a scheduling step failed");
                return;
            }
            if (endedIteration != iteration) {
                latch(Verdict.Reason.ENGINE, "main ended before the end of the iteration was decided");
                return;
            }
            engine.resetIteration(number);
            if (!open.isEmpty()) {
                latch(Verdict.Reason.ENGINE, "a segment is not complete at the end of an iteration");
            }
            if (!latched()) {
                boolean all;
                boolean anyCut;
                boolean atReceive;
                synchronized (processes) {
                    all = processes.values().stream().allMatch(p -> p.status == Status.ENDED);
                    anyCut = !cut.isEmpty();
                    // At the normal end a held process that is neither cut nor at a failed assume is at a receive.
                    atReceive = processes.values().stream().anyMatch(p -> p.status != Status.ENDED && !p.assume);
                    cut = Set.of();
                }
                // The order of DESIGN-A 4.3: some process cut, else some process stuck, else complete.
                if (anyCut) {
                    cutIterations++;
                } else if (all) {
                    complete++;
                } else {
                    blocked++;
                    if (!atReceive) {
                        assumeOnly++;
                    }
                }
                running = false;
                // Only now: the iteration of this item was counted.
                itemInProgress = null;
            }
        } catch (Throwable t) {
            // The next initIteration sees the latch and ends the check.
            engineFault("resetIteration", t);
        }
    }

    /** What the engine throws here leaves the check, whose completion is then not normal. */
    @Override
    public void teardown(JmcModelCheckerReport report) {
        if (gate.inside() != 0) {
            latch(Verdict.Reason.LATE_CALLBACK, "at the tear-down");
            return;
        }
        SchedulingStrategy e = engine;
        if (e != null) {
            e.teardown(report);
        }
    }

    // ---------------------------------------------------------------- events

    @Override
    public void updateEvent(JmcRuntimeEvent event) {
        MpHarnessAccess.Snapshot caller = MpHarnessAccess.current();
        if (caller != null && event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
            // Before the gate, so that a thread refused there is waited for as well.
            noted.add(new Noted(caller.iteration(), caller.taskId(), Thread.currentThread()));
        }
        if (!gate.enter()) {
            if (caller == null) {
                // The verdict may not be decided yet; no process and no thread of the check can come here then.
                latch(Verdict.Reason.CALLER, event.getType() + " by a plain thread after the end");
            }
            throw HaltExecutionException.error("the cutoff run is over");
        }
        boolean mustThrow;
        try {
            mustThrow = receive(event, caller);
        } catch (Throwable t) {
            engineFault("updateEvent " + event.getType(), t);
            mustThrow = false;
        } finally {
            gate.leave();
        }
        if (mustThrow) {
            throw HaltExecutionException.error("refused by the cutoff run");
        }
    }

    /**
     * Handles an event. A refusal is recorded and the method returns normally: the process goes on to its yield, and
     * {@link #nextTask} ends the iteration.
     *
     * @return whether the caller must get an exception: a call inside an evaluation, which may run on the scheduler
     *     thread and must not go on to a yield; an await in the initialiser, where the later block of task 1 would be
     *     caught by the join itself
     */
    private boolean receive(JmcRuntimeEvent event, MpHarnessAccess.Snapshot caller) {
        if (refuseCallInEvaluation()) {
            return true;
        }
        JmcRuntimeEvent.Type type = event.getType();
        long task = event.getTaskId();
        boolean onCheckThread = caller == null && Thread.currentThread() == checkThread;
        if (type == JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT) {
            // Never given to the engine, so no waiter is registered anywhere.
            refuse("await");
            return onCheckThread;
        }
        if (caller != null && (caller.callFailed() || caller.end() == BodyEnd.TOOL)) {
            latch(Verdict.unknown(Verdict.Reason.TOOL, caller.taskId(), null, "a call of the API failed before"));
        }
        if (onCheckThread && type == JmcRuntimeEvent.Type.FINISH_EVENT) {
            latch(Verdict.Reason.ENGINE, "main ended");
            return false;
        }
        boolean main = onCheckThread && task == MAIN && !initialised;
        if (!main && !isRunning(caller, task, type)) {
            latch(Verdict.unknown(Verdict.Reason.CALLER, caller == null ? 0 : caller.taskId(), null,
                    type + " of task " + task));
            return false;
        }
        switch (type) {
            case START_EVENT -> {
                if (!main) {
                    started(event, task);
                }
            }
            case FINISH_EVENT -> {
                if (finished(caller)) {
                    return false;
                }
            }
            case TASK_CREATED_EVENT -> created(event, main);
            case MP_SEND_EVENT, MP_RECV_REQUEST_EVENT, ND_EVENT -> requested(event, task, main);
            case MP_CHECKPOINT_EVENT -> { }
            default -> {
                if (!isolation) {
                    latch(Verdict.Reason.FOREIGN_EVENT, type.name());
                }
            }
        }
        if (!latched()) {
            engine.updateEvent(event);
        }
        return false;
    }

    /**
     * R3, R4 (U1, U2): whether the event's task is the process claimed by the calling thread, of this iteration, and
     * that process is running; for a start event, whether it was created and has no thread yet.
     */
    private boolean isRunning(MpHarnessAccess.Snapshot caller, long task, JmcRuntimeEvent.Type type) {
        if (caller == null || caller.taskId() != task || caller.iteration() != iteration) {
            return false;
        }
        synchronized (processes) {
            Proc p = processes.get(task);
            if (p == null) {
                return false;
            }
            if (type == JmcRuntimeEvent.Type.START_EVENT) {
                return p.status == Status.CREATED && p.thread == null;
            }
            return p.status == Status.RUNNING && p.thread == Thread.currentThread();
        }
    }

    private void created(JmcRuntimeEvent event, boolean byMain) {
        Long id = event.getParam("createdTask");
        Object role = event.getParam("role");
        Object daemon = event.getParam("daemon");
        synchronized (processes) {
            // Registered also if refused: its thread may still raise a start event.
            if (processes.putIfAbsent(id, new Proc(String.valueOf(role))) != null || id != MAIN + processes.size()) {
                latch(Verdict.Reason.REFUSED, "task ids are not given in the order of creation");
            }
        }
        if (!byMain) {
            refuse("creation of a process by a process");
        } else if (Boolean.TRUE.equals(daemon)) {
            refuse("daemon");
        }
    }

    private void started(JmcRuntimeEvent event, long task) {
        Object startedBy = event.getParam("startedBy");
        synchronized (processes) {
            Proc p = processes.get(task);
            p.thread = Thread.currentThread();
            p.status = Status.WAITING;
        }
        if (!Long.valueOf(MAIN).equals(startedBy)) {
            refuse("start of a process by a process");
        }
    }

    /** A send, receive or choice, including a failed assume. */
    private void requested(JmcRuntimeEvent event, long task, boolean main) {
        if (main) {
            refuse("the initialiser does more than create and start processes");
            return;
        }
        Object requestModel = event.getParam("model");
        Object awaitOfBlocked = event.getParam("awaitOfBlocked");
        Object drainDaemons = event.getParam("drainDaemons");
        Object assume = event.getParam("assume");
        synchronized (processes) {
            Proc p = processes.get(task);
            p.requests++;
            p.status = Status.HELD;
            p.assume = Boolean.TRUE.equals(assume);
            if (awaitOfBlocked != null || drainDaemons != null) {
                latch(Verdict.Reason.ENGINE, "a request that only an await or a daemon raises");
            } else if (requestModel != null && assume == null) {
                if (requestModel != CommunicationModel.ASYN && requestModel != CommunicationModel.P2P) {
                    refuse("communication model " + requestModel);
                } else if (model == null) {
                    model = (CommunicationModel) requestModel;
                } else if (model != requestModel) {
                    refuse("two communication models");
                }
            }
        }
    }

    /**
     * The decision on the end of a process (R5). What it threw is only tested by {@code instanceof} and {@code
     * Class.isInstance}, and named by {@code getClass().getName()}.
     *
     * <p>A failure of a declared kind becomes the verdict only if the engine confirms that the process stands where the
     * graph says ({@link CutoffEngine#confirmFailure}, DESIGN-A 4.8 (8)); it is asked before the latch, outside the
     * lock. What the engine throws reaches {@link #updateEvent}, which latches ENGINE. In a declaration check a
     * confirmed failure latches nothing, and the search goes on (DESIGN-A 4.6, protocol): it is published here, if
     * nothing was latched meanwhile, and the end event is used up.
     *
     * <p>If JMC has a refusal on record then, the failure can come from what was refused, and the verdict is REFUSED.
     *
     * <p>A {@code LinkageError} may concern a class of JMC, so it is never a failure of the program, also if a declared
     * kind such as {@code Error} includes it.
     *
     * @return whether the event was used up by {@link CutoffEngine#failed} and must not reach the engine as well
     */
    private boolean finished(MpHarnessAccess.Snapshot caller) {
        synchronized (processes) {
            processes.get(caller.taskId()).status = Status.ENDED;
        }
        BodyEnd end = caller.end();
        if (end == BodyEnd.RETURNED) {
            return false;
        }
        long process = caller.taskId();
        Throwable thrown = caller.thrown();
        String name = thrown == null ? null : thrown.getClass().getName();
        if (end == BodyEnd.THREW && thrown instanceof LinkageError) {
            latch(Verdict.unknown(Verdict.Reason.LINKAGE, process, name, ""));
        } else if (end == BodyEnd.THREW && !declared(thrown)) {
            latch(Verdict.unknown(Verdict.Reason.UNDECLARED_FAILURE, process, name, ""));
        } else if (end == BodyEnd.THREW) {
            if (latched()) {
                return false;
            }
            prefix = null;
            boolean confirmed = confirmed(process);
            String refused = confirmed ? JmcRefusal.refused() : null;
            if (refused != null) {
                // For example a class that an agent attached after the start could not instrument: the failure can come
                // from it. For SAFE the checker asks the same after the last execution.
                latch(Verdict.Reason.REFUSED, refused);
                return false;
            }
            if (confirmed && bound > 0) {
                if (!(engine instanceof CutoffEngine checking) || prefix == null) {
                    latch(Verdict.unknown(Verdict.Reason.ENGINE, process, name, "a declaration check needs an engine"
                            + " that confirms a failure with its causal prefix"));
                    return true;
                }
                segmentCompleted(process);
                if (!latched()) {
                    failureSeen(process, name, prefix.events());
                    checking.failed(process);
                }
                return true;
            }
            if (confirmed) {
                // Before the latch, so that who sees the verdict sees the record.
                failure = prefix == null ? null : failureRecord(process, name, prefix);
                latch(Verdict.unsafe(process, name));
            } else {
                latch(Verdict.unknown(Verdict.Reason.DRIFT, process, name,
                        "a process failed where the graph does not have it"));
            }
        } else if (end == BodyEnd.CONTROL) {
            latch(Verdict.unknown(Verdict.Reason.CONTROL, process, name, ""));
        } else {
            // TOOL was latched before; without an end the event was not raised by the harness.
            latch(Verdict.unknown(Verdict.Reason.CALLER, process, name, "an end event from inside the body"));
        }
        return false;
    }

    /**
     * Whether the engine confirms a failure. An engine that is no {@link CutoffEngine} is not asked and its failures
     * are UNSAFE unconfirmed. This is for the test doubles of the lifecycle tests only, which have no graph; see
     * {@link CutoffRun.EngineFactory}.
     */
    private boolean confirmed(long process) {
        return !(engine instanceof CutoffEngine e) || e.confirmFailure(process);
    }

    /** The failure record (DESIGN-A 4.5): the engine's prefix with what is known here. Runs no code of the program. */
    private FailureRecord failureRecord(long process, String failureClass, FailureRecord.Prefix p) {
        List<FailureRecord.ProcessTrace> all = new ArrayList<>();
        int started = 0;
        synchronized (processes) {
            // Task ids are given in the order of creation.
            for (Map.Entry<Long, Proc> e : processes.entrySet()) {
                FailureRecord.Trace trace = p.traces().get(e.getKey());
                if (trace == null) {
                    throw new IllegalStateException("no trace of process " + e.getKey());
                }
                all.add(new FailureRecord.ProcessTrace(e.getKey(), e.getValue().role, all.size(), trace));
                started += e.getValue().status == Status.CREATED ? 0 : 1;
            }
        }
        return new FailureRecord(FailureRecord.VERSION, process, failureClass, p.events(),
                initialised ? FailureRecord.MainPhase.WAITING : FailureRecord.MainPhase.INIT, all.size(), started, all,
                p.mode().name(), options,
                new FailureRecord.Statistics(iteration, complete, blocked, cutIterations));
    }

    private boolean declared(Throwable thrown) {
        if (thrown instanceof AssertionError) {
            return true;
        }
        for (Class<? extends Throwable> kind : options.failures()) {
            if (kind.isInstance(thrown)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- choices, in a scheduling step

    /** Never throws and never returns {@code null}: the runtime would make no step any more, or ask again. */
    @Override
    public SchedulingChoice<?> nextTask() {
        if (!gate.enter()) {
            return SchedulingChoice.blockTask(MAIN);
        }
        try {
            return choose();
        } catch (Throwable t) {
            engineFault("nextTask", t);
            return endIteration();
        } finally {
            gate.leave();
        }
    }

    /**
     * R10: while the initialiser runs, main is the only task resumed, so no body runs before it has returned; after
     * that, main is never resumed, only blocked, which ends the iteration.
     */
    private SchedulingChoice<?> choose() {
        if (latched()) {
            return endIteration();
        }
        if (!initialised) {
            return SchedulingChoice.task(MAIN);
        }
        if (!isolation && anyRunning()) {
            latch(Verdict.Reason.CALLER, "a yield without a request");
            return endIteration();
        }
        SchedulingChoice<?> choice = engine.nextTask();
        if (latched()) {
            return endIteration();
        }
        if (choice != null && choice.isBlockTask() && Long.valueOf(MAIN).equals(choice.getTaskId())) {
            if (!isolation && !settled()) {
                latch(Verdict.Reason.ENGINE, "the iteration was ended before every process was at a request or ended");
            }
            return endIteration();
        }
        if (choice == null || choice.isBlockTask() || choice.isBlockExecution() || choice.getTaskId() == null
                || choice.getTaskId() == MAIN || !commit(choice.getTaskId(), choice.getValue())) {
            latch(Verdict.Reason.ENGINE, "the engine made a choice that is not allowed");
            return endIteration();
        }
        return choice;
    }

    /** R6: the flag is set before the choice is returned, so before main can wake and the generation can move. */
    private SchedulingChoice<?> endIteration() {
        endedIteration = iteration;
        return SchedulingChoice.blockTask(MAIN);
    }

    /**
     * Whether every process stands at a request or has ended: the state in which alone an iteration may end (DESIGN-A
     * 4.1, step 1; a cut process stands at a request). Otherwise a process whose body never ran would count as blocked.
     *
     * <p>This tests only that a process is held, not why. That a held process is cut, at a failed assume or at a receive
     * without a source, and not at a request that could be answered, is guaranteed by the engine ({@code
     * MustStrategy.choose()}), not here.
     */
    private boolean settled() {
        synchronized (processes) {
            return processes.values().stream().allMatch(p -> p.status == Status.HELD || p.status == Status.ENDED);
        }
    }

    private boolean anyRunning() {
        synchronized (processes) {
            return processes.values().stream().anyMatch(p -> p.status == Status.RUNNING);
        }
    }

    /**
     * R4: writes the answer to the last request of a process, and the status, before the choice is returned.
     *
     * <p>The test of the verdict excludes a commit after a refused {@link #confirm}, which latches under the same lock.
     * It excludes no commit after another latch: the caller of the run may latch right after the test. After the engine
     * has named cut processes it must end the iteration, so no process is resumed any more.
     *
     * @return whether the answer was committed: the process stood at a request, or at its start and gets no answer
     */
    private boolean commit(long task, Object answer) {
        UnaryOperator<Object> hook = commitForTesting;
        Object committed = hook == null ? answer : hook.apply(answer);
        synchronized (processes) {
            Proc p = processes.get(task);
            if (latched() || !cut.isEmpty() || p == null || !(p.status == Status.HELD
                    || p.status == Status.WAITING && answer == null
                    || isolation && p.status == Status.RUNNING)) {
                return false;
            }
            p.committed = committed != NO_COMMIT;
            p.committedRequest = p.requests;
            p.committedAnswer = committed;
            p.status = Status.RUNNING;
            if (next != null && next.process() == task) {
                open.put(task, next);
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- for the caller of the run

    void closeGate() {
        gate.close();
    }

    /**
     * Whether an iteration is open and a scheduling step of the runtime has thrown in this run. The runtime skips every
     * step after that, so no process is chosen any more, whatever the cause.
     *
     * <p>The flag means "a step threw", not "no process will be chosen any more":
     * <ul>
     *   <li>It can come from a step of an earlier iteration of this run, made by a leftover thread whose iteration
     *       ended between the last {@code Generation.exitIfLeftover} of the step and {@code scheduleTask}. It then
     *       stays: the runtime never clears it.
     *   <li>It is not set by a {@code LeftoverThreadExit} that leaves a step; that is no failure, by design.
     *   <li>It is not set by a step that is skipped because the caller was interrupted or is inside a step already. If
     *       no other step follows, such a run ends by the time limit, as UNKNOWN(TIME).
     * </ul>
     *
     * <p>The flag belongs to the scheduler, which {@code JmcRuntime.setup} makes anew for each check; a run is refused
     * if a check ran before it. {@link #iterationOpen} is read first: it is written after the set-up, so who reads true
     * sees the scheduler of this check.
     */
    boolean schedulerLost() {
        return iterationOpen && JmcRuntime.schedulerFailed();
    }

    /** Makes the run inconclusive if {@link #schedulerLost}. For main, whose wait has ended by a throwable. */
    void latchLostScheduler() {
        if (schedulerLost()) {
            latch(Verdict.Reason.SCHEDULER, "a scheduling step failed");
        }
    }

    /**
     * Waits for the end of the check thread. The runtime has no other thread of its own: a scheduling step runs on the
     * check thread or on that of a process, for which {@link #drain} waits.
     */
    boolean ownThreadsEnded(Thread check, long deadline) {
        return awaitEnd(check, deadline);
    }

    /** The conditions for SAFE as they are now (R9); the two about the end of the check come from the caller. */
    CutoffRun.Certificate certificate(boolean completedNormally, boolean threadsEnded) {
        return new CutoffRun.Certificate(initialisedOnce, itemInProgress == null, exhausted, completedNormally,
                gate.isClosedAndEmpty(), threadsEnded, allNoted, JmcRuntime.strategy() == this);
    }

    /** Executions in which every process ended. To be read after the check has completed. */
    long complete() {
        return complete;
    }

    /** Executions that ended with a process that cannot go on, and none cut. To be read as {@link #complete}. */
    long blocked() {
        return blocked;
    }

    /** Those of {@link #blocked} in which some process is stuck at a receive: the deadlocks of DESIGN-A 7. */
    long receiveDeadlock() {
        return blocked - assumeOnly;
    }

    /** Those of {@link #blocked} in which every process that has not ended is at a failed assume. */
    long assumeOnly() {
        return assumeOnly;
    }

    /** Executions that ended with a process cut. To be read as {@link #complete}. */
    long cutCount() {
        return cutIterations;
    }

    /** The processes named as cut in the current iteration, until it is counted; for tests. */
    Set<Long> cutProcesses() {
        synchronized (processes) {
            return cut;
        }
    }

    /** The record of the failure that is the verdict UNSAFE, or {@code null}; to be read after that verdict only. */
    FailureRecord failure() {
        return failure;
    }
}
