package org.mpi_sws.jmc.strategies.trust;

import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;

import java.util.ArrayList;
import java.util.List;

/**
 * Translates runtime events into the Trust algorithm's {@link Event}s.
 *
 * <p>This is the boundary between JMC's runtime and the Trust strategy. It maps each {@link
 * JmcRuntimeEvent} to zero or more trust events, applying the conventions the algorithm relies on:
 *
 * <ul>
 *   <li>task ids are shifted from the runtime's 1-indexed scheme to Trust's 0-indexed scheme
 *       (subtracting 1);
 *   <li>thread start/finish/join become {@code NOOP} events on {@link LocationStore#ThreadLocation}
 *       (tagged with attributes read back by {@link EventUtils});
 *   <li>a lock acquire is expanded into a {@code READ_EX}/{@code WRITE_EX} read-modify-write pair,
 *       and a lock release into a {@code WRITE};
 *   <li>unsupported runtime events yield an empty list.
 * </ul>
 */
public class EventFactory {
    /**
     * Creates a new event mapping the runtime event to the trust event.
     *
     * <p>Returns empty list if event not supported.
     *
     * @param runtimeEvent The runtime event.
     * @return A list of trust events (empty if not supported).
     */
    public static List<Event> fromRuntimeEvent(JmcRuntimeEvent runtimeEvent) {
        // Note: Subtract 1 from the task id since the runtime is 1-indexed
        switch (runtimeEvent.getType()) {
            case START_EVENT -> {
                // Update EventUtils::isThreadStart if anything changes here
                Event event =
                        new Event(
                                runtimeEvent.getTaskId() - 1,
                                LocationStore.ThreadLocation,
                                Event.Type.NOOP);
                event.setAttribute("thread_start", true);
                Long startedBy = runtimeEvent.getParam("startedBy");
                event.setAttribute("started_by", startedBy - 1);
                // The id the runtime gave the task in the execution that adds this start.
                Long runtimeTask = runtimeEvent.getParam("runtimeTask");
                event.setAttribute(
                        "runtime_task",
                        runtimeTask == null ? runtimeEvent.getTaskId() : runtimeTask);
                if (Boolean.FALSE.equals(runtimeEvent.getParam("starterWaits"))) {
                    // The starting task went on without waiting for this start.
                    event.setAttribute("starter_waits", false);
                }
                return List.of(event);
            }
            case WRITE_EVENT -> {
                Event event =
                        atLocation(runtimeEvent, Event.Type.WRITE);
                return List.of(event);
            }
            case READ_EVENT -> {
                Event event =
                        atLocation(runtimeEvent, Event.Type.READ);
                return List.of(event);
            }
            case FINISH_EVENT /*, HALT_EVENT*/ -> {
                // Update EventUtils::isThreadFinish if anything changes here
                Event event =
                        new Event(
                                runtimeEvent.getTaskId() - 1,
                                LocationStore.ThreadLocation,
                                Event.Type.NOOP);
                event.setAttribute("thread_finish", true);
                return List.of(event);
            }
            case JOIN_COMPLETE_EVENT -> {
                // Update EventUtils::isThreadJoin if anything changes here
                Event event =
                        new Event(
                                runtimeEvent.getTaskId() - 1,
                                LocationStore.ThreadLocation,
                                Event.Type.NOOP);
                Long joinedTask = runtimeEvent.getParam("joinedTask");
                event.setAttribute("thread_join", true);
                event.setAttribute("joined_task", joinedTask - 1);
                if (Boolean.TRUE.equals(runtimeEvent.getParam("requestedAtStart"))) {
                    // The request was reported with the start, not in a step of the task.
                    event.setAttribute("requested_at_start", true);
                }
                return List.of(event);
            }
            //            case JOIN_REQUEST_EVENT -> {
            //                // Update EventUtils::isThreadJoin if anything changes here
            //                Event event =
            //                        new Event(
            //                                runtimeEvent.getTaskId() - 1,
            //                                LocationStore.ThreadLocation,
            //                                Event.Type.NOOP);
            //                Long joinedTask = runtimeEvent.getParam("joinedTask");
            //                event.setAttribute("thread_join", true);
            //                event.setAttribute("joined_task", joinedTask - 1);
            //                return List.of(event);
            //            }
            case FAIR_BLOCKING_LOCK_ACQUIRE_EVENT -> {
                Event event1 =
                        atLocation(runtimeEvent, Event.Type.READ_EX);
                event1.setAttribute("lock_acquire", true);
                Event event2 =
                        atLocation(runtimeEvent, Event.Type.WRITE_EX);
                event2.setAttribute("lock_acquire", true);
                return List.of(event1, event2);
            }
            case LOCK_ACQUIRED_EVENT -> {
                Event event =
                        atLocation(runtimeEvent, Event.Type.NOOP);
                event.setAttribute("lock_acquired", true);
                return List.of(event);
            }
            case LOCK_RELEASE_EVENT -> {
                Event event =
                        atLocation(runtimeEvent, Event.Type.WRITE);
                event.setAttribute("lock_release", true);
                return List.of(event);
            }
            case ASSUME_EVENT -> {
                Event event = new Event(runtimeEvent.getTaskId() - 1, null, Event.Type.ASSUME);
                boolean result = runtimeEvent.getParam("result");
                event.setAttribute("result", result);
                return List.of(event);
            }
            // The trust family does not model the message-passing API. An explicit case is
            // required so that these events are not silently dropped by the empty-list fallthrough
            // below; a strategy that cannot answer them must fail loudly.
            case MP_SEND_EVENT, MP_RECV_REQUEST_EVENT, ND_EVENT, MP_CONSTRAINT_EVENT -> throw
                    JmcRefusal.recorded(
                            new JmcUnsupportedEventException(runtimeEvent.getType(), "trust"));
            case SYMBOLIC_EVENT -> {
                Event event =
                        new Event(
                                runtimeEvent.getTaskId() - 1,
                                null,
                                Event.Type.SYMBOLIC);
                JmcBooleanFormula formula =
                        runtimeEvent.getParam("booleanFormula");
                event.setAttribute("booleanFormula", formula);
                return List.of(event);
            }
        }

        return new ArrayList<>();
    }

