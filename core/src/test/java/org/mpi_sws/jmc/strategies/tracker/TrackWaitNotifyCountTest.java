package org.mpi_sws.jmc.strategies.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent.Type;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which waiting tasks a notification of a monitor lets wake up: a {@code notify} exactly one of
 * the tasks that are in the wait set of the monitor when it is made, a {@code notifyAll} all of
 * them. A notification has no effect on a task that begins to wait later, nor on the waiters of
 * another monitor. The rows give the tracker the events of one or two monitors in the order in
 * which the runtime raises them and check the set of runnable tasks it returns.
 *
 * <p>Tasks 1 to 4 wait, task 9 notifies. The tracker does not choose the task that a {@code
 * notify} wakes: a waiting task is a candidate, and runnable, as long as some choice for the
 * notifications made since it began to wait wakes it, given the tasks that have woken up already.
 */
class TrackWaitNotifyCountTest {

    /** The task that notifies; it never waits. */
    private static final long NOTIFIER = 9L;
    /** The message of the error raised by the wake-up of a task that is not a candidate. */
    private static final String NOT_A_CANDIDATE = "No available tasks to wake up";

    /** The monitor of all events whose helper names no other. */
    private final Object monitor = new Object();
    /** The second monitor of the rows with two monitors. */
    private final Object otherMonitor = new Object();
    /** The tracker under test. */
    private final TrackWaitNotify tracker = new TrackWaitNotify();

    // ------------------------------------------------------------------ events

    /** Raises a lock event of the task on the given monitor; returns the runnable tasks. */
    private Set<Long> lockEvent(Object on, Type type, long task) {
        return tracker.updateEvent(
                new JmcRuntimeEvent.Builder()
                        .type(type)
                        .taskId(task)
                        .param("instance", on)
                        .build());
    }

    /** Raises a wait, wake-up or notification event of the task on the given monitor. */
    private Set<Long> monitorEvent(Object on, Type type, long task) {
        return tracker.updateEvent(
                new JmcRuntimeEvent.Builder()
                        .type(type)
                        .taskId(task)
                        .param("object", on)
                        .build());
    }

    /** {@link #monitorEvent(Object, Type, long)} on {@link #monitor}. */
    private Set<Long> monitorEvent(Type type, long task) {
        return monitorEvent(monitor, type, task);
    }

    /** Raises the start events of the tasks. */
    private void start(long... tasks) {
        for (long task : tasks) {
            tracker.updateEvent(
                    new JmcRuntimeEvent.Builder()
                            .type(Type.START_EVENT)
                            .taskId(task)
                            .param("startedBy", 1L)
                            .build());
        }
    }

    /** The task asks for the monitor. */
    private Set<Long> request(long task) {
        return lockEvent(monitor, Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT, task);
    }

    /** The task, which has asked for the monitor, gets it. */
    private Set<Long> acquired(long task) {
        return lockEvent(monitor, Type.LOCK_ACQUIRED_EVENT, task);
    }

    /** The task asks for the given monitor, which is free, and gets it. */
    private void acquire(Object on, long task) {
        lockEvent(on, Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT, task);
        lockEvent(on, Type.LOCK_ACQUIRED_EVENT, task);
    }

    /** {@link #acquire(Object, long)} on {@link #monitor}. */
    private void acquire(long task) {
        acquire(monitor, task);
    }

    /** The task leaves the given monitor. */
    private Set<Long> release(Object on, long task) {
        return lockEvent(on, Type.LOCK_RELEASE_EVENT, task);
    }

    /** {@link #release(Object, long)} on {@link #monitor}. */
    private Set<Long> release(long task) {
        return release(monitor, task);
    }

    /** The task enters the given monitor and waits, which releases the monitor. */
    private Set<Long> enterAndWait(Object on, long task) {
        acquire(on, task);
        return monitorEvent(on, Type.WAIT_EVENT, task);
    }

    /** {@link #enterAndWait(Object, long)} on {@link #monitor}. */
    private Set<Long> enterAndWait(long task) {
        return enterAndWait(monitor, task);
    }

