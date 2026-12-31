package org.mpi_sws.jmc.api.mp;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.api.util.concurrent.JmcTaskName;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.AssertionSummariser;
import org.mpi_sws.jmc.strategies.mp.CallMarks;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * The thread a Must process runs on: {@link org.mpi_sws.jmc.api.util.concurrent.JmcThread}'s
 * runtime handshake, reproduced exactly, plus one thing {@code JmcThread} lacks — a failure of the
 * process body is handed to whoever awaits the process.
 *
 * <p>The handshake, identical to {@code JmcThread}'s so that a strategy sees the same events in the
 * same order: the task id is minted at construction ({@link JmcRuntime#addNewTask()}) and the
 * creating task recorded; {@link #start()} records the starting task, pauses it, starts the JVM
 * thread and waits; {@link #run()} reports {@code START_EVENT} with that starter as
 * {@code startedBy} (it need not be the creator), yields under the new task id,
 * runs the body, and in a {@code finally} reports {@code FINISH_EVENT} and joins the task;
 * {@link #join1()} reports {@code JOIN_REQUEST_EVENT} and, after the JVM join,
 * {@code JOIN_COMPLETE_EVENT}, each through a yield.
 *
 * <p>The difference: {@code JmcThread.run} catches {@code Exception} only and logs it, and an
 * {@code Error} such as an {@code AssertionError} leaves to an uncaught-exception handler whose
 * {@code HALT_EVENT} nothing consumes — the checker never learns that a process failed. Here {@code
 * run()} catches every {@link Throwable}; the two JMC control-flow signals (re-execution requested,
 * task blocked) are logged as before, and anything else is stored as the process's <em>failure</em>
 * and rethrown by {@link #join1()} on the joiner's thread, right after the {@code JOIN_COMPLETE}
 * yield. The joiner is main (a program must await every process it spawns), where the checker
 * records it as the iteration's error. Nothing escapes {@code run()}, so no uncaught-exception
 * handler is installed and no {@code HALT_EVENT} is reported.
 *
 * <p><b>Awaiting a process that ended blocked</b> (as in Must's semantics and TraceForge's
 * join): the awaiter does not return. {@link #join1()} then raises, instead of
 * {@code JOIN_COMPLETE_EVENT}, a blocking {@code MP_RECV_REQUEST_EVENT} whose guard accepts
 * nothing, marked {@code awaitOfBlocked}; the strategy parks it as it parks any blocking receive
 * with nothing to read and blocks it when nothing else can run, and the {@code HaltTaskException}
 * that blocks it propagates.
 *
 * <p><b>Creation is reported</b>: the constructor raises {@code TASK_CREATED_EVENT} on the
 * creator's thread with {@code createdTask}, an event type that only this class raises (and only
 * the message-passing strategies consume), so that a strategy can name the task when it is created
 * (as TraceForge names a thread at its spawn), before any event can carry its {@code Tid}. It is a
 * notification, not a scheduling point (no yield). Apart from it and the blocked await, the event
 * sequence is {@code JmcThread}'s.
 *
 * <p><b>Daemons</b>: the creation event carries {@code daemon}; a daemon is not awaitable
 * ({@link #join1()} refuses before raising any event). See {@link MpProcess#spawnDaemon}.
 *
 * <p><b>A failure is an error of the iteration when it happens</b> (as TraceForge ends the
 * exploration on a panic in any thread, joined or not). {@code FINISH_EVENT}
 * carries {@code failed} and {@code failure} (the throwable's {@code toString()}); the strategies
 * (mp-random, must) latch it as the iteration's fault and hand it to main on main's next event, so
 * a program cannot catch a process failure at an await. The rethrow in {@link #join1()} remains for
 * a joiner that reaches it first.
 *
 * <p>No method of this class is named {@code join} or {@code yield}: the agent's
 * {@code ThreadCallReplacerClassVisitor} rewrites every {@code join()V} call site.
 */
public final class MpThread extends Thread {

    private static final Logger LOGGER = LogManager.getLogger(MpThread.class);

    private final Long taskId;
    private final Long createdBy;
    /**
     * The task that started this process, recorded as {@code startedBy} in the start event: the
     * creator until {@link #start()} sets it to the starting task.
     */
    private Long startedBy;
    /** The iteration this process belongs to: {@link #EPOCH} when it was created. */
    private final long epoch;
    /**
     * The runtime's {@link Generation} when this process was created. Its thread carries it while the process runs
     * ({@link #run()}), so that the runtime's own checks end the thread once the iteration is over, as they end a
     * leftover {@code JmcThread}.
     */
    private final long generation;
    /** The body; set at construction, or once before {@link #start()} for a process made by {@code MpProcess.create}. */
    private volatile Runnable body;

    /** Whether the process was made by {@code MpProcess.create}/{@code createDaemon}: reported on its creation event. */
    private final boolean pending;

    /**
     * Whether this is a daemon process (as TraceForge's {@code spawn_daemon}): not awaitable, and
     * main need not await it. Reported on the creation event.
     */
    private final boolean daemon;

    /** The role the process was spawned with, reported on the creation event; empty for none. */
    private final String role;

    /** Daemons created since {@link #resetDaemonCount()}, counted on every creation path. */
    private static final AtomicInteger DAEMONS_CREATED = new AtomicInteger();

    /**
     * The iteration counter. The message-passing strategies advance it first
     * thing in {@code resetIteration}, before the runtime's task manager wakes every task still
     * paused with {@code null}. A process thread woken that way belongs to an iteration that is
     * over (it was parked when the iteration ended with an error), and the wake can land after the
     * next iteration, or the next run in the same JVM, has started: its events would then reach the
     * new iteration's strategy under a task id the new iteration has reused (a failed {@code
     * FINISH_EVENT} failing an unrelated run; a scheduler resuming a task that does not exist; a
     * hang). Such a thread now ends silently: every runtime call of this package checks the counter
     * first ({@link #exitIfStale()}), and {@link #run()} raises no {@code FINISH_EVENT} and no join
     * for it.
     *
     * <p>That alone is not enough: a stale thread wakes inside the runtime's own wait,
     * which removes the task's future <em>by id</em> before control returns here; if the next
     * iteration had already reused the id, it would remove the new task's future. So no process is
     * created while a process thread of an earlier iteration is still alive ({@link #ALIVE},
     * {@link #awaitOlderThreads}): ids are reused only after every stale thread has finished its
     * cleanup.
     *
     * <p>Limit: a stale thread unwinds with {@link Stale}, but Java still runs the body's
     * {@code finally} code. Calls into this package from there end it again; code that touches only
     * the program's own state, blocks or loops cannot be stopped — the next process creation then
     * fails loudly after {@link #staleWaitMillis} instead of hanging.
     */
    private static final AtomicLong EPOCH = new AtomicLong();

    /**
     * The process whose harness is running on the calling thread, or none: set when {@link #run()} starts and
     * restored to what it was when {@code run()} returns (so a {@code run()} called inside another harness leaves
     * the outer process current). The package resolves the current process through this mapping, never through the
     * class of {@link Thread#currentThread()}, so that the thread a process runs on need not be an {@code
     * MpThread}.
     *
     * <p>On a thread started by {@link #start()} this answers exactly as the old class test did while the harness
     * runs. One case differs: {@code run()} called directly (not through {@code start()}) on main or on another
     * thread runs the harness as that process, so for its duration the caller counts as that process ({@link
     * MpProcess#runMain} refuses, the stale check applies). Programs written against the Must API never call {@code
     * run()} themselves; {@link MpProcess} starts every process.
     */
    private static final ThreadLocal<MpThread> CURRENT = new ThreadLocal<>();

    /**
     * The process running on the calling thread.
     *
     * @return the process, or {@code null} on any thread that is not running a process harness (main included,
     *     outside a direct {@code run()} call)
     */
    static MpThread current() {
        return CURRENT.get();
    }

    /**
     * Whether the calling thread runs a process, on a platform or a virtual thread.
     *
     * @return {@code true} if it does
     */
    public static boolean runsAProcess() {
        return CURRENT.get() != null;
    }

    /** Process threads started and not yet returned from {@link #run()}; guarded by itself. */
    private static final Set<MpThread> ALIVE = new HashSet<>();

    /** The default of {@link #staleWaitMillis}: 30 s. */
    public static final long DEFAULT_STALE_WAIT_MILLIS = 30_000L;

    /**
     * How long a process creation waits for the threads of earlier iterations to end; {@link
     * #DEFAULT_STALE_WAIT_MILLIS} unless set with {@link #setStaleWaitMillis} (the split mode of the
     * Must strategy uses 300 s).
     */
    private static volatile long staleWaitMillis = DEFAULT_STALE_WAIT_MILLIS;

    /**
     * How long a process creation waits for the threads of earlier iterations to end.
     *
     * @return the bound in milliseconds
     */
    public static long staleWaitMillis() {
        return staleWaitMillis;
    }

    /**
     * Sets how long a process creation waits for the threads of earlier iterations to end.
     *
     * @param millis the bound in milliseconds, at least 1
     * @throws IllegalArgumentException if {@code millis} is less than 1
     */
    public static void setStaleWaitMillis(long millis) {
        if (millis < 1) {
            throw new IllegalArgumentException("stale-thread wait must be at least 1 ms, was " + millis);
        }
        staleWaitMillis = millis;
    }

    /**
     * The system property that runs process bodies on virtual threads: {@code -Djmc.mp.virtualThreads=true}. Off by
     * default. Needs a JDK with virtual threads (21 or later); on an older JDK loading this class fails, the cause
     * naming the property. Read once, when the class is loaded.
     *
     * <p>On JDK 21 a virtual thread that parks while holding a monitor pins its carrier, and one in {@code
     * Object.wait} holds its carrier too (the scheduler may add a carrier to compensate, up to its maximum pool
     * size). The hand-off does neither: the scheduler releases its monitors before a task parks on its future. {@link
     * #awaitOlderThreads} calls {@code Object.wait}, only while threads of an earlier iteration are alive.
     */
    public static final String VIRTUAL_THREADS_PROPERTY = "jmc.mp.virtualThreads";

    /**
     * The factory of virtual threads when {@link #VIRTUAL_THREADS_PROPERTY} is set, else {@code null}. Looked up
     * reflectively once, so that the class still compiles for Java 17.
     */
    private static final ThreadFactory VIRTUAL = Boolean.getBoolean(VIRTUAL_THREADS_PROPERTY) ? virtualFactory() : null;

    private static ThreadFactory virtualFactory() {
        try {
            Object builder = Thread.class.getMethod("ofVirtual").invoke(null);
            return (ThreadFactory) Class.forName("java.lang.Thread$Builder").getMethod("factory").invoke(builder);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(VIRTUAL_THREADS_PROPERTY + " is set but this JVM ("
                    + System.getProperty("java.version") + ") has no virtual threads", e);
        }
    }

    /**
     * With {@link #VIRTUAL_THREADS_PROPERTY}: the virtual thread that runs this process's {@link #run()}, set by
     * {@link #start()}; this {@code Thread} object itself is then never started. {@code null} otherwise, and before
     * the start.
     */
    private volatile Thread carrier;

    /** What ended the body, other than JMC control flow; rethrown to the joiner by {@link #join1()}. */
    private volatile Throwable failure;

    /** The {@code AssertionError} of this process's failed {@code JmcAssert.check}, or {@code null}. */
    private volatile AssertionError reportedAssertion;

    /** Whether the body ended because the strategy blocked the task (Must's blocked label). */
    private volatile boolean endedBlocked;

    /**
     * Whether an operation of this package failed on this process's thread (R2); {@code null} unless a strategy that
     * judges failures itself was installed when the process was created.
     */
    private final CallMarks marks;

    /**
     * The strategy this process was created under, if it judges failures itself ({@link TrustedFailures}); else
     * {@code null}, and then the process runs in {@link #harness()}.
     */
    private final TrustedFailures trusted;
    /** The iteration of {@link #trusted} in which this process was created; 0 without one. */
    private final long iteration;
    /** 1 once the thread that JMC started for this process has claimed it (R3); only with {@link TrustedFailures}. */
    private volatile int claimed;
    private static final AtomicIntegerFieldUpdater<MpThread> CLAIMED =
            AtomicIntegerFieldUpdater.newUpdater(MpThread.class, "claimed");
    /** How the body ended, set by the trusted harness before the end event; {@code null} until then. */
    private MpHarnessAccess.BodyEnd ended;
    /** What the body threw, set together with {@link #ended}; no method of it is called here. */
    private Throwable thrown;

    /**
     * Creates the thread for a process body; mints the task id now, as {@code JmcThread} does.
     *
     * @param body the process body
     */
    public MpThread(Runnable body) {
        this(refuseDirect(body), false, "");
    }

    /**
     * Creates the thread for a process body with a role; mints the task id now. The
     * role travels on the creation event; an export identifies a process by it, not by position.
     *
     * @param body the process body
     * @param role the role name; the empty string for none
     */
    public MpThread(Runnable body, String role) {
        this(refuseDirect(body), false, role);
    }

    /**
     * Creates the thread for a process body, a daemon or not; mints the task id now.
     *
     * @param body the process body
     * @param daemon whether the process is a daemon: main need not await it, it is not awaitable,
     *     and its ending blocked on a receive does not make the execution blocked
     */
    public MpThread(Runnable body, boolean daemon) {
        this(refuseDirect(body), daemon, "");
    }

    private MpThread(Runnable body, boolean daemon, String role) {
        this(Objects.requireNonNull(body, "body"), daemon, role, false);
    }

    /**
     * Creates the thread of a process whose body is given later ({@link #install}), for
     * {@code MpProcess.create}: mints the task id and reports the creation now, marked {@code pending}.
     *
     * @param role the role name; the empty string for none
     * @param daemon whether the process is a daemon
     */
    MpThread(String role, boolean daemon) {
        this(null, daemon, role, true);
    }

    private MpThread(Runnable body, boolean daemon, String role, boolean pending) {
        super();
        this.body = body;
        this.pending = pending;
        this.daemon = daemon;
        this.role = Objects.requireNonNull(role, "role");
        exitIfStale();
        SchedulingStrategy installed = JmcRuntime.strategy();
        this.marks = installed instanceof TrustedFailures ? new CallMarks() : null;
        this.trusted = installed instanceof TrustedFailures s && s.active() ? s : null;
        this.iteration = trusted == null ? 0 : trusted.iteration();
        this.epoch = EPOCH.get();
        this.generation = Generation.current();
        awaitOlderThreads(epoch);
        // Counted before the runtime calls below: if the generation moves on between the check above and them,
        // they end the thread after the count (a creation that never happened is counted, in an iteration that is
        // over; runMain resets the count before the next body).
        if (daemon) {
            DAEMONS_CREATED.incrementAndGet();
        }
        this.taskId = JmcRuntime.addNewTask();
        this.createdBy = JmcRuntime.currentTask();
        JmcTaskName.made(taskId, createdBy, generation);
        this.startedBy = createdBy;
        // Tell the strategy now, on the creator's thread, so that it can name the task by
        // its creation path before the program uses its Tid (a send to it, a payload naming it).
        JmcRuntimeEvent.Builder created =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.TASK_CREATED_EVENT)
                        .taskId(createdBy)
                        .param("createdTask", taskId)
                        .param("daemon", daemon)
                        .param("role", role);
        if (pending) {
            // Only processes made by MpProcess.create carry it: every other creation event is unchanged.
            created.param("pending", true);
        }
        JmcRuntime.updateEvent(ApiCall.event(created.build()));
    }

    /**
     * Creates a process for {@link MpProcess}: as the public constructors, which a strategy that judges failures
     * itself refuses to the program.
     */
    static MpThread make(Runnable body, boolean daemon, String role) {
        return new MpThread(body, daemon, role);
    }

    /**
     * Sets the body of a process made by {@code MpProcess.create}, once, before {@link #start()}.
     *
     * @param b the body
     * @throws IllegalStateException if the process already has a body
     */
    void install(Runnable b) {
        if (body != null) {
            throw new IllegalStateException("process " + taskId + " already has a body");
        }
        body = Objects.requireNonNull(b, "body");
    }

    /** The task that created this process. */
    Long createdBy() {
        return createdBy;
    }


    /**
     * The JMC task id of this process.
     *
     * @return the id
     */
    public Long getTaskId() {
        return taskId;
    }

    /**
     * Starts the process under JMC's control, exactly as {@code JmcThread.start()}: pauses the
     * current task, starts the JVM thread, and waits until the runtime resumes the parent.
     *
     * <p>A second call throws, as in Java. One by a task other than the first starter is refused.
     *
     * @throws IllegalThreadStateException if the calling task has started this process before
     */
    @Override
    public void start() {
        refuseDirect();
        start0();
    }

    /** {@link #start()} for {@link MpProcess}, without the refusal of a direct call. */
    void start0() {
        exitIfStale();
        if (outlived()) {
            // A process object of an earlier iteration or check: its harness would end at once, without the start
            // event that lets the starter go on, so the starter would wait for ever.
            throw new IllegalStateException("process " + taskId + " belongs to an earlier execution");
        }
        Long current = JmcRuntime.currentTask();
        if (VIRTUAL == null ? super.getState() != State.NEW : carrier != null) {
            // Before the pause, which nothing would take back: the program can catch this and go on.
            if (!current.equals(startedBy) && !current.equals(taskId)) {
                // Which start fails depends on the order, and a failed one is no event.
                JmcRefusal.refuse("start() of a process that another process has started");
            }
            throw new IllegalThreadStateException();
        }
        // The started process inherits the starter's causal past, which need not be the creator's.
        // Thread.start() orders this write before run() reads it.
        startedBy = current;
        JmcRuntime.pause(current);
        boolean added;
        synchronized (ALIVE) {
            // false if the thread is registered already: its registration stays
            added = ALIVE.add(this);
        }
        try {
            if (VIRTUAL == null) {
                super.start();
            } else {
                startVirtual();
            }
        } catch (RuntimeException | Error e) {
            if (added) {
                // No harness will run to remove it: a failed start must not hold up later
                // creations.
                synchronized (ALIVE) {
                    ALIVE.remove(this);
                    ALIVE.notifyAll();
                }
            }
            throw e;
        }
        JmcRuntime.wait(current);
        exitIfStale();
    }

    /**
     * Starts {@link #run()} on a new virtual thread, refusing a second start as {@link Thread#start()} does.
     * Synchronized so that two racing starts cannot both create one.
     */
    private synchronized void startVirtual() {
        if (carrier != null) {
            throw new IllegalThreadStateException();
        }
        Thread t = VIRTUAL.newThread(this);
        // Published before the thread can run, so that a joiner that learns of the process's end through the
        // runtime always finds the thread to join; withdrawn if the start fails.
        carrier = t;
        try {
            t.start();
        } catch (RuntimeException | Error e) {
            carrier = null;
            throw e;
        }
        Runnable hook = afterVirtualStartForTesting;
        if (hook != null) {
            hook.run();
        }
    }

    /**
     * Run on the starting thread right after a virtual thread starts, for tests only: it holds the starter where a
     * publication after the start would still be pending. {@code null} outside tests.
     */
    static volatile Runnable afterVirtualStartForTesting;

    /**
     * Run by {@link #run()} after the harness returned, before the thread ends, for tests only: it keeps a finished
     * process's thread alive, so that a join that does not wait for that thread is seen. {@code null} outside tests.
     */
    static volatile Runnable afterHarnessForTesting;

    /**
     * The thread that runs this process's {@link #run()} once started: the virtual thread with {@link
     * #VIRTUAL_THREADS_PROPERTY}, else this thread.
     */
    Thread runningThread() {
        Thread c = carrier;
        return c != null ? c : this;
    }

    /** Whether process bodies run on virtual threads ({@link #VIRTUAL_THREADS_PROPERTY}). */
    static boolean virtualThreads() {
        return VIRTUAL != null;
    }

    /** The harness; see the class comment. */
    @Override
    public void run() {
        // R12: under every other strategy this is null, and what follows is the harness as it was.
        TrustedFailures strategy = trusted != null ? trusted : trustedStrategy();
        if (strategy != null) {
            trustedRun(strategy);
            return;
        }
        MpThread outer = CURRENT.get();
        CURRENT.set(this);
        // The thread carries this process's generation while it runs it (any thread: a platform or a virtual one,
        // or the thread of a direct run() call), and what it carried before once it returns.
        long outerGeneration = Generation.carry(generation);
        try {
            harness();
        } catch (Throwable e) {
            // The harness's own runtime calls (the start and end events, the join) lie outside the body's handler; an
            // exit raised there ends the thread as silently as one from the body.
            if (!(e instanceof ThreadExit)) {
                throw e;
            }
            LOGGER.debug("Process {} ended by the exit of an iteration that is over", taskId);
        } finally {
            Runnable hook = afterHarnessForTesting;
            if (hook != null) {
                hook.run();
            }
            Generation.restore(outerGeneration);
            if (outer == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(outer);
            }
            synchronized (ALIVE) {
                ALIVE.remove(this);
                ALIVE.notifyAll();
            }
        }
    }

    private void harness() {
        if (outlived()) {
            LOGGER.debug("Process {} started after its iteration ended; ending without events", taskId);
            return;
        }
        JmcRuntimeEvent start =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.START_EVENT)
                        .taskId(taskId)
                        .param("startedBy", startedBy)
                        .build();
        boolean stoppedAtTheStart = false;
        try {
            JmcRuntime.updateEvent(start);
        } catch (HaltTaskException e) {
            // Of a process that the clean-up of a stopped one has started: in the program it is never started.
            stoppedAtTheStart = true;
            LOGGER.debug("Process {} stopped at its start: {}", taskId, e.getMessage());
        }
        boolean stale = false;
        try {
            JmcRuntime.yield(taskId);
            exitIfStale();
            if (!stoppedAtTheStart) {
                body.run();
            }
        } catch (Throwable e) {
            if (e instanceof ThreadExit) {
                // Stale or the runtime's LeftoverThreadExit: the thread of an iteration that is over ends here.
                stale = true;
            } else if (e instanceof HaltExecutionException h && h.isReexecutionNeeded()) {
                LOGGER.debug("Re-execution needed, throwing HaltExecutionException");
            } else if (e instanceof HaltTaskException h && h.isBlocked()) {
                LOGGER.debug("Blocked task execution, throwing HaltTaskException");
                // Of a close(), for example: Java throws what was thrown first.
                failure = JmcRuntime.errorOfTheVirtualMachine(e);
                endedBlocked = failure == null;
                noteErrorOfTheVirtualMachine(e);
            } else {
                LOGGER.error("Exception running the process: {}", e.toString());
                failure = e;
                noteErrorOfTheVirtualMachine(e);
            }
        }
        // outlived() also covers a body that caught the exit and returned, including in the window in which the
        // runtime's generation has moved on and the strategy's epoch not yet.
        if (stale || outlived()) {
            // The iteration this process belonged to is over: report nothing to the next one.
            LOGGER.debug("Process {} outlived its iteration; ending without events", taskId);
            return;
        }
        if (JmcRuntime.isPastItsEnd() && JmcRuntime.errorOfTheVirtualMachine(failure) == null
                && stopsAtAssumptions()) {
            // JMC stopped the process, and its code went on: it caught the stop, or its clean-up threw something else.
            // In the program it waits for ever, and so does its awaiter. mp-state stops the awaiter itself.
            endedBlocked = true;
        }
        JmcRuntimeEvent finish =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.FINISH_EVENT)
                        .taskId(taskId)
                        .param("failed", failure != null)
                        .param("failure", String.valueOf(failure))
                        // The failure is the very error of a failed JmcAssert.check (not a replacement thrown later,
                        // e.g. from a finally block); or the body caught that error and returned.
                        .param("assertion", failure != null && failure == reportedAssertion)
                        .param("caughtAssertion", failure == null && reportedAssertion != null)
                        .build();
        try {
            JmcRuntime.updateEvent(finish);
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to finish task : {}", e.getMessage());
        }
        JmcRuntime.join(taskId);
    }

    /**
     * {@link #run()} under a strategy that judges failures itself. The process is claimed first (R3): only the thread
     * that JMC started for it, and only once (R11: {@link #runningThread()} is the virtual thread, published before its
     * start, or this thread). A call by anyone else is refused before {@link #CURRENT} or any event
     * is touched.
     */
    private void trustedRun(TrustedFailures strategy) {
        // Without marks the process was made before the strategy was installed.
        if (marks == null || Thread.currentThread() != runningThread() || !CLAIMED.compareAndSet(this, 0, 1)) {
            strategy.toolFault(TrustedFailures.Fault.DIRECT_ENTRY);
            throw HaltExecutionException.error("direct call of MpThread.run");
        }
        CURRENT.set(this);
        long outerGeneration = Generation.carry(generation);
        try {
            trustedHarness(strategy);
        } catch (Throwable e) {
            // Nothing below lets a throwable of the program out; this is a failure of the harness itself.
            if (!strategy.iterationEnded(iteration)) {
                strategy.toolFault(TrustedFailures.Fault.HARNESS);
            }
        } finally {
            Runnable hook = afterHarnessForTesting;
            if (hook != null) {
                hook.run();
            }
            Generation.restore(outerGeneration);
            CURRENT.remove();
            synchronized (ALIVE) {
                ALIVE.remove(this);
                ALIVE.notifyAll();
            }
        }
    }

    /**
     * Whether the strategy keeps a process at a failed {@code JmcAssume.assume} as at a failed {@code
     * MpProcess.assume}. Not for programs.
     */
    public static boolean stopsAtAssumptions() {
        SchedulingStrategy strategy = JmcRuntime.strategy();
        if (strategy instanceof MeasureGraphCoverageStrategy coverage) {
            strategy = coverage.measured();
        }
        return strategy instanceof MpRandomSchedulingStrategy || strategy instanceof MustStrategy;
    }

    /**
     * In a process that JMC has stopped, the strategy takes no failure: its clean-up is no part of the execution. An
     * error of the virtual machine there means that JMC cannot vouch for the execution, so the check learns of it here.
     */
    private void noteErrorOfTheVirtualMachine(Throwable e) {
        if (JmcRuntime.isTaskHalted() && JmcRuntime.errorOfTheVirtualMachine(e) != null) {
            JmcRuntime.taskFailed(taskId, e);
        }
    }

    /**
     * The harness under a strategy that judges failures itself; {@link #harness()} is not used then.
     *
     * <p>Trusted termination (R5): between the end of the body and the strategy's decision, only a null test,
     * {@code instanceof}, {@code Class.isInstance} (by the strategy) and {@code getClass().getName()} are applied to
     * what the body threw; there is no log statement in this method or below it.
     *
     * <p>Leftovers (R6): every return before the end event first asks {@link TrustedFailures#iterationEnded}. If the
     * iteration has not ended, the fault is recorded and the end event and the join still follow, so that the
     * scheduler is called and the run ends at once.
     */
    private void trustedHarness(TrustedFailures strategy) {
        boolean entered = false;
        try {
            if (outlived()) {
                if (strategy.iterationEnded(iteration)) {
                    return;
                }
                strategy.toolFault(TrustedFailures.Fault.LEFTOVER);
            } else {
                JmcRuntime.updateEvent(ApiCall.event(
                        new JmcRuntimeEvent.Builder()
                                .type(JmcRuntimeEvent.Type.START_EVENT)
                                .taskId(taskId)
                                .param("startedBy", startedBy)
                                .build()));
                JmcRuntime.yield(taskId);
                exitIfStale();
                confirm(marks, null);
                entered = true;
            }
        } catch (Throwable fault) {
            if (strategy.iterationEnded(iteration)) {
                return;
            }
            strategy.toolFault(TrustedFailures.Fault.HARNESS);
        }
        Throwable e = null;
        if (entered) {
            try {
                body.run();
            } catch (Throwable t) {
                e = t;
            }
        }
        MpHarnessAccess.BodyEnd end = bodyEnd(entered, e);
        if (end == MpHarnessAccess.BodyEnd.TOOL || end == MpHarnessAccess.BodyEnd.LEFTOVER) {
            if (strategy.iterationEnded(iteration)) {
                return;
            }
            if (end == MpHarnessAccess.BodyEnd.LEFTOVER) {
                // An exit without the strategy's evidence is not one of a leftover thread.
                strategy.toolFault(TrustedFailures.Fault.LEFTOVER);
                end = MpHarnessAccess.BodyEnd.CONTROL;
            }
        }
        thrown = e;
        ended = end;
        // A flag left set by the body would lose the wake-up of the scheduler below, and the run would end by time.
        Thread.interrupted();
        try {
            JmcRuntime.updateEvent(ApiCall.event(
                    new JmcRuntimeEvent.Builder()
                            .type(JmcRuntimeEvent.Type.FINISH_EVENT)
                            .taskId(taskId)
                            .param("failed", e != null)
                            .param("failure", e == null ? "null" : e.getClass().getName())
                            .param("assertion", false)
                            .param("caughtAssertion", false)
                            .build()));
        } catch (Throwable fault) {
            if (strategy.iterationEnded(iteration)) {
                return;
            }
            strategy.toolFault(TrustedFailures.Fault.HARNESS);
        }
        try {
            JmcRuntime.join(taskId);
        } catch (Throwable fault) {
            if (!strategy.iterationEnded(iteration)) {
                strategy.toolFault(TrustedFailures.Fault.HARNESS);
            }
        }
    }

    /**
     * How the body ended, first match. A failed call of this package comes first, also after a normal return, so that
     * nothing the program does after one counts as its own behaviour.
     */
    private MpHarnessAccess.BodyEnd bodyEnd(boolean entered, Throwable e) {
        if (!entered || marks.isOpen() || marks.hasFailed()) {
            return MpHarnessAccess.BodyEnd.TOOL;
        }
        if (e instanceof ThreadExit || outlived()) {
            return MpHarnessAccess.BodyEnd.LEFTOVER;
        }
        if (e instanceof HaltTaskException || e instanceof HaltExecutionException
                || e instanceof HaltCheckerException || e instanceof VirtualMachineError) {
            return MpHarnessAccess.BodyEnd.CONTROL;
        }
        return e != null ? MpHarnessAccess.BodyEnd.THREW : MpHarnessAccess.BodyEnd.RETURNED;
    }

    /**
     * Awaits the process, exactly as {@code JmcThread.join1()}, then rethrows its failure, if any,
     * on the calling thread.
     *
     * @throws InterruptedException if the JVM join is interrupted
     */
    public void join1() throws InterruptedException {
        refuseDirect();
        join0();
    }

    /** {@link #join1()} for {@link MpProcess}, without the refusal of a direct call. */
    void join0() throws InterruptedException {
        exitIfStale();
        if (daemon) {
            throw new IllegalStateException("process " + taskId + " is a daemon, which is not awaitable");
        }
        Long requestingTask = JmcRuntime.currentTask();
        JmcRuntimeEvent request =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT)
                        .taskId(requestingTask)
                        .param("waitingTask", taskId)
                        .build();
        try {
            JmcRuntime.updateEventAndYield(ApiCall.event(request));
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to join task : {}", e.getMessage());
        }
        exitIfStale();
        Thread c = carrier;
        if (c != null) {
            c.join(0L);
        } else {
            super.join(0L);
        }
        exitIfStale();
        if (endedBlocked) {
            awaitBlocked(requestingTask);
        }
        JmcRuntimeEvent completed =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT)
                        .taskId(requestingTask)
                        .param("joinedTask", taskId)
                        .build();
        try {
            JmcRuntime.updateEventAndYield(ApiCall.event(completed));
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to complete join task : {}", e.getMessage());
        }
        exitIfStale();
        Throwable f = failure;
        if (f != null && f == reportedAssertion
                && JmcRuntime.strategy() instanceof AssertionSummariser s && s.assertionSummarised(taskId)) {
            // A summarised failed assertion: the process is the execution's err process, and its awaiter goes on.
            return;
        }
        if (f != null) {
            if (f instanceof Error er) {
                throw er;
            }
            if (f instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("process " + taskId + " failed", f);
        }
    }

    /**
     * The awaiter of a process that ended blocked blocks too (class comment). Raises a blocking
     * receive that nothing can match and lets the block end the awaiter; never returns normally.
     */
    private void awaitBlocked(Long requestingTask) {
        exitIfStale();
        JmcRuntimeEvent request =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT)
                        .taskId(requestingTask)
                        .param("model", CommunicationModel.P2P)
                        .param("guard", (Predicate<MpMessage>) m -> false)
                        .param("blocking", true)
                        .param("awaitOfBlocked", taskId)
                        .build();
        // A HaltTaskException (the strategy blocked the awaiter) propagates, ending the awaiter.
        Object answer = JmcRuntime.updateEventAndYield(ApiCall.event(request));
        exitIfStale();
        if (answer instanceof MpFaultValue f) {
            throw HaltExecutionException.error(f.message());
        }
        throw new IllegalStateException("contract violation: the strategy resumed task " + requestingTask
                + " (answer " + answer + ") past its await of process " + taskId + ", which ended blocked");
    }

    /**
     * The throwable that ended the body, if any — for tests.
     *
     * @return the failure, or {@code null}
     */
    public Throwable failure() {
        return failure;
    }

    /**
     * Advances the iteration counter ({@link #EPOCH}); the message-passing strategies call it first
     * thing in {@code resetIteration}, before the runtime wakes the tasks still paused.
     */
    public static void newEpoch() {
        EPOCH.incrementAndGet();
    }

    /**
     * Waits until no process thread of an iteration before {@code current} is alive (class field
     * {@link #EPOCH}): its cleanup may still remove a task future by an id this iteration is about
     * to reuse. Normally returns at once; after an iteration that ended with a paused process it
     * waits for that thread's silent exit. It compares epochs only: a thread left over only by the
     * runtime's generation (a replay whose run failed moves the generation at its tear-down, not the
     * epoch) is not waited for; the task manager removes a future only if it is still the same
     * object, and the generation checks end that thread at its next runtime entry.
     *
     * @throws IllegalStateException if a thread of an earlier iteration is still alive after
     *     {@link #staleWaitMillis}: a body's {@code finally} code blocked or looped
     */
    private static void awaitOlderThreads(long current) {
        long wait = staleWaitMillis;
        long deadline = System.currentTimeMillis() + wait;
        synchronized (ALIVE) {
            while (true) {
                List<Long> older = new ArrayList<>();
                for (MpThread t : ALIVE) {
                    if (t.epoch < current) {
                        older.add(t.taskId);
                    }
                }
                if (older.isEmpty()) {
                    return;
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    throw new IllegalStateException("process thread(s) " + older + " of an earlier iteration"
                            + " are still running " + wait + " ms after it ended; a process"
                            + " body's finally code must not block or loop");
                }
                try {
                    ALIVE.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while waiting for the processes of an"
                            + " earlier iteration to end", e);
                }
            }
        }
    }

    /**
     * Reports a failed {@code JmcAssert.check} of the calling process before its {@code AssertionError} is thrown: on
     * a process thread of the current iteration, raises {@link JmcRuntimeEvent.Type#MP_ASSERT_FAILED_EVENT} with the
     * message and remembers the error, so that the process's end and its awaiter can tell this very error from
     * another failure. A thread of an iteration that is over ends here, as at every other runtime call. Nothing happens
     * on a thread that is not a process, when the run's strategy does not summarise failed assertions, or inside a
     * receive guard, whichever process's thread evaluates it (the error is then thrown exactly as without this
     * call).
     *
     * @param error the error about to be thrown
     */
    public static void reportAssertion(AssertionError error) {
        MpThread t = CURRENT.get();
        if (t == null || !(JmcRuntime.strategy() instanceof AssertionSummariser s) || !s.summarisesAssertions()) {
            return;
        }
        exitIfStale();
        if (s.evaluatingGuard()) {
            // The guard's own throw, not a failed check of this process.
            return;
        }
        if (t.reportedAssertion == null) {
            // A second failed check (e.g. in a finally block) is refused by the strategy; the first error stays the
            // one the process's end is compared with.
            t.reportedAssertion = error;
        }
        JmcRuntimeEvent event = new JmcRuntimeEvent.Builder()
                .type(JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT)
                .taskId(t.taskId)
                .param("message", String.valueOf(error.getMessage()))
                .build();
        try {
            JmcRuntime.updateEvent(ApiCall.event(event));
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to report the failed assertion of task {}: {}", t.taskId, e.getMessage());
        }
        exitIfStale();
    }

    /**
     * Ends the calling thread, by throwing {@link Stale}, if it is a process thread whose iteration
     * is over (by either counter, {@link #outlived()}); does nothing on main or on a current process.
     * Called after every runtime call of this package that can wake a thread, and before every call
     * that raises an event or changes this package's shared state.
     */
    static void exitIfStale() {
        MpThread t = CURRENT.get();
        if (t != null && t.outlived()) {
            throw new Stale(t.taskId);
        }
    }

    // ------------------------------------------------------------------ calls of this package (R1, R2)

    /**
     * Begins an operation of this package under a strategy that judges failures itself; called through {@link
     * ApiCall#enter} as the first statement of each operation that raises an event, waits, or can fail for a reason of
     * JMC. Marks the call on the calling process or on main, then refuses a call made while that strategy evaluates
     * program code (before any task lookup: the evaluation may run inside a scheduling step).
     *
     * <p>There is no {@code finally} for the marks on purpose: whatever leaves the operation other than its normal
     * return leaves the call open, before a handler of the program can run.
     *
     * @param operation the name of the operation, for the refusal
     * @return the marks set, or {@code null} on a thread that is neither; to be passed to {@link #exitCall}
     */
    static CallMarks enterCall(String operation) {
        if (!(JmcRuntime.strategy() instanceof TrustedFailures s)) {
            return null;
        }
        CallMarks marks = mark(s);
        if (s.active()) {
            ApiCall.refuseInEvaluation(s, operation);
        }
        return marks;
    }

    /**
     * Marks the calling process, or main while it runs the initialiser, as inside a call. Nothing before the marks can
     * fail for a reason of JMC.
     *
     * <p>On main, a call after a failed one is refused at once. If the failed one was a wait, the started process is no
     * longer awaited: the runtime may have another current task or none, or its scheduler may have ended because it
     * found main not paused. A further wait of main might then never end. A process needs no refusal here: its next
     * event is refused, or its end is.
     */
    static CallMarks mark(TrustedFailures strategy) {
        MpThread t = CURRENT.get();
        CallMarks marks = t != null ? t.marks : strategy.mainMarks();
        if (marks == null) {
            // Here and not only at the event: a call may fail before it, for example because there is no current task.
            strategy.noteCaller();
        } else {
            marks.begin();
            if (t == null && marks.hasFailed()) {
                strategy.toolFault(TrustedFailures.Fault.FAILED_CALL);
                throw HaltExecutionException.error("a call of the API failed before in the initialiser");
            }
        }
        return marks;
    }

    /**
     * Checks the answer of a scheduling operation (R4): called after the wait and its {@link #exitIfStale()}. A normal
     * return of the runtime's wait does not prove that the strategy answered this request, so a strategy that judges
     * failures itself is asked. Does nothing under any other strategy.
     *
     * @param marks what {@link ApiCall#enter} returned
     * @param answer what the wait returned
     */
    static void confirm(CallMarks marks, Object answer) {
        if (marks != null && JmcRuntime.strategy() instanceof TrustedFailures s && !s.confirm(answer)) {
            s.toolFault(TrustedFailures.Fault.DELIVERY);
            throw HaltExecutionException.error("an answer that the strategy did not give");
        }
    }

    /** Ends an operation normally: the last statement before its return, and the only place that clears a mark. */
    static void exitCall(CallMarks marks) {
        if (marks != null) {
            marks.end();
        }
    }

    /** The active strategy if it judges failures itself, else {@code null}. */
    static TrustedFailures trustedStrategy() {
        return JmcRuntime.strategy() instanceof TrustedFailures s && s.active() ? s : null;
    }

    /**
     * Refuses a direct call of an operation that only JMC may use, under a strategy that judges failures itself: the
     * fault is recorded first, so the run cannot end with a verdict if the program swallows the exception.
     */
    static void refuseDirect() {
        TrustedFailures s = trustedStrategy();
        if (s != null) {
            s.toolFault(TrustedFailures.Fault.DIRECT_ENTRY);
            throw HaltExecutionException.error("direct use of a class of JMC's runtime");
        }
    }

    /** {@link #refuseDirect()} as the first action of a public constructor. */
    private static Runnable refuseDirect(Runnable body) {
        refuseDirect();
        return body;
    }

    /** What the strategy may read of this process (R3), or {@code null} if it is not claimed by the calling thread. */
    MpHarnessAccess.Snapshot snapshot() {
        if (claimed == 0 || Thread.currentThread() != runningThread()) {
            return null;
        }
        return new MpHarnessAccess.Snapshot(taskId, iteration, marks.isOpen(), marks.hasFailed(), ended, thrown);
    }

    /** Whether a call is open on this process; for tests, on its own thread. */
    boolean callOpen() {
        return marks != null && marks.isOpen();
    }

    /** Whether a call failed on this process; for tests, on its own thread. */
    boolean callFailed() {
        return marks != null && marks.hasFailed();
    }

    /**
     * Whether the iteration of this process is over: either counter has moved on since it was created, the strategy's
     * epoch ({@link #EPOCH}) or the runtime's {@link Generation} (which also moves at the tear-down of a check, and
     * under a strategy that does not move the epoch).
     *
     * @return {@code true} if the process belongs to an iteration or check that is over
     */
    boolean outlived() {
        return epoch != EPOCH.get() || generation != Generation.current();
    }

    /**
     * Unwinds a process thread that outlived its iteration. An {@code Error}, so that a body
     * catching {@code Exception} does not swallow it; {@link #run()} catches it and ends without
     * events. A {@link ThreadExit}, as the runtime's own exit is.
     */
    static final class Stale extends Error implements ThreadExit {
        private static final long serialVersionUID = 1L;

        Stale(Long taskId) {
            super("process " + taskId + " outlived its iteration", null, false, false);
            JmcRuntime.noteToldToEnd();
        }
    }

    /** Resets the daemon count; {@link MpProcess#runMain} calls it before the body. */
    static void resetDaemonCount() {
        DAEMONS_CREATED.set(0);
    }

    /**
     * The daemons created since the last reset, through any constructor.
     *
     * @return the count
     */
    static int daemonsCreated() {
        return DAEMONS_CREATED.get();
    }

    /**
     * Whether this process is a daemon.
     *
     * @return the flag
     */
    public boolean isMpDaemon() {
        return daemon;
    }

    /**
     * The role this process was spawned with.
     *
     * @return the role; empty for none
     */
    public String role() {
        return role;
    }

    @Override
    public String toString() {
        return "MpThread-" + taskId;
    }
}
