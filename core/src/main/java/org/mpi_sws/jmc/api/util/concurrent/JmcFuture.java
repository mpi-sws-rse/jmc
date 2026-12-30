package org.mpi_sws.jmc.api.util.concurrent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.ThreadExit;

import java.util.concurrent.*;

/**
 * A future that runs a callable/runnable on a dedicated {@link JmcThread} task under JMC control.
 *
 * <p>Replacement for {@code FutureTask}/{@code RunnableFuture}. It wraps the work in a {@code
 * JmcThread} bound to a runtime task id and stores the result in a backing {@link CompletableFuture}
 * whose {@code result} field's reads/writes are reported to the runtime. {@code get()} joins the
 * worker task before reading the result. Used by the JMC executor services; cancellation and
 * timeouts are not yet supported.
 *
 * @param <T> The return type of the callable function.
 */
public class JmcFuture<T> implements RunnableFuture<T> {
    // TODO: Add support for cancellation and timeouts.

    /** Logger for future lifecycle diagnostics. */
    private static final Logger LOGGER = LogManager.getLogger(JmcFuture.class);

    /** Backing completable future holding the result; its {@code result} field is reported to the runtime. */
    private final CompletableFuture<T> future;
    /** Runtime task id of the worker thread running this future. */
    private final Long taskId;
    /** The JMC thread that runs the wrapped work and completes {@link #future}. */
    private final JmcThread thread;
    /** Whether the executor has removed the task before it started; see {@link #remove()}. */
    private boolean removed;
    /** Whether the function of the task was started. */
    private boolean begun;
    /**
     * Decides between the start of the function and the removal of the task, which race; {@code null} if
     * no task was submitted to the pool before this one, or if the strategy does not need to know.
     */
    private JmcReentrantLock beginOrRemove;
    /** Whether the program has run the task itself after its removal. */
    private boolean calledByProgram;
    /**
     * Whether JMC had told the task to stop when it ended: it has no result then, whatever it has
     * thrown or returned. Written before the worker gives its turn away.
     */
    private volatile boolean stopped;
    /** The result if the task is a thread that was given to the pool; {@code null} otherwise. */
    private T resultOfThread;
    /** What the function has thrown, or {@code null}. */
    private Throwable thrown;
    /** What the program passed to {@code execute}, or {@code null} if it got this future. */
    private Runnable submitted;

    /**
     * Creates a future that runs a callable and completes with its result.
     *
     * @param function the callable to run
     * @param taskId the runtime task id for the worker thread
     */
    public JmcFuture(Callable<T> function, Long taskId) {
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
               this.future ,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.taskId = taskId;
        this.thread =
                new JmcThread(
                        () -> {
                            try {
                                set(function.call());
                                return;
                            } catch (Throwable e) {
                                fail(e);
                            }
                        },
                        taskId);
    }

    /**
     * Creates a future that runs a runnable and completes with {@code null}.
     *
     * @param runnable the runnable to run
     * @param taskId the runtime task id for the worker thread
     */
    public JmcFuture(Runnable runnable, Long taskId) {
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
                this.future ,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.taskId = taskId;
        this.thread =
                new JmcThread(
                        () -> {
                            try {
                                runnable.run();
                                set(null);
                            } catch (Throwable e) {
                                fail(e);
                            }
                        },
                        taskId);
    }

    /**
     * Creates a future that runs a runnable and completes with the given result.
     *
     * @param runnable the runnable to run
     * @param result the value to complete with
     * @param taskId the runtime task id for the worker thread
     */
    public JmcFuture(Runnable runnable, T result, Long taskId) {
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
                this.future ,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.taskId = taskId;
        this.thread =
                new JmcThread(
                        () -> {
                            try {
                                runnable.run();
                                set(result);
                            } catch (Throwable e) {
                                fail(e);
                            }
                        },
                        taskId);
    }

    /**
     * Creates a future backed directly by an existing {@link JmcThread}, which completes with the
     * given result. The first such future has the task id of the thread, each later one a new id.
     *
     * @param thread the JMC thread whose body to run
     * @param result the value to complete with
     * @throws IllegalStateException if {@code thread} was created in an earlier iteration or check
     */
    public JmcFuture(JmcThread thread, T result) {
        Generation.exitIfLeftover();
        thread.requireCurrentGeneration();
        thread.refuseOwnRunMethod();
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
                this.future ,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.thread = thread.givenToAPool();
        this.taskId = this.thread.getTaskId();
        this.resultOfThread = result;
    }

    /**
     * Creates a future backed directly by an existing {@link JmcThread}; its result is null.
     *
     * @param thread the JMC thread to run
     * @throws IllegalStateException if {@code thread} was created in an earlier iteration or check
     */
    public JmcFuture(JmcThread thread) {
        this(thread, (T) null);
    }

