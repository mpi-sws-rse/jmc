package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;

/**
 * Whether the task that a thread runs is halted: {@link JmcRuntime#isTaskHalted}, after {@link
 * JmcRuntime#noteStop} and {@link JmcRuntime#noteNextTask}, and what {@link
 * JmcRuntime#interruptByProgram(Thread, String)} makes of it during a check.
 *
 * <p>A halt counts for the task in which it happens: not for the next task on the same thread, and
 * not in the next iteration.
 *
 * <p>No iteration is started. Each test plays the worker of a pool on a thread of its own, because
 * the runtime keeps the halt per thread.
 */
@Timeout(60)
class TaskHaltedTest {

    /** The report directory of the runtime. */
    private static final String REPORT = "build/test-results/jmc-report";

    /** The name of the refused call. */
    private static final String NAME = "the interrupt";

    /** Sets the runtime up; no check is running. */
    @BeforeEach
    void setUp() {
        JmcRuntime.setup(
                new JmcRuntimeConfiguration.Builder()
                        .strategy(RecStrategy.withoutExecutors())
                        .build());
        JmcRuntime.resetIteration(0);
    }

    /** Ends the check, if a test began one, and tears the runtime down. */
    @AfterEach
    void cleanUp() {
        JmcRefusal.end();
        JmcRuntime.resetIteration(0);
        JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT));
    }

    /** Runs the steps on a new thread, and throws what they throw. */
    private static void onNewThread(Runnable steps) throws Exception {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                steps.run();
                            } catch (Throwable t) {
                                thrown.set(t);
                            }
                        });
        worker.setDaemon(true);
        worker.start();
        worker.join();
        if (thrown.get() instanceof Error error) {
            throw error;
        }
        if (thrown.get() instanceof Exception exception) {
            throw exception;
        }
    }

    /** The interrupt is refused, with the name of the call. */
    private static void assertInterruptRefused() {
        JmcUnsupportedFeatureException thrown =
                assertThrows(
                        JmcUnsupportedFeatureException.class,
                        () -> JmcRuntime.interruptByProgram(Thread.currentThread(), NAME));
        assertEquals("not supported: " + NAME, thrown.getMessage());
    }

    /** A thread that was not told to stop runs no halted task. */
    @Test
    void taskIsNotHaltedWithoutAStop() throws Exception {
        onNewThread(() -> assertFalse(JmcRuntime.isTaskHalted()));
    }

    /** The task that is told to stop is halted. */
    @Test
    void taskIsHaltedAfterAStop() throws Exception {
        onNewThread(
                () -> {
                    JmcRuntime.noteStop();
                    assertTrue(JmcRuntime.isTaskHalted());
                });
    }

    /** The next task on the thread of a halted one is not halted. */
    @Test
    void nextTaskIsNotHalted() throws Exception {
        onNewThread(
                () -> {
                    JmcRuntime.noteStop();
                    JmcRuntime.noteNextTask();
                    assertFalse(JmcRuntime.isTaskHalted());
                });
    }

    /** A halt of the next task counts for that task. */
    @Test
    void nextTaskIsHaltedByItsOwnStop() throws Exception {
        onNewThread(
                () -> {
                    JmcRuntime.noteStop();
                    JmcRuntime.noteNextTask();
                    JmcRuntime.noteStop();
                    assertTrue(JmcRuntime.isTaskHalted());
                });
    }

    /** The first task of a worker can be halted as well. */
    @Test
    void firstTaskOfAWorkerIsHaltedByItsStop() throws Exception {
        onNewThread(
                () -> {
                    JmcRuntime.noteNextTask();
                    JmcRuntime.noteStop();
                    assertTrue(JmcRuntime.isTaskHalted());
                });
    }

    /** A halt ends with its iteration, also if the thread begins no other task. */
    @Test
    void haltEndsWithItsIteration() throws Exception {
        onNewThread(
                () -> {
                    JmcRuntime.noteStop();
                    JmcRuntime.resetIteration(0);
                    assertFalse(JmcRuntime.isTaskHalted());
                });
    }

    /** During a check, the interrupt of a halted task is neither refused nor to be made. */
    @Test
    void interruptOfAHaltedTaskIsNotRefused() throws Exception {
        JmcRefusal.begin();
        onNewThread(
                () -> {
                    JmcRuntime.noteStop();
                    assertFalse(JmcRuntime.interruptByProgram(Thread.currentThread(), NAME));
                    assertNull(JmcRefusal.refused(), "a refusal is recorded");
                });
    }

    /** During a check, the interrupt of the next task on the thread is refused. */
    @Test
    void interruptOfTheNextTaskIsRefused() throws Exception {
        JmcRefusal.begin();
        onNewThread(
                () -> {
                    JmcRuntime.noteStop();
                    JmcRuntime.noteNextTask();
                    assertInterruptRefused();
                });
    }
}