    /** The notifier enters the given monitor, raises the notifications in order and leaves. */
    private Set<Long> notifierRaisesOn(Object on, Type... notifications) {
        acquire(on, NOTIFIER);
        for (Type notification : notifications) {
            monitorEvent(on, notification, NOTIFIER);
        }
        return release(on, NOTIFIER);
    }

    /** {@link #notifierRaisesOn(Object, Type...)} on {@link #monitor}. */
    private Set<Long> notifierRaises(Type... notifications) {
        return notifierRaisesOn(monitor, notifications);
    }

    /** The task takes the given monitor back, wakes up and leaves the monitor. */
    private Set<Long> wakeUpAndLeave(Object on, long task) {
        acquire(on, task);
        monitorEvent(on, Type.WAKEUP_EVENT, task);
        return release(on, task);
    }

    /** {@link #wakeUpAndLeave(Object, long)} on {@link #monitor}. */
    private Set<Long> wakeUpAndLeave(long task) {
        return wakeUpAndLeave(monitor, task);
    }

    /** The task takes the monitor back, wakes up and waits again without leaving in between. */
    private Set<Long> wakeUpAndWaitAgain(long task) {
        acquire(task);
        monitorEvent(Type.WAKEUP_EVENT, task);
        return monitorEvent(Type.WAIT_EVENT, task);
    }

    /** The wake-up of a task that holds the monitor and is not a candidate is an error. */
    private void assertWakeUpIsAnError(long task) {
        acquire(task);
        HaltCheckerException error =
                assertThrows(
                        HaltCheckerException.class,
                        () -> monitorEvent(Type.WAKEUP_EVENT, task),
                        "wake-up of task " + task);
        assertEquals(NOT_A_CANDIDATE, error.getMessage());
    }

    // ------------------------------------------------------------------ helpers

    /** The notifier and the given tasks. */
    private static Set<Long> notifierAnd(Long... tasks) {
        Set<Long> set = new HashSet<>(List.of(tasks));
        set.add(NOTIFIER);
        return set;
    }

    /** All orders of the tasks. */
    private static List<List<Long>> orders(List<Long> tasks) {
        if (tasks.isEmpty()) {
            return List.of(List.of());
        }
        List<List<Long>> result = new ArrayList<>();
        for (Long first : tasks) {
            List<Long> rest = new ArrayList<>(tasks);
            rest.remove(first);
            for (List<Long> tail : orders(rest)) {
                List<Long> order = new ArrayList<>();
                order.add(first);
                order.addAll(tail);
                result.add(order);
            }
        }
        return result;
    }

    /** Starts the tasks and the notifier on a cleared tracker; then each task waits. */
    private void allWait(List<Long> tasks) {
        tracker.reset();
        start(NOTIFIER);
        for (Long task : tasks) {
            start(task);
        }
        Set<Long> runnable = Set.of();
        for (Long task : tasks) {
            runnable = enterAndWait(task);
        }
        assertEquals(notifierAnd(), runnable, "all of " + tasks + " wait");
    }

    /** The notifications let all the tasks wake up, whatever the order of the wake-ups. */
    private void assertAllWakeUp(List<Long> tasks, Type... notifications) {
        Set<Long> all = notifierAnd(tasks.toArray(new Long[0]));
        for (List<Long> order : orders(tasks)) {
            allWait(tasks);
            assertEquals(all, notifierRaises(notifications), order + ": after the notifications");
            for (Long task : order) {
                assertEquals(all, wakeUpAndLeave(task), order + ": after the wake-up of " + task);
            }
        }
    }

    // ------------------------------------------------------------------ notifyAll

    /** A notifyAll wakes a single waiter. */
    @Test
    void notifyAll_oneWaiterWakesUp() {
        assertAllWakeUp(List.of(1L), Type.NOTIFY_ALL_EVENT);
    }