    /**
     * Returns the runtime task id of the worker thread running this future.
     *
     * @return the task id
     */
    public Long getTaskId() {
        return taskId;
    }

    /**
     * Returns the generation of the thread object that runs this future's work; an executor worker
     * carries it while it runs this future.
     *
     * @return the generation of the inner thread object
     */
    final long taskGeneration() {
        return thread.carriedGeneration();
    }

    /**
     * Reports the start of the task at its submission; see {@link JmcThread#reportStart}.
     *
     * @param previous the task that has to end before this one runs, or {@code null}
     */
    final void reportStart(Long previous) {
        if (previous != null) {
            beginOrRemove = new JmcReentrantLock(new Object());
        }
        thread.reportStart(previous);
    }

    /**
     * Removes the task as {@link #remove()} does, if its start was reported at its submission and its
     * function has not begun. The strategy sees the choice between the two.
     *
     * @return whether the task was removed now
     */
    final boolean removeIfNotBegun() {
        if (beginOrRemove == null) {
            return false;
        }
        beginOrRemove.lock();
        try {
            return !begun && remove();
        } finally {
            beginOrRemove.unlock();
        }
    }

    /** Whether the worker is to call the function of the task, which it asks once. */
    private boolean begin() {
        if (beginOrRemove == null) {
            begun = !removed;
            return begun;
        }
        beginOrRemove.lock();
        try {
            begun = !removed;
            return begun;
        } finally {
            beginOrRemove.unlock();
        }
    }

    /**
     * Removes the task from its executor, which shuts down before the task has started: the executor
     * does not call its function any more.
     *
     * @return whether the task was not removed before
     */
    final boolean remove() {
        boolean first = !removed;
        removed = true;
        return first;
    }

    /**
     * Records the runnable that the program passed to {@code execute}.
     *
     * @param runnable the runnable
     */
    final void setSubmitted(Runnable runnable) {
        submitted = runnable;
    }

    /**
     * Returns the task as the program knows it: the runnable it passed to {@code execute}, otherwise
     * this future.
     *
     * @return the task as the program knows it
     */
    final Runnable asSubmitted() {
        return submitted != null ? submitted : this;
    }

    /**
     * Waits until the task has ended, without a read of its result. For {@code awaitTermination}.
     *
     * @throws InterruptedException if interrupted
     */
    final void awaitEnd() throws InterruptedException {
        thread.joinTask(0L, JmcThread.LIMITED);
    }

    /**
     * Waits until the result is there. For a task that was removed from its executor, this is when the
     * program has run it.
     *
     * @param millis the timeout of the join (not modelled)
     * @throws InterruptedException if interrupted
     */
    private void awaitResult(long millis) throws InterruptedException {
        if (!calledByProgram) {
            thread.joinTask(millis, null);
        }
        while (removed && !future.isDone()) {
            if (JmcRuntime.isPastItsEnd()) {
                // Neither the count nor the yield would end the loop.
                JmcRuntime.rethrowIfCutShort();
            }
            // No event: counted, or the bound on the events would not end a wait for ever.
            JmcRuntime.countStep();
            JmcRuntime.yield();
        }
    }

    /**
     * Cancel the future.
     *
     * <p>Currently unsupported by Jmc. Cannot stop tasks yet.
     *
     * @param b Whether to interrupt the future.
     * @return Whether the future was successfully cancelled.
     */
    @Override
    public boolean cancel(boolean b) {
        JmcRuntime.noteMissingWakeUp("java.util.concurrent.Future.cancel");
        return false;
    }

    /**
     * Returns whether the future was cancelled (reporting a read of the backing future's state and
     * yielding).
     *
     * @return whether the future is cancelled
     */
    @Override
    public boolean isCancelled() {
        JmcRuntimeUtils.readEventWithoutYield(
                this.future, "java/util/concurrent/CompletableFuture", "result", "Z");
        boolean cancelled = future.isCancelled();
        JmcRuntime.yield();
        return cancelled;
    }

    /**
     * Returns whether the future is done (reporting a read of the backing future's state and
     * yielding).
     *
     * @return whether the future is complete
     */
    @Override
    public boolean isDone() {
        JmcRuntimeUtils.readEventWithoutYield(
                this.future, "java/util/concurrent/CompletableFuture", "result", "Z");
        boolean done = future.isDone();
        JmcRuntime.yield();
        return done;
    }

