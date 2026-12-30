package org.mpi_sws.jmc.strategies.mp;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.consistency.TaskClocks;
import org.mpi_sws.jmc.mp.consistency.VectorClock;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Envelope;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.semantics.Buffers;
import org.mpi_sws.jmc.mp.semantics.Delivery;
import org.mpi_sws.jmc.mp.semantics.Pending;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.StaticInitRules;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The random sampling strategy for message-passing programs, registered as {@code "mp-random"}:
 * the {@link RandomSchedulingStrategy} plus ownership of the communication state and an answer
 * for every message-passing event.
 *
 * <p>The strategy, not the API, owns the following state, which is rebuilt every iteration:
 * <ul>
 *   <li>the pending messages, in a {@link Buffers} created {@link Buffers#withClocks() with clocks}
 *       (this strategy does not merge states, so clocks cost nothing, and enabling them
 *       unconditionally makes causally-delivered ({@code cd}) models correct without knowing the
 *       program's set of models);</li>
 *   <li>the per-task vector clocks ({@link TaskClocks}), joined on spawn ({@code START_EVENT}'s
 *       {@code startedBy}), on join ({@code JOIN_COMPLETE_EVENT}'s {@code joinedTask}), on every
 *       delivery, and ticked on every emission;</li>
 *   <li>the per-task send counter that gives each send its {@code sendIndex}; the index is
 *       assigned here, never by the API.</li>
 * </ul>
 *
 * <p>How it answers:
 * <ul>
 *   <li>{@code MP_SEND_EVENT}: emit into the buffers, then re-examine any receive parked on that
 *       destination.</li>
 *   <li>{@code MP_RECV_REQUEST_EVENT}: compute the candidate set with
 *       {@link Delivery#deliverable} and, for a non-blocking receive, add {@code ⊥} <em>whether or
 *       not anything is pending</em>; pick one uniformly at random with the seeded generator and
 *       hand it back as an {@link MpDeliveryValue} on the task's next scheduling choice. A
 *       blocking receive with an empty candidate set is <b>parked</b>: the task stays out of
 *       scheduling until a send to it arrives and the request is re-resolved <em>with an
 *       answer</em>; a task whose request is open is always either parked or answered. If nothing
 *       else can run while receives are parked, the parked tasks are blocked
 *       ({@link SchedulingChoice#blockTask}), as in the Must algorithm's blocked executions, in
 *       <b>descending task id</b>. This way every spawned process unwinds ({@code FINISH_EVENT},
 *       join) before main is blocked and the iteration ends with no task left paused; a paused
 *       task would be woken with {@code null} at reset and its late {@code FINISH_EVENT} would
 *       land in the next iteration. The iteration is counted as <b>blocked</b> in the report the
 *       first time this happens ({@link JmcModelCheckerReport#setBlockedIterations}), which is
 *       what {@code @JmcExpectExecutions} subtracts.</li>
 *   <li>{@code ND_EVENT}: a uniformly random index, as a {@link PrimitiveValue}.</li>
 *   <li>{@code MP_CONSTRAINT_EVENT} and the symbolic events of {@code api.symbolic}: refused with a {@link
 *       JmcUnsupportedEventException}; there are no symbolic values here.</li>
 * </ul>
 *
 * <p><b>After a block.</b> A blocked task counts as finished under JMC's conventions: whoever
 * awaits it proceeds, and if main is the one blocked the checker ends the iteration. The rest of
 * the program therefore runs on after a block, and assertions placed after {@code Handle.await()}
 * of a blocked process are not evidence about the protocol; only the blocked-iteration count is.
 * Which parked receiver is blocked first is a semantic choice: if receiver {@code R} is parked
 * and the only sender to {@code R} awaits another parked task {@code T}, blocking {@code T} first
 * lets {@code R} be answered, while blocking {@code R} first loses that behaviour. Descending id
 * is the order that keeps the runtime sound; the behaviours it loses are a sampling limitation of
 * this strategy, like its not rescheduling a blocked receive across iterations. The exhaustive
 * Must strategy treats blocked executions systematically.
 *
 * <p><b>Daemons.</b> A daemon process (see {@code MpProcess.spawnDaemon}) is never awaited. A
 * daemon blocked on a receive does not make the iteration count as blocked. After main's body
 * returns, main raises a final request ({@code drainDaemons}) that is answered only when no other
 * task can move; once it is answered, daemons are exempt from the rule that spawned processes
 * must be awaited.
 *
 * <p><b>Guards.</b> A receive guard is evaluated here, inside
 * {@link #updateEvent(JmcRuntimeEvent)}, on the thread that triggered the evaluation: the
 * requester, or a later sender whose message re-resolves a parked receive. A guard that performs
 * an instrumented access (a read of a field of an instrumented class, or any JMC API call)
 * re-enters the runtime from inside the strategy, which is unsound: the evaluating thread would
 * pause mid-resolve. Such a guard is detected and reported as a {@link HaltExecutionException},
 * thrown at the point of detection and, because a spawned task's exceptions are only logged by
 * {@code JmcThread.run}, <em>latched</em> so that it fails the run whichever thread evaluated the
 * guard. Delivery to main is single-shot: the fault is thrown on main's next event, or, if main
 * is itself parked, main is resumed with an {@link MpFaultValue} that the API turns into the
 * exception on main's thread. The latch is released only when the <em>checker</em> has recorded
 * the error for the iteration, never on delivery: at {@link #resetIteration(int)}, a latched
 * fault that the report does not show (main halted without an event of its own, or main
 * <b>caught</b> the delivered exception and went on) is thrown from there as a last resort. That
 * throw skips the runtime's own task reset, which the checker's tear-down performs instead. This
 * is why the exceptions thrown by {@code Channel.recv} are JMC control flow and must propagate.
 * A faulted iteration is not counted as blocked. A guard must read only its argument and
 * captured locals or final fields.
 *
 * <p><b>Every spawned process must be awaited.</b> JMC ends the iteration when main returns and
 * does not wait for spawned tasks; a process still started-and-not-finished at main's
 * {@code FINISH_EVENT} would be woken with {@code null} at reset and its late events would
 * corrupt the next iteration (observed as a hang or a false guard fault). The strategy therefore
 * refuses it: main's {@code FINISH_EVENT} with live processes throws a
 * {@link HaltExecutionException} naming them. The Must algorithm would treat such an execution as
 * blocked and explore on; that would require the checker to yield after main's end.
 *
 * <p>The choice among candidates is the only decision this class makes; the semantics in
 * {@code org.mpi_sws.jmc.mp.semantics} only computes the set of allowed choices. Replacing the
 * random pick with "the first candidate" would change what is explored.
 *
 * <p>This strategy <em>samples</em>. It is not exhaustive and does not reschedule a blocked
 * receive across iterations; exhaustive exploration is done by the Must strategy. The
 * message-passing answers are recorded in the trace, but replay of an {@code mp-random} run is
 * not supported.
 *
 * <p>Not final, so a test may subclass it and override {@link #resetIteration(int)} to snapshot
 * {@link #buffers()} and {@link #clocks()} at the end of an iteration before they are cleared,
 * which is the supported way to observe the strategy's state.
 */
public class MpRandomSchedulingStrategy extends RandomSchedulingStrategy
        implements MpAwareStrategy, AssertionSummariser {

    private static final Logger LOGGER = LogManager.getLogger(MpRandomSchedulingStrategy.class);

    /** Whether a process's failed {@code JmcAssert.check} is summarised as its {@code err} status (off by default). */
    private boolean assertionsAsErr;

    /** The processes (task ids) whose {@code JmcAssert.check} failed in this iteration, with the messages. */
    private final Map<Long, String> asserted = new LinkedHashMap<>();

    /** {@link #asserted} of the iteration that ended last, kept for a subclass's summary of it. */
    private Map<Long, String> lastAsserted = Map.of();

    /** The iterations, ended without a fault, in which at least one process's assertion failed. */
    private int assertionIterations;

    /** A blocking receive waiting for a message: what it asked for. */
    private record ParkedReceive(CommunicationModel model, Predicate<MpMessage> guard) {}

    private Buffers buffers = Buffers.withClocks();
    private TaskClocks clocks = TaskClocks.EMPTY;
    private final Map<Long, Long> sendCount = new HashMap<>();
    private final Map<Long, SchedulingChoiceValue> answers = new HashMap<>();
    private final TreeMap<Long, ParkedReceive> parked = new TreeMap<>();

    /**
     * The report of the current check, kept from {@link #initIteration} to count blocked
     * iterations.
     */
    private JmcModelCheckerReport report;

    /** Blocked iterations so far in this check; written to the report as it grows. */
    private int blockedIterations;

    /** Whether the current iteration has already been counted as blocked. */
    private boolean iterationBlocked;

    /**
     * Whether the current iteration ended at a deadlock of locks, notifications and joins. The scheduler then
     * stops every task itself, so the tasks that are still live at the reset are not abandoned ones.
     */
    private boolean endedAtDeadlock;

    /** Set while a guard is being evaluated; an event arriving meanwhile is a re-entrant guard. */
    private boolean resolving;

    /** A fault detected this iteration, held until the checker records it (see class doc). */
    private HaltExecutionException fault;
    /** The kind of the run's first fault, or {@code null} while there is none; never reset. */
    private MpFailureKind failureKind;

    /**
     * Whether {@link #fault} has been handed to main once, either by throwing it on main's next
     * event or by resuming a parked main with an {@link MpFaultValue}.
     */
    private boolean delivered;

    /** Whether main has ended the check itself in this iteration: what is still open in it is no fault. */
    private boolean cutShort;

    /** Tasks that reported {@code START_EVENT} and not yet {@code FINISH_EVENT}, main excluded. */
    private final Set<Long> live = new TreeSet<>();

    /** Daemon processes of this iteration (the creation event's {@code daemon} parameter). */
    private final Set<Long> daemons = new TreeSet<>();

    /**
     * Tasks parked on an await of a blocked process; their block is not that of a receive
     * (see the {@code awaitOfBlocked} parameter of the request event).
     */
    private final Set<Long> awaitBlocked = new TreeSet<>();

    /**
     * The tasks that were stopped in this iteration: blocked by {@link #nextTask} when no task could run, or
     * released from their await of such a task, or started by such a task. The runtime knows of a stop too
     * ({@link JmcRuntime#isPastItsEnd()}), but answers only on the thread of the task; this set answers for
     * another task, as for the one that awaits or was started.
     * In the program a stopped task waits for ever where it was
     * stopped. The code of it that still runs here (a {@code finally} block, a handler that caught the exception
     * that stopped it, the code after an await that returned because the awaited process swallowed its stop)
     * runs only so that the iteration can end, and is no part of any execution: an operation of the
     * message-passing API that it calls has no effect and stops the task again, and its failure is no failure of
     * the program.
     *
     * <p>A task that ended itself by {@code JmcAssume.assume(false)} is in neither today: it ends at once, while
     * the other tasks can still run, and what its {@code finally} blocks send or choose keeps its effect.
     * Emptied at the start of every iteration.
     */
    private final Set<Long> stopped = new TreeSet<>();

    /** Every task created in this iteration (main included), to refuse a send to a task that does not exist. */
    private final Set<Long> created = new TreeSet<>(Set.of(1L));

    /** Processes made by {@code MpProcess.create} and not yet started, with their labels. */
    private final Map<Long, String> pendingNotStarted = new TreeMap<>();

    /** Whether main is parked on its final request ({@code drainDaemons}). */
    private boolean mainDraining;

    /** Whether main's final request ({@code drainDaemons}) has been answered. */
    private boolean drained;

    /**
     * Creates the strategy.
     *
     * @param seed the random seed
     * @param reportPath where traces are written
     */
    public MpRandomSchedulingStrategy(Long seed, String reportPath) {
        super(seed, reportPath);
    }

    /** Not tested with message passing. */
    @Override
    public StaticInitRules staticInitRules() {
        return StaticInitRules.NONE;
    }

    @Override
    public boolean knowsUpdateEvents() {
        return true;
    }

    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report)
            throws HaltExecutionException {
        super.initIteration(iteration, report);
        this.report = report;
        iterationBlocked = false;
        stopped.clear();
        endedAtDeadlock = false;
        cutShort = false;
        if (iteration == 0) {
            blockedIterations = 0;
        }
    }

    /**
     * Handles one event. Tracker bookkeeping goes to the superclass; the message-passing events,
     * and the spawn/join events that carry clock information, are handled as the class doc
     * describes. A re-entrant event, one arriving while a guard is being evaluated, is a fault.
     *
     * @param event the event
     * @throws HaltTaskException on an operation of a task that was stopped, which has no effect; otherwise
     *     propagated from the superclass
     * @throws JmcUnsupportedEventException on a symbolic event
     * @throws HaltExecutionException on a re-entrant guard; on main's next event after a fault
     *     detected on another task's thread; or on main's {@code FINISH_EVENT} or
     *     {@code ASSUME_EVENT(false)} while a spawned process is still live
     */
    @Override
    public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
        long task = event.getTaskId();
        JmcRuntimeEvent.Type type = event.getType();
        if (resolving) {
            fail("a receive guard performed an instrumented access (" + type + " from task " + task
                    + " while a guard was being evaluated); a guard may read only its argument and "
                    + "captured locals or final fields", task == 1L);
        }
        if (type == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT || MustStrategy.isLegacySymbolic(type)) {
            throw refusal(type);
        }
        if (type == JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT) {
            // Raised only when summarising is on and outside a receive guard (see MpThread.reportAssertion).
            if (stopped.contains(task) || JmcRuntime.isPastItsEnd()) {
                // A failed check in the clean-up code of a stopped task is no assertion of the program.
                return;
            }
            if (assertionsAsErr && task != 1L) {
                if (asserted.containsKey(task)) {
                    fail("process " + task + " failed a second JmcAssert.check after its failed assertion; a process"
                            + " must raise no event after it", false);
                }
                Object message = optParam(event, "message");
                asserted.putIfAbsent(task, message == null ? "" : message.toString());
            }
            return;
        }
        if (asserted.containsKey(task) && type != JmcRuntimeEvent.Type.FINISH_EVENT) {
            fail("process " + task + " raised " + type + " after its failed assertion; a process must raise no event"
                    + " after a failed JmcAssert.check", false);
        }
        if (fault != null && !delivered && task == 1L) {
            throw deliverFault();
        }
        if ((stopped.contains(task) || JmcRuntime.isPastItsEnd()) && operationOfAStoppedTask(event)) {
            // Before the event has any effect: nothing is sent, read, chosen or created. A task that ended
            // itself by an assumption that does not hold is not among these: Java runs its clean-up code while
            // the other tasks go on, and what that code sends is part of the execution.
            LOGGER.debug("Task {} was stopped; its {} has no effect and stops it again", task, type);
            throw HaltTaskException.blocked(task);
        }
        super.updateEvent(event);
        if (type == JmcRuntimeEvent.Type.TASK_CREATED_EVENT) {
            if (Boolean.TRUE.equals(optParam(event, "daemon")) && optParam(event, "createdTask") instanceof Long c) {
                daemons.add(c);
            }
            if (optParam(event, "createdTask") instanceof Long c) {
                created.add(c);
                if (Boolean.TRUE.equals(optParam(event, "pending"))) {
                    String role = optParam(event, "role") instanceof String r ? r : "";
                    pendingNotStarted.put(c, role.isEmpty() ? "task " + c : role);
                }
            }
        } else if (type == JmcRuntimeEvent.Type.START_EVENT) {
            Long startedBy = event.getParam("startedBy");
            if (startedBy == null || !stopped.contains(startedBy)) {
                // Not for a start by the clean-up code of a stopped task: in the program that process stays
                // created and never started, and is reported as any such process is.
                pendingNotStarted.remove(task);
            }
            // A started task is a valid destination even without a creation event (a JmcThread raises none).
            created.add(task);
            if (startedBy != null) {
                clocks = clocks.spawn(startedBy, task);
            }
            if (task != 1L) {
                live.add(task);
            }
            if (startedBy != null && stopped.contains(startedBy)) {
                // Started by the clean-up code of a stopped task, from a process created earlier: in the program
                // it is never started. It is stopped before its code runs.
                stopped.add(task);
                throw HaltTaskException.blocked(task);
            }
        } else if (type == JmcRuntimeEvent.Type.FINISH_EVENT) {
            live.remove(task);
            if (task == 1L) {
                // Main was stopped and its code returned all the same (it caught the stop): in the program main
                // still waits, so nothing is asked of the processes it left behind.
                if (!stopped.contains(task)) {
                    if (!pendingNotStarted.isEmpty()) {
                        fail(neverStarted(), true);
                    }
                    requireNoLiveProcess("returned");
                }
            } else if (Boolean.TRUE.equals(optParam(event, "failed")) && !stopped.contains(task)
                    && !(asserted.containsKey(task) && Boolean.TRUE.equals(optParam(event, "assertion")))) {
                // A process failure is an error of the iteration when it happens, whether or not
                // the process is awaited: latched on the failing thread, delivered to main like
                // any latched fault.
                latch("process " + task + " failed: " + optParam(event, "failure"), MpFailureKind.PROCESS);
            }
        } else if (type == JmcRuntimeEvent.Type.ASSUME_EVENT) {
            // assume(false) halts the task with a HaltTaskException after this event; for main
            // that ends the iteration without a FINISH_EVENT, so the abandoned-process check
            // must run here.
            if (task == 1L && Boolean.FALSE.equals(event.getParam("result"))) {
                requireNoLiveProcess("halted on assume(false)");
            }
        } else if (type == JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT) {
            Long joined = event.getParam("joinedTask");
            if (joined != null) {
                clocks = clocks.join(task, joined);
                if (stopped.contains(joined)) {
                    // In the program this await does not return: the awaited process waits for ever. It
                    // returned here because the code of that process ended otherwise than by its stop. The
                    // awaiter is stopped where it awaits, like the task it awaited.
                    stopped.add(task);
                    throw HaltTaskException.blocked(task);
                }
            }
        } else if (type == JmcRuntimeEvent.Type.MP_SEND_EVENT) {
            CommunicationModel model = event.getParam("model");
            Tid dst = event.getParam("dst");
            if (!created.contains(dst.raw())) {
                fail("a send names task " + dst.raw() + ", which no process of this execution has; use the Tid of a"
                        + " Pending or Handle (MpProcess.create/spawn)", task == 1L);
            }
            MpMessage value = event.getParam("value");
            long index = sendCount.merge(task, 1L, Long::sum) - 1;
            Envelope envelope = new Envelope(Tid.of(task), index, dst, model, value);
            TaskClocks.Emission emission = clocks.emit(task);
            clocks = emission.clocks();
            buffers = buffers.emit(envelope, emission.stamp());
            // Not the envelope: the text of a message is made by code of the program.
            LOGGER.debug("Task {} emitted message {} to {} under {}", task, index, dst, model);
            retryParked(dst.raw());
        } else if (type == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT) {
            if (optParam(event, "awaitOfBlocked") != null || Boolean.TRUE.equals(optParam(event, "assume"))) {
                // An await of a blocked process, or a failed MpProcess.assume: the caller's block makes the
                // iteration blocked even for a daemon.
                awaitBlocked.add(task);
            }
            if (task == 1L && optParam(event, "drainDaemons") != null) {
                mainDraining = true;
            }
            CommunicationModel model = event.getParam("model");
            Predicate<MpMessage> guard = event.getParam("guard");
            Boolean blocking = event.getParam("blocking");
            if (!resolve(task, model, guard, blocking)) {
                parked.put(task, new ParkedReceive(model, guard));
                LOGGER.debug("Task {} parked: nothing deliverable under {}", task, model);
            }
        } else if (type == JmcRuntimeEvent.Type.ND_EVENT) {
            Integer optionCount = event.getParam("optionCount");
            int chosen = chooseNondet(task, optionCount);
            answers.put(task, new PrimitiveValue(chosen));
            LOGGER.debug("Task {} nondet over {} options: chose {}", task, optionCount, chosen);
        }
    }

    /**
     * Whether an event of a stopped task is an operation of the message-passing API, which has no effect and stops
     * the task again: a send, a receive request of any kind (an await or a failed {@code MpProcess.assume} among
     * them), a choice, or the creation of a process. The end of the task is not among them, nor is an event of
     * another kind.
     *
     * @param event the event
     * @return whether the event is such an operation
     */
    private static boolean operationOfAStoppedTask(JmcRuntimeEvent event) {
        JmcRuntimeEvent.Type type = event.getType();
        return type == JmcRuntimeEvent.Type.MP_SEND_EVENT || type == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT
                || type == JmcRuntimeEvent.Type.ND_EVENT || type == JmcRuntimeEvent.Type.TASK_CREATED_EVENT;
    }

    /**
     * Resolves a receive request: samples among the deliverable messages (and {@code ⊥} for a
     * non-blocking receive) and records the answer for {@code task}.
     *
     * @return whether an answer was recorded; {@code false} for a blocking receive with nothing to
     *     read, which the caller keeps (or puts) in {@link #parked}
     */
    private boolean resolve(long task, CommunicationModel model, Predicate<MpMessage> guard, boolean blocking) {
        List<Pending> candidates = evaluateGuard(task, model, guard);
        int k = chooseReceive(task, candidates, blocking);
        if (k < 0) {
            return false;
        }
        if (k == candidates.size()) {
            answers.put(task, MpDeliveryValue.bottom());
            LOGGER.debug("Task {} non-blocking receive reads ⊥ ({} pending candidates)", task, candidates.size());
            return true;
        }
        Pending chosen = candidates.get(k);
        Envelope e = chosen.envelope();
        buffers = buffers.remove(e);
        VectorClock stamp = chosen.clock();
        clocks = clocks.deliver(task, stamp);
        answers.put(task, MpDeliveryValue.of(e.src(), e.sendIndex(), e.value()));
        LOGGER.debug("Task {} reads message {} of {} (of {} candidates)", task, e.sendIndex(), e.src(),
                candidates.size());
        return true;
    }

    /**
     * The answer to a receive: an index into {@code candidates}, {@code candidates.size()} for {@code ⊥} (non-blocking
     * receives only), or -1 to leave a blocking receive parked. Uniform here; a subclass may decide otherwise.
     *
     * @param task the receiver
     * @param candidates the deliverable messages, possibly none
     * @param blocking whether the receive blocks
     * @return the choice
     */
    protected int chooseReceive(long task, List<Pending> candidates, boolean blocking) {
        int options = candidates.size() + (blocking ? 0 : 1);
        if (options == 0) {
            return -1;
        }
        return options == 1 ? 0 : random.nextInt(options);
    }

    /**
     * The answer to a nondeterministic choice among {@code optionCount} options. Uniform here.
     *
     * @param task the choosing task
     * @param optionCount the options, at least 2
     * @return the chosen index
     */
    protected int chooseNondet(long task, int optionCount) {
        return random.nextInt(optionCount);
    }

    /**
     * The task to run next among the runnable ones (in ascending id). Uniform here.
     *
     * @param runnable the runnable tasks, at least one
     * @return the chosen task
     */
    protected long chooseTask(List<Long> runnable) {
        return runnable.size() == 1 ? runnable.get(0) : runnable.get(random.nextInt(runnable.size()));
    }

    /** {@link Delivery#deliverable} under the re-entrancy watch described in the class doc. */
    private List<Pending> evaluateGuard(long task, CommunicationModel model, Predicate<MpMessage> guard) {
        Predicate<MpMessage> evaluated = guard == null ? null : m -> {
            try {
                return guard.test(m);
            } catch (Throwable t) {
                if (t.getClass() == HaltExecutionException.class
                        && JmcRuntime.CALL_IN_GUARD.equals(t.getMessage())) {
                    latch(t.getMessage(), MpFailureKind.RULE);
                    throw t;
                }
                if (!assertionsAsErr) {
                    throw t;
                }
                // The receiver's guard fault, recorded here: the thread it propagates on (the receiver's or a
                // sender's) may catch it, and a failed check in the guard raises no event (evaluatingGuard).
                latch("the receive guard of process " + task + " threw " + describe(t)
                        + "; a guard must not throw or call the JMC API", MpFailureKind.PROCESS);
                throw t;
            }
        };
        resolving = true;
        try {
            return Delivery.deliverable(buffers, model, Tid.of(task), evaluated);
        } finally {
            resolving = false;
        }
    }

    /**
     * After a send to {@code dst}: if a blocking receive of {@code dst} is parked, try it again.
     * The receive leaves {@link #parked} only once it has an answer.
     */
    private void retryParked(long dst) {
        ParkedReceive pr = parked.get(dst);
        if (pr != null && resolve(dst, pr.model(), pr.guard(), true)) {
            parked.remove(dst);
        }
    }

    /**
     * Records {@code message} as this iteration's fault and throws it (see the class doc).
     *
     * @param message the fault
     * @param onMain whether the throw itself reaches main (the call is on main's thread or on the
     *     checker's, for main's {@code FINISH_EVENT}), so that it counts as the single-shot
     *     delivery
     */
    private void fail(String message, boolean onMain) {
        HaltExecutionException f = HaltExecutionException.error(message);
        if (fault == null) {
            fault = f;
            if (failureKind == null) {
                failureKind = MpFailureKind.RULE;
            }
            delivered = onMain;
        }
        LOGGER.error("mp-random fault: {}", message);
        throw f;
    }

    /**
     * Records the refusal of an event as this iteration's fault, so that the run fails also if the program catches the
     * exception, and as a broken rule, not a failure of the process.
     *
     * @param type the type of the refused event
     * @return the exception for the caller to throw
     */
    private JmcUnsupportedEventException refusal(JmcRuntimeEvent.Type type) {
        JmcUnsupportedEventException e = new JmcUnsupportedEventException(type, getClass().getSimpleName());
        latch(e.getMessage());
        return e;
    }

    /**
     * Records {@code message} as this iteration's fault without throwing: the caller is a process's
     * thread, whose {@code FINISH_EVENT} must complete; main receives the fault on its next event.
     *
     * @param message the fault
     */
    protected void latch(String message) {
        latch(message, MpFailureKind.RULE);
    }

    private void latch(String message, MpFailureKind kind) {
        if (fault == null) {
            fault = HaltExecutionException.error(message);
            delivered = false;
            if (failureKind == null) {
                failureKind = kind;
            }
        }
        LOGGER.error("mp-random fault: {}", message);
    }

    /**
     * Records {@code kind} as the run's failure kind unless one is recorded already.
     *
     * @param kind the kind of a fault about to be raised
     */
    protected void noteFailure(MpFailureKind kind) {
        if (failureKind == null) {
            failureKind = kind;
        }
    }

    /**
     * The kind of the run's first fault: {@link MpFailureKind#PROCESS} when a process failed, {@link
     * MpFailureKind#RULE} when the program broke a rule of the API or a summary was refused. A failure of main
     * itself leaves it {@code null}.
     *
     * @return the kind, or {@code null} if no fault was recorded
     */
    public MpFailureKind failureKind() {
        return failureKind;
    }

    /** {@code t} as text; its class name if its {@code toString} throws. */
    private static String describe(Throwable t) {
        try {
            return String.valueOf(t);
        } catch (Throwable e) {
            return t.getClass().getName() + " (whose toString() threw)";
        }
    }

    /** The fault of a process made by {@code MpProcess.create} and never started. */
    private String neverStarted() {
        Map.Entry<Long, String> e = pendingNotStarted.entrySet().iterator().next();
        return "process " + e.getValue() + " (task " + e.getKey() + ") was created by create() but never started";
    }

    /** A parameter that an event may lack entirely (events built without parameters have none). */
    private static Object optParam(JmcRuntimeEvent event, String key) {
        Map<String, Object> ps = event.getParams();
        return ps == null ? null : ps.get(key);
    }

    /**
     * The abandoned-process rule (see the class doc): main may not end the iteration while a
     * spawned process is still live.
     *
     * @param how what main did, for the message
     */
    private void requireNoLiveProcess(String how) {
        if (!liveForRule().isEmpty()) {
            fail("main " + how + " while process(es) " + live + " were still live"
                    + (parked.isEmpty() ? "" : " (parked: " + parked.keySet() + ")")
                    + "; every spawned process must be awaited (or have terminated) before main"
                    + " returns — JMC does not wait for spawned tasks", true);
        }
    }

    /**
     * The live processes the abandoned-process rule counts: daemons are exempt once main's final
     * request has been answered.
     */
    private Set<Long> liveForRule() {
        if (!drained) {
            return live;
        }
        Set<Long> l = new TreeSet<>(live);
        l.removeAll(daemons);
        return l;
    }

    /**
     * The spawned processes that have started and not finished — exposed for tests.
     *
     * @return the live task ids, main excluded
     */
    public Set<Long> liveProcesses() {
        return Set.copyOf(live);
    }

    /** Whether the checker has recorded an error for {@code iteration} on the report. */
    private boolean errorRecordedFor(int iteration) {
        return report != null && report.getErrorIteration() != null
                && report.getErrorIteration() == iteration;
    }

    /** Marks the latched fault as handed to main once, and returns it. */
    private HaltExecutionException deliverFault() {
        delivered = true;
        return fault;
    }

    /**
     * Picks the next task among the active tasks that are not parked on a receive, attaching the
     * pending message-passing answer if it has one. If only parked tasks remain, blocks the parked
     * task with the highest id — main last — and counts the iteration as blocked.
     */
    @Override
    public SchedulingChoice<?> nextTask() {
        Set<Long> runnable = new TreeSet<>(getActiveTasks());
        runnable.removeAll(parked.keySet());
        if (runnable.isEmpty()) {
            if (parked.isEmpty()) {
                return null;
            }
            long blocked = parked.lastKey();
            parked.remove(blocked);
            if (blocked == 1L && fault != null && !delivered) {
                // Main is parked and a fault is latched: resume main with the fault instead of
                // blocking it, so the run fails on main's thread rather than ending as a
                // "blocked" iteration that the checker never hears about.
                LOGGER.debug("Main parked with a latched fault; delivering the fault");
                return SchedulingChoice.task(1L, new MpFaultValue(deliverFault().getMessage()));
            }
            if (blocked == 1L && fault == null && !pendingNotStarted.isEmpty()) {
                // Main is about to be blocked with a created process never started: an error, delivered to main
                // like a latched fault (an exception here would end the scheduler loop).
                latch(neverStarted());
                return SchedulingChoice.task(1L, new MpFaultValue(deliverFault().getMessage()));
            }
            if (blocked == 1L && mainDraining) {
                // Main's final request after its body: every other task has finished or
                // blocked, so it is answered, not blocked.
                mainDraining = false;
                drained = true;
                return SchedulingChoice.task(1L, new PrimitiveValue(0));
            }
            boolean daemonOnReceive = daemons.contains(blocked) && !awaitBlocked.contains(blocked);
            if (!iterationBlocked && fault == null && !daemonOnReceive) {
                // A daemon blocked on a receive does not make the iteration blocked.
                iterationBlocked = true;
                blockedIterations++;
                if (report != null) {
                    report.setBlockedIterations(blockedIterations);
                }
            }
            LOGGER.debug("No runnable task; blocking parked receive of task {}", blocked);
            stopped.add(blocked);
            return SchedulingChoice.blockTask(blocked);
        }
        List<Long> order = new ArrayList<>(runnable);
        long task = chooseTask(order);
        SchedulingChoiceValue answer = answers.remove(task);
        if (answer != null) {
            SchedulingChoice<?> choice = SchedulingChoice.task(task, answer);
            curTrace.addChoice(choice);
            return choice;
        }
        return makeSchedulingChoice(task);
    }

    @Override
    public void resetIteration(int iteration) {
        // First thing, before the runtime wakes the tasks still paused: starts a new epoch in
        // MpThread, so that late events of tasks left over from the previous iteration are ignored.
        MpThread.newEpoch();
        super.resetIteration(iteration);
        buffers = Buffers.withClocks();
        clocks = TaskClocks.EMPTY;
        sendCount.clear();
        answers.clear();
        if (!parked.isEmpty() && fault == null) {
            // Defensive: the FINISH_EVENT check in updateEvent refuses this shape before it gets
            // here.
            LOGGER.warn("Iteration {} ended with {} receive(s) still parked: {}", iteration,
                    parked.size(), parked.keySet());
        }
        parked.clear();
        resolving = false;
        boolean recorded = errorRecordedFor(iteration);
        boolean atDeadlock = endedAtDeadlock;
        endedAtDeadlock = false;
        if (fault == null && !cutShort && !atDeadlock && !liveForRule().isEmpty() && !recorded) {
            // Main ended the iteration by a path this strategy could not intercept (a
            // HaltTaskException from a source other than a receive or assume) while spawned
            // processes were still live: the abandoned-process hang. Refuse it here rather than
            // let the reset wake the leaked tasks into the next iteration. Skipped when the
            // checker has already recorded an error for this iteration, so a real failure is
            // never masked by this one.
            fault = HaltExecutionException.error("main ended (blocked or halted) while process(es) "
                    + live + " were still live and could not be unwound; every spawned process must"
                    + " be awaited or have terminated before main ends");
            if (iterationBlocked) {
                // The block that ended main was not a blocked execution in the Must sense but
                // this deadlock; do not report the failed iteration as blocked.
                blockedIterations--;
                if (report != null) {
                    report.setBlockedIterations(blockedIterations);
                }
            }
        }
        if (fault == null && !cutShort && !pendingNotStarted.isEmpty() && !recorded) {
            // A process made by MpProcess.create and never started, with main ending by a path that raises
            // neither FINISH nor a parked main (a core assume(false), a HaltTaskException from elsewhere).
            fault = HaltExecutionException.error(neverStarted());
        }
        live.clear();
        daemons.clear();
        awaitBlocked.clear();
        stopped.clear();
        created.clear();
        created.add(1L);
        pendingNotStarted.clear();
        mainDraining = false;
        drained = false;
        HaltExecutionException f = fault;
        if (f == null && !recorded && !asserted.isEmpty() && !defersAssertionCount()) {
            assertionIterations++;
        }
        lastAsserted = Map.copyOf(asserted);
        asserted.clear();
        fault = null;
        delivered = false;
        cutShort = false;
        if (f != null && !recorded) {
            // Last resort: the checker did not record this iteration's fault — main halted without
            // an event of its own, or main caught the delivered exception and carried on. Throwing
            // here makes the checker report it; JmcRuntime.resetIteration then skips its own
            // taskManager.reset() and clearSyncLocks() — the tear-down resets the task manager,
            // and the sync locks stay stale only for a later check in the same JVM.
            throw f;
        }
    }

    /**
     * A deadlock of locks, notifications and joins, with no task parked on a receive: the iteration is counted
     * as blocked in this strategy's own count, once, like one that a blocked receive ended. It is not an error:
     * the check goes on with the next iteration, as under the strategy for threads that this one extends. A fault
     * that is latched is still reported when the iteration is reset. An execution in which a process was created
     * and never started does not come here: that process is not parked, so the scheduler does not ask.
     */
    @Override
    protected int countDeadlock() {
        endedAtDeadlock = true;
        if (!iterationBlocked && fault == null) {
            iterationBlocked = true;
            blockedIterations++;
            if (report != null) {
                report.setBlockedIterations(blockedIterations);
            }
        }
        return blockedIterations;
    }

    @Override
    public String endedByTheProgram() {
        cutShort = true;
        return fault == null ? null : fault.getMessage();
    }

    /** Whether main has ended the check itself in the iteration under way. */
    protected final boolean isCutShort() {
        return cutShort;
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        super.teardown(report);
        report.setBlockedIterations(blockedIterations);
    }

    /**
     * Turns summarising of failed assertions on or off (see {@link AssertionSummariser}); off by default, where a
     * failed {@code JmcAssert.check} in any process fails the run.
     *
     * @param on whether to summarise failed assertions
     */
    public void setAssertionsAsErr(boolean on) {
        assertionsAsErr = on;
    }

    @Override
    public boolean summarisesAssertions() {
        return assertionsAsErr;
    }

    @Override
    public boolean evaluatingGuard() {
        return resolving;
    }

    @Override
    public boolean assertionSummarised(long runtimeTask) {
        return assertionsAsErr && asserted.containsKey(runtimeTask);
    }

    /**
     * The number of iterations, ended without a fault, in which at least one process's assertion failed.
     *
     * @return the count, 0 when summarising is off
     */
    public int assertionIterations() {
        return assertionIterations;
    }

    /**
     * Whether a subclass counts an iteration with a failed assertion itself, after its own checks of the iteration
     * (see {@link #countAssertionIteration()}); {@code false} here.
     *
     * @return {@code true} if the subclass counts
     */
    protected boolean defersAssertionCount() {
        return false;
    }

    /** Counts the iteration that ended last as one with a failed assertion. */
    protected void countAssertionIteration() {
        assertionIterations++;
    }

    /**
     * The processes whose assertion failed in the iteration that ended last (task id to message).
     *
     * @return the processes, empty when summarising is off
     */
    protected Map<Long, String> lastAsserted() {
        return lastAsserted;
    }

    /**
     * The number of iterations of this check so far in which some receive was blocked.
     *
     * @return the blocked-iteration count, as written to the report
     */
    public int blockedIterations() {
        return blockedIterations;
    }

    /**
     * The pending messages — exposed for tests and diagnostics; never for the API.
     *
     * @return the current buffers
     */
    public Buffers buffers() {
        return buffers;
    }

    /**
     * The task clocks — exposed for tests and diagnostics.
     *
     * @return the current clocks
     */
    public TaskClocks clocks() {
        return clocks;
    }

    /** Only the messages are explored, not the memory. */
    @Override
    public boolean missesRacesOnArrayElements() {
        return false;
    }
}