    /** A notifyAll wakes both waiters, whichever wakes up first. */
    @Test
    void notifyAll_twoWaitersWakeUpInEveryOrder() {
        assertAllWakeUp(List.of(1L, 2L), Type.NOTIFY_ALL_EVENT);
    }

    /** A notifyAll wakes all three waiters, in each of the six orders. */
    @Test
    void notifyAll_threeWaitersWakeUpInEveryOrder() {
        assertAllWakeUp(List.of(1L, 2L, 3L), Type.NOTIFY_ALL_EVENT);
    }

    /** All waiters ask for the monitor while the notifier holds it, then take it in turn. */
    @Test
    void notifyAll_waitersThatContendForTheMonitorWakeUpInEveryOrder() {
        List<Long> tasks = List.of(1L, 2L, 3L);
        Set<Long> all = notifierAnd(1L, 2L, 3L);
        for (List<Long> order : orders(tasks)) {
            allWait(tasks);
            acquire(NOTIFIER);
            assertEquals(all, monitorEvent(Type.NOTIFY_ALL_EVENT, NOTIFIER), "all are notified");
            for (Long task : tasks) {
                request(task);
            }
            assertEquals(all, release(NOTIFIER), order + ": the monitor is free");
            Set<Long> notBlocked = notifierAnd();
            for (Long task : order) {
                notBlocked.add(task);
                acquired(task);
                assertEquals(
                        notBlocked,
                        monitorEvent(Type.WAKEUP_EVENT, task),
                        order + ": the others are blocked while task " + task + " is inside");
                assertEquals(all, release(task), order + ": task " + task + " has left");
            }
        }
    }

    /** A notifyAll after a notify still wakes every waiter that is left. */
    @Test
    void notifyThenNotifyAll_bothWaitersWakeUp() {
        assertAllWakeUp(List.of(1L, 2L), Type.NOTIFY_EVENT, Type.NOTIFY_ALL_EVENT);
    }

    // ------------------------------------------------------------------ notify

    /** Two notifies wake both waiters, whichever wakes up first. */
    @Test
    void twoNotifies_twoWaitersWakeUpInEveryOrder() {
        assertAllWakeUp(List.of(1L, 2L), Type.NOTIFY_EVENT, Type.NOTIFY_EVENT);
    }

    /** Two notifies wake any two of three waiters; the third needs a notify of its own. */
    @Test
    void twoNotifies_exactlyTwoOfThreeWaitersWakeUp() {
        List<Long> tasks = List.of(1L, 2L, 3L);
        Set<Long> all = notifierAnd(1L, 2L, 3L);
        for (List<Long> order : orders(tasks)) {
            Long first = order.get(0);
            Long second = order.get(1);
            Long third = order.get(2);
            allWait(tasks);
            assertEquals(
                    all,
                    notifierRaises(Type.NOTIFY_EVENT, Type.NOTIFY_EVENT),
                    order + ": each waiter is a candidate");
            assertEquals(all, wakeUpAndLeave(first), order + ": one wake-up is left");
            assertEquals(
                    notifierAnd(first, second),
                    wakeUpAndLeave(second),
                    order + ": the third task waits again");
            assertEquals(all, notifierRaises(Type.NOTIFY_EVENT), order + ": a third notify");
            assertEquals(all, wakeUpAndLeave(third), order + ": the third task wakes up");
        }
    }

    /** One notify wakes either of two waiters; the other needs a notify of its own. */
    @Test
    void oneNotify_oneOfTwoWaitersWakesUpAndTheOtherNeedsAnotherNotify() {
        List<Long> tasks = List.of(1L, 2L);
        Set<Long> all = notifierAnd(1L, 2L);
        for (List<Long> order : orders(tasks)) {
            Long first = order.get(0);
            Long second = order.get(1);
            allWait(tasks);
            assertEquals(all, notifierRaises(Type.NOTIFY_EVENT), order + ": both are candidates");
            assertEquals(
                    notifierAnd(first),
                    wakeUpAndLeave(first),
                    order + ": the other task waits again");
            assertEquals(all, notifierRaises(Type.NOTIFY_EVENT), order + ": a second notify");
            assertEquals(all, wakeUpAndLeave(second), order + ": the other task wakes up");
        }
    }

