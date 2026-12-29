package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /** The task has been stopped by then: what it asks is no part of an execution. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust", "must"})
    void aStoppedTaskThatAsksIsNotRefused(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    try {
                        JmcAssume.assume(false);
                    } finally {
                        new JmcRandom().nextInt(2);
                    }
                });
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
