package org.mpi_sws.jmc.strategies.tracker;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Abstract scheduling strategy that maintains the set of currently runnable ("active") tasks.
 *
 * <p>It delegates to a list of {@link Tracker}s, each watching a category of events (task lifecycle,
 * locks, wait/notify, static init, executors). On every event the runnable set is recomputed as the
 * <em>intersection</em> of all trackers' runnable sets, so any tracker can independently block a
 * task. Concrete strategies (e.g. {@link
 * org.mpi_sws.jmc.strategies.RandomSchedulingStrategy}) extend this class and only decide which of
 * the active tasks to schedule.
 */
public abstract class TrackActiveTasksStrategy implements SchedulingStrategy {

    /** Logger used to trace the computed active-task set. */
    private static final Logger LOGGER = LogManager.getLogger(TrackActiveTasksStrategy.class);

    /** Every task ID seen so far this iteration. */
    private final Set<Long> allTasks;
    /** The currently runnable subset of {@link #allTasks}. Guarded by {@link #tasksLock}. */
    private final Set<Long> activeTasks;
    /**
     * Lock guarding {@link #allTasks} and {@link #activeTasks}, and held during a whole {@link
     * #updateEvent}, the trackers' updates included.
     */
    private final Object tasksLock = new Object();

    /** The trackers consulted on every event; the active set is their intersection. */
    private final List<Tracker> trackers;

    /**
     * Constructs a new strategy with the default trackers: {@link TrackTasks}, {@link
     * TrackWaitNotify}, {@link TrackStaticInit}, and {@link TrackExecutors}.
     */
    public TrackActiveTasksStrategy() {
        this.allTasks = new HashSet<>();
        this.activeTasks = new HashSet<>();
        this.trackers = List.of(new TrackTasks(),
                new TrackWaitNotify(),
                new TrackStaticInit(),
                new TrackExecutors());
    }

    /**
     * Constructs a new strategy with a custom list of trackers.
     *
     * @param trackers the trackers whose runnable sets are intersected to form the active set
     */
    public TrackActiveTasksStrategy(List<Tracker> trackers) {
        this.allTasks = new HashSet<>();
        this.activeTasks = new HashSet<>();
        this.trackers = trackers;
    }

    /** The tasks that are not scheduled again in this iteration, whatever the trackers say. */
    private final Set<Long> waitingForEver = new HashSet<>();

    /**
     * Takes a task out of the active ones until the end of the iteration. {@link #markInactive(Long)} holds
     * only until the next event of any task.
     *
     * @param threadId the task
     */
    protected void waitForEver(Long threadId) {
        synchronized (tasksLock) {
            waitingForEver.add(threadId);
            for (Tracker tracker : trackers) {
                if (tracker instanceof TrackStaticInit initializers) {
                    initializers.waitsForEver(threadId);
                }
            }
            activeTasks.remove(threadId);
        }
    }

    /**
     * Whether each task that has not ended was taken out by {@link #waitForEver(Long)}. Then none is left that could
     * go on, whatever would end a wait in Java.
     *
     * @param mainEnded whether main has ended
     */
    protected boolean isOnlyWaitingForEver(boolean mainEnded) {
        synchronized (tasksLock) {
            for (Long task : allTasks) {
                if (!waitingForEver.contains(task) && !JmcRuntime.hasEnded(task) && !(mainEnded && task == 1L)) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>No-op at this level; subclasses may override to seed per-iteration state.
     */
    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report) {
    }

    /**
     * Recomputes the active-task set from the given event.
     *
     * <p>Adds the event's task to {@link #allTasks}, then intersects that set with the runnable set
     * returned by each {@link Tracker} for this event. The resulting intersection becomes the new
     * {@link #activeTasks}.
     *
     * <p>The whole update is one critical section. If two threads report events at the same time, a
     * set computed before the other event must not be stored after it: it would make a task active
     * again that has ended in between.
     *
     * @param event the event to process
     */
    @Override
    public void updateEvent(JmcRuntimeEvent event) {
        synchronized (tasksLock) {
            allTasks.add(event.getTaskId());
            Set<Long> localActiveTasks = new HashSet<>(this.allTasks);
            for (Tracker tracker : trackers) {
                if (tracker.getClass() == TrackTasks.class) {
                    // The same update and intersection, without TrackTasks' snapshot copy
                    // (localActiveTasks is this method's own HashSet).
                    ((TrackTasks) tracker).updateAndRetainActive(event, localActiveTasks);
                } else {
                    localActiveTasks.retainAll(tracker.updateEvent(event));
                }
            }

            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("Active tasks: {}", new HashSet<>(localActiveTasks));
            }
            localActiveTasks.removeAll(waitingForEver);

            // Refilled, not replaced: the set's internal history decides the iteration order that
            // getActiveTasks() copies, and strategies that pick by that order must see it unchanged.
            this.activeTasks.clear();
            this.activeTasks.addAll(localActiveTasks);
        }
    }

    /** Clears the task sets and resets every tracker. */
    private void clear() {
        synchronized (tasksLock) {
            activeTasks.clear();
            allTasks.clear();
            waitingForEver.clear();
        }
        for (Tracker tracker : trackers) {
            tracker.reset();
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Clears all task and tracker state for the next iteration.
     */
    @Override
    public void resetIteration(int iteration) {
        clear();
    }

    /**
     * {@inheritDoc}
     *
     * <p>Clears all task and tracker state on shutdown.
     */
    @Override
    public void teardown(JmcModelCheckerReport report) {
        clear();
    }

    /**
     * Asked when no task is active.
     *
     * @return the name of a wait that Java has not, or {@code null}: the program is in a deadlock
     */
    protected String waitThatJavaHasNot() {
        synchronized (tasksLock) {
            for (Tracker tracker : trackers) {
                String wait = tracker.waitThatJavaHasNot();
                if (wait != null) {
                    return wait;
                }
            }
            return null;
        }
    }

    /**
     * Returns whether the given thread is active.
     *
     * @param threadId the thread ID
     * @return whether the given thread is active
     */
    protected Boolean isActive(Long threadId) {
        synchronized (tasksLock) {
            return activeTasks.contains(threadId);
        }
    }

    public void updateExternalValue(SchedulingChoice<?> task) {
        for (Tracker tracker : trackers) {
            if (tracker instanceof TrackWaitNotify || tracker instanceof TrackLocks) {
                tracker.updateExternalValue(task);
            }
        }
    }

    /**
     * Returns the set of active tasks.
     *
     * @return the set of active tasks
     */
    protected Set<Long> getActiveTasks() {
        synchronized (tasksLock) {
            return new HashSet<>(activeTasks);
        }
    }

    /**
     * Marks the given thread as active.
     *
     * @param threadId the thread ID
     */
    protected void markActive(Long threadId) {
        synchronized (tasksLock) {
            activeTasks.add(threadId);
        }
    }

    /**
     * Marks the given thread as inactive.
     *
     * @param threadId the thread ID
     */
    protected void markInactive(Long threadId) {
        synchronized (tasksLock) {
            activeTasks.remove(threadId);
        }
    }
}