    // ------------------------------------------------------------------ no waiter, late waiter

    /** Tasks 1 and 2 wait after the notification; one notify then wakes exactly one of them. */
    private void assertNotificationWithoutWaiterHasNoEffect(Type notification) {
        start(1L, 2L, NOTIFIER);
        assertEquals(notifierAnd(1L, 2L), notifierRaises(notification), "nobody waits");
        assertEquals(notifierAnd(2L), enterAndWait(1L), "task 1 waits");
        assertEquals(notifierAnd(), enterAndWait(2L), "task 2 waits");
        assertEquals(notifierAnd(1L, 2L), notifierRaises(Type.NOTIFY_EVENT), "one notify");
        assertEquals(notifierAnd(1L), wakeUpAndLeave(1L), "task 2 waits again");
    }

    /** A notify that finds nobody waiting is lost: it wakes no later waiter. */
    @Test
    void notifyWithoutWaiter_hasNoEffect() {
        assertNotificationWithoutWaiterHasNoEffect(Type.NOTIFY_EVENT);
    }

    /** A notifyAll that finds nobody waiting is lost: it wakes no later waiter. */
    @Test
    void notifyAllWithoutWaiter_hasNoEffect() {
        assertNotificationWithoutWaiterHasNoEffect(Type.NOTIFY_ALL_EVENT);
    }

    /** Task 2 waits after the notification of task 1: it needs a notification of its own. */
    private void assertLateWaiterIsNotWoken(Type notification) {
        start(1L, 2L, NOTIFIER);
        assertEquals(notifierAnd(2L), enterAndWait(1L), "task 1 waits");
        assertEquals(notifierAnd(1L, 2L), notifierRaises(notification), "task 1 is notified");
        assertEquals(notifierAnd(1L), enterAndWait(2L), "task 2 waits, task 1 is a candidate");
        assertEquals(notifierAnd(1L), wakeUpAndLeave(1L), "task 2 still waits");
        assertEquals(notifierAnd(1L, 2L), notifierRaises(Type.NOTIFY_EVENT), "task 2 is notified");
        assertEquals(notifierAnd(1L, 2L), wakeUpAndLeave(2L), "task 2 wakes up");
    }

    /** A task that begins to wait after a notify is not woken by it. */
    @Test
    void waiterAfterNotify_isNotWokenByIt() {
        assertLateWaiterIsNotWoken(Type.NOTIFY_EVENT);
    }

    /** A task that begins to wait after a notifyAll is not woken by it. */
    @Test
    void waiterAfterNotifyAll_isNotWokenByIt() {
        assertLateWaiterIsNotWoken(Type.NOTIFY_ALL_EVENT);
    }

    /** Two notifies for a single waiter: the second one is not kept for later waiters. */
    @Test
    void surplusNotify_isNotKeptForLaterWaiters() {
        start(1L, 2L, 3L, NOTIFIER);
        enterAndWait(1L);
        notifierRaises(Type.NOTIFY_EVENT, Type.NOTIFY_EVENT);
        assertEquals(notifierAnd(1L, 2L, 3L), wakeUpAndLeave(1L), "task 1 wakes up");
        enterAndWait(2L);
        assertEquals(notifierAnd(1L), enterAndWait(3L), "tasks 2 and 3 wait");
        assertEquals(notifierAnd(1L, 2L, 3L), notifierRaises(Type.NOTIFY_EVENT), "one notify");
        assertEquals(notifierAnd(1L, 2L), wakeUpAndLeave(2L), "task 3 waits again");
    }

