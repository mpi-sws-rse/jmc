package org.mpi_sws.jmc.runtime;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongConsumer;

/**
 * Owns all per-task state used by the runtime.
 *
 * <p>A <em>task</em> is any concurrent computation managed by JMC (a thread, a future, an executor
 * task, ...). For each task this class tracks its {@link TaskState} and, while the task is paused,
 * the {@link CompletableFuture} it is blocked on. Resuming a task amounts to completing that future,
 * optionally with a value.
 *
 * <p>Centralizing task ownership here ensures futures are completed and dropped consistently,
 * avoiding memory leaks when many tasks are created. Used by {@link JmcRuntime} and by the {@code
 * Scheduler} (via the runtime) to pause, resume, block, and terminate tasks.
 *
 * <p>The acts a program thread makes here (taking an id, adding, pausing, terminating a task, and
 * looking up or removing its future in {@link #wait(Long)}) first check, inside the lock that guards
 * the state they change, that the calling thread is not left over ({@link
 * Generation#exitIfLeftover()}): a leftover thread ends there before it changes the state of the
 * current iteration.
 */
public class TaskManager {

    /** Logger used to trace task resume failures and the "stop all" path. */
    private static final Logger LOGGER = LogManager.getLogger(TaskManager.class);

    static {
        Generation.init();
    }

    /**
     * The lifecycle state of a task managed by the {@link TaskManager}.
     */
    public enum TaskState {
        /** The task is currently executing (it has been resumed by the scheduler). */
        RUNNING,
        /** The task is paused, waiting on its future to be completed. */
        BLOCKED,
        /** The task has been allocated an ID but has not started running yet. */
        CREATED,
        /** The task has finished (or been terminated) and will not run again. */
        TERMINATED,
    }

    /**
     * Monotonic counter for the next task ID to assign. Starts at 1 (the main task) and is handed
     * out by {@link #nextTaskId()}. Guarded by {@link #idCounterLock}.
     */
    private Long idCounter;

    /** Lock guarding {@link #idCounter}. */
    private final Object idCounterLock = new Object();

    /**
     * Maps each task ID to its current {@link TaskState}. Guarded by {@link #tasksLock}.
     */
    private final Map<Long, TaskState> taskStates;

    /**
     * Maps each currently-paused task ID to the {@link CompletableFuture} it is blocked on.
     * Completing the future resumes the task. Guarded by {@link #tasksLock}.
     */
    private final Map<Long, CompletableFuture<?>> taskFutures;

    /**
     * The tasks of threads that the program has made and neither started nor given to a pool, and the tasks that
     * wait in the queue of a pool. Guarded by {@link #tasksLock}.
     */
    private final Set<Long> notStarted = new HashSet<>();

    /** The threads parked in {@link #wait(Long)}, by the future they wait for. */
    private final Map<CompletableFuture<?>, Thread> parked = new ConcurrentHashMap<>();

    /** Lock guarding {@link #taskStates} and {@link #taskFutures}. */
    private final Object tasksLock = new Object();

    /**
     * Returns the next task ID to be assigned.
     *
     * @return the next task ID to be assigned
     */
    private Long nextTaskId() {
        synchronized (idCounterLock) {
            Generation.exitIfLeftover();
            return idCounter++;
        }
    }

    /**
     * Internal testing support, not part of JMC's user API: called by {@link #wait(Long)} with the
     * task id after the task's future has completed, normally or exceptionally, and before the
     * future is removed. {@code null}, the default, does nothing. It lets JMC's own tests hold a
     * woken task between its wake-up and its cleanup.
     */
    private static volatile LongConsumer wakeHookForTesting;

    /**
     * Internal testing support, not part of JMC's user API: sets the hook that {@link #wait(Long)}
     * calls after a task's future has completed and before the future is removed.
     *
     * @param hook the hook, or {@code null} to clear it
     */
    public static void setWakeHookForTesting(LongConsumer hook) {
        wakeHookForTesting = hook;
    }

    /** Calls the testing hook, if one is set. */
    private static void wakeHook(Long taskId) {
        LongConsumer hook = wakeHookForTesting;
        if (hook != null) {
            hook.accept(taskId);
        }
    }

    /**
     * Internal testing support, not part of JMC's user API: the generation seen at the start of the
     * last {@link #reset()}. No production code reads it.
     */
    volatile long lastResetGenerationForTest = -1L;

