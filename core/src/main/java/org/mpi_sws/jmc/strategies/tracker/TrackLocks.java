package org.mpi_sws.jmc.strategies.tracker;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.ValueTracker;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link Tracker} for lock acquire/release events: it reports as runnable every task that is not
 * currently blocked waiting for a held lock.
 *
 * <p>It processes {@code LOCK_ACQUIRE_EVENT}, {@code LOCK_ACQUIRED_EVENT}, and {@code
 * LOCK_RELEASE_EVENT} (emitted by {@code JmcReentrantLock}) to maintain, per lock, which task owns it,
 * which are waiting on it, and which want a free lock — so a task contending for a held lock is
 * omitted from the runnable set (and thus blocked by the owning {@link TrackActiveTasksStrategy}
 * intersection). {@link TrackWaitNotify} extends it to add monitor {@code wait}/{@code notify}.
 *
 * <p>A lock can be of a class of the program, with its own {@code hashCode()} and {@code equals()}.
 * The tracker calls neither: they can read shared fields, and such a read gives up control inside
 * this update. Such locks are told apart by identity (see {@link #key}).
 */
public class TrackLocks implements Tracker {

    private static final Logger LOGGER = LogManager.getLogger(TrackLocks.class);

    /**
     * For each lock, Contains a list of tasks that want the lock. Once the task acquires the lock,
     * it is removed from the set.
     */
    private final Map<Object, Set<LockRequest>> waitingTasks;

    /**
     * For each lock, the set of tasks that have requested it while it was free but have not yet been
     * confirmed as the owner (via a {@code LOCK_ACQUIRED_EVENT}).
     */
    private final Map<Object, Set<LockRequest>> wantingTasks;

    /** Maps each known task to the lock it currently holds, if any. */
    private final Map<Long, Optional<Object>> activeTasks;

    /**
     * For each held lock, the task that holds it. Unlike {@link #activeTasks}, it knows every lock of
     * a task that holds several. Read only by the owner query and at
     * a deadlock.
     */
    private final Map<Object, Long> owners;

    private final ValueTracker externalValueTracker;

    /** Constructs a new TrackLocks object. */
    public TrackLocks() {
        this.waitingTasks = new ConcurrentHashMap<>();
        this.wantingTasks = new ConcurrentHashMap<>();
        this.activeTasks = new ConcurrentHashMap<>();
        this.owners = new ConcurrentHashMap<>();
        this.externalValueTracker = new ValueTracker();
    }

    /** Whether a task has taken a lock again that it holds: the first release then frees it. */
    private boolean takenAgain;

    /**
     * An object of a lock event, compared by identity: its class can override {@code hashCode()} and
     * {@code equals()}.
     *
     * @param lock the lock
     */
    private record IdentityKey(Object lock) {
        @Override
        public int hashCode() {
            return System.identityHashCode(lock);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof IdentityKey that && that.lock == lock;
        }

        @Override
        public String toString() {
            return lock.getClass().getName() + "@" + Integer.toHexString(hashCode());
        }
    }

    /**
     * Returns the key of a lock in the maps of the trackers. An {@code Integer} is the number JMC gives
     * to a monitor and is its own key. Every other object is compared by identity, and none of its
     * methods is called.
     *
     * @param lock the object that names the lock in an event
     * @return its key
     */
    static Object key(Object lock) {
        return lock instanceof Integer ? lock : new IdentityKey(Objects.requireNonNull(lock));
    }

    /**
     * Updates based on lock acquire and release events.
     *
     * <p>For every acquire event, if the lock is already acquired, the task is made to wait.
     * Tracked in {@link TrackLocks#waitingTasks}.
     *
     * <p>If it is not yet acquired, it is put in {@link TrackLocks#wantingTasks} and retained in
     * active tasks.
     *
     * <p>For every release event, the corresponding waiting tasks are marked as active.
     *
     * @param event the event to update
     * @return the set of active tasks
     */
    @Override
    public Set<Long> updateEvent(JmcRuntimeEvent event) {

        Long taskId = event.getTaskId();
        if (taskId == null) {
            // Ignore events without a task ID
            return getActiveTasks();
        }
        activeTasks.putIfAbsent(taskId, Optional.empty());

        LockRequest lockRequest = isLockAcquire(event);

        if (lockRequest != null) {
            Object lock = event.getParam("instance");
            boolean result = tryLock(lockRequest, lock);
            if (result) {
                return getActiveTasks();
            }
        } else if (event.isLockAcquired()) {
            Object lock = event.getParam("instance");
            lockAcquired(taskId, lock);
        } else if (event.isLockRelease()) {
            Object lock = event.getParam("instance");
            unlock(taskId, lock);
        } else if (event.isLocked()) {
            Object lock = event.getParam("instance");
            boolean result = waitingTasks.containsKey(key(lock));
            storeExternalValue(taskId, result);
        } else if (event.isLockOwner()) {
            Object lock = event.getParam("instance");
            storeExternalValue(taskId, taskId.equals(owners.get(key(lock))));
        }
        return getActiveTasks();
    }

    private LockRequest isLockAcquire(JmcRuntimeEvent  event) {
        if (event.getType() == JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT) {
            return LockRequest.fairBlockingRequest(event.getTaskId());
        }

        if (event.getType() == JmcRuntimeEvent.Type.FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT) {
            return LockRequest.fairNonblockingRequest(event.getTaskId());
        }

        if (event.getType() == JmcRuntimeEvent.Type.UNFAIR_BLOCKING_LOCK_ACQUIRE_EVENT) {
            return LockRequest.unfairBlockingRequest(event.getTaskId());
        }

        if (event.getType() == JmcRuntimeEvent.Type.UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT) {
            return LockRequest.unfairNonblockingRequest(event.getTaskId());
        }

        return null;
    }

    /**
     * Handles a lock-acquire request for a task. Two cases: the request is blocking (the task may be blocked if the
     * lock is held by another task) or non-blocking (the task is not blocked and may proceed if the lock is free).
     *
     * @param lockRequest the lock request stats including the requester thread-id and type of the request
     * @param lock the lock instance being requested
     * @return {@code true} if the task may proceed (reentrant case), {@code false} otherwise
     */
    protected boolean tryLock(LockRequest lockRequest, Object lock) {
        if (lockRequest.isBlocking()) {
            return blockingTryLock(lockRequest, lock);
        } else {
            return nonblockingTryLock(lockRequest, lock);
        }
    }

    /**
     * Handles a blocking lock-acquire request for a task. Three cases: the task already holds the lock
     * (reentrant, allowed); the lock is held by another task (the task is blocked and removed from
     * active); or the lock is free (the task is recorded as wanting it and stays active).
     *
     * @param lockRequest the lock request stats including the requester thread-id and type of the request
     * @param lock the lock instance being requested
     * @return {@code true} if the task may proceed (reentrant case), {@code false} otherwise
     */
    private boolean blockingTryLock(LockRequest lockRequest, Object lock) {
        // Want the lock. Three cases.
        // 1. Current task already has the lock. Ignore.
        if (isLockOwned(lockRequest, lock)) {
            return true;
        }
        // 2. The lock is already acquired by another task. The current task is added to the
        // waiting list.
        if (waitingTasks.containsKey(key(lock))) {
            LOGGER.debug("Task {} waits for lock {}", lockRequest.getTaskId(), key(lock).hashCode());
            Set<LockRequest> lockRequests = waitingTasks.get(key(lock));
            lockRequests.add(lockRequest);
            activeTasks.remove(lockRequest.getTaskId());
        } else {
            // 3. The lock is not acquired by any task. The current task is added to the
            // wanting list.
            LOGGER.debug("Task {} wants lock {}", lockRequest.getTaskId(), key(lock).hashCode());
            wantingTasks.putIfAbsent(key(lock), new HashSet<>());
            wantingTasks.get(key(lock)).add(lockRequest);
        }
        return false;
    }

    private boolean nonblockingTryLock(LockRequest lockRequest, Object lock) {
        // Want the lock. Three cases.
        // 1. Current task already has the lock. Ignore.
        if (isLockOwned(lockRequest, lock)) {
            storeExternalValue(lockRequest.getTaskId(), true);
            return true;
        }

        // 2. The lock is already acquired by another task. The current task failed to get the lock
        // and will continue without it.
        if (waitingTasks.containsKey(key(lock))) {
            LOGGER.debug("Task {} failed to acquire lock {}", lockRequest.getTaskId(), key(lock).hashCode());
            storeExternalValue(lockRequest.getTaskId(), false);
        } else {
            // 3. The lock is not acquired by any task. The current task is added to the
            // wanting list. We avoid of granting the lock to this task immidiatley to enble
            // this task to race with any other potential competitor. However, we assume that the task will acquire the
            // lock successfully, and store this information in the value tracker. If the scheduler decides to
            // resume this task as a winner of the race, then everything is fine. Otherwise, after the competitor won
            // the race, upon removing this task from wanting list, the stored information in the value tracker
            // will be updated to a failed lock acquire.
            LOGGER.debug("Task {} wants lock {}", lockRequest.getTaskId(), key(lock).hashCode());
            wantingTasks.putIfAbsent(key(lock), new HashSet<>());
            wantingTasks.get(key(lock)).add(lockRequest);
            storeExternalValue(lockRequest.getTaskId(), true);
        }
        return false;
    }

    private void storeExternalValue(long id, Object value) {
        if (externalValueTracker.containsValue(id)) {
            LOGGER.error("Value for id {} already exists in external tracker. This should not happen.", id);
            throw new RuntimeException("Value for id " + id + " already exists");
        }

        LOGGER.debug("Storing value {} for id {}", value, id);
        externalValueTracker.setValue(id, value);
    }

    private void updateExternalValue(long id, Object value) {
        if (!externalValueTracker.containsValue(id)) {
            LOGGER.error("Value for id {} does not exist in external tracker. This should not happen.", id);
            throw new RuntimeException("Value for id " + id + " does not exist");
        }

        LOGGER.debug("Updating value {} for id {}", value, id);
        externalValueTracker.setValue(id, value);
    }

    private boolean isLockOwned(LockRequest lockRequest, Object lock) {
        Optional<Object> owner = activeTasks.get(lockRequest.getTaskId());
        if (owner.isPresent()) {
            if (owner.get() == lock) {
                LOGGER.debug("Lock already included by task {}", lockRequest.getTaskId());
                takenAgain = true;
                return true;
            }
        }
        return false;
    }

    /**
     * Records that a task has acquired a lock. The task becomes the owner; every other task that was
     * wanting the same lock is moved to the waiting set (blocked) and removed from active.
     *
     * @param taskId the task that acquired the lock
     * @param lock the lock instance that was acquired
     */
    protected void lockAcquired(Long taskId, Object lock) {
        // The lock is acquired by the current task. Remove it from the wanting list and add
        // the rest to waiting
        // list.
        activeTasks.put(taskId, Optional.of(lock));
        owners.put(key(lock), taskId);
        waitingTasks.putIfAbsent(key(lock), new HashSet<>());
        Set<LockRequest> wantingList = wantingTasks.get(key(lock));
        if (wantingList != null) {
            for (LockRequest wantingRequest : wantingList) {

                if (Objects.equals(wantingRequest.getTaskId(), taskId)) {
                    // Ignore the current task
                    continue;
                }

                // If the waiting task wants the lock upon a blocking acquire event, it must be added to the waiting tasks
                // and must be removed form the active tasks.
                if (wantingRequest.isBlocking()) {
                    waitingTasks.get(key(lock)).add(wantingRequest);
                    activeTasks.remove(wantingRequest.getTaskId());
                } else {
                    // If the waiting task wants the lock upon a non-blocking acquire event, the external value
                    // tracker must be updated properly.
                    updateExternalValue(wantingRequest.getTaskId(), false);
                }
            }
            wantingTasks.remove(key(lock));
        }
    }

    /**
     * Records that a task has released a lock. The owner is cleared and every task waiting on the
     * lock is made active again (re-contending as wanting).
     *
     * @param taskId the task releasing the lock
     * @param lock the lock instance being released
     */
    protected void unlock(Long taskId, Object lock) {
        // The lock is released. The waiting tasks are marked as active.
        LOGGER.debug("Task {} released lock {}", taskId, key(lock).hashCode());
        activeTasks.put(taskId, Optional.empty());
        owners.remove(key(lock));
        Set<LockRequest> blockedRequests = waitingTasks.get(key(lock));
        wantingTasks.put(key(lock), new HashSet<>());
        if (blockedRequests != null) {
            for (LockRequest blockedRequest : blockedRequests) {
                activeTasks.put(blockedRequest.getTaskId(), Optional.empty());
                wantingTasks.get(key(lock)).add(blockedRequest);
            }
            waitingTasks.remove(key(lock));
        }
    }

    @Override
    public void updateExternalValue(SchedulingChoice<?> task) {
        long id = task.getTaskId();
        if (externalValueTracker.containsValue(id)) {
            Object value = externalValueTracker.getValue(id);
            LOGGER.debug("Updating external value {} for task: {}", value, id);
            externalValueTracker.removeValue(id);

            PrimitiveValue val = new  PrimitiveValue(value);
            task.setValue(val);
        }
    }

    /**
     * Returns the set of tasks not currently blocked on a lock (the keys of {@link #activeTasks}).
     *
     * @return the set of active (non-lock-blocked) tasks
     */
    protected Set<Long> getActiveTasks() {
        return activeTasks.keySet();
    }

    /**
     * {@inheritDoc}
     *
     * <p>This tracker lets a task take the lock again that it has taken last, but not one that it has
     * taken before that: the task then waits for itself. A lock taken again is free after the first
     * release, so that another task can enter where Java keeps it out.
     */
    @Override
    public String waitThatJavaHasNot() {
        for (Map.Entry<Object, Set<LockRequest>> waiting : waitingTasks.entrySet()) {
            Long owner = owners.get(waiting.getKey());
            for (LockRequest request : waiting.getValue()) {
                if (owner != null && owner == request.getTaskId()) {
                    return "taking a lock or monitor again while holding it, after taking another one";
                }
            }
        }
        return takenAgain ? "a deadlock after taking a lock or monitor again while holding it" : null;
    }

    /** Whether a task holds a lock. */
    boolean holds(Long taskId, Object lock) {
        return taskId.equals(owners.get(key(lock)));
    }

    /** Clears all tracked lock state. */
    @Override
    public void reset() {
        activeTasks.clear();
        waitingTasks.clear();
        wantingTasks.clear();
        owners.clear();
        takenAgain = false;
        externalValueTracker.reset();
    }
}