    /**
     * Waits for the task to finish and returns its result.
     *
     * <p>Joins the worker thread (via {@code join1}), reports a read of the result, and yields before
     * returning it.
     *
     * @return the computed result
     * @throws InterruptedException if the join is interrupted
     * @throws ExecutionException if the task completed exceptionally
     */
    @Override
    public T get() throws InterruptedException, ExecutionException {
        LOGGER.debug("Waiting on future: {}", thread.getTaskId());
        awaitResult(0L);
        JmcRuntimeUtils.readEventWithoutYield(
                this.future, "java/util/concurrent/CompletableFuture", "result", "Z");
        T result = result();
        JmcRuntime.yield();
        return result;
    }

    /**
     * Refused in a check, also for a task that has ended: JMC has no execution in which the time runs
     * out and would miss what the program does then. Outside a check it waits without a limit.
     *
     * @param l the timeout magnitude (ignored)
     * @param timeUnit the timeout unit (ignored)
     * @return the computed result
     * @throws org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException if a check is running
     * @throws InterruptedException if the join is interrupted
     * @throws ExecutionException if the task completed exceptionally
     * @throws TimeoutException declared for API compatibility
     */
    @Override
    public T get(long l, TimeUnit timeUnit)
            throws InterruptedException, ExecutionException, TimeoutException {
        long waitTime = timeUnit.toMillis(l);
        JmcRefusal.refuse("java.util.concurrent.Future.get with a time limit");
        awaitResult(waitTime);
        LOGGER.debug("Waiting on future {} with timeout: {}ms", thread.getTaskId(), waitTime);
        JmcRuntimeUtils.readEventWithoutYield(
                this.future, "java/util/concurrent/CompletableFuture", "result", "Z");
        T result = result();
        JmcRuntime.yield();
        return result;
    }

    /** The result, which is there: the task has ended. */
    private T result() throws InterruptedException, ExecutionException {
        try {
            T result = future.get();
            if (stopped) {
                JmcRuntime.stopWith(null);
            }
            return result;
        } catch (ExecutionException e) {
            if (stopped) {
                JmcRuntime.stopWith(e.getCause());
            }
            throw e;
        } catch (CancellationException e) {
            // Thrown by the task, as cancel() does nothing; the backing future does not wrap it.
            if (stopped) {
                JmcRuntime.stopWith(e);
            }
            throw new ExecutionException(e);
        }
    }

    /**
     * Completes the backing future with what the function has thrown. The runtime decides whether that
     * fails the check ({@link JmcRuntime#taskFailed}): the program may never ask for it. An {@link
     * Error} does, also if the program catches the {@link ExecutionException} of {@link #get()}.
     *
     * <p>A task that an assumption or the strategy has halted waits for ever and keeps its worker.
     * What the worker runs after it cannot happen, and the runtime ignores an {@code Error} of it. Limit: a
     * halted worker can still get a task that a free worker of the pool would run in Java; an {@code Error}
     * of that task is ignored in this execution too.
     *
     * @param e what the function has thrown
     */
    private void fail(Throwable e) {
        if (e instanceof ThreadExit) {
            // Not a result of the task: the thread itself ends.
            throw (Error) e;
        }
        thrown = e;
        JmcRuntime.taskFailed(taskId, e);
        future.completeExceptionally(e);
    }

    /**
     * Runs the task on the calling worker. Whoever waits for the result gets one, however the task
     * ends.
     */
    private void runAsTask() {
        JmcRuntime.noteNextTask();
        Throwable end = thread.runWithoutJoin(this::begin);
        if (JmcRuntime.isTaskHalted()) {
            stopped = true;
        }
        if (end != null) {
            future.completeExceptionally(end);
        } else if (begun) {
            // For a thread that was given to the pool; any other task has its result.
            set(resultOfThread);
        }
    }

    /** Runs the function as part of the calling task, which is halted with it. */
    private void runInCaller() {
        try {
            thread.run1();
            set(resultOfThread);
        } catch (Throwable e) {
            fail(e);
        }
        if (JmcRuntime.isTaskHalted()) {
            stopped = true;
            JmcRuntime.stopAgain(thrown);
        }
    }

    /**
     * Completes the backing future with the given value.
     *
     * @param value the result to complete with
     */
    private void set(T value) {
        future.complete(value);
    }

    /**
     * Runs the underlying function as the task of this future. If the task was removed from its
     * executor, the program calls this itself; then the function runs as part of the calling task,
     * once.
     */
    public void run() {
        if (removed) {
            if (!calledByProgram) {
                calledByProgram = true;
                runInCaller();
            }
            return;
        }
        LOGGER.debug("Starting future: {}", thread.getTaskId());
        runAsTask();
    }

    /** Called by the worker: as {@link #run()}, but without the function if the task was removed. */
    final void runByWorker() {
        LOGGER.debug("Starting future: {}", thread.getTaskId());
        runAsTask();
    }
}