    /**
     * Internal testing support, not part of JMC's user API: the lock guarding the task states and
     * futures. No production code reads it.
     *
     * @return the lock
     */
    Object tasksLockForTest() {
        return tasksLock;
    }

    /**
     * Internal testing support, not part of JMC's user API: the lock guarding the id counter. No
     * production code reads it.
     *
     * @return the lock
     */
    Object idCounterLockForTest() {
        return idCounterLock;
    }

    /**
     * Constructs a new TaskManager object.
     */
    public TaskManager() {
        this.idCounter = 1L;
        this.taskStates = new HashMap<>();
        this.taskFutures = new HashMap<>();
    }

    /**
     * Resets the TaskManager object.
     */
    public void reset() {
        lastResetGenerationForTest = Generation.current();
        synchronized (idCounterLock) {
            idCounter = 1L;
        }
        synchronized (tasksLock) {
            taskStates.clear();
            notStarted.clear();
            for (CompletableFuture<?> future : taskFutures.values()) {
                boolean own = RegionProfiler.releasing(future, RegionProfiler.CAUSE_RESET);
                boolean done = future.complete(null);
                RegionProfiler.released(future, RegionProfiler.CAUSE_RESET, own, done);
            }
            taskFutures.clear();
        }
    }

    /**
     * Adds a new task to the TaskManager object. The task is assigned the next available task ID
     * and a default name "Task-ID".
     *
     * @return the ID of the task
     */
    public Long addNextTask() {
        Long customTaskId = nextTaskId();
        synchronized (tasksLock) {
            Generation.exitIfLeftover();
            taskStates.put(customTaskId, TaskState.CREATED);
        }
        return customTaskId;
    }

    /**
     * Adds the task of a thread that the program makes. It counts as waiting for nothing until {@link
     * #starts}: the program need not start it.
     *
     * @return the ID of the task
     */
    public Long addThread() {
        Long taskId = nextTaskId();
        synchronized (tasksLock) {
            Generation.exitIfLeftover();
            taskStates.put(taskId, TaskState.CREATED);
            notStarted.add(taskId);
        }
        return taskId;
    }

    /**
     * Notes that no worker of the pool is free for the task. Called before the task is put into the queue.
     *
     * @param taskId the task
     */
    public void waitsForAWorker(Long taskId) {
        synchronized (tasksLock) {
            Generation.exitIfLeftover();
            notStarted.add(taskId);
        }
    }

    /**
     * Notes that the thread of the task is started or given to a pool, or that a worker has taken the task from
     * the queue. Called while the starting task still runs, or by the worker before it runs the task.
     *
     * @param taskId the task
     */
    public void starts(Long taskId) {
        synchronized (tasksLock) {
            Generation.exitIfLeftover();
            notStarted.remove(taskId);
        }
    }

    /**
     * Pauses the task with the specified custom ID. A new future is created and stored in the
     * {@link TaskManager#taskFutures} map. If the task is already paused, a {@link
     * TaskAlreadyPaused} exception is thrown.
     *
     * @param taskId the custom ID of the task
     * @return a future that completes when the task is resumed
     * @throws TaskAlreadyPaused if the task with the specified custom ID is already paused
     */
    public <T> CompletableFuture<T> pause(Long taskId) throws TaskAlreadyPaused {
        CompletableFuture<T> future = new CompletableFuture<>();
        synchronized (tasksLock) {
            Generation.exitIfLeftover();
            if (taskFutures.containsKey(taskId)) {
                throw new TaskAlreadyPaused();
            }
            taskStates.put(taskId, TaskState.BLOCKED);
            taskFutures.put(taskId, future);
        }
        return future;
    }

    /**
     * Resumes the task with the specified custom ID. The future associated with the task is
     * completed.
     *
     * @param taskId the custom ID of the task
     * @throws TaskNotExists if the task with the specified custom ID does not exist
     */
    public void resume(Long taskId) throws TaskNotExists {
        synchronized (tasksLock) {
            CompletableFuture<?> future = taskFutures.get(taskId);
            if (future == null) {
                // The task is not paused or has been completed.
                throw new TaskNotExists(taskId);
            }
            boolean own = RegionProfiler.releasing(future, RegionProfiler.CAUSE_DECISION);
            boolean done = future.complete(null);
            RegionProfiler.released(future, RegionProfiler.CAUSE_DECISION, own, done);
            //taskFutures.remove(taskId); nstead, we let the future be removed when the waiting thread is
            // resumed and reaches the line after future.get() in wait()
            taskStates.put(taskId, TaskState.RUNNING);
        }
    }

