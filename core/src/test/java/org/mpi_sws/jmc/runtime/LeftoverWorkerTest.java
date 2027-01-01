package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.await;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.name;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.parkedRead;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcScheduledExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Executor workers whose task is left over when an iteration ends: the worker ends the task, does not
 * join or terminate it in the next iteration, and goes on; a worker that was idle runs the next
 * iteration's tasks as current.
 */
class LeftoverWorkerTest {

    private final List<String> rec = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<Thread> worker = new AtomicReference<>();
    private final AtomicReference<ExecutorService> pool = new AtomicReference<>();
    private final AtomicReference<Long> taskId = new AtomicReference<>();
    private final CountDownLatch woken = new CountDownLatch(1);
    private final CountDownLatch go = new CountDownLatch(1);

    private void shutdownPool() {
        ExecutorService p = pool.get();
        if (p != null) {
            p.shutdown();
        }
    }

    /** Waits until the thread has ended or waits in a queue's take(). */
    private static void awaitInTake(Thread t) {
        long deadline = System.currentTimeMillis() + LeftoverSupport.BOUND_MS;
        while (t.isAlive() && System.currentTimeMillis() < deadline) {
            if (t.getState() == Thread.State.WAITING) {
                for (StackTraceElement e : t.getStackTrace()) {
                    if (e.getMethodName().equals("take")) {
                        return;
                    }
                }
            }
            Thread.onSpinWait();
        }
    }

    /** Body of a task that is parked at main's end and lets the exit pass. */
    private void parkedTask(RecStrategy s) {
        worker.set(Thread.currentThread());
        s.preferMain = true;
        parkedRead();
    }

    /** Body of a task that is parked at main's end, swallows the exit and returns when released. */
    private void swallowingTask(RecStrategy s) {
        // Else the next execution would wait for this task, which waits for the next execution.
        StartedThreads.forgetCaller();
        worker.set(Thread.currentThread());
        s.preferMain = true;
        try {
            parkedRead();
            rec.add("parked returned");
        } catch (Throwable x) {
            rec.add("woken " + name(x));
        }
        woken.countDown();
        await(go);
    }