    /**
     * Creates the events of {@code Object.wait}, {@code notify} and {@code notifyAll}, which only the
     * exploration knows: {@link #fromRuntimeEvent} has none for them.
     *
     * <p>A wait is a release of the monitor. The task takes the monitor again by an ordinary acquire,
     * and reports the end of the wait after it.
     *
     * @param runtimeEvent the runtime event
     * @return a list with the event; empty for a runtime event of another type
     */
    static List<Event> ofWaitOrNotification(JmcRuntimeEvent runtimeEvent) {
        Event event;
        switch (runtimeEvent.getType()) {
            case WAIT_EVENT -> {
                event = new Event(runtimeEvent.getTaskId() - 1, null, Event.Type.WRITE);
                event.setAttribute("lock_release", true);
                event.setAttribute(EventUtils.WAIT, true);
            }
            case WAKEUP_EVENT -> {
                event = new Event(runtimeEvent.getTaskId() - 1, null, Event.Type.NOOP);
                event.setAttribute("wait_end", true);
            }
            case NOTIFY_EVENT, NOTIFY_ALL_EVENT -> {
                event = new Event(runtimeEvent.getTaskId() - 1, null, Event.Type.NOOP);
                event.setAttribute(
                        "notify_all",
                        runtimeEvent.getType() == JmcRuntimeEvent.Type.NOTIFY_ALL_EVENT);
            }
            default -> {
                return List.of();
            }
        }
        // The same location as in the events of the lock of the monitor.
        event.setAccess(new Location(runtimeEvent.getParam("object"), JmcReentrantLock.MONITOR));
        return List.of(event);
    }

    /** An event of the task at the location of the runtime event. */
    private static Event atLocation(JmcRuntimeEvent runtimeEvent, Event.Type type) {
        Event event = new Event(runtimeEvent.getTaskId() - 1, null, type);
        event.setAccess(Location.fromRuntimeEvent(runtimeEvent));
        return event;
    }
}
