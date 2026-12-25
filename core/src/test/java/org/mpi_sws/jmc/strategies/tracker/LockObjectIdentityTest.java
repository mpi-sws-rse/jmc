package org.mpi_sws.jmc.strategies.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.LeftoverSupport;

import java.util.Set;

/**
 * Locks named by an object of the program. The trackers run inside the strategy's critical section,
 * so they must compare such an object by identity and call none of its methods.
 */
class LockObjectIdentityTest {

    /** An object whose {@code hashCode()} gives up control, as a read of a shared field does. */
    private static final class Yielding {
        @Override
        public int hashCode() {
            JmcRuntime.yield();
            return 7;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Yielding;
        }
    }

    /** An object that refuses every call; its class makes all instances equal. */
    private static final class Untouchable {
        @Override
        public int hashCode() {
            throw new AssertionError("hashCode() called by a tracker");
        }

        @Override
        public boolean equals(Object other) {
            throw new AssertionError("equals() called by a tracker");
        }

        @Override
        public String toString() {
            throw new AssertionError("toString() called by a tracker");
        }

        /** The hash code that JMC looks for on instrumented objects. */
        public int jmcHashCode() {
            throw new AssertionError("jmcHashCode() called by a tracker");
        }
    }

    /** An object equal to every other one of its class. */
    private static final class AllEqual {
        @Override
        public int hashCode() {
            return 7;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof AllEqual;
        }
    }

    private static JmcRuntimeEvent lockEvent(JmcRuntimeEvent.Type type, long task, Object lock) {
        return new JmcRuntimeEvent.Builder().type(type).taskId(task).param("instance", lock).build();
    }

    private static JmcRuntimeEvent monitorEvent(JmcRuntimeEvent.Type type, long task, Object monitor) {
        return new JmcRuntimeEvent.Builder().type(type).taskId(task).param("object", monitor).build();
    }

    /** Task 1 holds the first lock, task 2 asks for the second one: the tasks that may then run. */
    private static Set<Long> activeAfter(Object held, Object wanted) {
        TrackLocks tracker = new TrackLocks();
        tracker.updateEvent(lockEvent(JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT, 1, held));
        tracker.updateEvent(lockEvent(JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT, 1, held));
        return Set.copyOf(tracker.updateEvent(
                lockEvent(JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT, 2, wanted)));
    }

    @Test
    @Timeout(120)
    void checkEnds_whenHashCodeOfTheObjectGivesUpControl() {
        int[] count = new int[1];
        assertNull(LeftoverSupport.runCheck(2, new LeftoverSupport.RecStrategy(), i -> {
            JmcReentrantLock lock = new JmcReentrantLock(new Yielding());
            JmcThread other = new JmcThread(() -> {
                lock.lock();
                count[0]++;
                lock.unlock();
            });
            other.start();
            lock.lock();
            count[0]++;
            lock.unlock();
            try {
                other.join1();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }), "the check did not end normally");
        assertEquals(4, count[0], "critical sections of two threads in two iterations");
    }

    @Test
    void lockWaitAndNotify_callNoMethodOfTheObject() {
        Object monitor = new Untouchable();
        TrackWaitNotify tracker = new TrackWaitNotify();
        tracker.updateEvent(lockEvent(JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT, 1, monitor));
        tracker.updateEvent(lockEvent(JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT, 1, monitor));
        assertEquals(Set.of(1L), tracker.updateEvent(
                lockEvent(JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT, 2, monitor)),
                "task 2 waits for the lock");
        assertEquals(Set.of(2L), tracker.updateEvent(
                monitorEvent(JmcRuntimeEvent.Type.WAIT_EVENT, 1, monitor)),
                "task 1 waits and has released the lock");
        tracker.updateEvent(lockEvent(JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT, 2, monitor));
        assertEquals(Set.of(1L, 2L), tracker.updateEvent(
                monitorEvent(JmcRuntimeEvent.Type.NOTIFY_EVENT, 2, monitor)),
                "task 1 is notified");
        tracker.updateEvent(lockEvent(JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT, 2, monitor));
        assertEquals(Set.of(1L, 2L), tracker.updateEvent(
                monitorEvent(JmcRuntimeEvent.Type.WAKEUP_EVENT, 1, monitor)),
                "task 1 wakes up");
        assertEquals(Set.of(1L, 2L), tracker.updateEvent(
                monitorEvent(JmcRuntimeEvent.Type.NOTIFY_ALL_EVENT, 2, monitor)),
                "nobody waits");
    }

    @Test
    void equalObjects_areTwoLocks() {
        assertEquals(Set.of(1L, 2L), activeAfter(new AllEqual(), new AllEqual()));
    }

    @Test
    void equalNumbers_areOneMonitor() {
        Integer held = Integer.valueOf(100_000);
        Integer wanted = Integer.valueOf(Integer.parseInt("100000"));
        assertEquals(Set.of(1L), activeAfter(held, wanted));
    }
}
