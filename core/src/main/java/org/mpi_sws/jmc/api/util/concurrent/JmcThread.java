package org.mpi_sws.jmc.api.util.concurrent;

import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.GenerationCarrier;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.LeftoverThreadExit;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;

import java.util.Objects;

/**
 * This class is a wrapper around the Java Thread class - {@link java.lang.Thread}. It is used to
 * intercept the start, finish, and interrupt events of a thread.
 *
 * <p>The goal is to replace all references to Thread with JmcThread in bytecode instrumentation.
 *
 * <p>The method to be overridden is now run1 and similarly the method to join is join1.
 *
 * <p>A JmcThread belongs to the iteration it was created in (its {@link Generation}). When that
 * iteration ends while the thread still runs, the thread is left over and ends at its next runtime
 * entry by a {@link LeftoverThreadExit}, which its own {@link #run()} catches. A thread object of an
 * earlier iteration or check cannot be started, joined or run by a current thread: those calls throw
 * {@link IllegalStateException}.
 */
public class JmcThread extends Thread implements GenerationCarrier {

    /** Logger for this thread; re-bound with the task id once one is assigned. */
    private static Logger LOGGER = LogManager.getLogger(JmcThread.class);

    /** The flag of a method that the compiler has added to call the one of the superclass. */
    private static final int ACC_BRIDGE = 0x40;

    /** JMC task id identifying this thread to the runtime (may be {@code null} for a wrapper). */
    private final Long jmcThreadId;
    /** Task id of the task that created this thread. */
    private final Long createdBy;
    /**
     * Task id of the task that started this thread, recorded as {@code startedBy} in the start
     * event. It is the creator until {@link #start()} sets it to the starting task, or {@link
     * #givenToAPool()} and {@link #reportStart} to the task that gives the thread to a pool; a thread
     * that is run otherwise ({@link #runWithoutJoin()}) reports its creator.
     */
    private Long startedBy;

    /** The task whose call of {@link #start} has started this thread; unlike {@link #startedBy}, no pool sets it. */
    private Long starter;
    /**
     * The generation this thread was created in, or {@link GenerationCarrier#NONE} for a wrapper of
     * a thread that is not a JmcThread.
     */
    private final long generation;
    /**
     * Whether this thread has reported its own halt, so that {@link #handleInterrupt} does not report
     * it again. Read and written by this thread only: the JVM calls the handler on the dying thread.
     */
    private boolean haltReported;
    /** Whether {@link #reportStart} has reported the start of this thread before it runs. */
    private boolean startReported;
    /** The task that has to end before this one runs, or {@code null}; set by {@link #reportStart}. */
    private Long previousTask;
    /** Whether this thread was given to a pool. */
    private boolean inAPool;

    /** Whether the JVM has called {@link #run()} on this thread. Read and written by this thread only. */
    private boolean entered;

    /** The name as the program sees it; for a wrapper that of the thread it stands for. */
    private final JmcThreadName name;

    /** The text of the first throwable told to the runtime; {@code null} if there was none. */
    private volatile String failureText;

    // TODO: extend to all constructors of Thread and handle ThreadGroups, also all join methods
    //      Should be a drop in replacement for all possible ways to use Threads

    /**
     * Constructs a new JmcThread object.
     */
    public JmcThread() {
        this(JmcRuntime.addNewThread());
    }

    /**
     * Constructs a new JmcThread object with the given Runnable.
     */
    public JmcThread(Runnable r) {
        this(r, JmcRuntime.addNewThread());
    }

    /**
     * Constructs a new JmcThread object with the given name.
     *
     * @throws NullPointerException if the name is null; no task is created then
     */
    public JmcThread(String name) {
        this(null, name);
    }

    /**
     * Constructs a new JmcThread object with the given Runnable and name.
     *
     * @throws NullPointerException if the name is null; no task is created then
     */
    public JmcThread(Runnable r, String name) {
        this(r, Objects.requireNonNull(name, "'name' cannot be null"), JmcRuntime.addNewThread());
    }

    private JmcThread(Runnable r, String name, Long jmcThreadId) {
        this(r, jmcThreadId);
        setName(name);
    }

