package org.mpi_sws.jmc.strategies.tracker;

import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

import java.util.Set;

/** Tracks the active tasks based on events. */
public interface Tracker {
    /**
     * Processes an event and returns the tasks this tracker currently considers runnable.
     *
     * <p>The owning {@link TrackActiveTasksStrategy} intersects the returned set with those of the
     * other trackers, so a tracker effectively blocks any task it omits.
     *
     * <p>Called with the owner's lock held. An implementation must not wait for another task, and must
     * not call code of the program (an object's {@code hashCode()}, for example): that code can report
     * events and give up control, and the scheduler would then wait for the lock for ever.
     *
     * @param event the event to process
     * @return the set of tasks this tracker considers runnable
     * @throws HaltCheckerException if the tracker detects a condition that must stop the whole check
     */
    Set<Long> updateEvent(JmcRuntimeEvent event) throws HaltCheckerException;

    /** Resets the tracker. */
    void reset();

    /**
     * Asked when no task is active. A tracker can keep a task waiting that Java would let go on; then
     * the program is in no deadlock.
     *
     * @return the name of such a wait, or {@code null} if this tracker has none
     */
    default String waitThatJavaHasNot() {
        return null;
    }

    default void updateExternalValue(SchedulingChoice<?> task) {
        // By default, trackers do not track external values, so this method does nothing. Override if needed.
    }
}
