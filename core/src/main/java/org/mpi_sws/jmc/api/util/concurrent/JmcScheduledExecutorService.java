package org.mpi_sws.jmc.api.util.concurrent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.GenerationCarrier;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.LeftoverThreadExit;
import org.mpi_sws.jmc.runtime.StaticInitOrder;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A scheduled executor service for JMC model checking.
 *
 * <p>This class extends {@link ScheduledThreadPoolExecutor} to maintain type compatibility
 * with code that casts to ScheduledThreadPoolExecutor. In JMC's controlled execution:
 * <ul>
 *   <li>Scheduling delays are modeled as yield points (no actual time delay)</li>
 *   <li>Periodic tasks (scheduleAtFixedRate, scheduleWithFixedDelay) execute once</li>
 *   <li>All tasks are executed by worker threads managed by JMC's runtime</li>
 * </ul>
 */
public class JmcScheduledExecutorService  extends ScheduledThreadPoolExecutor {

    /** What a deadlock after the start of a periodic task is reported with: JMC runs the task once. */
    private static final String PERIODIC =
            "a periodic task of java.util.concurrent.ScheduledExecutorService";

    /** Logger for pool lifecycle and worker diagnostics. */
    private static final Logger LOGGER = LogManager.getLogger(JmcScheduledExecutorService.class);

    //Worker thread management - same pattern as JmcExecutorService
    /** Number of tasks currently running; updated by the worker threads. */
    private AtomicInteger counter;
    /** Number of worker threads in the pool. As in Java, a pool of size 0 has one for its tasks. */
    private final int capacity;
    /** Queue of submitted tasks the workers pull from (holds {@code JmcFuture}/{@code JmcScheduledFuture} and markers). */
    private BlockingQueue<Runnable> queue;
    /** The pool's worker threads. */
    private final List<JmcScheduledExecutorWorker> workers = new ArrayList<>();
    /** Whether the pool has been shut down. */
    private final AtomicBoolean isShutdown = new AtomicBoolean(false);
    /** Whether the workers were stopped at the end of an iteration; new ones start with the next task. */
    private boolean workersStopped;
    /** The names of the workers. */
    private final JmcPoolNames names;
    /** The execution in which the executor was registered last. */
    private long registeredIn = GenerationCarrier.NONE;
    /** The tasks submitted in this iteration, for {@link #awaitTermination}. */
    private final List<Runnable> submitted = new ArrayList<>();
    /** The tasks that have waited for the end of the pool in the iteration {@link #awaitedIn}. */
    private final Set<Long> awaitedBy = new HashSet<>();
    /** The iteration that {@link #awaitedBy} belongs to. */
    private long awaitedIn = GenerationCarrier.NONE;
    /** The tasks of {@link #submitted} that are not in the queue yet. */
    private final Set<Runnable> accepted = new HashSet<>();
    /** Marker in the queue behind the last task of a pool that is shut down; it ends one worker. */
    private static final Runnable NO_MORE_TASKS = () -> {};

    /**
     * Creates a scheduled executor service with the specified core pool size.
     *
     * @param corePoolSize the number of threads to keep in the pool
     */
    public JmcScheduledExecutorService(int corePoolSize) {
        super(corePoolSize);
        counter = new AtomicInteger(0);
        capacity = Math.max(1, corePoolSize);
        names = new JmcPoolNames(capacity);
        JmcRuntimeUtils.created(this);
        startWorkers();
    }

    /**
     * Creates a scheduled executor service with the specified core pool size and thread factory.
     *
     * @param corePoolSize the number of threads to keep in the pool
     * @param threadFactory the factory to use when creating new threads
     */
    public JmcScheduledExecutorService(int corePoolSize, ThreadFactory threadFactory) {
        super(corePoolSize, threadFactory);
        counter = new AtomicInteger(0);
        capacity = Math.max(1, corePoolSize);
        names = new JmcPoolNames(capacity);
        JmcRuntimeUtils.created(this);
        startWorkers();

    }

    private static Long taskIdOf(Runnable task) {
        return task instanceof JmcFuture<?> future
                ? future.getTaskId()
                : ((JmcScheduledFuture<?>) task).getTaskId();
    }