    /**
     * Resumes the task with the specified custom ID, delivering a value to it.
     *
     * <p>The task's future is removed and the task is marked {@link TaskState#RUNNING}, then the
     * future is completed with {@code value}. The value becomes the return of the task's pending
     * {@link #wait(Long)} call (used to deliver reactive/symbolic results). If the stored future
     * cannot be cast to the expected type, a {@link TaskNotExists} is thrown.
     *
     * @param <T> the type of the value delivered to the task
     * @param taskId the custom ID of the task
     * @param value the value to deliver to the resumed task
     * @throws TaskNotExists if the task with the specified custom ID does not exist
     */
    @SuppressWarnings("unchecked")
    public <T> void resume(Long taskId, T value) throws TaskNotExists {
        CompletableFuture<?> future;
        synchronized (tasksLock) {
            future = taskFutures.get(taskId);
            if (future == null) {
                // The task is not paused or has been completed.
                throw new TaskNotExists(taskId);
            }
            //taskFutures.remove(taskId); Instead, we let the future be removed when the waiting thread is
            // resumed and reaches the line after future.get() in wait()
            taskStates.put(taskId, TaskState.RUNNING);
        }
        try {
            CompletableFuture<T> castedFuture = (CompletableFuture<T>) future;
            boolean own = RegionProfiler.releasing(castedFuture, RegionProfiler.CAUSE_DECISION);
            boolean done = castedFuture.complete(value);
            RegionProfiler.released(castedFuture, RegionProfiler.CAUSE_DECISION, own, done);
            LOGGER.debug("Task {} is resumed with value {} on future {}", taskId, value, future);
        } catch (ClassCastException e) {
            LOGGER.error("Failed to cast future for task: {}", taskId);
            throw new TaskNotExists(taskId);
        }
    }

    /**
     * Completes the task's future exceptionally with the given exception.
     *
     * <p>Used to unblock a paused task by signalling a failure to its pending {@link #wait(Long)}
     * call (for example, blocking a task with a {@link HaltTaskException}). Does nothing if the task
     * has no pending future.
     *
     * @param taskId the custom ID of the task
     * @param e the exception to complete the task's future with
     */
    public void error(Long taskId, Exception e) {
        synchronized (tasksLock) {
            CompletableFuture<?> future = taskFutures.get(taskId);
            if (future == null) {
                return;
            }
            boolean own = RegionProfiler.releasing(future, RegionProfiler.CAUSE_DECISION);
            boolean done = future.completeExceptionally(e);
            RegionProfiler.released(future, RegionProfiler.CAUSE_DECISION, own, done);
            //taskFutures.remove(taskId); nstead, we let the future be removed when the waiting thread is
            // resumed and reaches the line after future.get() in wait()
        }
    }

    /**
     * Terminates the task with the specified custom ID. The future associated with the task is
     * completed.
     *
     * @param taskId the custom ID of the task
     */
    public void terminate(Long taskId) {
        synchronized (tasksLock) {
            Generation.exitIfLeftover();
            taskStates.put(taskId, TaskState.TERMINATED);
            CompletableFuture<?> future = taskFutures.get(taskId);
            if (future == null) {
                return;
            }
            boolean own = RegionProfiler.releasing(future, RegionProfiler.CAUSE_TERMINATE);
            boolean done = future.complete(null);
            RegionProfiler.released(future, RegionProfiler.CAUSE_TERMINATE, own, done);
            //taskFutures.remove(taskId); instead, we let the future be removed when the waiting thread is
            // resumed and reaches the line after future.get() in wait()
        }
    }

    /**
     * Whether every task that has not ended is parked, and only the scheduler can resume it. This is
     * not so while a thread pool has yet to begin a task that a worker is free for, while a thread is on its way
     * to its park, or if one was interrupted. A thread that the program has made but not started does not count,
     * nor does a task for which no worker is free: only a task that goes on could start it, or free a worker.
     *
     * <p>Looks twice. A task that was not parked yet can interrupt one that was already looked at,
     * and park before its own turn comes. After the first look all were parked, so no task of the
     * program can do that during the second. An interrupt by a thread that is no task is not seen.
     *
     * @param own the task of the calling thread, which will park next, or {@code null}
     * @return whether all tasks that have not ended are parked; {@code false} if there are none
     */
    public boolean allParked(Long own) {
        synchronized (tasksLock) {
            return lookForParked(own) && lookForParked(own);
        }
    }

