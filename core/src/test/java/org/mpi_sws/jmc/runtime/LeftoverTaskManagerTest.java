package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.atomic.AtomicReference;

/**
 * The checks of {@link TaskManager} stand inside the lock that guards the state they protect: a
 * carrier thread that is current when it asks for the lock, and left over when it gets it, ends
 * there without changing the state. Driven on a {@link TaskManager} of the test's own, with a test
 * carrier thread; the test holds the lock while it moves the generation on.
 */
class LeftoverTaskManagerTest {

    /** A carrier thread of the generation current at its construction. */
    static final class Carrier extends Thread implements GenerationCarrier {
        private final long generation = Generation.current();
        final AtomicReference<String> outcome = new AtomicReference<>("none");

        Carrier(Runnable r) {
            super(r, "leftover-test-carrier");
            setDaemon(true);
        }

        @Override
        public final long carriedGeneration() {
            return generation;
        }
    }

    /** A call made by the carrier. */
    interface Call {
        void run() throws Exception;
    }

    private static Carrier carrier(Call call) {
        AtomicReference<Carrier> self = new AtomicReference<>();
        Carrier c = new Carrier(() -> {
            try {
                call.run();
                self.get().outcome.set("returned");
            } catch (Throwable t) {
                self.get().outcome.set(LeftoverSupport.name(t));
            }
        });
        self.set(c);
        return c;
    }

    private static void awaitBlocked(Thread t) {
        long deadline = System.currentTimeMillis() + LeftoverSupport.BOUND_MS;
        while (t.getState() != Thread.State.BLOCKED) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("carrier never blocked on the lock: " + t.getState());
            }
            Thread.onSpinWait();
        }
    }

    /**
     * Starts the carrier while the test holds the lock, waits until the carrier is blocked on it,
     * moves the generation on, and releases the lock.
     */
    private static Carrier runAcrossTheAdvance(Object lock, Call call) {
        Carrier c = carrier(call);
        synchronized (lock) {
            c.start();
            awaitBlocked(c);
            Generation.advance();
        }
        LeftoverSupport.joinBounded(c);
        return c;
    }

    @Test
    @Timeout(60)
    void pauseEndsWithoutAFuture() {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Long id = tm.addNextTask();
        Carrier c = runAcrossTheAdvance(tm.tasksLockForTest(), () -> tm.pause(id));
        assertEquals("LeftoverThreadExit", c.outcome.get());
        assertThrows(TaskNotExists.class, () -> tm.resume(id), "a future was put for the id");
    }

    @Test
    @Timeout(60)
    void waitEndsWithoutTakingTheFuture() throws Exception {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Long id = tm.addNextTask();
        tm.pause(id);
        Carrier c = runAcrossTheAdvance(tm.tasksLockForTest(), () -> tm.wait(id));
        assertFalse(c.isAlive(), "the carrier took the future and waits on it");
        assertEquals("LeftoverThreadExit", c.outcome.get());
    }

    @Test
    @Timeout(60)
    void terminateEndsWithoutAStateWrite() {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Long id = tm.addNextTask();
        Carrier c = runAcrossTheAdvance(tm.tasksLockForTest(), () -> tm.terminate(id));
        assertEquals("LeftoverThreadExit", c.outcome.get());
        assertEquals(TaskManager.TaskState.CREATED, tm.getStatus(id));
    }

    @Test
    @Timeout(60)
    void newIdEndsWithoutAdvancingTheCounter() {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Carrier c = runAcrossTheAdvance(tm.idCounterLockForTest(), tm::addNextTask);
        assertEquals("LeftoverThreadExit", c.outcome.get());
        assertEquals(2L, tm.addNextTask(), "the next id");
    }

    @Test
    @Timeout(60)
    void newTaskEndsWithoutAnEntry() {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Carrier c = runAcrossTheAdvance(tm.tasksLockForTest(), tm::addNextTask);
        assertEquals("LeftoverThreadExit", c.outcome.get());
        assertNull(tm.getStatus(2L), "an entry for the id the carrier took");
    }

    @Test
    @Timeout(60)
    void waitAfterTheAdvanceEndsWithoutTakingTheNewerFuture() throws Exception {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Long id = tm.addNextTask();
        Carrier c = carrier(() -> tm.wait(id));
        Generation.advance();
        tm.pause(id);
        c.start();
        LeftoverSupport.joinBounded(c);
        assertFalse(c.isAlive(), "the carrier took the newer future and waits on it");
        assertEquals("LeftoverThreadExit", c.outcome.get());
    }

    @Test
    @Timeout(60)
    void wokenWaitEndsAtTheNormalReturn() throws Exception {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Long id = tm.addNextTask();
        tm.pause(id);
        Carrier c = carrier(() -> tm.wait(id));
        c.start();
        awaitWaiting(c);
        Generation.advance();
        tm.reset();
        LeftoverSupport.joinBounded(c);
        assertEquals("LeftoverThreadExit", c.outcome.get());
    }

    @Test
    @Timeout(60)
    void interruptedWaitEndsAtTheExceptionalReturn() throws Exception {
        TaskManager tm = new TaskManager();
        tm.addNextTask();
        Long id = tm.addNextTask();
        tm.pause(id);
        Carrier c = carrier(() -> tm.wait(id));
        c.start();
        awaitWaiting(c);
        Generation.advance();
        c.interrupt();
        LeftoverSupport.joinBounded(c);
        assertEquals("LeftoverThreadExit", c.outcome.get());
    }

    private static void awaitWaiting(Thread t) {
        long deadline = System.currentTimeMillis() + LeftoverSupport.BOUND_MS;
        while (t.getState() != Thread.State.WAITING) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("carrier never parked: " + t.getState());
            }
            Thread.onSpinWait();
        }
    }
}
