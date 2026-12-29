package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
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

    /** Random and pct do not decide a formula, and trust does not decide an asserted one: the program gets an exception where it asks for the answer. */
    @ParameterizedTest
    @CsvSource({"random,question", "random,assertion", "random,message", "pct,question", "pct,assertion", "pct,message",
        "trust,assertion", "trust,message"})
    void aMissingAnswerFailsTheCheck(String strategy, String kind) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(3)
                                .reportPath("build/test-results/caught-strategy-failure")
                                .build());
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> checker.check(new JmcFunctionalTestTarget("question", () -> ask(kind))));
        assertTrue(e.getMessage().contains("not supported by the strategy"), e.getMessage());
    }

    private static void ask(String kind) {
        if (kind.equals("question")) {
            try {
                JmcRuntimeUtils.SymEvent(null);
            } catch (RuntimeException caught) {
                // goes on
            }
            return;
        }
        // Not caught: it ends the thread, and in Java an exception does no more than that.
        Thread thread =
                new Thread(
                        () -> {
                            if (kind.equals("message")) {
                                JmcAssert.check((JmcBooleanFormula) null, "text");
                            } else {
                                JmcAssert.check((JmcBooleanFormula) null);
                            }
                        });
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