    /** After a reset, a notify wakes one waiter, whatever was still owed before the reset. */
    @Test
    void reset_forgetsOutstandingWakeUps() {
        allWait(List.of(1L, 2L));
        notifierRaises(Type.NOTIFY_ALL_EVENT);
        allWait(List.of(1L, 2L));
        assertEquals(notifierAnd(1L, 2L), notifierRaises(Type.NOTIFY_EVENT), "one notify");
        assertEquals(notifierAnd(1L), wakeUpAndLeave(1L), "task 2 waits again");
    }

    // ---------------------------------------------------- waiters between notifications

    /**
     * The early tasks wait and the first notifications are made, which must be enough to wake all
     * of them; then the late tasks wait and one notify is made. All are candidates.
     */
    private void notifyEarlyThenLate(List<Long> early, List<Long> late, Type... first) {
        allWait(early);
        assertEquals(
                notifierAnd(early.toArray(new Long[0])),
                notifierRaises(first),
                early + " are notified");
        Set<Long> all = notifierAnd(early.toArray(new Long[0]));
        for (Long task : late) {
            start(task);
            enterAndWait(task);
        }
        all.addAll(late);
        assertEquals(all, notifierRaises(Type.NOTIFY_EVENT), "one notify after " + late + " wait");
    }

    /**
     * After {@link #notifyEarlyThenLate}, whatever the order of the wake-ups: all early tasks and
     * exactly one of the late ones wake up, and the other late ones wait for another notification.
     */
    private void assertEarlyAndOneLateWakeUp(List<Long> early, List<Long> late, Type... first) {
        for (Long chosen : late) {
            Set<Long> woken = notifierAnd(chosen);
            woken.addAll(early);
            Set<Long> all = new HashSet<>(woken);
            all.addAll(late);
            List<Long> tasks = new ArrayList<>(early);
            tasks.add(chosen);
            for (List<Long> order : orders(tasks)) {
                notifyEarlyThenLate(early, late, first);
                Set<Long> expected = all;
                for (Long task : order) {
                    if (task.equals(chosen)) {
                        expected = woken;
                    }
                    assertEquals(
                            expected,
                            wakeUpAndLeave(task),
                            order + ": after the wake-up of " + task);
                }
                assertEquals(all, notifierRaises(Type.NOTIFY_ALL_EVENT), order + ": notifyAll");
                for (Long task : late) {
                    if (!task.equals(chosen)) {
                        assertEquals(all, wakeUpAndLeave(task), order + ": at last " + task);
                    }
                }
            }
        }
    }

    /** The first notify can only wake task 1, so the second wakes one of the tasks 2 and 3. */
    @Test
    void notify_twoLateWaiters_notify_theEarlyAndOneLateWaiterWakeUp() {
        assertEarlyAndOneLateWakeUp(List.of(1L), List.of(2L, 3L), Type.NOTIFY_EVENT);
    }

    /** The notifyAll wakes task 1 only, so the notify wakes one of the tasks 2 and 3. */
    @Test
    void notifyAll_twoLateWaiters_notify_theEarlyAndOneLateWaiterWakeUp() {
        assertEarlyAndOneLateWakeUp(List.of(1L), List.of(2L, 3L), Type.NOTIFY_ALL_EVENT);
    }

    /** Task 1 is chosen by the first notify; the second finds nobody and is lost. */
    @Test
    void surplusNotifyBeforeTheWakeUp_isNotKeptForLateWaiters() {
        assertEarlyAndOneLateWakeUp(
                List.of(1L), List.of(2L, 3L), Type.NOTIFY_EVENT, Type.NOTIFY_EVENT);
    }

    /** The notifyAll wakes tasks 1 and 2, so the notify wakes one of the tasks 3 and 4. */
    @Test
    void notifyAllOfTwo_twoLateWaiters_notify_bothEarlyAndOneLateWaiterWakeUp() {
        assertEarlyAndOneLateWakeUp(List.of(1L, 2L), List.of(3L, 4L), Type.NOTIFY_ALL_EVENT);
    }

