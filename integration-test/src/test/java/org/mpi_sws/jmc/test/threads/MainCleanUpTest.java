package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/** What the clean-up of main throws after an assumption has stopped main is no failure. */
class MainCleanUpTest {

    private static final int ITERATIONS = 20;

    private static JmcModelCheckerReport run(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .reportPath("build/test-results/main-clean-up")
                                .build())
                .check(new JmcFunctionalTestTarget("clean-up", program::run));
    }

    private static void assertSameAsWithoutCleanUp(String strategy, JmcModelCheckerReport report)
            throws Exception {
        JmcModelCheckerReport plain = run(strategy, () -> JmcAssume.assume(false));
        assertEquals(plain.getTotalIterations(), report.getTotalIterations(), "executions");
        assertEquals(plain.getBlockedIterations(), report.getBlockedIterations(), "blocked");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anExceptionOfTheCleanUpIsNoFailure(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                throwException();
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anAssertionOfTheCleanUpIsNoFailure(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                throwError();
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    /** The clean-up uses an operation that the strategy does not support, and catches that or not. */
    @ParameterizedTest
    @CsvSource({"random, true", "random, false", "pct, true", "pct, false"})
    void aRefusedOperationOfTheCleanUpIsNoFailure(String strategy, boolean caught) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                try {
                                    Nondet.chooseBoolean();
                                } catch (RuntimeException e) {
                                    if (!caught) {
                                        throw e;
                                    }
                                }
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    /** The clean-up of a failed assertion never ends, so the assertion does not leave main. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aFailureWhoseCleanUpIsStoppedIsNoFailure(String strategy) throws Exception {
        JmcModelCheckerReport report =
                run(
                        strategy,
                        () -> {
                            try (Resource resource = () -> JmcAssume.assume(false)) {
                                throwError();
                            }
                        });
        assertSameAsWithoutCleanUp(strategy, report);
    }

    private interface Resource extends AutoCloseable {
        @Override
        void close();
    }

    /** The same clean-up is reported if the assumption holds. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void theCleanUpOfARunningMainIsReported(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                run(
                                        strategy,
                                        () -> {
                                            try {
                                                JmcAssume.assume(true);
                                            } finally {
                                                throwException();
                                            }
                                        }));
        assertEquals("clean-up", e.getMessage());
    }

    /** Throws what it is given on a write of a stopped task, up to a number of times. */
    @JmcIgnoreInstrumentation
    private static final class FailingAtWrites extends RandomSchedulingStrategy {
        private final RuntimeException error;
        private int left;

        private FailingAtWrites(String reportPath, RuntimeException error, int times) {
            super(1L, reportPath);
            this.error = error;
            this.left = times;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            super.updateEvent(event);
            if (event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT
                    && JmcRuntime.isTaskHalted()
                    && left > 0) {
                left--;
                throw error;
            }
        }
    }

    /**
     * Checks a program whose clean-up writes after the stop of main.
     *
     * @param throwsAfterwards whether the clean-up then throws an exception of its own
     * @return how often the program has run
     */
    private static int runsWithAWriteInTheCleanUp(
            RuntimeException ofStrategy, int times, boolean throwsAfterwards) throws Exception {
        int[] runs = {0};
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyConstructor(
                                        c -> new FailingAtWrites(c.getReportPath(), ofStrategy, times))
                                .numIterations(ITERATIONS)
                                .reportPath("build/test-results/main-clean-up")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "clean-up",
                                () -> {
                                    runs[0]++;
                                    AtomicInteger x = new AtomicInteger();
                                    try {
                                        JmcAssume.assume(false);
                                    } finally {
                                        try {
                                            x.set(1);
                                        } finally {
                                            if (throwsAfterwards) {
                                                throwException();
                                            }
                                        }
                                    }
                                }));
        return runs[0];
    }

    /** An execution that the strategy gives up during the clean-up is run again and not counted. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aReexecutionAskedForInTheCleanUpIsNotCounted(boolean throwsAfterwards) throws Exception {
        assertEquals(
                ITERATIONS + 3,
                runsWithAWriteInTheCleanUp(
                        HaltExecutionException.reexecutionNeeded(), 3, throwsAfterwards));
    }

    /** A defect of the strategy is not hidden by the stop of main. */
    @Test
    void anErrorOfTheStrategyInTheCleanUpFailsTheCheck() {
        assertThrows(
                JmcCheckerException.class,
                () -> runsWithAWriteInTheCleanUp(new IllegalStateException("defect"), 1, false));
    }

    private static void throwException() {
        throw new IllegalStateException("clean-up");
    }

    private static void throwError() {
        throw new AssertionError("clean-up");
    }
}