    /**
     * Private constructor for wrapping an existing thread/runnable.
     *
     * <p>When {@code initialize} is {@code true} a new runtime task is allocated and the interrupt
     * handler installed; when {@code false} no task is created (used by {@link #currentThread()} to
     * wrap a non-JMC thread) — in which case JMC methods must not be called on the result.
     *
     * @param r the runnable to wrap
     * @param initialize whether to allocate a JMC task and install the interrupt handler
     */
    private JmcThread(Runnable r, boolean initialize) {
        super(r);
        if (initialize) {
            this.jmcThreadId = JmcRuntime.addNewTask();
            this.generation = Generation.current(); // first: currentTask() ends a leftover thread
            this.createdBy = JmcRuntime.currentTask();
            JmcTaskName.made(jmcThreadId, createdBy, generation);
            super.setUncaughtExceptionHandler(this::handleInterrupt);
            this.name = nameAfterTask();
        } else {
            this.jmcThreadId = null;
            this.createdBy = null;
            this.generation = NONE;
            JmcThreadName ofWorker = JmcPoolNames.ofWorker();
            this.name =
                    ofWorker != null
                            ? ofWorker
                            : isMainTask()
                                    ? JmcThreadName.ofMain()
                                    : JmcThreadName.ofUnknown((Thread) r);
            setName(name.current());
        }
        this.startedBy = createdBy;
    }

    /**
     * Constructs a new JmcThread object with the given JMC thread ID.
     */
    public JmcThread(Long jmcThreadId) {
        super();
        this.jmcThreadId = jmcThreadId;
        this.generation = Generation.current(); // first: currentTask() ends a leftover thread
        this.createdBy = JmcRuntime.currentTask();
        this.startedBy = createdBy;
        JmcTaskName.made(jmcThreadId, createdBy, generation);
        super.setUncaughtExceptionHandler(this::handleInterrupt);
        this.name = nameAfterTask();
        JmcRuntimeUtils.created(this);
        LOGGER = LogManager.getLogger(JmcThread.class.getName() + " Task=" + jmcThreadId);
    }

    /**
     * Constructs a new JmcThread object with the given Runnable and JMC thread ID.
     */
    public JmcThread(Runnable r, Long jmcThreadId) {
        super(r);
        this.jmcThreadId = jmcThreadId;
        this.generation = Generation.current(); // first: currentTask() ends a leftover thread
        this.createdBy = JmcRuntime.currentTask();
        this.startedBy = createdBy;
        JmcTaskName.made(jmcThreadId, createdBy, generation);
        super.setUncaughtExceptionHandler(this::handleInterrupt);
        this.name = nameAfterTask();
        JmcRuntimeUtils.created(this);
    }

    /**
     * Names an unnamed thread after its task, by the number that {@link JmcTaskName#digits} gives.
     * The JDK's own numbers go on from one execution to the next, and depend on the order in which
     * tasks create threads, so that a program which uses such a name would not repeat itself. The
     * first unnamed thread of main, which is task 1, is {@code Thread-2}.
     */
    private JmcThreadName nameAfterTask() {
        JmcTaskName task = JmcTaskName.of(jmcThreadId);
        setName("Thread-" + (task == null ? jmcThreadId : task.digits(2)));
        return new JmcThreadName(this, createdBy, jmcThreadId);
    }

    /**
     * Replaces {@link Thread#getName()}, which is final. The call is no event.
     *
     * @param thread the thread
     * @return its name
     */
    public static String nameOf(Thread thread) {
        return thread instanceof JmcThread t
                ? t.name.get()
                : new JmcThreadName(thread.getName()).get();
    }

    /**
     * Replaces {@link Thread#setName(String)}, which is final. The call is no event.
     *
     * @param thread the thread
     * @param name its new name
     */
    public static void rename(Thread thread, String name) {
        thread.setName(name);
        if (thread instanceof JmcThread t) {
            t.name.set(name);
        } else if (JmcRefusal.inACheck()) {
            // a thread of a library: who else uses its name is not known
            CheckLimits.note(JmcThreadName.SET_LIMIT);
        }
    }

