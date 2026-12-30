package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** The agent leaves a class with a finalizer as it is: a check that uses one is not complete. */
public class FinalizerClassTest {

    /** A counter without a lock. */
    static class Counter {
        int n;

        void add() {
            int old = n;
            n = old + 1;
        }
    }

    /** The same with a finalizer. */
    static class WithFinalizer {
        int n;

        void add() {
            int old = n;
            n = old + 1;
        }

        @SuppressWarnings({"checkstyle:NoFinalizer", "deprecation", "removal"})
        @Override
        protected void finalize() {}
    }

    private static final WithFinalizer BEFORE = new WithFinalizer();

    private static final String REASON =
            "the code of the class " + WithFinalizer.class.getName() + " is not tracked, because it has a finalizer";

    private static void twice(Runnable add) {
        Thread other = new Thread(add);
        other.start();
        add.run();
        try {
            other.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String incomplete(String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(100).seed(1L).build();
        return new JmcModelChecker(config).check(new JmcFunctionalTestTarget("finalizer", program)).getIncomplete();
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aCheckThatUsesTheClassIsIncomplete(String strategy) throws JmcCheckerException {
        assertEquals(REASON, incomplete(strategy, () -> twice(new WithFinalizer()::add)));
        assertEquals(REASON, incomplete(strategy, () -> twice(BEFORE::add)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void withoutTheClassNothingIsSaid(String strategy) throws JmcCheckerException {
        assertEquals(null, incomplete(strategy, () -> twice(() -> {})));
        assertThrows(
                JmcCheckerException.class,
                () ->
                        incomplete(
                                strategy,
                                () -> {
                                    Counter counter = new Counter();
                                    twice(counter::add);
                                    if (counter.n != 2) {
                                        throw new AssertionError("a lost update");
                                    }
                                }));
    }
}
