package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.LeftoverSupport.Rec;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;
import org.mpi_sws.jmc.strategies.tracker.Tracker;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The {@code HALT_EVENT} of a thread whose body throws an error: it is reported once, before the
 * thread's {@code FINISH_EVENT}, and a check with such a thread ends and fails with the error.
 */
class ThreadHaltOrderTest {

    /** The first thread the program creates; it dies of an error. */
    private static final long DYING = 2L;
    /** The second thread the program creates; it ends normally. */
    private static final long OTHER = 3L;

    private static void join(JmcThread t) {
        try {
            t.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<JmcRuntimeEvent.Type> typesOf(RecStrategy s, long task) {
        synchronized (s.events) {
            return s.events.stream().filter(r -> r.taskId == task).map(r -> r.type).toList();
        }
    }

    /** The check ended after main had reached its end, and failed with the error of the thread. */
    private static void assertFailedAfterTheEndOfMain(
            Throwable result, AssertionError error, RecStrategy s) {
        assertInstanceOf(JmcCheckerException.class, result, "the end of the check");
        assertSame(error, result.getCause(), "the failure of the check");
        assertTrue(typesOf(s, 1L).contains(JmcRuntimeEvent.Type.FINISH_EVENT),
                "main did not reach its end");
    }

    private static void waitFor(CountDownLatch l) {
        try {
            l.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Forces the order that hung a check: a halt reported after the finish of its own task is computed
     * while the other task is active and held in its update until that task has ended. A halt reported
     * before the finish is not held.
     */
    private static final class LateHalt implements Tracker {
        private final CountDownLatch haltComputed = new CountDownLatch(1);
        private final CountDownLatch otherEnded = new CountDownLatch(1);
        private volatile boolean haltFirst;
        private volatile boolean finished;

        @Override
        public Set<Long> updateEvent(JmcRuntimeEvent event) {
            boolean dying = event.getTaskId() == DYING;
            if (dying && event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT) {
                finished = true;
            } else if (dying && event.getType() == JmcRuntimeEvent.Type.HALT_EVENT) {
                haltFirst = !finished;
                haltComputed.countDown();
                if (finished) {
                    waitFor(otherEnded);
                }
            }
            return Set.of(1L, DYING, OTHER);
        }

        @Override
        public void reset() {}
    }

    @Test
    @Timeout(120)
    void checkEnds_whenAnotherTaskEndsAroundTheHalt() {
        LateHalt late = new LateHalt();
        CountDownLatch otherStarted = new CountDownLatch(1);
        CountDownLatch haltStored = new CountDownLatch(1);
        RecStrategy s = new RecStrategy(List.of(new TrackTasks(), late)) {
            @Override
            public void updateEvent(JmcRuntimeEvent event) {
                boolean end = event.getTaskId() == OTHER
                        && event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT;
                boolean halt = event.getType() == JmcRuntimeEvent.Type.HALT_EVENT;
                if (end) {
                    waitFor(late.haltComputed);
                } else if (halt && late.finished) {
                    waitFor(otherStarted);
                }
                super.updateEvent(event);
                if (event.getTaskId() == OTHER && event.getType() == JmcRuntimeEvent.Type.START_EVENT) {
                    otherStarted.countDown();
                }
                if (end && !late.haltFirst) {
                    late.otherEnded.countDown();
                    waitFor(haltStored);
                } else if (halt) {
                    haltStored.countDown();
                }
            }
        };
        AtomicReference<Thread> dyingThread = new AtomicReference<>();
        AssertionError error = new AssertionError("the thread dies");
        Throwable result = LeftoverSupport.runCheck(1, s, i -> {
            JmcThread dying = new JmcThread(() -> {
                throw error;
            });
            dyingThread.set(dying);
            JmcThread other = new JmcThread(() -> {});
            dying.start();
            other.start();
            join(other);
            join(dying);
        });
        assertFailedAfterTheEndOfMain(result, error, s);
        assertTrue(LeftoverSupport.joinBounded(dyingThread.get()), "the dying thread ends");
        assertEquals(List.of(JmcRuntimeEvent.Type.START_EVENT, JmcRuntimeEvent.Type.HALT_EVENT,
                JmcRuntimeEvent.Type.FINISH_EVENT), typesOf(s, DYING), "events of the dying thread");
    }

    @Test
    @Timeout(120)
    void refusedHaltIsReportedOnce_andTheCheckEnds() {
        RecStrategy s = RecStrategy.withoutExecutors();
        s.onEvent = event -> {
            if (event.getType() == JmcRuntimeEvent.Type.HALT_EVENT) {
                throw new UnsupportedOperationException("no halt here");
            }
        };
        AtomicReference<Thread> dying = new AtomicReference<>();
        AssertionError error = new AssertionError("the thread dies");
        Throwable result = LeftoverSupport.runCheck(1, s, i -> {
            JmcThread t = new JmcThread(() -> {
                throw error;
            });
            dying.set(t);
            t.start();
            join(t);
        });
        assertFailedAfterTheEndOfMain(result, error, s);
        assertTrue(LeftoverSupport.joinBounded(dying.get()), "the dying thread ends");
        assertEquals(List.of(JmcRuntimeEvent.Type.START_EVENT, JmcRuntimeEvent.Type.HALT_EVENT,
                JmcRuntimeEvent.Type.FINISH_EVENT), typesOf(s, DYING), "events of the dying thread");
    }

    @Test
    @Timeout(120)
    void inlineRun_givesTheErrorToTheCaller_andReportsNoHalt() {
        RecStrategy s = RecStrategy.withoutExecutors();
        AssertionError error = new AssertionError("the body fails");
        AtomicReference<Throwable> caught = new AtomicReference<>();
        Throwable result = LeftoverSupport.runCheck(1, s, i -> {
            JmcThread t = new JmcThread(() -> {
                throw error;
            });
            try {
                t.run();
            } catch (AssertionError e) {
                caught.set(e);
            }
        });
        assertNull(result, "the check did not end normally");
        assertSame(error, caught.get(), "what the caller of run() gets");
        List<Rec> halts;
        synchronized (s.events) {
            halts = s.events.stream().filter(r -> r.type == JmcRuntimeEvent.Type.HALT_EVENT).toList();
        }
        assertEquals(List.of(), halts, "halt events");
    }
}
