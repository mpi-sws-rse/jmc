package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;

/**
 * The store of the locks that stand for monitors, driven by the calls that the agent puts in the
 * place of {@code synchronized}. Each program runs on the main task of a check alone, so one
 * schedule exists and one or two iterations suffice. What it observes is compared after the check.
 */
class MonitorStoreTest {

    /** More objects than are needed to find two with one identity hash code of 31 bits. */
    private static final int MANY = 2_000_000;

    /** An object whose methods cannot be called. */
    private static final class Untouchable {
        @Override
        public int hashCode() {
            throw new AssertionError("hashCode() called");
        }

        @Override
        public boolean equals(Object other) {
            throw new AssertionError("equals() called");
        }

        /** The hash code that JMC looks for on instrumented objects. */
        public int jmcHashCode() {
            throw new AssertionError("jmcHashCode() called");
        }
    }

    private static void check(
            int iterations, LeftoverSupport.RecStrategy strategy, Runnable body) {
        assertNull(
                LeftoverSupport.runCheck(iterations, strategy, i -> body.run()),
                "the check did not end normally");
    }

    /** Enters and leaves a block on the object and returns the lock that stood for it. */
    private static JmcReentrantLock block(Object monitor) {
        JmcRuntimeUtils.syncBlockLock(monitor);
        JmcReentrantLock lock = JmcRuntimeUtils.getSyncLock(monitor);
        JmcRuntimeUtils.syncBlockUnLock(monitor);
        return lock;
    }

    @Test
    @Timeout(120)
    void noMethodOfTheMonitor_isCalled() {
        JmcReentrantLock[] locks = new JmcReentrantLock[2];
        check(1, new LeftoverSupport.RecStrategy(), () -> {
            Object monitor = new Untouchable();
            JmcRuntimeUtils.syncMethodLock(monitor);
            locks[0] = JmcRuntimeUtils.getSyncLock(monitor);
            JmcRuntimeUtils.syncMethodUnLock(monitor);
            locks[1] = block(monitor);
        });
        assertNotNull(locks[0]);
        assertSame(locks[0], locks[1]);
    }

    /**
     * All events of a block carry the same object, the number of the monitor, and never the object
     * of the program. A strategy may compare it by identity or by value.
     */
    @Test
    @Timeout(120)
    void lockEvents_carryTheNumberOfTheMonitor() {
        LeftoverSupport.RecStrategy strategy = new LeftoverSupport.RecStrategy();
        List<Object> named = Collections.synchronizedList(new ArrayList<>());
        strategy.onEvent = event -> {
            switch (event.getType()) {
                case FAIR_BLOCKING_LOCK_ACQUIRE_EVENT, LOCK_ACQUIRED_EVENT, LOCK_RELEASE_EVENT ->
                        named.add(event.getParams().get("instance"));
                default -> { }
            }
        };
        JmcReentrantLock[] lock = new JmcReentrantLock[1];
        check(1, strategy, () -> lock[0] = block(new ArrayList<>()));
        assertEquals(3, named.size(), "lock events of one block");
        assertInstanceOf(Integer.class, lock[0].getInstance());
        for (Object instance : named) {
            assertSame(lock[0].getInstance(), instance);
        }
    }

    /** Two different objects with the same identity hash code. */
    private static Object[] objectsWithOneIdentityHashCode() {
        Map<Integer, Object> seen = new HashMap<>();
        for (int i = 0; i < MANY; i++) {
            Object next = new Object();
            Object earlier = seen.putIfAbsent(System.identityHashCode(next), next);
            if (earlier != null) {
                return new Object[] {earlier, next};
            }
        }
        throw new AssertionError("no two objects with one identity hash code");
    }

    @Test
    @Timeout(120)
    void objectsWithOneIdentityHashCode_haveTwoNumbers() {
        Object[] monitors = objectsWithOneIdentityHashCode();
        JmcReentrantLock[] locks = new JmcReentrantLock[2];
        check(1, new LeftoverSupport.RecStrategy(), () -> {
            locks[0] = block(monitors[0]);
            locks[1] = block(monitors[1]);
        });
        assertNotNull(locks[0]);
        assertNotNull(locks[1]);
        assertNotEquals(locks[0].getInstance(), locks[1].getInstance());
    }

    /** The second iteration finds no lock of the first one, also for an object of both. */
    @Test
    @Timeout(120)
    void locks_endWithTheirIteration() {
        Object monitor = new Object();
        List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        List<JmcReentrantLock> locks = Collections.synchronizedList(new ArrayList<>());
        check(2, new LeftoverSupport.RecStrategy(), () -> {
            sizes.add(JmcRuntimeUtils.syncLockStoreSizeForTest());
            locks.add(block(monitor));
        });
        assertEquals(2, locks.size(), "iterations");
        assertEquals(0, sizes.get(1), "locks in the store at the start of the second iteration");
        assertNotSame(locks.get(0), locks.get(1));
    }
}
