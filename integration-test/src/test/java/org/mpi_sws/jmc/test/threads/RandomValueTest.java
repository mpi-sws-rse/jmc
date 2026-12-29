package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;

/** A {@link JmcRandom} gets its values from the strategy, or the check fails. */
public class RandomValueTest {

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void theStrategyGivesTheValue(String strategy) throws Exception {
        check(strategy, () -> assertTrue(new JmcRandom().nextInt(2) < 2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void aFailureForOneValueIsFound(String strategy) {
        JmcCheckerException e = failure(strategy, RandomValueTest::failForOne);
        assertTrue(String.valueOf(e.getCause()).contains("one"), String.valueOf(e.getCause()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "must"})
    void withoutAValueTheCheckIsRefused(String strategy) {
        JmcCheckerException e = failure(strategy, () -> new JmcRandom().nextInt(2));
        assertTrue(e.getMessage().contains("not supported by the strategy"), e.getMessage());
        assertTrue(e.getMessage().contains("RANDOM_VALUE"), e.getMessage());
        // A refusal, not a failure of the program.
        assertInstanceOf(JmcUnsupportedEventException.class, e.getCause());
        assertFalse(e.getMessage().contains("failed"), e.getMessage());
    }

    /** A thread that an assumption has halted writes the number, and main reads it. */
    private static void writeOfAHaltedThread() {
        int[] number = new int[1];
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                number[0] = new JmcRandom().nextInt(2);
                            }
                        });
        thread.start();
        if (number[0] == 1) {
            throw new AssertionError("one");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void theNumberOfAHaltedThreadIsTheStrategys(String strategy) {
        JmcCheckerException e = failure(strategy, RandomValueTest::writeOfAHaltedThread);
        assertTrue(String.valueOf(e.getCause()).contains("one"), String.valueOf(e.getCause()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "must"})
    void theNumberOfAHaltedThreadIsRefused(String strategy) {
        JmcCheckerException e =
                failure(
                        strategy,
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                new JmcRandom().nextInt(2);
                            }
                        });
        assertInstanceOf(JmcUnsupportedEventException.class, e.getCause());
        assertTrue(e.getMessage().contains("RANDOM_VALUE"), e.getMessage());
    }

    @Test
    void theWriteOfAHaltedThreadIsRefused() {
        JmcCheckerException e = failure("trust", RandomValueTest::writeOfAHaltedThread);
        assertInstanceOf(JmcUnsupportedEventException.class, e.getCause());
    }

    /** The thread waits for ever and is released when the execution has ended: nobody sees the number. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void afterTheEndOfTheExecutionNothingIsRefused(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    Object monitor = new Object();
                    Thread thread =
                            new Thread(
                                    () -> {
                                        try {
                                            synchronized (monitor) {
                                                monitor.wait();
                                            }
                                        } catch (InterruptedException e) {
                                            throw new IllegalStateException(e);
                                        } finally {
                                            new JmcRandom().nextInt(2);
                                        }
                                    });
                    thread.start();
                });
    }

    /** A halted task that catches its halt and asks again and again still ends for the number of events. */
    @Test
    void aLoopOfAHaltedTaskEnds() {
        JmcCheckerConfiguration.Builder config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(1)
                        .maxEvents(200)
                        .reportPath("build/test-results/random-value");
        JmcCheckerException e =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(60),
                        () ->
                                assertThrows(
                                        JmcCheckerException.class,
                                        () ->
                                                new JmcModelChecker(config.build())
                                                        .check(
                                                                new JmcFunctionalTestTarget(
                                                                        "loop",
                                                                        RandomValueTest::askForEver))));
        assertTrue(e.getMessage().contains("The check is incomplete"), e.getMessage());
    }

    private static void askForEver() {
        while (true) {
            try {
                new JmcRandom().nextInt(2);
            } catch (RuntimeException e) {
                // Goes on, as a program can.
            }
        }
    }

    private static void failForOne() {
        if (new JmcRandom().nextInt(2) == 1) {
            throw new AssertionError("one");
        }
    }

    private static JmcCheckerException failure(String strategy, Runnable program) {
        return assertThrows(JmcCheckerException.class, () -> check(strategy, program));
    }

    private static void check(String strategy, Runnable program) throws Exception {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(100)
                                .reportPath("build/test-results/random-value")
                                .build())
                .check(new JmcFunctionalTestTarget("value", program::run));
    }
}