    /**
     * Add a future to the work queue and yield to allow workers to pick it up.
     * Uses the same pattern as JmcExecutorService.offer().
     *
     * @param runnable the task
     * @throws RejectedExecutionException if the executor has been shut down
     */
    private void offer(Runnable runnable) {
        JmcRuntime.refuseOutside("a task of a thread pool");
        boolean ordered = JmcExecutorService.needsOrder();
        if (ordered) {
            JmcExecutorService.readShutdown(this);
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
            submitted.add(runnable);
            accepted.add(runnable);
        }
        if (ordered) {
            JmcRuntime.yield();
        }
        if (refused) {
            throw new RejectedExecutionException("The executor has been shut down");
        }
        if (ordered) {
            // The delays, which JMC does not model, may order the tasks otherwise than their submission.
            JmcExecutorService.endCheckIfNoneIsFree(counter.get(), capacity);
        }
        if (counter.get() < capacity) {
            //If we know that the task will be immediately picked up,
            // We pause and wait for the matching yield
            Long taskId = JmcRuntime.currentTask();
            JmcRuntime.pause(taskId);
            putInQueue(runnable);
            JmcRuntime.wait(taskId);
        } else {
            //Otherwise all other actual JVM threads are blocked.
            // Hence, we just yield and allow one of them to continue
            JmcRuntime.taskWaitsForAWorker(taskIdOf(runnable));
            putInQueue(runnable);
            JmcRuntime.yield();
        }
    }