    /** Once task 2 has woken up, no notification is left that could wake task 3. */
    @Test
    void wakeUpOfASecondLateWaiter_isAnError() {
        for (Type first : List.of(Type.NOTIFY_EVENT, Type.NOTIFY_ALL_EVENT)) {
            notifyEarlyThenLate(List.of(1L), List.of(2L, 3L), first);
            wakeUpAndLeave(2L);
            assertWakeUpIsAnError(3L);
        }
    }

    /**
     * Tasks 1 and 2 wait, a notify, tasks 3 and 4 wait, a notify: one of the tasks 1 and 2 wakes
     * up, and one more task. All four are candidates.
     */
    private void twoWaitersBeforeEachOfTwoNotifies() {
        allWait(List.of(1L, 2L));
        assertEquals(notifierAnd(1L, 2L), notifierRaises(Type.NOTIFY_EVENT), "first notify");
        start(3L, 4L);
        enterAndWait(3L);
        assertEquals(notifierAnd(1L, 2L), enterAndWait(4L), "tasks 3 and 4 wait");
        assertEquals(
                notifierAnd(1L, 2L, 3L, 4L), notifierRaises(Type.NOTIFY_EVENT), "second notify");
    }

    /** A late task took the second notify: the first is left, for one of the early tasks. */
    @Test
    void twoWaitersBeforeEachNotify_lateWaiterFirst_thenOneEarlyWaiterWakesUp() {
        for (Long late : List.of(3L, 4L)) {
            for (Long early : List.of(1L, 2L)) {
                String order = late + ", " + early;
                twoWaitersBeforeEachOfTwoNotifies();
                assertEquals(
                        notifierAnd(1L, 2L, late),
                        wakeUpAndLeave(late),
                        order + ": the other late task waits again");
                assertEquals(
                        notifierAnd(late, early),
                        wakeUpAndLeave(early),
                        order + ": the other early task waits again");
            }
        }
    }

    /** An early task took the first notify: the second can wake each of the other three. */
    @Test
    void twoWaitersBeforeEachNotify_earlyWaiterFirst_thenAnyOtherWaiterWakesUp() {
        for (Long early : List.of(1L, 2L)) {
            for (Long second : List.of(1L, 2L, 3L, 4L)) {
                if (second.equals(early)) {
                    continue;
                }
                String order = early + ", " + second;
                twoWaitersBeforeEachOfTwoNotifies();
                assertEquals(
                        notifierAnd(1L, 2L, 3L, 4L),
                        wakeUpAndLeave(early),
                        order + ": the others are candidates");
                assertEquals(
                        notifierAnd(early, second),
                        wakeUpAndLeave(second),
                        order + ": the other two wait again");
            }
        }
    }

    // ------------------------------------------------------------------ waiting again

    /**
     * Both waiters ask for the monitor while the notifier holds it; one takes it and the only
     * wake-up. The other waits again with its request pending. A later notify makes it runnable
     * once the monitor is free, and it takes the monitor without a second request.
     */
    @Test
    void taskSentBackToWaitWithAPendingLockRequest_isWokenByALaterNotify() {
        List<Long> tasks = List.of(1L, 2L);
        Set<Long> all = notifierAnd(1L, 2L);
        for (List<Long> order : orders(tasks)) {
            Long first = order.get(0);
            Long second = order.get(1);
            allWait(tasks);
            acquire(NOTIFIER);
            assertEquals(all, monitorEvent(Type.NOTIFY_EVENT, NOTIFIER), order + ": a notify");
            request(first);
            assertEquals(notifierAnd(), request(second), order + ": the monitor is taken");
            assertEquals(all, release(NOTIFIER), order + ": the monitor is free");
            acquired(first);
            assertEquals(
                    notifierAnd(first),
                    monitorEvent(Type.WAKEUP_EVENT, first),
                    order + ": the first task wakes up");
            assertEquals(notifierAnd(first), release(first), order + ": the second waits again");
            acquire(NOTIFIER);
            assertEquals(
                    notifierAnd(first),
                    monitorEvent(Type.NOTIFY_EVENT, NOTIFIER),
                    order + ": the second task is notified, the monitor is taken");
            assertEquals(all, release(NOTIFIER), order + ": the second task can go on");
            acquired(second);
            assertEquals(
                    all,
                    monitorEvent(Type.WAKEUP_EVENT, second),
                    order + ": the second task wakes up");
            assertEquals(all, release(second), order + ": the second task has left");
        }
    }

