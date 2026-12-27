package org.mpi_sws.jmc.test.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;

/** The bound on the events of one execution: a program that never ends is reported as incomplete. */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class EventBoundTest {

    private static JmcModelCheckerReport check(
            String strategy, long maxEvents, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10)
                        .seed(1L)
                        .maxEvents(maxEvents)
                        .build();
        return new JmcModelChecker(config).check(new JmcFunctionalTestTarget("bound", program));
    }

    private static void assertIncomplete(
            String thread, String strategy, JmcFunctionalTestTarget.Target program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, 500, program));
        assertTrue(e.getMessage().startsWith("The check is incomplete"), e.getMessage());
        assertTrue(e.getMessage().contains(thread), e.getMessage());
        assertTrue(!(e.getCause() instanceof AssertionError), "not a failure of the program");
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void joinedThreadThatNeverEnds(String strategy) {
        assertIncomplete(
                "(task 3)",
                strategy,
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    Thread ends = new Thread(() -> x.set(1));
                    Thread loops =
                            new Thread(
                                    () -> {
                                        while (x.get() < 2) {
                                            // waits for a write that nobody does
                                        }
                                    });
                    ends.start();
                    loops.start();
                    join(ends);
                    join(loops);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void mainThatNeverEnds(String strategy) {
        assertIncomplete(
                "(task 1)",
                strategy,
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    while (x.get() < 2) {
                        // as above
                    }
                });
    }

    /** What main makes of its halt is not a failure of the program. */
    @Test
    void mainThatTurnsItsHaltIntoAFailure() {
        assertIncomplete(
                "(task 1)",
                "random",
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    try {
                        while (x.get() < 2) {
                            // as above
                        }
                    } catch (RuntimeException e) {
                        throw new AssertionError(e);
                    }
                });
    }

    /** A program that catches every exception and goes on does not keep the check from ending. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void mainThatCatchesItsHaltAndGoesOn(String strategy) {
        assertIncomplete(
                "(task 1)",
                strategy,
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    while (true) {
                        try {
                            x.get();
                        } catch (RuntimeException e) {
                            // goes on
                        }
                    }
                });
    }

    /** Passed by an event without a scheduling step after it: the end is reached, but not in the bound. */
    @Test
    void executionThatEndsJustBeyondTheBound() throws JmcCheckerException {
        JmcFunctionalTestTarget.Target program =
                () -> {
                    for (int i = 0; i < 20; i++) {
                        JmcRuntime.updateEvent(
                                new JmcRuntimeEvent.Builder()
                                        .type(JmcRuntimeEvent.Type.READ_EVENT)
                                        .taskId(1L)
                                        .param("owner", "x")
                                        .param("name", "x")
                                        .param("descriptor", "I")
                                        .param("instance", EventBoundTest.class)
                                        .build());
                    }
                };
        assertThrows(JmcCheckerException.class, () -> check("random", 15, program));
        check("random", 100, program);
    }

    /** Main catches its halt and starts a thread, which waits for the turn of the new thread. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void mainThatCatchesItsHaltAndStartsAThread(String strategy) {
        assertIncomplete("(task 1)", strategy, EventBoundTest::catchesItsHaltAndStarts);
    }

    /** Interrupts the calling thread; not instrumented, so that JMC does not see the call. */
    @JmcIgnoreInstrumentation
    static final class CallingThread {

        private CallingThread() {}

        /** Sets the interrupt flag of the calling thread. */
        static void interruptItself() {
            Thread.currentThread().interrupt();
        }

        /** Fails if the interrupt flag of the calling thread is not set; leaves it as it is. */
        static void requireInterrupted() {
            if (!Thread.currentThread().isInterrupted()) {
                throw new AssertionError("the thread is not interrupted");
            }
        }
    }

    /** An interrupted thread runs no scheduling step, except one that ends the execution. */
    @Test
    void interruptedThreadThatPassesTheBound() {
        assertIncomplete(
                "(task 2)",
                "random",
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    Thread t =
                            new Thread(
                                    () -> {
                                        for (int i = 0; i < 600; i++) {
                                            // passes the bound without a scheduling step
                                            JmcRuntime.updateEvent(
                                                    new JmcRuntimeEvent.Builder()
                                                            .type(JmcRuntimeEvent.Type.READ_EVENT)
                                                            .taskId(2L)
                                                            .build());
                                        }
                                        CallingThread.interruptItself();
                                        CallingThread.requireInterrupted();
                                        x.get();
                                    });
                    t.start();
                    join(t);
                });
    }

    private static void catchesItsHaltAndStarts() {
        AtomicInteger x = new AtomicInteger(0);
        Thread t = new Thread(() -> x.set(1));
        try {
            for (int i = 0; i < 1000; i++) {
                x.get();
            }
        } catch (RuntimeException e) {
            // goes on
        }
        t.start();
        join(t);
    }

    /** A replay that is cut short is not a replay that passed. */
    @Test
    void replayThatIsCutShort() {
        class Replay extends RandomSchedulingStrategy implements ReplayableSchedulingStrategy {
            Replay() {
                super(1L, "build/test-results/jmc-report");
            }

            @Override
            public void recordTrace() {}

            @Override
            public void replayRecordedTrace() {}
        }

        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                new JmcCheckerConfiguration.Builder()
                                                        .strategyConstructor(c -> new Replay())
                                                        .numIterations(1)
                                                        .maxEvents(500)
                                                        .build())
                                        .replay(
                                                new JmcFunctionalTestTarget(
                                                        "bound",
                                                        () -> {
                                                            AtomicInteger x = new AtomicInteger(0);
                                                            for (int i = 0; i < 1000; i++) {
                                                                x.set(i);
                                                            }
                                                        })));
        assertTrue(e.getMessage().startsWith("The check is incomplete"), e.getMessage());
    }

    /** A failure of the program after a long execution within the bound stays the verdict. */
    @Test
    void failureWithinTheBound() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "random",
                                        500,
                                        () -> {
                                            AtomicInteger x = new AtomicInteger(0);
                                            for (int i = 0; i < 100; i++) {
                                                x.set(i);
                                            }
                                            throw new AssertionError("of the program");
                                        }));
        assertTrue(e.getMessage().contains("of the program"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void executionWithinTheBound(String strategy) throws JmcCheckerException {
        JmcModelCheckerReport report =
                check(
                        strategy,
                        500,
                        () -> {
                            AtomicInteger x = new AtomicInteger(0);
                            for (int i = 0; i < 100; i++) {
                                x.set(i);
                            }
                        });
        assertEquals("trust".equals(strategy) ? 1 : 10, report.getTotalIterations());
    }
}
