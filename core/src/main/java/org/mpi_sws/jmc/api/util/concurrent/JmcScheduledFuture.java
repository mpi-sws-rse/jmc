package org.mpi_sws.jmc.api.util.concurrent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.ThreadExit;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.*;

/**
 * A scheduled future that runs a callable or runnable function in a new thread.
 * Implements {@link RunnableScheduledFuture} for JMC model checking.
 *
 * <p>In JMC's controlled execution, delays are not modeled - all scheduled tasks
 * execute immediately. The delay information is stored but not used for actual timing.
 *
 * @param <T> The return type of the callable function.
 */
public class JmcScheduledFuture<T> implements RunnableScheduledFuture<T> {

    /** Logger for scheduled-future lifecycle diagnostics. */
    private static final Logger LOGGER = LogManager.getLogger(JmcScheduledFuture.class);

    /** Backing completable future holding the result; its {@code result} field is reported to the runtime. */
    private final CompletableFuture<T> future;
    /** Runtime task id of the worker thread running this future. */
    private final Long taskId;
    /** The JMC thread that runs the wrapped work and completes {@link #future}. */
    private final JmcThread thread;
    /** Whether the executor has removed the task before it started; see {@link #remove()}. */
    private boolean removed;
    /** Whether the program has run the task itself after its removal. */
    private boolean calledByProgram;
    /**
     * Whether JMC had told the task to stop when it ended: it has no result then, whatever it has
     * thrown or returned. Written before the worker gives its turn away.
     */
    private volatile boolean stopped;
    /** The result if the task is a thread that was given to the pool; {@code null} otherwise. */
    private T resultOfThread;
    /** The tasks that have waited for the end of this one. */
    private final Set<Long> waitedBy = new HashSet<>();
    /** Whether the worker has called the function. */
    private boolean begun;
    /** What the function has thrown, or {@code null}. */
    private Throwable thrown;
    /** Requested delay; stored for API compatibility but not used (JMC does not model timing). */
    private final long delay;  // Stored but not used in JMC
    /** Unit of {@link #delay}; stored but not used. */
    private final TimeUnit unit;  // Stored but not used in JMC
    /** Whether the future has been cancelled. */
    private volatile boolean cancelled = false;
    /** Whether the task was scheduled as periodic (informational; periodic tasks run once in JMC). */
    private volatile boolean periodic = false;

    /**
     * Creates a scheduled future from a Callable with a new task ID.
     */
    public JmcScheduledFuture(Callable<T> function, Long taskId) {
        this(function, taskId, 0, TimeUnit.NANOSECONDS, false);
    }

    /**
     * Creates a scheduled future from a Callable with delay information.
     */
    public JmcScheduledFuture(Callable<T> function, Long taskId, long delay, TimeUnit unit, boolean periodic) {
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
                this.future,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.taskId = taskId;
        this.delay = delay;
        this.unit = unit;
        this.periodic = periodic;
        this.thread = new JmcThread(
                () -> {
                    try {
                        set(function.call());
                    } catch (Throwable e) {
                        fail(e);
                    }
                },
                taskId);
    }

    /**
     * Creates a scheduled future from a Runnable with a new task ID.
     */
    public JmcScheduledFuture(Runnable runnable, Long taskId) {
        this(runnable, taskId, 0, TimeUnit.NANOSECONDS, false);
    }

