package org.mpi_sws.jmc.runtime.scheduling;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcAtomicInteger;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/** The count behind the bound on the events of one execution. */
class EventBoundUnitTest {

    private static JmcRuntimeEvent event(JmcRuntimeEvent.Type type, long task) {
        return new JmcRuntimeEvent.Builder().type(type).taskId(task).build();
    }

    private static void reads(EventBound bound, long task, int n) {
        for (int i = 0; i < n; i++) {
            bound.count(event(JmcRuntimeEvent.Type.READ_EVENT, task));
        }
    }

    @Test
    void theBoundItselfIsAllowedAndOneMoreIsNot() {
        EventBound bound = new EventBound(10);
        reads(bound, 1, 10);
        assertNull(bound.end());
        reads(bound, 1, 1);
        assertNull(bound.message(), "passed, but the execution is not ended yet");
        assertNotNull(bound.end());
        assertNotNull(bound.message());
    }

    @Test
    void theEndOfATaskDoesNotPassTheBound() {
        EventBound bound = new EventBound(10);
        reads(bound, 2, 10);
        bound.count(event(JmcRuntimeEvent.Type.HALT_EVENT, 2));
        bound.count(event(JmcRuntimeEvent.Type.FINISH_EVENT, 2));
        assertNull(bound.end());
    }

    @Test
    void aThreadThatGoesOnAfterTheEndIsStopped() {
        EventBound bound = new EventBound(10);
        reads(bound, 1, 11);
        assertTrue(bound.end().contains("(task 1)"));
        assertThrows(EventBound.Exit.class, () -> reads(bound, 1, 1));
        assertDoesNotThrow(
                () -> bound.count(event(JmcRuntimeEvent.Type.FINISH_EVENT, 1)));
    }

    @Test
    void theThreadWithTheMostEventsIsNamedNotTheTask() throws InterruptedException {
        EventBound bound = new EventBound(20);
        bound.count(event(JmcRuntimeEvent.Type.START_EVENT, 1));
        reads(bound, 1, 7);
        Thread worker =
                new Thread(
                        () -> {
                            for (long task = 2; task <= 3; task++) {
                                bound.count(event(JmcRuntimeEvent.Type.START_EVENT, task));
                                reads(bound, task, (int) task + 3);
                            }
                        },
                        "the worker");
        worker.start();
        worker.join();
        assertTrue(bound.end().contains("13 of them of thread \"the worker\" (task 3)"), bound.message());
    }

    @Test
    void theNextExecutionStartsAtZeroAndZeroIsNoBound() {
        EventBound bound = new EventBound(10);
        reads(bound, 1, 11);
        bound.end();
        bound.reset();
        assertNull(bound.message());
        assertDoesNotThrow(() -> reads(bound, 1, 10));
        EventBound none = new EventBound(0);
        assertDoesNotThrow(() -> reads(none, 1, 1000));
        assertNull(none.end());
    }

    @Test
    void aStepAfterAStopEndsTheExecutionAlsoWithoutABound() {
        for (long max : new long[] {0, 10}) {
            EventBound bound = new EventBound(max);
            assertFalse(bound.countStep(1));
            bound.stop("the reason");
            assertTrue(bound.countStep(1), "the task has to yield");
            assertEquals("the reason", bound.end());
            assertThrows(EventBound.Exit.class, () -> bound.countStep(1));
            assertDoesNotThrow(() -> bound.countStep(2), "only main is ended by its next step");
        }
    }

    /**
     * The strategy would fail in the step that passes the bound, and is not asked there. Main catches
     * its halt and starts a thread: the first step of that thread must halt main again.
     */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theStrategyIsNotAskedPastTheBoundAndAStartDoesNotHang() {
        int[] asked = new int[1];
        class Fails extends RandomSchedulingStrategy {
            private int events;

            Fails() {
                super(1L, "build/test-results/bound");
            }

            @Override
            public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException {
                events++;
                super.updateEvent(event);
            }

            @Override
            public SchedulingChoice<?> nextTask() {
                if (events > 100) {
                    asked[0]++;
                    throw new IllegalStateException("of the strategy");
                }
                return super.nextTask();
            }
        }

        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                new JmcCheckerConfiguration.Builder()
                                                        .strategyConstructor(c -> new Fails())
                                                        .numIterations(1)
                                                        .maxEvents(100)
                                                        .build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "bound",
                                                        EventBoundUnitTest
                                                                ::catchesItsHaltAndStarts)));
        assertTrue(e.getMessage().startsWith("The check is incomplete"), e.getMessage());
        assertEquals(0, asked[0], "steps past the bound in which the strategy was asked");
    }

    /**
     * The strategy ends the check and then fails in the same step. The first step of the thread that
     * main starts must halt main again, although the scheduler has failed.
     */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aStartAfterAFailureOfTheStrategyDoesNotHang() {
        int[] asked = new int[1];
        class EndsAndFails extends RandomSchedulingStrategy {

            EndsAndFails() {
                super(1L, "build/test-results/bound");
            }

            @Override
            public SchedulingChoice<?> nextTask() {
                if (++asked[0] >= 100) {
                    JmcRuntime.endCheck("the reason");
                    throw new IllegalStateException("of the strategy");
                }
                return super.nextTask();
            }
        }

        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                new JmcCheckerConfiguration.Builder()
                                                        .strategyConstructor(
                                                                c -> new EndsAndFails())
                                                        .numIterations(1)
                                                        .build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "fails",
                                                        EventBoundUnitTest
                                                                ::catchesItsHaltAndStarts)));
        assertEquals("the reason", e.getMessage());
        assertEquals(100, asked[0], "steps in which the strategy was asked");
    }

    private static void catchesItsHaltAndStarts() {
        JmcAtomicInteger x = new JmcAtomicInteger(0);
        JmcThread t = new JmcThread(() -> x.set(1));
        try {
            for (int i = 0; i < 1000; i++) {
                x.get();
            }
        } catch (RuntimeException halt) {
            // goes on
        }
        t.start();
        try {
            t.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
