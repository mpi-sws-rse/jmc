package org.mpi_sws.jmc.strategies.tracker;

import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link Tracker} for task lifecycle and joins: it reports as runnable every started task that has
 * not finished and is not blocked joining on another task.
 *
 * <p>It processes {@code START_EVENT} (task becomes active), {@code FINISH_EVENT} (task completes and
 * releases any joiners), and {@code JOIN_REQUEST_EVENT} (the requester blocks until the target
 * completes) — emitted by {@code JmcThread}. Its runnable set is intersected with the other trackers'
 * by the owning {@link TrackActiveTasksStrategy}.
 */
public class TrackTasks implements Tracker {
    /** Tasks that have started and not yet finished or blocked on a join. */
    private final Set<Long> activeTasks;
    /** For each target task, the set of tasks blocked joining on it. */
    private final Map<Long, Set<Long>> waitingTasks;
    /** Tasks that have finished. */
    private final Set<Long> completedTasks;
    /** Lock guarding {@link #activeTasks}, {@link #waitingTasks}, and {@link #completedTasks}. */
    private final Object tasksLock = new Object();

    /**
     * The parameter of a {@code JOIN_REQUEST_EVENT} whose join ends in Java although the other task
     * has not ended: the name of the reason.
     */
    public static final String JOIN_ENDS = "joinEnds";

    /** The tasks that wait in such a join, and the reason. Guarded by {@link #tasksLock}. */
    private final Map<Long, String> joinsThatEnd = new HashMap<>();

    /**
     * Constructs a new TrackTasks object.
     */
    public TrackTasks() {
        this.activeTasks = new HashSet<>();
        this.completedTasks = new HashSet<>();
        this.waitingTasks = new ConcurrentHashMap<>();
    }

    /**
     * Tracks task start, finish, and join events.
     *
     * <p>On {@link JmcRuntimeEvent.Type#START_EVENT} the task becomes active. On {@link
     * JmcRuntimeEvent.Type#FINISH_EVENT} the task is moved to completed and any tasks joining on it
     * are released back to active. On {@link JmcRuntimeEvent.Type#JOIN_REQUEST_EVENT}, if the target
     * task (param {@code waitingTask}) has not yet completed, the requesting task is blocked until it
     * does.
     *
     * @param event the event to process
     * @return the set of currently active tasks
     */
    @Override
    public Set<Long> updateEvent(JmcRuntimeEvent event) {
        updateEvent0(event);
        return getActiveTasks();
    }

    /** {@link #updateEvent}'s state change, shared with {@link #updateAndRetainActive}. */
    private void updateEvent0(JmcRuntimeEvent event) {
        if (event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
            synchronized (tasksLock) {
                activeTasks.add(event.getTaskId());
            }
        } else if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT) {
            Long eventTask = event.getTaskId();
            synchronized (tasksLock) {
                activeTasks.remove(eventTask);
                completedTasks.add(eventTask);
                Set<Long> waitingList = waitingTasks.get(eventTask);
                if (waitingList != null) {
                    activeTasks.addAll(waitingList);
                    joinsThatEnd.keySet().removeAll(waitingList);
                    waitingTasks.remove(eventTask);
                }
            }
        } else if (event.getType() == JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT) {
            Long requestingTask = event.getTaskId();
            Long requestedTask = event.getParam("waitingTask");

            synchronized (tasksLock) {
                // If the requested task is active or not completed, mark the requesting task as
                // waiting
                if (activeTasks.contains(requestedTask)
                        || !completedTasks.contains(requestedTask)) {
                    Set<Long> waitingList =
                            waitingTasks.computeIfAbsent(requestedTask, k -> new HashSet<>());
                    waitingList.add(requestingTask);
                    activeTasks.remove(requestingTask);
                    String ends = event.getParam(JOIN_ENDS);
                    if (ends != null) {
                        joinsThatEnd.put(requestingTask, ends);
                    }
                }
                // else nothing to do. The task to wait on is already completed and hence the
                // scheduler can continue picking the current task
            }
        }
    }

    /**
     * {@link #updateEvent}'s state change, then {@code candidates.retainAll} of the active set, without
     * the snapshot copy. Only for {@link TrackActiveTasksStrategy}, and only on an instance of exactly
     * this class (a subclass's {@code updateEvent} override must run instead), with a plain
     * {@code HashSet} it owns: the intersection runs under {@link #tasksLock}, which is safe only
     * because that set calls no outside code.
     */
    void updateAndRetainActive(JmcRuntimeEvent event, Set<Long> candidates) {
        updateEvent0(event);
        synchronized (tasksLock) {
            candidates.retainAll(activeTasks);
        }
    }

    /**
     * Returns a snapshot copy of the currently active tasks.
     *
     * @return a copy of the active task set
     */
    private Set<Long> getActiveTasks() {
        synchronized (tasksLock) {
            return new HashSet<>(activeTasks);
        }
    }

    @Override
    public String waitThatJavaHasNot() {
        synchronized (tasksLock) {
            return joinsThatEnd.isEmpty() ? null : joinsThatEnd.values().iterator().next();
        }
    }

    /** Clears all tracked task state. */
    @Override
    public void reset() {
        synchronized (tasksLock) {
            activeTasks.clear();
            waitingTasks.clear();
            completedTasks.clear();
            joinsThatEnd.clear();
        }
    }
}