    /**
     * Whether the calling thread, which is not a JmcThread, runs the main task of a check. The JVM's
     * thread can have any name then, such as that of the build tool's worker.
     */
    private static boolean isMainTask() {
        if (Generation.isLeftover()) {
            return false;
        }
        try {
            return JmcRuntime.currentTask() == 1L;
        } catch (HaltExecutionException | NullPointerException e) {
            return false; // no check is running
        }
    }

    /** What {@link #currentThread()} gives in a process, which has a thread of its own. */
    private static final ThreadLocal<JmcThread> OF_PROCESS = new ThreadLocal<>();

    /**
     * Returns the current thread as a {@link JmcThread}.
     *
     * <p>If the current thread is already a {@code JmcThread} it is returned directly; otherwise it is
     * wrapped in a non-initialized {@code JmcThread} (no runtime task is allocated — JMC methods must
     * not be called on such a wrapper). Main, each thread of a pool and each process of the message-passing API have
     * one wrapper in an execution, as a program can compare the objects. Outside a check each call makes a new one.
     *
     * @return the current thread as a {@code JmcThread}
     */
    public static JmcThread currentThread() {
        Thread t = Thread.currentThread();
        if (t instanceof JmcThread) {
            return (JmcThread) t;
        }
        JmcThreadName name = JmcPoolNames.ofWorker();
        if (name == null && isMainTask()) {
            name = JmcThreadName.ofMain();
        }
        if (name == null && !JmcRefusal.inACheck()) {
            return new JmcThread(t, false);
        }
        // Not under the monitor of the name: the constructor of Thread can call code of the program.
        JmcThread known = name == null ? OF_PROCESS.get() : name.object();
        if (known == null) {
            known = new JmcThread(t, false);
            if (name == null) {
                OF_PROCESS.set(known);
            } else {
                name.setObject(known);
            }
        }
        return known;
    }

    /**
     * Interrupts the thread. An object made by {@link #currentThread()} for main or a worker of a pool
     * does not pass the interrupt on to that thread, which is noted.
     */
    @Override
    public void interrupt() {
        if (jmcThreadId == null) {
            JmcRuntime.noteMissingWakeUp("java.lang.Thread.interrupt() of main or of a pool's thread");
        }
        super.interrupt();
    }

    /**
     * Returns the task ID of this thread.
     *
     * @return The task ID of this thread.
     */
    public Long getTaskId() {
        return jmcThreadId;
    }

    /**
     * Returns the generation this thread was created in.
     *
     * @return the generation, or {@link GenerationCarrier#NONE} for a wrapper of a thread that is not
     *     a JmcThread
     */
    @Override
    public final long carriedGeneration() {
        return generation;
    }

    /**
     * Refuses a thread object of an earlier iteration or check. Called by a current thread (after
     * {@link Generation#exitIfLeftover()}) before it starts, joins or runs this object.
     *
     * @throws IllegalStateException if this object was created in an earlier generation
     */
    final void requireCurrentGeneration() {
        if (generation != NONE && generation != Generation.current()) {
            throw new IllegalStateException(
                    "thread object JmcThread-" + jmcThreadId + " was created in an earlier iteration or check");
        }
    }

