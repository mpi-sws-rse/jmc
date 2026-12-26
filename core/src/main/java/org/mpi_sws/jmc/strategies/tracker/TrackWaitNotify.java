package org.mpi_sws.jmc.strategies.tracker;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;


/**
 * Tracks Java monitor {@code wait}/{@code notify} semantics on top of {@link TrackLocks}.
 *
 * <p>Maintains, per monitor object, a set of tasks parked in {@code wait()} and a set of tasks that
 * have been notified and are eligible to re-acquire the monitor. A waiting task is blocked (and its
 * lock released); {@code notify}/{@code notifyAll} move waiters back toward active. The runnable set
 * it reports is intersected with the lock tracker's runnable set.
 */
public class TrackWaitNotify extends TrackLocks {

    /** Logger used to trace the runnable set after wait/notify processing. */
    private static final Logger LOGGER = LogManager.getLogger(TrackWaitNotify.class);

    /** Tasks considered runnable by this tracker (not parked in a wait set). */
    private final Set<Long> activeTasks;
    /** The tasks that wait on a monitor which they did not hold. */
    private final Set<Long> waitsWithoutMonitor = new HashSet<>();

    /** The tasks that wait on a thread object. */
    private final Set<Long> waitsOnThread = new HashSet<>();
    /** All tasks this tracker has observed at least one event from. */
    private final Set<Long> trackedTasks;
    /** For each monitor object (by {@link TrackLocks#key(Object)}), the tasks currently parked in {@code wait()}. */
    private final HashMap<Object, Set<Long>> waitingTasks;
    /**
     * For each monitor object (by {@link TrackLocks#key(Object)}), the tasks of its wait set
     * that a notification may still wake: they may go on to request the monitor again.
     */
    private final HashMap<Object, Set<Long>> availableTasks;
    /**
     * For each monitor object, the wake-ups that its notifications still owe, one entry per
     * notification in the order in which they were made: 1 for a {@code notify}, the number of
     * tasks in the wait set for a {@code notifyAll}, less the wake-ups already taken from it.
     *
     * <p>A notification can only wake a task that was in the wait set when it was made, so a
     * task may take a wake-up only from the notifications made after it began to wait. Which of
     * those tasks wake up is decided by the order in which they are scheduled.
     */
    private final HashMap<Object, List<Integer>> owedWakeups;
    /**
     * For each monitor object and each task in its wait set (parked or available), the number
     * of notifications recorded in {@link #owedWakeups} when the task began to wait: the index
     * there of the first notification that can wake it.
     */
    private final HashMap<Object, Map<Long, Integer>> waitsSince;

    /** Constructs a new wait/notify tracker with empty state. */
    public TrackWaitNotify() {
        this.activeTasks = new HashSet<>();
        this.trackedTasks = new HashSet<>();
        this.waitingTasks = new HashMap<>();
        this.availableTasks = new HashMap<>();
        this.owedWakeups = new HashMap<>();
        this.waitsSince = new HashMap<>();
    }