    /**
     * Schedule a Runnable task to execute after a delay.
     * In JMC, the delay is modeled as a yield point - the task executes immediately.
     */
    @Override
    public JmcScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
        JmcScheduledFuture<?> future = new JmcScheduledFuture<>(command, JmcRuntime.addNewTask());
        offer(future);
        return future;
    }

    /**
     * Schedule a Callable task to execute after a delay.
     * In JMC, the delay is modeled as a yield point - the task executes immediately.
     */
    @Override
    public <V> JmcScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
        JmcScheduledFuture<V> future = new JmcScheduledFuture<>(callable, JmcRuntime.addNewTask());
        offer(future);
        return future;
    }

    /**
     * Schedule a task to execute periodically at a fixed rate.
     * In JMC, periodic execution is not modeled - the task executes once.
     */
    @Override
    public JmcScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) {
        //Execute once since we do not have periodic execution in Jmc
        JmcRuntime.noteMissingWakeUp(PERIODIC);
        JmcScheduledFuture<?> future = new JmcScheduledFuture<>(command, JmcRuntime.addNewTask());
        offer(future);
        return future;
    }

    /**
     * Schedule a task to execute periodically with a fixed delay between executions.
     * In JMC, periodic execution is not modeled - the task executes once.
     */
    @Override
    public JmcScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) {
        //Execute once since there is no periodic execution in jmc
        JmcRuntime.noteMissingWakeUp(PERIODIC);
        JmcScheduledFuture<?> future = new JmcScheduledFuture(command, JmcRuntime.addNewTask());
        offer(future);
        return future;
    }


    /**
     * Submits a Callable task to the executor service.
     */
    @Override
    public <T> JmcFuture<T> submit(Callable<T> callable) {
        JmcFuture<T> future = new JmcFuture(callable, JmcRuntime.addNewTask());
        offer(future);
        return future;
    }


    /**
     * Submits a Runnable task with a result to the executor service.
     */
    @Override
    public <T> JmcFuture<T> submit(Runnable runnable, T result) {
        JmcFuture<T> future;
        if (runnable instanceof  JmcThread thread) {
            future = new JmcFuture<>(thread, result);
        } else {
            // Otherwise create a new JmcThread via JmcFuture's constructor
            future = new JmcFuture<>(runnable, result, JmcRuntime.addNewTask());
        }
        offer(future);
        return future;
    }


    /**
     * Submits a Runnable task to the executor service.
     */
    @Override
    public JmcFuture<?> submit(Runnable runnable) {
        JmcFuture<?> future;
        if (runnable instanceof  JmcThread thread) {
            future = new JmcFuture<>(thread);
        } else {
            future = new JmcFuture<>(runnable, JmcRuntime.addNewTask());
        }
        offer(future);
        return future;
    }

    /**
     * Executes a Runnable task.
     */
    @Override
    public void execute(Runnable runnable) {
        if (runnable instanceof JmcThread jmcThread ) {
            JmcFuture jmcFuture = new JmcFuture<>(jmcThread);
            offer(jmcFuture);
        } else {
            offer(new JmcFuture<>(runnable, JmcRuntime.addNewTask()));
        }
    }


    /**
     * Invokes all callable tasks and returns their futures.
     */
    @Override
    public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> collection) throws InterruptedException {
        JmcRuntime.noteMissingWakeUp(
                "java.util.concurrent.ExecutorService.invokeAll, which returns only after its tasks");
        //Map each callable to a future and run them
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> callable : collection) {
            JmcFuture<T> future = new JmcFuture<>(callable, JmcRuntime.addNewTask());
            futures.add(future);
            offer(future);
        }
        return futures;
    }


    /**
     * Invokes all callable tasks with a timeout and returns their futures.
     * Timeout is ignored in JMC.
     */
    @Override
    public <T> List<Future<T>> invokeAll(
            Collection<? extends  Callable<T>> collection, long l, TimeUnit timeUnit)
        throws InterruptedException {
        JmcRuntime.noteMissingWakeUp(
                "java.util.concurrent.ExecutorService.invokeAll with a time limit, which cancels tasks");
        return invokeAll(collection);
    }

    /**
     * Invokes any callable task and returns the result of the first completed one.
     */
    @Override
    public <T> T invokeAny(Collection<? extends Callable<T>> collection) throws InterruptedException, ExecutionException {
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
        while(true) {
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
            //Check if all tasks are completed
            if (completedTasks.size() == allTasks.size()) {
                break;
            }
        }
        return null;
    }


    /**
     * Invokes any callable task with a timeout and returns the result of the first completed one.
     * Timeout is ignored in JMC.
     */
    @Override
    public <T> T invokeAny(Collection<? extends Callable<T>> collection, long l, TimeUnit timeUnit)
            throws InterruptedException, ExecutionException, TimeoutException {
        // Currently we do not support timeouts, therefore the timeout here is ignored
        return invokeAny(collection);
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
            JmcScheduledExecutorWorker worker = new JmcScheduledExecutorWorker(i, queue, counter, names);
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
        if (JmcExecutorService.needsOrder()) {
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
        JmcExecutorService.writeShutdown(this);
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
        if (JmcExecutorService.needsOrder()) {
            // No task waits for a worker under such a strategy.
            super.shutdown();
            closeInOrder();
            return new ArrayList<>();
        }
        List<Runnable> removed = new ArrayList<>();
        for (Runnable task : queue) {
            if (task instanceof JmcFuture && ((JmcFuture<?>) task).remove()) {
                removed.add(((JmcFuture<?>) task).asSubmitted());
            } else if (task instanceof JmcScheduledFuture && ((JmcScheduledFuture<?>) task).remove()) {
                removed.add(task);
            }
        }
        close();
        return removed;
    }

    /**
     * Stops the workers at the end of an iteration, whether or not the program has shut the executor
     * down: interrupts and joins them. Only for the reset of an iteration, when no task of the program
     * runs any more. An executor that the program has not shut down, and keeps for the next iteration,
     * starts new workers when it gets its next task.
     *
     * <p>A static method, so that a subclass of the program cannot override it by accident.
     *
     * @param executor the executor whose workers to stop
     */
    public static void stopWorkers(JmcScheduledExecutorService executor) {
        executor.stopAndJoinWorkers();
    }

    /** See {@link #stopWorkers}. */
    private void stopAndJoinWorkers() {
        workersStopped = true;
        submitted.clear();
        for (JmcScheduledExecutorWorker worker : workers) {
            worker.shutdown();
            worker.interrupt();
        }
        for (JmcScheduledExecutorWorker worker : workers) {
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

    /** @return whether the executor has been shut down */
    @Override
    public boolean isShutdown() {
        return seesShutdown();
    }

    /** Whether the executor has been shut down, as the calling task sees it. */
    private boolean seesShutdown() {
        if (!JmcExecutorService.needsOrder()) {
            return isShutdown.get();
        }
        JmcExecutorService.readShutdown(this);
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
        if (JmcExecutorService.needsOrder()) {
            return JmcExecutorService.isTerminatedInOrder(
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
        for (Runnable task : new ArrayList<>(submitted)) {
            awaitEnd(task);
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
        submitted.removeIf(task -> generationOf(task) != Generation.current());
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
     * Returns the generation a submitted task belongs to.
     *
     * @param task a submitted {@code JmcFuture} or {@code JmcScheduledFuture}
     * @return its generation
     */
    private static long generationOf(Runnable task) {
        return task instanceof JmcFuture
                ? ((JmcFuture<?>) task).taskGeneration()
                : ((JmcScheduledFuture<?>) task).taskGeneration();
    }

    /**
     * Waits until a submitted task has ended.
     *
     * @param task a submitted {@code JmcFuture} or {@code JmcScheduledFuture}
     * @throws InterruptedException if interrupted
     */
    private static void awaitEnd(Runnable task) throws InterruptedException {
        if (task instanceof JmcFuture) {
            ((JmcFuture<?>) task).awaitEnd();
        } else {
            ((JmcScheduledFuture<?>) task).awaitEnd();
        }
    }

    /**
     * Worker thread that executes tasks from the queue.
     * Handles both JmcFuture and JmcScheduledFuture.
     */
    public static class JmcScheduledExecutorWorker extends Thread implements GenerationCarrier {

        /** Logger for this worker. */
        private static final Logger LOGGER = LogManager.getLogger(JmcScheduledExecutorWorker.class);

        /** The shared queue of tasks to run. */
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
         * @param queue the shared queue of tasks to run
         * @param workCounter the shared running-task counter
         * @param names the names of the pool
         */
        JmcScheduledExecutorWorker(int id, BlockingQueue<Runnable> queue,
                                            AtomicInteger workCounter, JmcPoolNames names) {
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
         * Worker loop: take a task ({@code JmcFuture} or {@code JmcScheduledFuture}), run it, and on
         * completion join its task (if no other task waits) or terminate it — until the pool is shut
         * down and has no task left, or its workers are stopped at the end of an iteration.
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
                Runnable task = null;
                Long taskId = null;
                try {
                    Runnable next = queue.take();
                    if (next == NO_MORE_TASKS) {
                        return;
                    }
                    task = next;

                    //Extract taskId based on task type
                    long generation = NONE;
                    if (task instanceof JmcFuture) {
                        taskId = ((JmcFuture<?>) task).getTaskId();
                        generation = ((JmcFuture<?>) task).taskGeneration();
                    } else if (task instanceof JmcScheduledFuture) {
                        taskId = ((JmcScheduledFuture<?>) task).getTaskId();
                        generation = ((JmcScheduledFuture<?>) task).taskGeneration();
                    }

                    LOGGER.debug("Scheduled worker {}  received task {}", id,  taskId);
                    workCounter.incrementAndGet();
                    carried = generation;
                    StaticInitOrder.threadTakesATask();
                    names.start(carried);
                    try {
                        JmcRuntime.threadStarts(taskId);
                        if (task instanceof JmcFuture) {
                            ((JmcFuture<?>) task).runByWorker();
                        } else {
                            ((JmcScheduledFuture<?>) task).runByWorker();
                        }
                    } catch (LeftoverThreadExit x) {
                        // A task of an earlier iteration or check ended; nothing is reported for it.
                    }
                    names.end();
                    workCounter.decrementAndGet();

                } catch (InterruptedException e) {
                    //Worker interrupted
                } finally {
                    try {
                        if (task != null && taskId != null && !Generation.isLeftover()) {
                            if (!hasWaitingTask(queue)) {
                                JmcRuntime.join(taskId);
                            } else {
                                JmcRuntime.terminate(taskId);
                            }
                        }
                    } catch (LeftoverThreadExit x) {
                        // The iteration ended between the check above and the join or termination.
                    }
                    carried = NONE;
                    LOGGER.debug("Scheduled worker {}  completed task", id);
                }
            }
        }

    }



}