    /**
     * JMC harness for a started thread.
     *
     * <p>Reports a {@code START_EVENT} (with the starting task as {@code startedBy}), yields under this
     * thread's task id so the runtime schedules it deterministically, runs the user body {@link
     * #run1()}, and finally — in a {@code finally} — reports a {@code FINISH_EVENT} and joins the
     * task. Re-execution and blocked-task signals are logged rather than propagated. An error of the
     * body is rethrown; its {@code HALT_EVENT} is reported before the {@code FINISH_EVENT}, while this
     * task still has control, because the join lets another task run. This method is
     * the entry point the JVM invokes when {@link #start()} launches the thread; user code lives in
     * {@code run1}.
     *
     * <p>Whatever ends the body, and what the report of the start or of the end throws, is told
     * to the runtime, which decides whether it fails the check ({@link JmcRuntime#taskFailed}).
     * If the report of the start fails, the body is not run and the task still ends and is
     * joined; a halt of the task as the answer to either report is logged only, and the body
     * runs after such a start.
     *
     * <p>All of this is for the call that the JVM makes. A call by the program, by another thread or
     * by the body itself, is an ordinary call, as in Java: the body runs as a part of the task of the
     * caller, nothing is reported for the task of this object, and the caller gets what the body
     * throws. If that is a refusal by the strategy or a halt for an error, the check fails also when
     * the caller catches it. The object can still be started later.
     *
     * <p>A {@link LeftoverThreadExit} ends the thread's own run silently. A program's call passes it
     * on, and cannot run a thread object of an earlier iteration or check ({@link
     * IllegalStateException}).
     */
    @Override
    public void run() {
        if (Thread.currentThread() != this || entered) {
            Generation.exitIfLeftover();
            requireCurrentGeneration();
            Long caller = taskOfTheCaller();
            try {
                run1();
            } catch (JmcUnsupportedEventException | HaltExecutionException e) {
                // The caller can catch it, but what follows a refused operation is not explored:
                // the check must not pass.
                if (caller != null) {
                    JmcRuntime.taskFailed(caller, e);
                }
                throw e;
            }
            return;
        }
        entered = true;
        try {
            Generation.exitIfLeftover();
            requireCurrentGeneration();
            JmcRuntimeEvent event =
                    new JmcRuntimeEvent.Builder()
                            .type(JmcRuntimeEvent.Type.START_EVENT)
                            .taskId(jmcThreadId)
                            .param("startedBy", startedBy)
                            .build();
            boolean started = true;
            try {
                JmcRuntime.updateEvent(event);
            } catch (RuntimeException | Error e) {
                if (e.getClass() == HaltTaskException.class) {
                    LOGGER.error("Failed to start task: {}", JmcRuntime.textOf(e));
                } else if (e instanceof ThreadExit) {
                    throw e;
                } else {
                    // The body is not run; the task still ends below, so that a task waiting
                    // for it goes on and the check can end with what is recorded here.
                    started = false;
                    LOGGER.error("Failed to start task: {}", recordFailure(e));
                }
            }
            try {
                if (started) {
                    JmcRuntime.yield(jmcThreadId);
                    run1();
                }
            } catch (Exception e) {
                // Whether it fails the check is decided by the runtime alone. An exception is
                // not passed on from here: the record is then all that is left of it.
                String text = recordFailure(e);
                // A halt is one by its exact class: no method of a subclass is called.
                if (e.getClass() == HaltExecutionException.class
                        && ((HaltExecutionException) e).isReexecutionNeeded()) {
                    LOGGER.debug("Re-execution needed, throwing HaltExecutionException");
                } else if (e.getClass() == HaltTaskException.class
                        && ((HaltTaskException) e).isBlocked()) {
                    LOGGER.debug("Blocked task execution, throwing HaltTaskException");
                } else {
                    LOGGER.error("Exception running the thread: {}", text);
                }
            } catch (Throwable e) {
                recordFailure(e);
                if (!(e instanceof LeftoverThreadExit)) {
                    reportHalt();
                }
                throw e;
            } finally {
                event =
                        new JmcRuntimeEvent.Builder()
                                .type(JmcRuntimeEvent.Type.FINISH_EVENT)
                                .taskId(jmcThreadId)
                                .build();
                try {
                    JmcRuntime.updateEvent(event);
                } catch (RuntimeException | Error e) {
                    if (e.getClass() == HaltTaskException.class) {
                        LOGGER.error("Failed to finish task : {}", JmcRuntime.textOf(e));
                    } else if (e instanceof ThreadExit) {
                        throw e;
                    } else {
                        // Recorded; the task is still joined, so that the check can end.
                        LOGGER.error("Failed to finish task : {}", recordFailure(e));
                    }
                }
                JmcRuntime.join(jmcThreadId);
            }
        } catch (LeftoverThreadExit x) {
            // The thread is left over and ends here.
        } catch (RuntimeException e) {
            // Thrown outside the body and its end event: where the task was joined.
            recordFailure(e);
            throw e;
        }
    }