    private boolean lookForParked(Long own) {
        boolean any = false;
        for (Map.Entry<Long, TaskState> task : taskStates.entrySet()) {
            if (task.getValue() == TaskState.TERMINATED || notStarted.contains(task.getKey())) {
                continue;
            }
            CompletableFuture<?> future = taskFutures.get(task.getKey());
            if (task.getValue() != TaskState.BLOCKED || future == null || future.isDone()) {
                return false;
            }
            // In this order: a thread that has seen its interrupt, and cleared it, no longer
            // waits.
            boolean isOwn = task.getKey().equals(own);
            Thread thread = isOwn ? Thread.currentThread() : parked.get(future);
            if (thread == null
                    || thread.isInterrupted()
                    || !isOwn && thread.getState() != Thread.State.WAITING) {
                return false;
            }
            any = true;
        }
        return any;
    }

    /**
     * Return the size of the task pool.
     *
     * @return the size of the task pool
     */
    public int size() {
        synchronized (tasksLock) {
            return taskStates.size();
        }
    }

    /**
     * Update the state of the task with the specified custom ID.
     *
     * @param taskId the custom ID of the task
     * @param state  the new state of the task
     */
    public void markStatus(Long taskId, TaskState state) {
        synchronized (tasksLock) {
            taskStates.put(taskId, state);
        }
    }

    /**
     * Return the state of the task with the specified custom ID.
     *
     * @param taskId the custom ID of the task
     * @return the state of the task
     */
    public TaskState getStatus(Long taskId) {
        synchronized (tasksLock) {
            return taskStates.get(taskId);
        }
    }

    /**
     * Return all the tasks with the specified state.
     *
     * @param state the state of the tasks to find
     * @return a list of tasks with the specified state
     */
    public List<Long> findTasksWithStatus(TaskState state) {
        List<Long> result = new ArrayList<>();
        synchronized (tasksLock) {
            for (Map.Entry<Long, TaskState> entry : taskStates.entrySet()) {
                if (entry.getValue() == state) {
                    result.add(entry.getKey());
                }
            }
        }
        return result;
    }

    /**
     * Return custom IDs of all the tasks.
     *
     * @return a list of custom IDs of all the tasks
     */
    public List<Long> getActiveTasks() {
        ArrayList<Long> result = new ArrayList<>();
        synchronized (tasksLock) {
            for (Map.Entry<Long, TaskState> taskStateEntry : taskStates.entrySet()) {
                if (taskStateEntry.getValue() != TaskState.TERMINATED) {
                    result.add(taskStateEntry.getKey());
                }
            }
        }
        return result;
    }

    /**
     * Return true if the task with the specified system task ID is in the task pool and with status
     * provided.
     *
     * @param taskId the custom ID of the task
     * @param state  the state of the task
     * @return true if the task exists with status
     */
    public boolean isTaskOfStatus(Long taskId, TaskState state) {
        synchronized (tasksLock) {
            if (!taskStates.containsKey(taskId)) {
                return false;
            }
            return taskStates.get(taskId) == state;
        }
    }

