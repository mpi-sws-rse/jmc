package org.mpi_sws.jmc.api.util.concurrent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.GenerationCarrier;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.LeftoverThreadExit;
import org.mpi_sws.jmc.runtime.StaticInitOrder;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An executor service that runs tasks in new threads. It is a redefinition of {@link
 * java.util.concurrent.ExecutorService} for JMC model checking.
 *
 * <p>Currently, the executor service does not support stopping tasks: a task that has started runs to
 * its end, also after {@link #shutdownNow()}.
 */
public class JmcExecutorService extends ThreadPoolExecutor {

    /** Logger for pool lifecycle and worker diagnostics. */
    private static final Logger LOGGER = LogManager.getLogger(JmcExecutorService.class);

    /** Number of tasks currently running; incremented/decremented by the worker threads. */
    private AtomicInteger counter;
    /** Number of worker threads in the pool. */
    private final int capacity;
    /** Queue the workers pull from: submitted futures ({@link JmcFuture}) and markers. */
    private BlockingQueue<Runnable> queue;
    /** The pool's worker threads. */
    private final List<JmcExecutorWorker> workers = new ArrayList<>();
    /** Whether the pool has been shut down. */
    private final AtomicBoolean isShutdown = new AtomicBoolean(false);
    /** Whether the workers were stopped at the end of an iteration; new ones start with the next task. */
    private boolean workersStopped;
    /** The names of the workers. */
    private final JmcPoolNames names;
    /** The execution in which the executor was registered last. */
    private long registeredIn = GenerationCarrier.NONE;
    /** The tasks submitted in this iteration, for {@link #awaitTermination}. */
    private final List<JmcFuture<?>> submitted = new ArrayList<>();
    /**
     * Held during a submission to a pool with one worker, under a strategy that needs the order of the
     * tasks: two tasks may submit in either order.
     */
    private JmcReentrantLock submission;
    /** The last task submitted to a pool with one worker in {@link #submissionGeneration}. */
    private Long lastTask;
    /** The iteration that {@link #submission} and {@link #lastTask} belong to. */
    private long submissionGeneration = GenerationCarrier.NONE;
    /** The tasks that have waited for the end of the pool in the iteration {@link #awaitedIn}. */
    private final Set<Long> awaitedBy = new HashSet<>();
    /** The iteration that {@link #awaitedBy} belongs to. */
    private long awaitedIn = GenerationCarrier.NONE;
    /** The name under which the shutdown of a pool is reported. */
    private static final String POOL = "org/mpi_sws/jmc/api/util/concurrent/JmcExecutorService";
    /** The tasks of {@link #submitted} that are not in the queue yet. */
    private final Set<Runnable> accepted = new HashSet<>();
    /** Marker in the queue behind the last task of a pool that is shut down; it ends one worker. */
    private static final Runnable NO_MORE_TASKS = () -> {};

    /**
     * Creates a pool with {@code capacity} JMC worker threads, starts them, and registers the
     * executor with the runtime so it can be shut down between iterations.
     *
     * @param capacity the number of worker threads
     */
    public JmcExecutorService(int capacity) {

        super(capacity,
                capacity,
                0L,
                TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                new JmcThreadFactory());
        this.capacity = capacity;
        this.names = new JmcPoolNames(capacity);
        JmcRuntimeUtils.created(this);
        startWorkers();
    }

    /**
     * Creates a pool with {@code capacity} worker threads built from the given thread factory.
     *
     * @param capacity the number of worker threads
     * @param threadFactory the factory for the underlying JVM threads
     */
    public JmcExecutorService(int capacity, ThreadFactory threadFactory) {

        super(capacity,
                capacity,
                0L,
                TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                threadFactory);
        this.capacity = capacity;
        this.names = new JmcPoolNames(capacity);
        JmcRuntimeUtils.created(this);
        startWorkers();
    }

    /**
     * Full {@code ThreadPoolExecutor}-shaped constructor, provided so a class that extends {@code
     * ThreadPoolExecutor} can be redirected to this executor. The pool uses {@code maximumPoolSize}
     * JMC worker threads regardless of the passed queue.
     *
     * @param corePoolSize the core pool size (passed to the superclass)
     * @param maximumPoolSize the maximum pool size; also the number of JMC workers
     * @param keepAliveTime the keep-alive time (passed to the superclass)
     * @param timeUnit the keep-alive time unit
     * @param receivedQueue the work queue (passed to the superclass)
     */
    public JmcExecutorService(
            int corePoolSize,
            int maximumPoolSize,
            long keepAliveTime,
            TimeUnit timeUnit,
            BlockingQueue<Runnable> receivedQueue
    ) {
        super(
                corePoolSize,
                maximumPoolSize,
                keepAliveTime,
                timeUnit,
                receivedQueue
        );
        this.capacity = maximumPoolSize;
        this.names = new JmcPoolNames(capacity);
        JmcRuntimeUtils.created(this);
        startWorkers();
    }

    /**
     * Starts the workers with an empty queue and registers the executor with the runtime, so that its
     * workers are stopped at the end of the iteration.
     */
    private void startWorkers() {
        counter = new AtomicInteger(0);
        queue = new LinkedBlockingQueue<>();
        workers.clear();
        accepted.clear();
        if (JmcRuntime.isOutside()) {
            // The first task starts them, in the execution that ends them.
            workersStopped = true;
            return;
        }
        for (int i = 0; i < capacity; i++) {
            JmcExecutorWorker worker = new JmcExecutorWorker(i, queue, counter, names);
            workers.add(worker);
            worker.start();
        }
        workersStopped = false;
        register();
    }

    /** Lets the runtime stop the workers at the end of the execution, if the strategy wants that. */
    private void register() {
        registeredIn = Generation.current();
        JmcRuntimeUtils.registerExecutor(this);
    }

    /**
     * Shuts the executor down: it takes no new tasks, the tasks it has run to their end, and its
     * workers end when no task is left. Does not wait and does not interrupt a task, as in plain Java.
     */
    @Override
    public void shutdown() {
        super.shutdown();
        if (needsOrder()) {
            closeInOrder();
        } else {
            close();
        }
    }

    /**
     * As {@link #close()}, for a strategy that needs the order. Two tasks that shut the pool down at the
     * same time may both write; the strategy then explores the orders of the two writes.
     */
    private void closeInOrder() {
        if (seesShutdown()) {
            // Nothing is left to do, and nothing is written.
            return;
        }
        writeShutdown(this);
        close();
        JmcRuntime.yield();
    }

    /** Marks the executor shut down; its workers end behind the tasks it has accepted. */
    private void close() {
        if (!isShutdown.compareAndSet(false, true)) {
            return;
        }
        // A task that was accepted when its iteration ended never comes into the queue.
        forgetEarlierTasks();
        if (accepted.isEmpty()) {
            endWorkersAfterTheQueue();
        }
    }

    /** Puts one marker per worker behind the waiting tasks. */
    private void endWorkersAfterTheQueue() {
        for (int i = 0; i < capacity; i++) {
            queue.offer(NO_MORE_TASKS);
        }
    }

    /**
     * Puts an accepted task into the queue, and the markers behind it if the pool was shut down since it
     * was accepted.
     */
    private void putInQueue(Runnable task) {
        accepted.remove(task);
        queue.offer(task);
        if (accepted.isEmpty() && isShutdown.get()) {
            endWorkersAfterTheQueue();
        }
    }

    /**
     * Shuts the executor down and removes the tasks that wait for a worker: their functions are not
     * called any more, unless the program runs the returned tasks itself. A removed task still starts
     * and ends for the scheduler, because another task may wait for it. A task that runs is not
     * interrupted: JMC does not model this.
     *
     * <p>Limit: a task that already waits in {@code get()} for a removed task goes on only when a worker is
     * free, also if the program has run the removed task itself before.
     *
     * @return the tasks that were removed
     */
    @Override
    public List<Runnable> shutdownNow() {
        JmcRuntime.noteMissingWakeUp(
                "java.util.concurrent.ExecutorService.shutdownNow, which interrupts the tasks that run");
        if (needsOrder()) {
            return shutdownNowInOrder();
        }
        List<Runnable> removed = new ArrayList<>();
        for (Runnable task : queue) {
            if (task instanceof JmcFuture && ((JmcFuture<?>) task).remove()) {
                removed.add(((JmcFuture<?>) task).asSubmitted());
            }
        }
        close();
        return removed;
    }

    /**
     * As {@link #shutdownNow()}, for a strategy that needs the order. In a larger pool no task waits. In
     * a pool with one worker each task that had to wait has begun or is removed, whichever comes first.
     * The last one is removed first: a task begins only after all before it.
     */
    private List<Runnable> shutdownNowInOrder() {
        super.shutdown();
        if (capacity > 1) {
            closeInOrder();
            return new ArrayList<>();
        }
        LinkedList<Runnable> removed = new LinkedList<>();
        JmcReentrantLock held = submissionLock();
        held.lock();
        try {
            closeInOrder();
            forgetEarlierTasks();
            for (int i = submitted.size() - 1; i >= 0; i--) {
                if (submitted.get(i).removeIfNotBegun()) {
                    removed.addFirst(submitted.get(i).asSubmitted());
                }
            }
        } finally {
            held.unlock();
        }
        return removed;
    }

    /**
     * Stops the workers at the end of an iteration, whether or not the program has shut the executor
     * down: interrupts them, and joins those that run no task any more. Only for the reset of an iteration, when what
     * still runs of the tasks only unwinds. An executor that the program has not shut down, and keeps for the next iteration,
     * starts new workers when it gets its next task.
     *
     * <p>A static method, so that a subclass of the program cannot override it by accident.
     *
     * @param executor the executor whose workers to stop
     */
    public static void stopWorkers(JmcExecutorService executor) {
        executor.stopAndJoinWorkers();
    }

    /** See {@link #stopWorkers}. */
    private void stopAndJoinWorkers() {
        workersStopped = true;
        submitted.clear();
        for (JmcExecutorWorker worker : workers) {
            worker.shutdown();
            worker.interrupt();
        }
        for (JmcExecutorWorker worker : workers) {
            if (worker.carriedGeneration() != GenerationCarrier.NONE) {
                // Its task still runs, and may need what only the rest of the reset gives. The next execution
                // waits for it.
                continue;
            }
            try {
                worker.join();
            } catch (InterruptedException e) {
                LOGGER.error("Error while stopping worker thread", e);
            }
        }
    }

    /** Increments the running-task counter. */
    private void addWork() {
        counter.incrementAndGet();
    }

    /** Decrements the running-task counter. */
    private void removeWork() {
        counter.decrementAndGet();
    }

    /** @return whether the executor has been shut down */
    @Override
    public boolean isShutdown() {
        return seesShutdown();
    }

    /** Whether the executor has been shut down, as the calling task sees it. */
    private boolean seesShutdown() {
        if (!needsOrder()) {
            return isShutdown.get();
        }
        readShutdown(this);
        boolean result = isShutdown.get();
        JmcRuntime.yield();
        return result;
    }

    /**
     * Returns whether the executor is shut down and all its tasks have ended, and yields, so that a
     * program that asks in a loop lets the tasks go on.
     *
     * @return whether the executor is shut down and has no task left
     */
    @Override
    public boolean isTerminated() {
        if (needsOrder()) {
            return isTerminatedInOrder(
                    this,
                    isShutdown.get(),
                    awaitedIn == Generation.current()
                            && awaitedBy.contains(JmcRuntime.currentTask()));
        }
        boolean terminated = isShutdown.get() && counter.get() == 0 && !hasWaitingTask(queue);
        if (terminated) {
            JmcRuntime.noteOrdered();
        }
        JmcRuntime.yield();
        return terminated;
    }

    /**
     * As {@link #isTerminated()}, for a strategy that needs the order. Whether the tasks have ended is
     * known to a task that has waited for them itself; otherwise the answer depends on an order that the
     * strategy does not see, and the check ends.
     *
     * @param pool the pool
     * @param shutdown whether the pool is shut down
     * @param awaited whether the calling task has waited for the end of the tasks
     * @return whether the pool is shut down and has no task left
     */
    static boolean isTerminatedInOrder(ThreadPoolExecutor pool, boolean shutdown, boolean awaited) {
        readShutdown(pool);
        if (shutdown && !awaited) {
            JmcRuntime.endCheck(
                    "The check is incomplete: isTerminated() of a thread pool that is shut down is not"
                            + " supported by the strategy, unless the same thread has returned from"
                            + " awaitTermination() before. Use awaitTermination(), or the strategy random.");
        }
        JmcRuntime.yield();
        return shutdown;
    }

    /**
     * Waits until every task has ended, by a join of each task that the scheduler knows of. The timeout
     * is not modelled: after a shutdown the call waits as long as it takes; without a shutdown, where
     * only the timeout can end the wait, it returns at once.
     *
     * @param l the timeout magnitude (ignored)
     * @param timeUnit the timeout unit (ignored)
     * @return whether the executor was shut down
     * @throws InterruptedException if interrupted
     */
    @Override
    public boolean awaitTermination(long l, TimeUnit timeUnit) throws InterruptedException {
        if (!seesShutdown()) {
            JmcRuntime.yieldWithoutEvent();
            return false;
        }
        forgetEarlierTasks();
        for (JmcFuture<?> task : new ArrayList<>(submitted)) {
            task.awaitEnd();
        }
        if (awaitedIn != Generation.current()) {
            awaitedBy.clear();
            awaitedIn = Generation.current();
        }
        awaitedBy.add(JmcRuntime.currentTask());
        return true;
    }

    /**
     * Drops the tasks of an earlier iteration. Needed for an executor that the program keeps under a
     * strategy that does not call {@link #stopWorkers}.
     */
    private void forgetEarlierTasks() {
        submitted.removeIf(task -> task.taskGeneration() != Generation.current());
        accepted.retainAll(submitted);
    }

    /**
     * Returns whether a task waits for a worker.
     *
     * @param queue the queue of an executor
     * @return whether the queue holds a task
     */
    private static boolean hasWaitingTask(BlockingQueue<Runnable> queue) {
        // No task follows a marker.
        Runnable next = queue.peek();
        return next != null && next != NO_MORE_TASKS;
    }

    /**
     * Enqueues a future for the workers and hands control to the runtime.
     *
     * <p>When a worker is free (running task count below capacity) the submitting task pauses and
     * waits, so the task is picked up deterministically; otherwise it just yields to let one of the
     * blocked workers proceed.
     *
     * <p>Under a strategy that needs the order of the tasks (see {@link
     * SchedulingStrategy#needsOrderOfPoolTasks()}) the start of the task is reported here. In a pool
     * with one worker the task joins the one submitted before it; in a larger pool a task that finds no
     * free worker ends the check.
     *
     * @param future the future (worker task) to enqueue
     * @throws RejectedExecutionException if the executor has been shut down
     */
    private void offer(JmcFuture future) {
        // Before the pool changes: the task can be a thread that was made earlier.
        JmcRuntime.refuseOutside("a task of a thread pool");
        if (!needsOrder()) {
            enqueue(future, false);
        } else if (capacity > 1) {
            enqueue(future, true);
        } else {
            JmcReentrantLock held = submissionLock();
            held.lock();
            try {
                enqueue(future, true);
            } finally {
                held.unlock();
            }
        }
    }

    /** The lock {@link #submission} of this iteration, for a pool with one worker. */
    private JmcReentrantLock submissionLock() {
        if (submissionGeneration != Generation.current()) {
            // Neither this constructor nor these lines yield, so one task does this.
            submission = JmcReentrantLock.onNewObject();
            lastTask = null;
            submissionGeneration = Generation.current();
        }
        return submission;
    }

    /**
     * Reports a read of whether the pool is shut down, to a strategy that needs the order. The caller
     * yields after it has used the value.
     *
     * @param pool the pool
     */
    static void readShutdown(ThreadPoolExecutor pool) {
        JmcRuntimeUtils.readEventWithoutYield(pool, POOL, "isShutdown", "Z");
    }

    /**
     * Reports the shutdown of a pool, to a strategy that needs the order. The caller yields after it has
     * shut the pool down.
     *
     * @param pool the pool
     */
    static void writeShutdown(ThreadPoolExecutor pool) {
        JmcRuntimeUtils.writeEventWithoutYield(pool, true, POOL, "isShutdown", "Z");
    }

    /** Whether the strategy of the current check needs the order of the tasks of a pool. */
    static boolean needsOrder() {
        SchedulingStrategy strategy = JmcRuntime.strategy();
        return strategy != null && strategy.needsOrderOfPoolTasks();
    }

    /**
     * Ends the check if a task that is submitted now has to wait for a worker, which the strategy
     * cannot explore.
     *
     * @param running the number of tasks that run
     * @param capacity the number of workers
     */
    static void endCheckIfNoneIsFree(int running, int capacity) {
        if (running < capacity) {
            return;
        }
        JmcRuntime.endCheck(
                "The check is incomplete: a task has to wait for a worker of a thread pool ("
                        + capacity
                        + (capacity == 1 ? " worker" : " workers")
                        + "). This is not supported by the strategy, which does not explore the order"
                        + " of such tasks. Use a pool with as many workers as tasks, or the strategy"
                        + " random.");
        JmcRuntime.yield();
    }

    /**
     * See {@link #offer}.
     *
     * @param future the future to enqueue
     * @param ordered whether the start of the task is reported here
     */
    private void enqueue(JmcFuture<?> future, boolean ordered) {
        if (ordered) {
            readShutdown(this);
        }
        boolean refused = isShutdown.get();
        if (!refused) {
            if (workersStopped) {
                startWorkers();
            } else if (registeredIn != Generation.current() && !JmcRuntime.isOutside()) {
                // The workers are of an earlier execution, under a strategy that does not stop them.
                register();
            }
            forgetEarlierTasks();
            submitted.add(future);
            accepted.add(future);
        }
        if (ordered) {
            // A task that is taken is in the list of those to wait for before a shutdown can follow.
            JmcRuntime.yield();
        }
        if (refused) {
            throw new RejectedExecutionException("The executor has been shut down");
        }
        if (ordered) {
            if (capacity > 1) {
                endCheckIfNoneIsFree(counter.get(), capacity);
            }
            future.reportStart(lastTask);
            // Several workers run their tasks in no order.
            lastTask = capacity == 1 ? future.getTaskId() : null;
        }
        if (counter.get() < capacity) {
            // If we know that the task will be immediately picked up,
            // We pause and wait for the matching yield
            Long taskId = JmcRuntime.currentTask();
            JmcRuntime.pause(taskId);
            putInQueue(future);
            JmcRuntime.wait(taskId);
        } else {
            // Otherwise, all other actual JVM threads are blocked.
            // Hence, we just yield and allow one of them to continue
            JmcRuntime.taskWaitsForAWorker(future.getTaskId());
            putInQueue(future);
            JmcRuntime.yield();
        }
    }

    /**
     * Submits a callable, wrapping it in a {@link JmcFuture} bound to a new task and enqueuing it via
     * {@link #offer}.
     *
     * @param callable the callable to run
     * @return a {@link JmcFuture} for the task
     */
    @Override
    public <T> JmcFuture<T> submit(Callable<T> callable) {
        JmcFuture<T> future = new JmcFuture<>(callable, JmcRuntime.addNewTask());
        offer(future);
        return future;
    }

    /**
     * Submits a runnable with a fixed result. The first submission of a {@link JmcThread} reuses
     * its task id; otherwise a new task is allocated. The task is enqueued via {@link #offer}.
     *
     * @param runnable the runnable to run
     * @param t the result to return on completion
     * @return a {@link JmcFuture} for the task
     */
    @Override
    public <T> JmcFuture<T> submit(Runnable runnable, T t) {
        JmcFuture<T> future = null;
        if (runnable instanceof JmcThread thread) {
            future = new JmcFuture<>(thread, t);
        } else {
            // Otherwise, create a new JmcThread
            future = new JmcFuture<>(runnable, t, JmcRuntime.addNewTask());
        }
        offer(future);
        return future;
    }

    /**
     * Submits a runnable (with a {@code null} result). The first submission of a {@link
     * JmcThread} reuses its task id; otherwise a new task is allocated. The task is enqueued via {@link
     * #offer}.
     *
     * @param runnable the runnable to run
     * @return a {@link JmcFuture} for the task
     */
    @Override
    public JmcFuture<?> submit(Runnable runnable) {
        JmcFuture<?> future = null;
        if (runnable instanceof JmcThread jmcThread) {
            // If the runnable is already a JmcThread, reuse the taskId
            future = new JmcFuture<>(jmcThread);
        } else {
            // Otherwise, create a new JmcThread
            future = new JmcFuture<>(runnable, JmcRuntime.addNewTask());
        }
        offer(future);
        return future;
    }

    /**
     * Submits every callable in the collection (each as a new task) and returns their futures.
     *
     * @param collection the callables to run
     * @return a list of futures, one per callable
     * @throws InterruptedException if interrupted while enqueuing
     */
    @Override
    public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> collection)
            throws InterruptedException {
        JmcRuntime.noteMissingWakeUp(
                "java.util.concurrent.ExecutorService.invokeAll, which returns only after its tasks");
        // Map each callable to a future and run them
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> callable : collection) {
            JmcFuture<T> future = new JmcFuture<>(callable, JmcRuntime.addNewTask());
            futures.add(future);
            offer(future);
        }
        return futures;
    }

    /**
     * Same as {@link #invokeAll(Collection)}; the timeout is accepted for API compatibility but is
     * not enforced (JMC does not model timeouts).
     *
     * @param collection the callables to run
     * @param l the timeout magnitude (ignored)
     * @param timeUnit the timeout unit (ignored)
     * @return a list of futures, one per callable
     * @throws InterruptedException if interrupted while enqueuing
     */
    @Override
    public <T> List<Future<T>> invokeAll(
            Collection<? extends Callable<T>> collection, long l, TimeUnit timeUnit)
            throws InterruptedException {
        JmcRuntime.noteMissingWakeUp(
                "java.util.concurrent.ExecutorService.invokeAll with a time limit, which cancels tasks");
        return invokeAll(collection);
    }

    /**
     * Submits every callable and returns the result of the first one that completes.
     *
     * <p>Enqueues each callable as a task, then polls the futures for one that is done and returns its
     * result (a task whose {@code get} is interrupted is counted as completed; {@code null} is
     * returned if all complete without yielding a usable result).
     *
     * @param collection the callables to run
     * @return the result of the first completed callable, or {@code null}
     * @throws InterruptedException if interrupted while enqueuing
     * @throws ExecutionException if a task completes exceptionally
     */
    @Override
    public <T> T invokeAny(Collection<? extends Callable<T>> collection)
            throws InterruptedException, ExecutionException {
        JmcRuntime.noteMissingWakeUp(
                "java.util.concurrent.ExecutorService.invokeAny, which cancels the other tasks");
        List<JmcFuture> futures = new ArrayList<>();
        Set<Long> allTasks = new HashSet<>();
        for (Callable<T> callable : collection) {
            JmcFuture<T> future = new JmcFuture<>(callable, JmcRuntime.addNewTask());
            futures.add(future);
            allTasks.add(future.getTaskId());
            offer(future);
        }
        while (true) {
            Set<Long> completedTasks = new HashSet<>();
            for (JmcFuture<T> future : futures) {
                if (future.isDone()) {
                    try {
                        return future.get();
                    } catch (InterruptedException e) {
                        completedTasks.add(future.getTaskId());
                    }
                }
            }
            // Check if all tasks are completed
            if (completedTasks.size() == allTasks.size()) {
                break;
            }
        }
        return null;
    }

    /**
     * Same as {@link #invokeAny(Collection)}; the timeout is accepted for API compatibility but is
     * not enforced (JMC does not model timeouts).
     *
     * @param collection the callables to run
     * @param l the timeout magnitude (ignored)
     * @param timeUnit the timeout unit (ignored)
     * @return the result of the first completed callable, or {@code null}
     * @throws InterruptedException if interrupted while enqueuing
     * @throws ExecutionException if a task completes exceptionally
     * @throws TimeoutException declared for API compatibility
     */
    @Override
    public <T> T invokeAny(Collection<? extends Callable<T>> collection, long l, TimeUnit timeUnit)
            throws InterruptedException, ExecutionException, TimeoutException {
        // Currently we do not support timeouts, therefore the timeout here is ignored
        return invokeAny(collection);
    }

    /**
     * Executes a runnable on the pool without returning a future. If the runnable ends by an {@link
     * Error}, the check fails. If the runnable is already a {@link
     * JmcThread} its task id is reused; otherwise a new task is allocated. The task is enqueued via
     * {@link #offer}.
     *
     * @param runnable the runnable to run
     */
    @Override
    public void execute(Runnable runnable) {
        if (runnable instanceof JmcThread jmcThread) {
            // If the runnable is already a JmcThread, reuse the taskId
            JmcFuture<?> jmcFuture = new JmcFuture<>(jmcThread);
            jmcFuture.setSubmitted(runnable);
            offer(jmcFuture);
        } else {
            // Otherwise, create a new JmcThread
            JmcFuture<?> jmcFuture = new JmcFuture<>(runnable, JmcRuntime.addNewTask());
            jmcFuture.setSubmitted(runnable);
            offer(jmcFuture);
        }
    }

    /**
     * A pool worker thread: repeatedly takes a {@link JmcFuture} from the shared queue and runs it,
     * joining the task when the queue drains (or terminating it otherwise), until shut down.
     */
    private static class JmcExecutorWorker extends Thread implements GenerationCarrier {

        /** Logger for this worker. */
        private static final Logger LOGGER = LogManager.getLogger(JmcExecutorWorker.class);

        /** The shared queue of futures to run, and of markers. */
        private final BlockingQueue<Runnable> queue;
        /** Whether this worker has been asked to stop. */
        private final AtomicBoolean isShutdown = new AtomicBoolean(false);
        /** Shared count of running tasks, updated around each task run. */
        private final AtomicInteger workCounter;
        /** This worker's index in the pool. */
        private final int id;
        /** The names of the pool; the worker gets one with each task. */
        private final JmcPoolNames names;

        /**
         * The generation of the task this worker runs now, or {@link GenerationCarrier#NONE} while it
         * runs none. Written only by this worker.
         */
        private volatile long carried = NONE;

        /**
         * @param id this worker's index
         * @param queue the shared queue of futures to run
         * @param workCounter the shared running-task counter
         * @param names the names of the pool
         */
        public JmcExecutorWorker(
                int id,
                BlockingQueue<Runnable> queue,
                AtomicInteger workCounter,
                JmcPoolNames names) {
            this.names = names;
            this.queue = queue;
            this.workCounter = workCounter;
            this.id = id;
        }

        /** Requests this worker to stop after its current task. */
        public void shutdown() {
            isShutdown.set(true);
        }

        /** @return whether this worker has been asked to stop */
        public boolean isShutdown() {
            return isShutdown.get();
        }

        /**
         * Returns the generation of the task this worker runs now.
         *
         * @return the generation, or {@link GenerationCarrier#NONE} while the worker runs no task
         */
        @Override
        public final long carriedGeneration() {
            return carried;
        }

        /**
         * Worker loop: take a future, run it, and on completion join its task (if no other
         * task waits) or terminate it — until the pool is shut down and has no task left, or its
         * workers are stopped at the end of an iteration.
         *
         * <p>While it runs a task the worker carries the task's {@link Generation}. A task of an
         * earlier iteration or check ends at its next runtime entry by a {@link LeftoverThreadExit},
         * which the loop catches; such a task is neither joined nor terminated, and the worker goes on.
         * If the iteration ends after the worker has found its task current but before the join or
         * termination has acted, the join or termination ends by a {@link LeftoverThreadExit}; the loop
         * catches it as well, the task is neither joined nor terminated, and the worker goes on.
         * A pool that no reset shuts down (under a strategy without executor tracking, such as trust,
         * its estimators and must, or in tests) lowers its running-task count only when that task
         * ends, which may be after the next iteration has started.
         */
        @Override
        public void run() {
            while (!isShutdown.get()) {
                JmcFuture task = null;
                try {
                    Runnable next = queue.take();
                    if (next == NO_MORE_TASKS) {
                        return;
                    }
                    task = (JmcFuture) next;
                    LOGGER.debug("Received task {} in worker {}", task.getTaskId(), id);
                    workCounter.incrementAndGet();
                    carried = task.taskGeneration();
                    StaticInitOrder.threadTakesATask();
                    names.start(carried);
                    try {
                        JmcRuntime.threadStarts(task.getTaskId());
                        task.runByWorker();
                    } catch (LeftoverThreadExit x) {
                        // A task of an earlier iteration or check ended; nothing is reported for it.
                    }
                    names.end();
                    workCounter.decrementAndGet();
                } catch (InterruptedException e) {
                    LOGGER.debug("Interrupted", e);
                } finally {
                    try {
                        if (task != null && !Generation.isLeftover()) {
                            if (!hasWaitingTask(queue)) {
                                JmcRuntime.join(task.getTaskId());
                            } else {
                                JmcRuntime.terminate(task.getTaskId());
                            }
                        }
                    } catch (LeftoverThreadExit x) {
                        // The iteration ended between the check above and the join or termination.
                    }
                    carried = NONE;
                    LOGGER.debug("Completed task in worker {}", id);
                }
            }
        }
    }
}