    /** The task that makes a direct call of {@link #run()}, or {@code null} outside a check. */
    private static Long taskOfTheCaller() {
        try {
            return JmcRuntime.currentTask();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Refuses a thread whose class or superclass below this one has a {@code run()} of its own that the
     * agent has not renamed. The agent renames the method in the classes that it instruments; a class that
     * it leaves out below one of them keeps the name. After {@link #start()} that method would run outside
     * the task: the check would wait for ever or miss a failure.
     *
     * <p>A class that extends this one in its source can have such a method and is accepted; the
     * method then has to do what {@link #run()} does. The agent never makes the superclass of a class that
     * it leaves out this one, so that tells them apart.
     */
    private void refuseOwnRunMethodAtStart() {
        Class<?> owner = ownerOfRun();
        if (owner != JmcThread.class && owner.getSuperclass() != JmcThread.class) {
            JmcRefusal.refuse(
                    "a thread with the method run() of "
                            + owner.getName()
                            + ", which is not instrumented but extends an instrumented thread");
        }
    }

    /**
     * Refuses every thread that has a {@code run()} of its own, also one whose class extends this one in
     * its source. Called where a pool takes a thread: a pool only runs {@link #run1()}, so the method and
     * its failures would be missed.
     */
    final void refuseOwnRunMethod() {
        refuseOwnRunMethodAtStart();
        Class<?> owner = ownerOfRun();
        if (owner != JmcThread.class) {
            JmcRefusal.refuse(
                    "a thread with the method run() of "
                            + owner.getName()
                            + " in a pool, which only runs the method run1()");
        }
    }

    /** The class whose {@code run()} this thread has. A bridge only calls the one of the superclass. */
    private Class<?> ownerOfRun() {
        Class<?> c = getClass();
        while (c != JmcThread.class && !declaresRun(c)) {
            c = c.getSuperclass();
        }
        return c;
    }

    private static boolean declaresRun(Class<?> type) {
        try {
            return !type.getDeclaredMethod("run").isBridge();
        } catch (NoSuchMethodException e) {
            return false;
        } catch (LinkageError | TypeNotPresentException e) {
            // The declaration of another method names a class that does not exist.
            return resolvesToOwnRun(type);
        }
    }

    /** Looks up {@code run()} without reading the declarations of the other methods. */
    private static boolean resolvesToOwnRun(Class<?> type) {
        try {
            MethodHandles.Lookup lookup =
                    MethodHandles.privateLookupIn(type, MethodHandles.lookup());
            MethodHandleInfo run =
                    lookup.revealDirect(
                            lookup.findVirtual(type, "run", MethodType.methodType(void.class)));
            return run.getDeclaringClass() == type && (run.getModifiers() & ACC_BRIDGE) == 0;
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            // Not known: the thread is refused rather than a failure missed.
            return true;
        }
    }

    /**
     * Tells the runtime what ended the body of this task, for the checker to fail the check
     * with it if it is a failure ({@link JmcRuntime#taskFailed}), and keeps the text for the
     * handler of uncaught exceptions.
     *
     * @param error what the body threw
     * @return a text for the log that runs no code of the program
     */
    private String recordFailure(Throwable error) {
        String text = JmcRuntime.taskFailed(jmcThreadId, error);
        if (failureText == null) {
            failureText = text;
        }
        return text;
    }

    /**
     * Used to run just the function in a wrapped thread and not as a separate thred.
     *
     * <p>Used internally by the Executor service that will invoke threads in a larger thread
     * context.
     *
     * <p>A leftover caller ends here by a {@link LeftoverThreadExit}; a current caller cannot run a
     * thread object of an earlier iteration or check ({@link IllegalStateException}).
     */
    public void runWithoutJoin() {
        runWithoutJoin(() -> true);
    }

    /**
     * Reports the start of this thread, on the thread that submits it to a pool, before a worker calls
     * {@link #runWithoutJoin()}.
     *
     * @param previous the task that has to end before this one runs, or {@code null}: this task then
     *     joins it before its body
     */
    final void reportStart(Long previous) {
        Generation.exitIfLeftover();
        requireCurrentGeneration();
        startedBy = JmcRuntime.currentTask();
        try {
            report(JmcRuntimeEvent.Type.START_EVENT);
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to start task: {}", e.getMessage());
        }
        if (previous != null) {
            JmcRuntimeEvent request =
                    new JmcRuntimeEvent.Builder()
                            .type(JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT)
                            .taskId(jmcThreadId)
                            .param("waitingTask", previous)
                            .build();
            try {
                JmcRuntime.updateEvent(request);
            } catch (HaltTaskException e) {
                LOGGER.error("Failed to order task after the previous one: {}", e.getMessage());
            }
        }
        previousTask = previous;
        startReported = true;
    }

    /** Completes the join of the previous task, which {@link #reportStart} has requested. */
    private void joinPreviousTask() throws HaltTaskException {
        if (previousTask == null) {
            return;
        }
        JmcRuntime.updateEvent(
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT)
                        .taskId(jmcThreadId)
                        .param("joinedTask", previousTask)
                        .param("requestedAtStart", true)
                        .build());
        previousTask = null;
        JmcRuntime.yield(jmcThreadId);
    }

    /**
     * Same as {@link #runWithoutJoin()}, with or without the body of the thread.
     *
     * <p>The caller is a worker of a pool, which goes on with its next task: whatever ends this one is
     * told to the runtime ({@link JmcRuntime#taskFailed}) and returned. Only an exit of the thread
     * itself ({@link ThreadExit}) is thrown.
     *
     * @param runBody asked when the body would run: whether to run it. If not, the thread reports its
     *     start, its join of the previous task if there is one, and its end
     * @return what ended the task, or {@code null} if it has run to its end; a failure of the strategy at
     *     the end of the task is only told to the runtime
     */
    final Throwable runWithoutJoin(BooleanSupplier runBody) {
        Generation.exitIfLeftover();
        requireCurrentGeneration();
        Throwable end = null;
        if (!startReported) {
            try {
                report(JmcRuntimeEvent.Type.START_EVENT);
            } catch (Throwable e) {
                if (e instanceof ThreadExit) {
                    throw e;
                }
                LOGGER.error("Failed to start task: {}", recordFailure(e));
                if (e.getClass() != HaltTaskException.class) {
                    end = e;
                }
            }
        }
        startReported = false;
        try {
            if (end == null) {
                JmcRuntime.yield(jmcThreadId);
                joinPreviousTask();
                if (runBody.getAsBoolean()) {
                    run1();
                }
            }
        } catch (Throwable e) {
            if (e instanceof ThreadExit) {
                throw e;
            }
            end = e;
            LOGGER.error("Task ended by an exception (runWithoutJoin) : {}", recordFailure(e));
            if (e instanceof HaltTaskException) {
                reportEnd(JmcRuntimeEvent.Type.HALT_EVENT);
            }
        } finally {
            reportEnd(JmcRuntimeEvent.Type.FINISH_EVENT);
        }
        return end;
    }

    /** Reports the start or the end of this task as an event. */
    private void report(JmcRuntimeEvent.Type type) {
        JmcRuntimeEvent.Builder event = new JmcRuntimeEvent.Builder().type(type).taskId(jmcThreadId);
        if (type == JmcRuntimeEvent.Type.START_EVENT) {
            event.param("startedBy", startedBy);
        }
        JmcRuntime.updateEvent(event.build());
    }

    /**
     * Reports the end of a task of a pool. A failure of the strategy there is recorded as one of the
     * task.
     */
    private void reportEnd(JmcRuntimeEvent.Type type) {
        try {
            report(type);
        } catch (Throwable e) {
            if (e instanceof ThreadExit) {
                throw e;
            }
            LOGGER.error("Failed to report {} (runWithoutJoin) : {}", type, recordFailure(e));
        }
    }

    /**
     * Starts the thread under JMC's control.
     *
     * <p>Pauses the current (starting) task, calls {@link Thread#start()} to launch the new JVM
     * thread, and waits — handing control to the runtime so the newly started task is scheduled
     * deterministically rather than racing the parent.
     *
     * <p>A second call throws, as in Java. One by a task other than the first starter is refused.
     *
     * @throws IllegalThreadStateException if the calling task has started this thread before
     */
    @Override
    public void start() {
        Generation.exitIfLeftover();
        JmcRuntime.refuseOutside("java.lang.Thread.start()");
        requireCurrentGeneration();
        refuseOwnRunMethodAtStart();
        Long taskId = JmcRuntime.currentTask();
        if (super.getState() != State.NEW) {
            // Before the pause, which nothing would take back: the program can catch this and go on.
            if (!taskId.equals(starter) && !taskId.equals(jmcThreadId)) {
                // Which start fails depends on the order, and a failed one is no event.
                JmcRefusal.refuse("java.lang.Thread.start() of a thread that another thread has started");
            }
            throw new IllegalThreadStateException();
        }
        starter = taskId;
        // The started task inherits the starter's causal past, which need not be the creator's.
        // Thread.start() orders this write before run() reads it.
        startedBy = taskId;
        name.started(taskId);
        JmcRuntime.threadStarts(jmcThreadId);
        JmcRuntime.pause(taskId);
        super.start();
        JmcRuntime.wait(taskId);
    }

    /**
     * Records that the calling task gives this thread to a pool, which runs it: what this task has
     * done before happens before the body, as with a start.
     *
     * @return the thread to run: this one the first time, a new one with the same body, and an id of
     *     its own, when the program gives the same object to a pool again
     */
    final JmcThread givenToAPool() {
        if (inAPool) {
            return new JmcThread(this::run1, JmcRuntime.addNewTask());
        }
        inAPool = true;
        startedBy = JmcRuntime.currentTask();
        name.started(startedBy);
        JmcRuntime.threadStarts(jmcThreadId);
        return this;
    }

    /**
     * This method is overridden by the user.
     */
    public void run1() throws HaltTaskException {
        super.run();
    }

    /**
     * Uncaught-exception handler installed on this thread: reports a {@code HALT_EVENT} for the task,
     * unless {@link #run()} has already reported it, then logs the exception.
     *
     * @param t the thread that threw
     * @param e the uncaught throwable
     */
    private void handleInterrupt(Thread t, Throwable e) {
        if (!haltReported) {
            reportHalt();
        }
        // The task is no longer scheduled here: no method of the throwable is called.
        String text = failureText != null ? failureText : JmcRuntime.textOf(e);
        LOGGER.info("thread {} interrupted with exception: {}", t.getName(), text);
    }

    /**
     * Reports a {@code HALT_EVENT} for this task, so the runtime records that it was interrupted. If
     * the strategy refuses the event with an exception, that is logged and not thrown: it must not
     * replace the error that ends the thread. A {@link LeftoverThreadExit} is not caught here.
     */
    private void reportHalt() {
        haltReported = true;
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.HALT_EVENT)
                        .taskId(jmcThreadId)
                        .build();
        try {
            JmcRuntime.updateEvent(event);
        } catch (HaltTaskException | HaltExecutionException ex) {
            LOGGER.error("Failed to halt task on interrupt : {}", ex.getMessage());
        }
    }

    /**
     * Replacing the thread join to intercept the join Event
     *
     * @throws InterruptedException when the underlying join call fails
     */
    public void join1() throws InterruptedException {
        join1(0L);
    }

    /** The name of a wait for a task that only its time limit ends. The other waits with one are refused. */
    static final String LIMITED =
            "java.util.concurrent.ExecutorService.awaitTermination that only its time limit ends";

    /**
     * Replacing the Thread join to intercept the join Event.
     *
     * <p>A join of a thread that is not started returns at once, as in Java, if the strategy allows
     * it ({@link org.mpi_sws.jmc.strategies.SchedulingStrategy#joinReturnsBeforeStart()}).
     *
     * <p>A time of 0 waits without a limit, as in Java. Another time is refused in a check: JMC has no
     * execution in which it runs out.
     *
     * <p>Two joins are not supported. The object that {@link #currentThread()} makes for main or a
     * worker of a pool does not know when that thread ends. And a join gives up the monitor of the
     * joined thread in Java, which is not modelled, so the caller must not hold it.
     *
     * @param millis the maximum time to wait in milliseconds
     * @throws IllegalArgumentException if the time is negative
     * @throws InterruptedException when the underlying join call fails
     */
    public void join1(Long millis) throws InterruptedException {
        Generation.exitIfLeftover();
        JmcRuntime.refuseOutside("java.lang.Thread.join()");
        requireCurrentGeneration();
        if (millis < 0) {
            throw new IllegalArgumentException("timeout value is negative");
        }
        JmcRefusal.refuseIfTimed(millis, "java.lang.Thread.join with a time limit");
        if (jmcThreadId == null) {
            JmcRefusal.refuse("java.lang.Thread.join() of main or of a pool's thread");
        }
        JmcReentrantLock monitor = JmcRuntimeUtils.getSyncLock(this);
        if (monitor != null && monitor.isHeldByCaller()) {
            JmcRefusal.refuse("java.lang.Thread.join() of a thread whose monitor the caller holds");
        }
        if (getState() == State.NEW && JmcRuntime.strategy().joinReturnsBeforeStart()) {
            // Another task can start the thread before the join looks at it. A scheduling step is
            // skipped by an interrupted thread, and this join leaves the interrupt as it is.
            boolean interrupted = Thread.interrupted();
            JmcRuntime.yield();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            if (getState() == State.NEW) {
                return;
            }
        }
        String ends = null;
        if (getState() == State.NEW) {
            ends = "java.lang.Thread.join() on a thread that is not started";
        }
        waitForTask(millis, true, ends);
    }

    /**
     * Waits until the task of this object has ended. For the tasks of a pool too, which a worker
     * runs: their thread objects are never started.
     *
     * @param millis the timeout of the join (not modelled)
     * @param ends why the wait would end in Java although the task has not, or {@code null}
     * @throws InterruptedException when the underlying join call fails
     */
    final void joinTask(Long millis, String ends) throws InterruptedException {
        waitForTask(millis, false, ends);
    }

    /**
     * The wait of {@link #join1(Long)}, a join of the program, and of {@link #joinTask}.
     *
     * @param millis the limit of the join in the JDK once the task has ended
     * @param joinOfTheProgram whether the program has called a join of this thread
     * @param ends why the call would end in Java although this task has not, or {@code null}. JMC
     *     waits; the event names the reason, because such a wait is no deadlock.
     */
    private void waitForTask(Long millis, boolean joinOfTheProgram, String ends)
            throws InterruptedException {
        Generation.exitIfLeftover();
        requireCurrentGeneration();
        Long requestingTask = JmcRuntime.currentTask();
        JmcRuntimeEvent.Builder request =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT)
                        .taskId(requestingTask)
                        .param("waitingTask", jmcThreadId)
                        .param("joinOfTheProgram", joinOfTheProgram)
                        .param("threadNotStarted", getState() == State.NEW);
        if (ends != null) {
            request.param(TrackTasks.JOIN_ENDS, ends);
        }
        JmcRuntimeEvent requestEvent = request.build();
        try {
            JmcRuntime.updateEventAndYield(requestEvent);
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to join task : {}", e.getMessage());
        }
        if (JmcRuntime.isPastItsEnd() && !JmcRuntime.hasEnded(jmcThreadId)) {
            // Clean-up code of a stopped task: the other task is stopped only after this one.
            JmcRuntime.haltAgain();
        }
        super.join(millis);
        JmcRuntimeEvent completedEvent =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT)
                        .taskId(requestingTask)
                        .param("joinedTask", jmcThreadId)
                        .build();
        try {
            JmcRuntime.updateEventAndYield(completedEvent);
        } catch (HaltTaskException e) {
            LOGGER.error("Failed to complete join task : {}", e.getMessage());
        }
    }

    /** The text of the JDK, which contains the name: a use of it by the program, as {@link #nameOf}. */
    @Override
    public String toString() {
        ThreadGroup group = getThreadGroup();
        return "Thread["
                + name.get()
                + ","
                + getPriority()
                + ","
                + (group == null ? "" : group.getName())
                + "]";
    }
}
