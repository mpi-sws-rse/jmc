package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * A choice, a send, a receive and a failed assumption of the message-passing API end the check under a strategy that
 * cannot handle them, wherever the program makes them and whatever it does with the exception.
 */
public class RefusedEventsTest {

    record Ping() implements MpMessage {}

    private static List<String> operations() {
        return List.of("choice", "send", "recv", "assume");
    }

    private static List<String> places() {
        return List.of("main", "thread", "pool");
    }

    private static String event(String operation) {
        return switch (operation) {
            case "choice" -> "ND_EVENT";
            case "send" -> "MP_SEND_EVENT";
            default -> "MP_RECV_REQUEST_EVENT";
        };
    }

    private static void operate(String operation) {
        // Not CommunicationModel.P2P: some estimators end with an error at a static field that was never written.
        CommunicationModel p2p = CommunicationModel.valueOf("P2P");
        switch (operation) {
            case "choice" -> Nondet.chooseBoolean();
            case "send" -> Channel.send(p2p, Tid.of(1L), new Ping());
            case "recv" -> Channel.tryRecv(p2p);
            default -> MpProcess.assume(false);
        }
    }

    private static void program(String operation, String place, boolean caught) {
        Runnable body =
                () -> {
                    try {
                        operate(operation);
                    } catch (RuntimeException e) {
                        if (!caught) {
                            throw e;
                        }
                    }
                };
        switch (place) {
            case "main" -> body.run();
            case "thread" -> {
                Thread thread = new Thread(body);
                thread.start();
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            default -> {
                ExecutorService pool = Executors.newFixedThreadPool(1);
                Future<?> task = pool.submit(body);
                pool.shutdown();
                try {
                    task.get();
                } catch (InterruptedException | ExecutionException e) {
                    // what the task has thrown stays in its future
                }
            }
        }
    }

    private static JmcCheckerConfiguration.Builder configuration(String strategy) {
        return new JmcCheckerConfiguration.Builder()
                .strategyType(strategy)
                .numIterations(5)
                .seed(1L)
                .reportPath("build/test-results/refused-events");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "trust", "random", "pct", "fair-pct", "pestor", "abs-dag-estimation", "fj-pestor",
                "trust-estimation", "wg-trust-estimation"
            })
    void endsTheCheck(String strategy) {
        for (String operation : operations()) {
            for (String place : places()) {
                for (boolean caught : new boolean[] {false, true}) {
                    String row = strategy + " " + operation + " " + place + " " + caught;
                    JmcCheckerException e =
                            assertThrows(
                                    JmcCheckerException.class,
                                    () ->
                                            new JmcModelChecker(configuration(strategy).build())
                                                    .check(
                                                            new JmcFunctionalTestTarget(
                                                                    row, () -> program(operation, place, caught))),
                                    row);
                    assertTrue(
                            String.valueOf(e.getMessage()).startsWith(event(operation) + " is not supported by "),
                            row + ": " + e.getMessage());
                }
            }
        }
    }

    /**
     * A task that an assumption has stopped sends in its clean-up code. The other tasks go on and can see what is
     * missing.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void isRecordedAfterTheTaskWasStopped(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> stoppedTaskCleansUp(strategy, () -> () -> operate("send")));
        assertTrue(e.getMessage().startsWith("MP_SEND_EVENT is not supported by "), e.getMessage());
    }

    /** As before, with a call that trust refuses. */
    @Test
    void refusedCallIsRecordedAfterTheTaskWasStopped() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                stoppedTaskCleansUp(
                                        "trust",
                                        () -> {
                                            ReentrantLock lock = new ReentrantLock();
                                            return lock::isLocked;
                                        }));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    /** {@code program} is called by main and gives what the stopped task does in its clean-up code. */
    private static void stoppedTaskCleansUp(String strategy, Supplier<Runnable> program) throws JmcCheckerException {
        new JmcModelChecker(configuration(strategy).build())
                .check(
                        new JmcFunctionalTestTarget(
                                "stopped",
                                () -> {
                                    Runnable cleanUp = program.get();
                                    Thread thread =
                                            new Thread(
                                                    () -> {
                                                        try {
                                                            JmcAssume.assume(false);
                                                        } finally {
                                                            cleanUp.run();
                                                        }
                                                    });
                                    thread.start();
                                    try {
                                        thread.join();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }));
    }

    /**
     * A task that an assumption stops keeps its worker for ever, but a pool with a free worker runs
     * the other tasks. JMC can give them to the stopped worker, and what they are refused counts.
     */
    private static void afterAStoppedTask(int workers, Runnable next) {
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        pool.execute(() -> JmcAssume.assume(false));
        try {
            if (workers > 1) {
                pool.submit(() -> 0).get();
            }
            pool.submit(next).get();
        } catch (InterruptedException | ExecutionException e) {
            // what the task has thrown stays in its future
        }
        pool.shutdown();
    }

    @ParameterizedTest
    @CsvSource({"random, 1", "random, 2", "pct, 1", "pct, 2"})
    void isRecordedInTheTaskAfterAStoppedOne(String strategy, int workers) {
        assertThrows(
                JmcCheckerException.class,
                () ->
                        new JmcModelChecker(configuration(strategy).build())
                                .check(
                                        new JmcFunctionalTestTarget(
                                                "refusal",
                                                () -> afterAStoppedTask(workers, () -> operate("choice")))));
    }

    /** A stopped task gets no interrupt from a wait that is refused: the loop would never end. */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aWaitInTheCleanUpOfAStoppedTaskEnds() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                stoppedTaskCleansUp(
                                        "trust",
                                        () -> {
                                            Object monitor = new Object();
                                            return () -> waitForEver(monitor);
                                        }));
        assertTrue(e.getMessage().contains("java.lang.Object.wait()"), e.getMessage());
    }

    private static void waitForEver(Object monitor) {
        synchronized (monitor) {
            while (true) {
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    // goes on
                }
            }
        }
    }

    /** What the program does with the exception it catches does not change the error of the check. */
    @Test
    void errorNamesTheRefusedEvent() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(configuration("random").build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "changed",
                                                        () -> {
                                                            try {
                                                                operate("choice");
                                                            } catch (RuntimeException caught) {
                                                                caught.addSuppressed(new Error("of the program"));
                                                            }
                                                        })));
        assertEquals("ND_EVENT is not supported by RandomSchedulingStrategy", e.getMessage());
        Throwable last = e;
        while (last.getCause() != null) {
            last = last.getCause();
        }
        // by name: this class is instrumented, and must not read a static field between two checks
        assertEquals("ND_EVENT", ((JmcUnsupportedEventException) last).type().name());
        assertEquals(0, last.getSuppressed().length);
    }

    /** The strategies for message passing answer the choice in a process. */
    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-random", "mp-state"})
    void isAnsweredByTheStrategiesForMessagePassing(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(configuration(strategy).numIterations(100).build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "answered",
                                                        () ->
                                                                MpProcess.spawn(
                                                                                "chooser",
                                                                                () -> {
                                                                                    if (Nondet.chooseBoolean()) {
                                                                                        throw new AssertionError(
                                                                                                "chosen");
                                                                                    }
                                                                                })
                                                                        .await())));
        assertTrue(String.valueOf(e.getMessage()).contains("chosen"), e.getMessage());
    }
}