    /**
     * Creates a scheduled future from a Runnable with delay information.
     */
    public JmcScheduledFuture(Runnable runnable, Long taskId, long delay, TimeUnit unit, boolean periodic) {
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
                this.future,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.taskId = taskId;
        this.delay = delay;
        this.unit = unit;
        this.periodic = periodic;
        this.thread = new JmcThread(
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
     * Creates a scheduled future from a Runnable with a result value.
     */
    public JmcScheduledFuture(Runnable runnable, T result, Long taskId) {
        this(runnable, result, taskId, 0, TimeUnit.NANOSECONDS, false);
    }

    /**
     * Creates a scheduled future from a Runnable with a result value and delay information.
     */
    public JmcScheduledFuture(Runnable runnable, T result, Long taskId, long delay, TimeUnit unit, boolean periodic) {
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
                this.future,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.taskId = taskId;
        this.delay = delay;
        this.unit = unit;
        this.periodic = periodic;
        this.thread = new JmcThread(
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
     * Creates a scheduled future from an existing JmcThread with a result value.
     */
    public JmcScheduledFuture(JmcThread thread, T result) {
        this(thread, result, 0, TimeUnit.NANOSECONDS, false);
    }

    /**
     * Creates a scheduled future from an existing JmcThread with a result value and delay information.
     *
     * @throws IllegalStateException if {@code thread} was created in an earlier iteration or check
     */
    public JmcScheduledFuture(JmcThread thread, T result, long delay, TimeUnit unit, boolean periodic) {
        Generation.exitIfLeftover();
        thread.requireCurrentGeneration();
        thread.refuseOwnRunMethod();
        this.future = new CompletableFuture<>();
        JmcRuntimeUtils.created(this.future);
        JmcRuntimeUtils.writeEventWithoutYield(
                this.future,
                false, "java/util/concurrent/CompletableFuture", "result", "Z");
        JmcRuntime.yield();
        this.thread = thread.givenToAPool();
        this.taskId = this.thread.getTaskId();
        this.delay = delay;
        this.unit = unit;
        this.periodic = periodic;
        this.resultOfThread = result;
    }

    /**
     * Creates a scheduled future from an existing JmcThread.
     */
    public JmcScheduledFuture(JmcThread thread) {
        this(thread, 0, TimeUnit.NANOSECONDS, false);
    }

    /**
     * Creates a scheduled future from an existing JmcThread with delay information.
     *
     * @throws IllegalStateException if {@code thread} was created in an earlier iteration or check
     */
    public JmcScheduledFuture(JmcThread thread, long delay, TimeUnit unit, boolean periodic) {
        this(thread, (T) null, delay, unit, periodic);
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
     * Waits until the task has ended, without a read of its result. For {@code awaitTermination}.
     *
     * @throws InterruptedException if interrupted
     */
    final void awaitEnd() throws InterruptedException {
        thread.joinTask(0L, JmcThread.LIMITED);
        waitedBy.add(JmcRuntime.currentTask());
    }

    /**
     * Waits until the result is there. For a task that was removed from its executor, this is when the
     * program has run it.
     *
     * @param millis the timeout of the join (not modelled)
     * @throws InterruptedException if interrupted
     */
    private void awaitResult(long millis) throws InterruptedException {
        // The result of a cancelled task is there, and the task may never end. A strategy that needs the order would
        // not see that this depends on the cancellation, so there the caller waits for the task.
        boolean isThere = cancelled && !JmcExecutorService.needsOrder();
        if (!calledByProgram && !isThere) {
            thread.joinTask(millis, null);
            waitedBy.add(JmcRuntime.currentTask());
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
     * Returns the remaining delay. In JMC, always returns 0 since delays are not modeled.
     */
    @Override
    public long getDelay(TimeUnit unit) {
        // In JMC, delays are not modeled, so always return 0
        return delay;
    }

    /**
     * Compares this scheduled future with another delayed object.
     * In JMC, all delays are 0, so comparison is based on task ID.
     */
    @Override
    public int compareTo(Delayed other) {
        if (other == this) {
            return 0;
        }
        // In JMC, all delays are 0, so we compare by taskId for determinism
        if (other instanceof JmcScheduledFuture) {
            return Long.compare(this.taskId, ((JmcScheduledFuture<?>) other).taskId);
        }
        // Fall back to delay comparison
        long diff = getDelay(TimeUnit.NANOSECONDS) - other.getDelay(TimeUnit.NANOSECONDS);
        return (diff < 0) ? -1 : (diff > 0) ? 1 : 0;
    }

    /**
     * Returns whether this is a periodic task.
     * In JMC, periodic tasks are executed once, so this is informational only.
     */
    @Override
    public boolean isPeriodic() {
        return periodic;
    }

    /**
     * Cancel the future.
     * Currently, cancellation is limited in JMC - cannot stop running tasks.
     *
     * <p>What it does depends on whether the task has begun or ended. A strategy that needs the order
     * does not see that, unless the calling task has waited for this one; the check ends then.
     */
    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
        if (JmcExecutorService.needsOrder() && !waitedBy.contains(JmcRuntime.currentTask())) {
            JmcRuntime.endCheck(
                    "The check is incomplete: cancel() of a scheduled task is not supported by the"
                            + " strategy, unless the same thread has waited for the task before. Use"
                            + " the strategy random.");
            JmcRuntime.yield();
        }
        if (isDone()) {
            return false;
        }
        JmcRuntime.noteMissingWakeUp("java.util.concurrent.Future.cancel");
        cancelled = true;
        future.cancel(mayInterruptIfRunning);
        return true;
    }

    /**
     * Returns whether the future was cancelled (either via the backing future or this wrapper),
     * reporting a read of the backing future's state and yielding.
     *
     * @return whether the future is cancelled
     */
    @Override
    public boolean isCancelled() {
        JmcRuntimeUtils.readEventWithoutYield(
                this.future, "java/util/concurrent/CompletableFuture", "result", "Z");
        boolean isCancelled = future.isCancelled() || cancelled;
        JmcRuntime.yield();
        return isCancelled;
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
     * Waits for the scheduled task to finish and returns its result.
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
        LOGGER.debug("Waiting on scheduled future: {}", thread.getTaskId());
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
     * @param timeout the timeout magnitude (ignored)
     * @param unit the timeout unit (ignored)
     * @return the computed result
     * @throws org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException if a check is running
     * @throws InterruptedException if the join is interrupted
     * @throws ExecutionException if the task completed exceptionally
     * @throws TimeoutException declared for API compatibility
     */
    @Override
    public T get(long timeout, TimeUnit unit)
            throws InterruptedException, ExecutionException, TimeoutException {
        long waitTime = unit.toMillis(timeout);
        JmcRefusal.refuse("java.util.concurrent.Future.get with a time limit");
        awaitResult(waitTime);
        LOGGER.debug("Waiting on scheduled future {} with timeout: {}ms", thread.getTaskId(), waitTime);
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
            if (cancelled) {
                throw e;
            }
            // The backing future does not wrap one that the task has thrown.
            if (stopped) {
                JmcRuntime.stopWith(e);
            }
            throw new ExecutionException(e);
        }
    }

    /**
     * Completes the backing future with what the function has thrown. The runtime decides whether that
     * fails the check ({@link JmcRuntime#taskFailed}): the program may never ask for it.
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

    /** Whether the worker is to call the function of the task, which it asks once. */
    private boolean begin() {
        begun = !cancelled && !removed;
        return begun;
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
     * Runs the underlying function as the task of this future, unless the future was cancelled. If the
     * task was removed from its executor, the program calls this itself; then the function runs as
     * part of the calling task, once.
     */
    @Override
    public void run() {
        if (cancelled) {
            return;
        }
        if (removed) {
            if (!calledByProgram) {
                calledByProgram = true;
                runInCaller();
            }
            return;
        }
        LOGGER.debug("Starting scheduled future: {}", thread.getTaskId());
        runAsTask();
    }

    /**
     * Called by the worker: as {@link #run()}, but a task that was cancelled or removed still starts
     * and ends for the scheduler, without its function, because another task may wait for it.
     */
    final void runByWorker() {
        LOGGER.debug("Starting scheduled future: {}", thread.getTaskId());
        runAsTask();
    }
}
