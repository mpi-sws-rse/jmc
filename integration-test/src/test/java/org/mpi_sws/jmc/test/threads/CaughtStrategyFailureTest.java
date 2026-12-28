package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** A failure of the strategy fails the check, also if the program catches it. */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CaughtStrategyFailureTest {

    private static final int MARK = 4711;

    /** Random, but it fails on the write of the marked value. */
    @JmcIgnoreInstrumentation
    private static final class FailsAtTheMark extends RandomSchedulingStrategy {
        FailsAtTheMark() {
            super(1L, "build/test-results/caught-strategy-failure");
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            if (event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT
                    && Integer.valueOf(MARK).equals(event.getParam("newValue"))) {
                throw new IllegalStateException("the strategy is broken");
            }
            super.updateEvent(event);
        }
    }

    static final class Cell {
        int value;
    }

    private static void writeAndCatch() {
        try {
            new Cell().value = MARK;
        } catch (RuntimeException caught) {
            // goes on
        }
    }

    private static void run(String kind) {
        Runnable task = CaughtStrategyFailureTest::writeAndCatch;
        try {
            switch (kind) {
                case "submit" -> Executors.newFixedThreadPool(1).submit(task).get();
                case "schedule" ->
                        Executors.newScheduledThreadPool(1)
                                .schedule(task, 1, TimeUnit.MILLISECONDS)
                                .get();
                case "thread" -> {
                    Thread thread = new Thread(task);
                    thread.start();
                    thread.join();
                }
                default -> task.run();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"submit", "schedule", "thread", "main"})
    void theCheckFails(String kind) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyConstructor(c -> new FailsAtTheMark())
                                .numIterations(3)
                                .build());
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> checker.check(new JmcFunctionalTestTarget("caught", () -> run(kind))));
        assertTrue(e.getMessage().contains("the strategy is broken"), e.getMessage());
    }

    /** Random does not answer a symbolic question: the program gets an exception where it asks for the answer. */
    @Test
    void aMissingAnswerFailsTheCheck() throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder().strategyType("random").numIterations(3).build());
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> checker.check(new JmcFunctionalTestTarget("question", CaughtStrategyFailureTest::askAndCatch)));
        assertTrue(e.getMessage().contains("not supported by the strategy"), e.getMessage());
    }

    private static void askAndCatch() {
        try {
            JmcRuntimeUtils.SymEvent(null);
        } catch (RuntimeException caught) {
            // goes on
        }
    }
}