    /** The notify is used up by the first wait of task 1; its second wait competes afresh. */
    @Test
    void taskThatWaitsAgainAfterANotify_needsAnotherNotify() {
        for (Long second : List.of(1L, 2L)) {
            allWait(List.of(1L, 2L));
            notifierRaises(Type.NOTIFY_EVENT);
            assertEquals(notifierAnd(), wakeUpAndWaitAgain(1L), "both tasks wait");
            assertEquals(notifierAnd(1L, 2L), notifierRaises(Type.NOTIFY_EVENT), "a notify");
            assertEquals(
                    notifierAnd(second), wakeUpAndLeave(second), "only task " + second + " wakes");
        }
    }

    /** A notifyAll wakes a task once: when the task waits again, it needs a new notification. */
    @Test
    void taskThatWaitsAgainAfterNotifyAll_isNotWokenByIt() {
        allWait(List.of(1L, 2L));
        notifierRaises(Type.NOTIFY_ALL_EVENT);
        assertEquals(notifierAnd(2L), wakeUpAndWaitAgain(1L), "task 2 is still to wake up");
        assertEquals(notifierAnd(2L), wakeUpAndLeave(2L), "task 1 still waits");
        assertEquals(notifierAnd(1L, 2L), notifierRaises(Type.NOTIFY_EVENT), "a notify");
        assertEquals(notifierAnd(1L, 2L), wakeUpAndLeave(1L), "task 1 wakes up again");
    }

    /**
     * Two notifies wake tasks 1 and 2; task 1 wakes up and waits again, and with it task 3. The
     * next notify is for one of the tasks 1 and 3, since task 2 has been chosen before.
     */
    @Test
    void taskThatWaitsAgain_leavesTheEarlierNotifyToTheOtherWaiter() {
        for (Long chosen : List.of(1L, 3L)) {
            allWait(List.of(1L, 2L));
            notifierRaises(Type.NOTIFY_EVENT, Type.NOTIFY_EVENT);
            assertEquals(notifierAnd(2L), wakeUpAndWaitAgain(1L), "task 2 is still to wake up");
            start(3L);
            assertEquals(notifierAnd(2L), enterAndWait(3L), "task 3 waits");
            assertEquals(notifierAnd(1L, 2L, 3L), notifierRaises(Type.NOTIFY_EVENT), "a notify");
            assertEquals(
                    notifierAnd(2L, chosen),
                    wakeUpAndLeave(chosen),
                    "after the wake-up of " + chosen + " task 2 is still to wake up");
            assertEquals(notifierAnd(2L, chosen), wakeUpAndLeave(2L), "task 2 wakes up");
        }
    }

    // ------------------------------------------------------------------ two monitors

    /** Task 1 waits on one monitor, tasks 2 and 3 on the other; one notify is made on each. */
    @Test
    void notifyOnEachOfTwoMonitors_wakesOneWaiterOfEach() {
        start(1L, 2L, 3L, NOTIFIER);
        enterAndWait(monitor, 1L);
        enterAndWait(otherMonitor, 2L);
        assertEquals(notifierAnd(), enterAndWait(otherMonitor, 3L), "all wait");
        assertEquals(
                notifierAnd(1L), notifierRaisesOn(monitor, Type.NOTIFY_EVENT), "first monitor");
        assertEquals(
                notifierAnd(1L, 2L, 3L),
                notifierRaisesOn(otherMonitor, Type.NOTIFY_EVENT),
                "second monitor");
        assertEquals(
                notifierAnd(1L, 2L), wakeUpAndLeave(otherMonitor, 2L), "task 3 waits again");
        assertEquals(notifierAnd(1L, 2L), wakeUpAndLeave(monitor, 1L), "task 1 wakes up");
        assertEquals(
                notifierAnd(1L, 2L, 3L),
                notifierRaisesOn(otherMonitor, Type.NOTIFY_EVENT),
                "another notify for task 3");
        assertEquals(
                notifierAnd(1L, 2L, 3L), wakeUpAndLeave(otherMonitor, 3L), "task 3 wakes up");
    }

