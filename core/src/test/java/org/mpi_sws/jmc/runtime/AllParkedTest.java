package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CountDownLatch;

/**
 * {@link TaskManager#allParked}: whether nothing but the scheduler can make a task go on. Task 1 is
 * that of the calling thread, as in a scheduling step; task 2 waits in a thread of its own.
 */
@Timeout(60)
class AllParkedTest {

    private final TaskManager tasks = new TaskManager();
    private final Thread waiter = new Thread(this::waitForTurn);

    private void waitForTurn() {
        try {
            tasks.wait(Long.valueOf(2L)); // not Object.wait(long)
        } catch (Exception e) {
            // the thread goes on
        }
    }

    private void park() throws Exception {
        assertEquals(1L, tasks.addNextTask());
        assertEquals(2L, tasks.addNextTask());
        tasks.pause(1L);
        assertFalse(tasks.allParked(1L), "task 2 has not begun");
        tasks.pause(2L);
        assertFalse(tasks.allParked(1L), "the thread of task 2 is not parked yet");
        waiter.start();
        while (waiter.getState() != Thread.State.WAITING) {
            assertTrue(waiter.isAlive(), "the thread of task 2 has ended");
        }
    }

    @AfterEach
    void removeHook() {
        TaskManager.setWakeHookForTesting(null);
    }

    @Test
    void parkedTasks() throws Exception {
        park();
        assertTrue(tasks.allParked(1L));
        Thread.currentThread().interrupt();
        assertFalse(tasks.allParked(1L), "the calling thread was interrupted");
        assertTrue(Thread.interrupted());
        assertFalse(tasks.allParked(null), "task 1 has no thread that is parked");
        tasks.resume(2L);
        assertFalse(tasks.allParked(1L), "task 2 was resumed");
        waiter.join();
        tasks.terminate(2L);
        assertTrue(tasks.allParked(1L), "task 2 has ended");
    }

    /** A thread that nobody has started waits for nothing; one on its way does. */
    @Test
    void threadThatIsNotStarted() throws Exception {
        park();
        Long made = tasks.addThread();
        assertTrue(tasks.allParked(1L), "task 3 is not started");
        tasks.starts(made);
        assertFalse(tasks.allParked(1L), "task 3 is on its way");
        tasks.resume(2L);
        waiter.join();
    }

    /** The interrupted thread is held where it has left its park and cleared the interrupt. */
    @Test
    void interruptedTask() throws Exception {
        CountDownLatch left = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TaskManager.setWakeHookForTesting(
                task -> {
                    left.countDown();
                    try {
                        goOn.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
        park();
        assertTrue(tasks.allParked(1L));
        waiter.interrupt();
        assertFalse(tasks.allParked(1L), "task 2 was interrupted");
        left.await();
        while (waiter.getState() != Thread.State.WAITING) {
            assertTrue(waiter.isAlive(), "the thread of task 2 has ended");
        }
        assertFalse(tasks.allParked(1L), "task 2 goes on");
        goOn.countDown();
        waiter.join();
    }
}
