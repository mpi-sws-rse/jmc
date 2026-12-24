package org.mpi_sws.jmc.strategies.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

/**
 * Two threads report events at the same time. The first is held inside its update, after the tracker
 * of tasks has answered; the second reports the end of a task. The ended task must not be active
 * once both updates are done.
 */
class TrackActiveTasksUpdateTest {

    /**
     * Holds the update of a {@code HALT_EVENT} until the other thread's update is done or waits. It
     * gives up after 20 seconds; the two updates have then not overlapped.
     */
    private static final class Hold implements Tracker {
        private final CountDownLatch entered = new CountDownLatch(1);
        private volatile Thread other;
        private volatile boolean gaveUp;

        @Override
        public Set<Long> updateEvent(JmcRuntimeEvent event) {
            if (event.getType() == JmcRuntimeEvent.Type.HALT_EVENT) {
                entered.countDown();
                long deadline = System.nanoTime() + 20_000_000_000L;
                while (!gaveUp
                        && other.getState() != Thread.State.BLOCKED
                        && other.getState() != Thread.State.TERMINATED) {
                    Thread.onSpinWait();
                    gaveUp = System.nanoTime() - deadline > 0;
                }
            }
            return Set.of(1L, 2L, 3L);
        }

        @Override
        public void reset() {}
    }

    private static final class Strategy extends TrackActiveTasksStrategy {
        Strategy(Hold hold) {
            super(List.of(new TrackTasks(), hold));
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            return null;
        }
    }

    private static JmcRuntimeEvent event(JmcRuntimeEvent.Type type, long task) {
        return new JmcRuntimeEvent.Builder().type(type).taskId(task).build();
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endedTaskStaysInactive_whenAnotherUpdateOverlapsItsEnd() throws Exception {
        Hold hold = new Hold();
        Strategy strategy = new Strategy(hold);
        for (long task = 1; task <= 3; task++) {
            strategy.updateEvent(event(JmcRuntimeEvent.Type.START_EVENT, task));
        }
        strategy.updateEvent(event(JmcRuntimeEvent.Type.FINISH_EVENT, 2));
        assertEquals(Set.of(1L, 3L), strategy.getActiveTasks());

        Thread end = new Thread(() -> {
            try {
                hold.entered.await();
            } catch (InterruptedException e) {
                return;
            }
            strategy.updateEvent(event(JmcRuntimeEvent.Type.FINISH_EVENT, 3));
        }, "end-of-task-3");
        end.setDaemon(true);
        hold.other = end;
        end.start();
        strategy.updateEvent(event(JmcRuntimeEvent.Type.HALT_EVENT, 2));
        end.join(10_000L);

        assertTrue(!hold.gaveUp, "the second update did not come while the first was held");
        assertTrue(!end.isAlive(), "the second update ends");
        assertEquals(Set.of(1L), strategy.getActiveTasks(), "active tasks after task 3 has ended");
    }
}