    /** A notifyAll on one monitor and a notify on the other, their wake-ups interleaved. */
    @Test
    void notifyAllOnOneMonitorAndNotifyOnTheOther_doNotMix() {
        start(1L, 2L, 3L, 4L, NOTIFIER);
        enterAndWait(monitor, 1L);
        enterAndWait(monitor, 2L);
        enterAndWait(otherMonitor, 3L);
        assertEquals(notifierAnd(), enterAndWait(otherMonitor, 4L), "all wait");
        assertEquals(
                notifierAnd(1L, 2L),
                notifierRaisesOn(monitor, Type.NOTIFY_ALL_EVENT),
                "tasks 3 and 4 still wait");
        assertEquals(
                notifierAnd(1L, 2L, 3L, 4L),
                notifierRaisesOn(otherMonitor, Type.NOTIFY_EVENT),
                "tasks 3 and 4 are candidates");
        assertEquals(
                notifierAnd(1L, 2L, 3L, 4L), wakeUpAndLeave(monitor, 1L), "task 1 wakes up");
        assertEquals(
                notifierAnd(1L, 2L, 3L), wakeUpAndLeave(otherMonitor, 3L), "task 4 waits again");
        assertEquals(notifierAnd(1L, 2L, 3L), wakeUpAndLeave(monitor, 2L), "task 2 wakes up");
    }

    /** Both monitors owe wake-ups when the tracker is reset; none is left afterwards. */
    @Test
    void reset_forgetsTheNotificationsOfBothMonitors() {
        for (Type notification : List.of(Type.NOTIFY_ALL_EVENT, Type.NOTIFY_EVENT)) {
            tracker.reset();
            start(1L, 2L, 3L, 4L, NOTIFIER);
            enterAndWait(monitor, 1L);
            enterAndWait(monitor, 2L);
            enterAndWait(otherMonitor, 3L);
            assertEquals(notifierAnd(), enterAndWait(otherMonitor, 4L), "all wait");
            notifierRaisesOn(monitor, notification);
            assertEquals(
                    notifierAnd(1L, 2L, 3L, 4L),
                    notifierRaisesOn(otherMonitor, notification),
                    "all are candidates");
        }
        assertEquals(
                notifierAnd(1L, 3L, 4L), wakeUpAndLeave(monitor, 1L), "task 2 waits again");
        assertEquals(
                notifierAnd(1L, 3L), wakeUpAndLeave(otherMonitor, 3L), "task 4 waits again");
    }

    // ------------------------------------------------------------------ wake-up of a non-candidate

    /** The wake-up of a waiting task is an error if no notification was made. */
    @Test
    void wakeUpWithoutNotification_isAnError() {
        allWait(List.of(1L));
        assertWakeUpIsAnError(1L);
    }

    /** One notify allows one wake-up: that of the second waiter is an error. */
    @Test
    void wakeUpAfterTheLastOneIsTaken_isAnError() {
        allWait(List.of(1L, 2L));
        notifierRaises(Type.NOTIFY_EVENT);
        wakeUpAndLeave(1L);
        assertWakeUpIsAnError(2L);
    }

    /** Task 1 is a candidate; task 2 waits since after the notification and is not. */
    @Test
    void wakeUpOfALateWaiterWhileAnotherTaskIsACandidate_isAnError() {
        start(1L, 2L, NOTIFIER);
        enterAndWait(1L);
        notifierRaises(Type.NOTIFY_EVENT);
        enterAndWait(2L);
        assertWakeUpIsAnError(2L);
    }
}