    /**
     * Returns the earliest notification on the object that still owes a wake-up and can wake
     * the task.
     *
     * @param objectId the monitor object's key
     * @param taskId a task in the object's wait set
     * @return the index of that notification in {@link #owedWakeups}, or -1 if there is none
     */
    private int wakeupFor(Object objectId, Long taskId) {
        List<Integer> owed = this.owedWakeups.get(objectId);
        Map<Long, Integer> since = this.waitsSince.get(objectId);
        if (owed == null || since == null || !since.containsKey(taskId)) {
            return -1;
        }
        for (int i = since.get(taskId); i < owed.size(); i++) {
            if (owed.get(i) > 0) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Records a notification on the object that owes the given number of wake-ups and makes
     * the tasks of its wait set available. A notification that finds nobody in the wait set,
     * parked or available, is lost.
     *
     * @param objectId the monitor object's key
     * @param all whether every task of the wait set is to wake up, or one of them
     */
    private void notified(Object objectId, boolean all) {
        Set<Long> waitingList = this.waitingTasks.computeIfAbsent(objectId, k -> new HashSet<>());
        Set<Long> availableList =
                this.availableTasks.computeIfAbsent(objectId, k -> new HashSet<>());
        availableList.addAll(waitingList);
        this.activeTasks.addAll(waitingList);
        waitingList.clear();
        if (!availableList.isEmpty()) {
            this.owedWakeups
                    .computeIfAbsent(objectId, k -> new ArrayList<>())
                    .add(all ? availableList.size() : 1);
        }
    }

    /**
     * Tracks wait/notify events on top of lock tracking.
     *
     * <p>After delegating to {@link TrackLocks#updateEvent(JmcRuntimeEvent)}: {@code WAIT_EVENT}
     * parks the task on the object's wait set and releases its lock; {@code NOTIFY_EVENT} moves the
     * object's waiters to the available set and back to active, and owes one wake-up to the tasks
     * then in the wait set; {@code NOTIFY_ALL_EVENT} does the same and owes a wake-up to each of
     * them; {@code WAKEUP_EVENT} of an available task takes one wake-up of a notification made
     * after the task began to wait (it is an error if there is none), and the available tasks
     * that no notification can wake any more wait again. The result is intersected with the lock
     * tracker's active set.
     *
     * @param event the event to process
     * @return the set of tasks runnable according to both this tracker and the lock tracker
     */
    @Override
    public Set<Long> updateEvent(JmcRuntimeEvent event) {
        super.updateEvent(event);
        if (!this.trackedTasks.contains(event.getTaskId())) {
            this.activeTasks.add(event.getTaskId());
        }
        this.trackedTasks.add(event.getTaskId());
        switch (event.getType()) {
            case WAIT_EVENT -> {
                // Java throws an exception if the task does not hold the monitor. Here it waits.
                Object object = event.getParam("object");
                if (!holds(event.getTaskId(), object)) {
                    this.waitsWithoutMonitor.add(event.getTaskId());
                }
                // Java notifies all waiters of a thread object when that thread ends; JMC does not.
                if (Boolean.TRUE.equals(event.getParam("onThread"))) {
                    this.waitsOnThread.add(event.getTaskId());
                }
                Object objectId = key(object);
                Set<Long> waitingList =
                        this.waitingTasks.computeIfAbsent(objectId, k -> new HashSet<>());
                waitingList.add(event.getTaskId());
                this.waitingTasks.put(objectId, waitingList);
                List<Integer> owed = this.owedWakeups.get(objectId);
                this.waitsSince
                        .computeIfAbsent(objectId, k -> new HashMap<>())
                        .put(event.getTaskId(), owed == null ? 0 : owed.size());
                this.activeTasks.remove(event.getTaskId());
                this.unlock(event.getTaskId(), object);
            }
            case WAKEUP_EVENT -> {
                Object objectId = key(event.getParam("object"));
                Set<Long> waitingList =
                        this.waitingTasks.computeIfAbsent(objectId, k -> new HashSet<>());
                Set<Long> availableList =
                        this.availableTasks.computeIfAbsent(objectId, k -> new HashSet<>());
                Long taskId = event.getTaskId();
                if (!availableList.remove(taskId)) {
                    throw HaltCheckerException.error("No available tasks to wake up");
                }
                // The task takes the earliest wake-up it can: later ones stay for the tasks
                // that began to wait later and can take no other.
                int from = wakeupFor(objectId, taskId);
                if (from < 0) {
                    // Cannot happen: a task is available only while a notification can wake
                    // it. Kept as a check of that invariant.
                    availableList.add(taskId);
                    throw HaltCheckerException.error("No available tasks to wake up");
                }
                List<Integer> owed = this.owedWakeups.get(objectId);
                owed.set(from, owed.get(from) - 1);
                Map<Long, Integer> since = this.waitsSince.get(objectId);
                since.remove(taskId);
                this.waitsWithoutMonitor.remove(taskId);
                this.waitsOnThread.remove(taskId);
                // The available tasks that no notification can wake any more wait again.
                Set<Long> again = new HashSet<>();
                for (Long other : availableList) {
                    if (wakeupFor(objectId, other) < 0) {
                        again.add(other);
                    }
                }
                availableList.removeAll(again);
                waitingList.addAll(again);
                this.activeTasks.removeAll(again);
                if (since.isEmpty()) {
                    // Nobody is left whom the notifications made so far could wake.
                    this.owedWakeups.remove(objectId);
                    this.waitsSince.remove(objectId);
                }
            }
            case NOTIFY_EVENT -> notified(key(event.getParam("object")), false);
            case NOTIFY_ALL_EVENT -> notified(key(event.getParam("object")), true);
        }
        Set<Long> result = new HashSet<>(this.activeTasks);
        result.retainAll(super.getActiveTasks());
        LOGGER.debug("Active tasks after wait/notify: {}", result);
        return result;
    }

    @Override
    public String waitThatJavaHasNot() {
        // First the locks: a monitor that is freed too early makes a wait look like one without it.
        String forLock = super.waitThatJavaHasNot();
        if (forLock != null) {
            return forLock;
        }
        if (!this.waitsWithoutMonitor.isEmpty()) {
            return "java.lang.Object.wait() without holding the monitor";
        }
        return this.waitsOnThread.isEmpty()
                ? null
                : "java.lang.Object.wait() on a thread, which the end of that thread notifies";
    }

    /** Clears all wait/notify state and the underlying lock state. */
    @Override
    public void reset() {
        super.reset();
        this.activeTasks.clear();
        this.trackedTasks.clear();
        this.waitingTasks.clear();
        this.availableTasks.clear();
        this.owedWakeups.clear();
        this.waitsSince.clear();
        this.waitsWithoutMonitor.clear();
        this.waitsOnThread.clear();
    }
}