    @Test
    @Timeout(120)
    void workerInterruptedByTheStrategyResetEnds() {
        RecStrategy s = new RecStrategy();
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcExecutorService p = new JmcExecutorService(1);
                pool.set(p);
                p.submit(() -> {
                    s.preferMain = true;
                    try {
                        parkedRead();
                        rec.add("parked returned");
                    } catch (Throwable x) {
                        rec.add("woken " + name(x));
                    }
                });
            }));
            assertEquals(List.of("woken LeftoverThreadExit"), new ArrayList<>(rec));
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void executorWorkerSurvivesALeftoverTask() {
        RecStrategy s = RecStrategy.withoutExecutors();
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcExecutorService p = new JmcExecutorService(1);
                pool.set(p);
                p.submit(() -> parkedTask(s));
            }));
            awaitInTake(worker.get());
            assertTrue(worker.get().isAlive(), "the worker died");
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void scheduledExecutorWorkerSurvivesALeftoverTask() {
        RecStrategy s = RecStrategy.withoutExecutors();
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcScheduledExecutorService p = new JmcScheduledExecutorService(1);
                pool.set(p);
                p.schedule(() -> parkedTask(s), 0L, TimeUnit.MILLISECONDS);
            }));
            awaitInTake(worker.get());
            assertTrue(worker.get().isAlive(), "the worker died");
        } finally {
            shutdownPool();
        }
    }

    /** A task that swallows the exit; the next iteration's main releases it and reads the state. */
    private RecStrategy swallowingScenario(AtomicReference<TaskManager.TaskState> stateInIteration1) {
        return swallowingScenario(stateInIteration1, false);
    }

    /**
     * A task that swallows the exit, in a plain or a scheduled pool; the next iteration's main
     * releases it and reads the state of its id.
     */
    private RecStrategy swallowingScenario(
            AtomicReference<TaskManager.TaskState> stateInIteration1, boolean scheduled) {
        RecStrategy s = RecStrategy.withoutExecutors();
        assertNull(LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                if (scheduled) {
                    JmcScheduledExecutorService p = new JmcScheduledExecutorService(1);
                    pool.set(p);
                    taskId.set(p.schedule(() -> swallowingTask(s), 0L, TimeUnit.MILLISECONDS).getTaskId());
                } else {
                    JmcExecutorService p = new JmcExecutorService(1);
                    pool.set(p);
                    taskId.set(p.submit(() -> swallowingTask(s)).getTaskId());
                }
            } else {
                assertTrue(await(woken), "the task was not woken");
                go.countDown();
                awaitInTake(worker.get());
                stateInIteration1.set(JmcRuntime.taskManagerForTest().getStatus(taskId.get()));
            }
        }));
        return s;
    }

    @Test
    @Timeout(120)
    void workerSurvivesALeftoverTaskThatSwallowedTheExit() {
        AtomicReference<TaskManager.TaskState> state = new AtomicReference<>();
        try {
            swallowingScenario(state);
            assertEquals(List.of("woken LeftoverThreadExit"), new ArrayList<>(rec));
            assertTrue(worker.get().isAlive(), "the worker died");
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void leftoverTaskIsNotTerminatedInTheNextIteration() {
        AtomicReference<TaskManager.TaskState> state = new AtomicReference<>();
        try {
            swallowingScenario(state);
            assertNull(state.get(), "state of the leftover's id in the next iteration");
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void shutdownNowWorkerEndsAtTheReset() {
        RecStrategy s = new RecStrategy();
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcExecutorService p = new JmcExecutorService(1);
                pool.set(p);
                taskId.set(p.submit(() -> {
                    worker.set(Thread.currentThread());
                    s.preferMain = true;
                    try {
                        parkedRead();
                        rec.add("parked returned");
                    } catch (Throwable x) {
                        rec.add("woken " + name(x));
                    }
                }).getTaskId());
                p.shutdownNow();
            }));
            assertTrue(LeftoverSupport.joinBounded(worker.get()), "the worker is alive");
            assertEquals(List.of("woken LeftoverThreadExit"), new ArrayList<>(rec));
            synchronized (s.events) {
                for (LeftoverSupport.Rec r : s.events) {
                    assertFalse(r.type == JmcRuntimeEvent.Type.FINISH_EVENT && taskId.get().equals(r.taskId),
                            "finish of the leftover task: " + r);
                }
            }
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void idleWorkerRunsACurrentTask() throws Exception {
        RecStrategy s = RecStrategy.withoutExecutors();
        try {
            assertNull(LeftoverSupport.runCheck(2, s, i -> {
                if (i == 0) {
                    pool.set(new JmcExecutorService(1));
                }
                try {
                    assertEquals(i, ((JmcExecutorService) pool.get()).submit(() -> i).get());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }), "the second iteration did not end");
        } finally {
            shutdownPool();
        }
    }

    /** A thread object run as a pool task: parked at main's end, then it throws a halt. */
    final class Halting extends JmcThread {
        private final RecStrategy strategy;

        Halting(RecStrategy strategy) {
            this.strategy = strategy;
        }

        @Override
        public void run1() throws HaltTaskException {
            swallowingTask(strategy);
            throw HaltTaskException.error(getTaskId(), HaltTaskException.Type.TASK_ERROR);
        }
    }

    @Test
    @Timeout(120)
    void haltOfALeftoverPoolTaskReachesNoStrategy() {
        RecStrategy s = RecStrategy.withoutExecutors();
        try {
            assertNull(LeftoverSupport.runCheck(2, s, i -> {
                if (i == 0) {
                    JmcExecutorService p = new JmcExecutorService(1);
                    pool.set(p);
                    Halting h = new Halting(s);
                    taskId.set(h.getTaskId());
                    p.execute(h);
                } else {
                    assertTrue(await(woken), "the task was not woken");
                    go.countDown();
                    awaitInTake(worker.get());
                }
            }));
            assertTrue(s.eventsNaming(1, taskId.get()).isEmpty(),
                    "events of the leftover's id in iteration 1: " + s.eventsNaming(1, taskId.get()));
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void oldQueuedTaskOfASurvivingPoolEnds() {
        RecStrategy s = RecStrategy.withoutExecutors();
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcExecutorService p = new JmcExecutorService(1);
                pool.set(p);
                p.submit(() -> parkedTask(s));
                p.submit(() -> {
                    rec.add("queued task ran");
                });
            }));
            awaitInTake(worker.get());
            assertTrue(worker.get().isAlive(), "the worker died");
            assertTrue(rec.isEmpty(), "records: " + rec);
        } finally {
            shutdownPool();
        }
    }

    // ---- the scheduled pool: the counterparts of the tests above ----

    @Test
    @Timeout(120)
    void scheduledWorkerInterruptedByTheStrategyResetEnds() {
        RecStrategy s = new RecStrategy();
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcScheduledExecutorService p = new JmcScheduledExecutorService(1);
                pool.set(p);
                p.schedule(() -> {
                    s.preferMain = true;
                    try {
                        parkedRead();
                        rec.add("parked returned");
                    } catch (Throwable x) {
                        rec.add("woken " + name(x));
                    }
                }, 0L, TimeUnit.MILLISECONDS);
            }));
            assertEquals(List.of("woken LeftoverThreadExit"), new ArrayList<>(rec));
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void scheduledWorkerSurvivesALeftoverTaskThatSwallowedTheExit() {
        AtomicReference<TaskManager.TaskState> state = new AtomicReference<>();
        try {
            swallowingScenario(state, true);
            assertEquals(List.of("woken LeftoverThreadExit"), new ArrayList<>(rec));
            assertTrue(worker.get().isAlive(), "the worker died");
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void scheduledLeftoverTaskIsNotTerminatedInTheNextIteration() {
        AtomicReference<TaskManager.TaskState> state = new AtomicReference<>();
        try {
            swallowingScenario(state, true);
            assertNull(state.get(), "state of the leftover's id in the next iteration");
        } finally {
            shutdownPool();
        }
    }

    // ---- the iteration ends between the worker's check and its join or termination ----

    /**
     * Tells whether the thread is blocked on a monitor in {@code TaskManager.terminate}, called by
     * {@code JmcRuntime.join} or {@code JmcRuntime.terminate} directly from a worker loop; waits for
     * that within the bound.
     */
    private static boolean blockedInTheWorkersTerminate(Thread t) {
        long deadline = System.currentTimeMillis() + LeftoverSupport.BOUND_MS;
        while (System.currentTimeMillis() < deadline) {
            if (t.getState() == Thread.State.BLOCKED) {
                StackTraceElement[] st = t.getStackTrace();
                for (int k = 0; k + 2 < st.length; k++) {
                    if (st[k].getClassName().endsWith(".TaskManager") && st[k].getMethodName().equals("terminate")
                            && st[k + 1].getClassName().endsWith(".JmcRuntime")
                            && st[k + 2].getClassName().endsWith("Worker")
                            && st[k + 2].getMethodName().equals("run")) {
                        return true;
                    }
                }
            }
            Thread.onSpinWait();
        }
        return false;
    }

    /**
     * Arms the strategy: when a pool worker posts the finish of its task, a helper thread takes the
     * task manager's lock and waits until the worker is blocked on it in the join or termination of
     * its loop, that is, after the worker has found its task current. Holding the lock, the helper
     * advances the generation, as a reset does first, and lets go. Once the worker waits for its next
     * task or has ended, the helper joins the task in the worker's place, so that the iteration ends.
     */
    private void advanceAtTheWorkersJoin(RecStrategy s) {
        s.onEvent = e -> {
            Thread w = Thread.currentThread();
            if (e.getType() != JmcRuntimeEvent.Type.FINISH_EVENT || !(w instanceof GenerationCarrier)
                    || w instanceof JmcThread || worker.get() != null) {
                return;
            }
            worker.set(w);
            Long id = e.getTaskId();
            Object lock = JmcRuntime.taskManagerForTest().tasksLockForTest();
            if (Thread.holdsLock(lock)) {
                rec.add("finish posted under the lock");
                return;
            }
            CountDownLatch held = new CountDownLatch(1);
            Thread h = new Thread(() -> {
                synchronized (lock) {
                    held.countDown();
                    if (!blockedInTheWorkersTerminate(w)) {
                        rec.add("worker not blocked in its join");
                        return;
                    }
                    Generation.advance();
                }
                awaitInTake(w);
                JmcRuntime.join(id);
            }, "leftover-test-lock-holder");
            h.setDaemon(true);
            h.start();
            await(held);
        };
    }

    @Test
    @Timeout(120)
    void executorWorkerSurvivesAnExitAtItsJoin() {
        RecStrategy s = RecStrategy.withoutExecutors();
        advanceAtTheWorkersJoin(s);
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcExecutorService p = new JmcExecutorService(1);
                pool.set(p);
                p.submit(() -> rec.add("task ran"));
            }));
            assertEquals(List.of("task ran"), new ArrayList<>(rec));
            awaitInTake(worker.get());
            assertTrue(worker.get().isAlive(), "the worker died");
            assertEquals(GenerationCarrier.NONE, ((GenerationCarrier) worker.get()).carriedGeneration(),
                    "generation carried by the idle worker");
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void scheduledWorkerSurvivesAnExitAtItsJoin() {
        RecStrategy s = RecStrategy.withoutExecutors();
        advanceAtTheWorkersJoin(s);
        try {
            assertNull(LeftoverSupport.runCheck(1, s, i -> {
                JmcScheduledExecutorService p = new JmcScheduledExecutorService(1);
                pool.set(p);
                p.schedule(() -> {
                    rec.add("task ran");
                }, 0L, TimeUnit.MILLISECONDS);
            }));
            assertEquals(List.of("task ran"), new ArrayList<>(rec));
            awaitInTake(worker.get());
            assertTrue(worker.get().isAlive(), "the worker died");
            assertEquals(GenerationCarrier.NONE, ((GenerationCarrier) worker.get()).carriedGeneration(),
                    "generation carried by the idle worker");
        } finally {
            shutdownPool();
        }
    }
}