    /**
     * Blocks until the task with the specified custom ID is resumed, returning any delivered value.
     *
     * <p>Blocks on the task's future via {@code get()}. Returns {@code null} immediately if the task
     * has no pending future. A {@link HaltTaskException} or a re-execution {@link
     * HaltExecutionException} wrapped as the future's cause is unwrapped and rethrown; any other
     * failure is propagated as {@link ExecutionException}. Invoked by {@link JmcRuntime#wait(Long)}.
     *
     * @param <T> the type of the value delivered when the task is resumed
     * @param taskId the custom ID of the task
     * @return the value delivered when the task is resumed, or {@code null} if there is no pending
     *     future
     * @throws InterruptedException if the waiting thread is interrupted
     * @throws ExecutionException if the task's future completed exceptionally
     */
    @SuppressWarnings("unchecked")
    public <T> T wait(Long taskId) throws InterruptedException, ExecutionException {
        CompletableFuture<?> future;
        synchronized (tasksLock) {
            Generation.exitIfLeftover();
            future = taskFutures.get(taskId);
        }
        if (future == null) {
            RegionProfiler.waitWithoutFuture();
            LOGGER.debug("Task {} has no pending future to wait on", taskId);
            return null;
        }
        try {
            CompletableFuture<T> castedFuture = (CompletableFuture<T>) future;
            LOGGER.debug("Task {} is waiting on future {}", taskId, future);
            T result;
            RegionProfiler.parkBegin(castedFuture);
            parked.put(castedFuture, Thread.currentThread());
            try {
                result = castedFuture.get();
            } finally {
                parked.remove(castedFuture);
                RegionProfiler.resumed(castedFuture);
            }
            wakeHook(taskId);
            // A thread will reach this line only if the scheduler has completed it's corresponding future object.
            // Remove it only if the map still holds this same future: after a reset the id may
            // already belong to a newer task, whose future must stay.
            synchronized (tasksLock) {
                Generation.exitIfLeftover();
                taskFutures.remove(taskId, future);
            }
            LOGGER.debug("Task {} is now resumed with value {} from future {}", taskId, result, future);
            return result;
        } catch (Exception e) {
            wakeHook(taskId);
            // The future must be removed even if an exception happens; as above, only if the map
            // still holds this same future.
            synchronized (tasksLock) {
                Generation.exitIfLeftover();
                taskFutures.remove(taskId, future);
            }
            Throwable cause = e.getCause();
            if (cause instanceof HaltTaskException) {
                throw (HaltTaskException) cause;
            } else if (cause instanceof HaltExecutionException && ((HaltExecutionException) cause).isReexecutionNeeded()) {
                LOGGER.debug("The future related to task {} has been completed exceptionally" +
                        " for re-execution purpose", taskId);
                throw HaltExecutionException.reexecutionNeeded();
            } else {
                throw e;
            }
        }
    }

    /**
     * Stops every task in the pool at once.
     *
     * <p>Completes all pending task futures exceptionally with a {@link HaltExecutionException}
     * error and then clears both the futures and the state map. This is the bulk counterpart to the
     * incremental {@link #doNextStop()} / {@link #stopTask(Long)} teardown.
     */
    public void stopAll() {
        synchronized (tasksLock) {
            for (Map.Entry<Long, CompletableFuture<?>> entry : taskFutures.entrySet()) {
                entry.getValue()
                        .completeExceptionally(HaltExecutionException.error("Stopping execution"));
                // wait
            }
            taskFutures.clear();
            taskStates.clear();
        }
    }

    /**
     * Selects the next task to stop while the scheduler is unwinding an execution.
     *
     * <p>Returns the highest task ID that is neither {@link TaskState#TERMINATED} nor {@link
     * TaskState#CREATED} (i.e. a started task that can still be stopped), or {@code -1} if none
     * remain. Used by the scheduler's "stop all" mode to tear tasks down in descending ID order.
     *
     * @return the ID of the next task to stop, or {@code -1L} if there is none
     */
    public Long doNextStop() {
        synchronized (tasksLock) {
            List<Long> taskIds = new ArrayList<>(taskStates.keySet());
            taskIds.sort(Long::compareTo);
            for (int i = taskIds.size() - 1; i >= 0; i--) {
                Long taskId = taskIds.get(i);
                if (taskStates.get(taskId) != TaskState.TERMINATED &&
                        taskStates.get(taskId) != TaskState.CREATED) {
                    return taskId;
                }
            }
        }
        return -1L;
    }

    /**
     * Stops a single paused task by failing its future with a re-execution signal.
     *
     * <p>Completes the task's future exceptionally with {@link
     * HaltExecutionException#reexecutionNeeded()}, causing its pending {@link #wait(Long)} to
     * unwind. Does nothing if the task has no pending future. Invoked by the scheduler's "stop all"
     * mode (after {@link #doNextStop()} selects the task).
     *
     * @param taskId the custom ID of the task to stop
     */
    public void stopTask(Long taskId) {
        synchronized (tasksLock) {
            CompletableFuture<?> future = taskFutures.get(taskId);
            if (future != null) {
                boolean own = RegionProfiler.releasing(future, RegionProfiler.CAUSE_DECISION);
                boolean done = future.completeExceptionally(HaltExecutionException.reexecutionNeeded());
                RegionProfiler.released(future, RegionProfiler.CAUSE_DECISION, own, done);
            }
        }
    }
}
