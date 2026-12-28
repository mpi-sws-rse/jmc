package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A check ends as not supported if a thread that JMC does not control runs code of the program. */
public class UnknownThreadTest {

    /** Stands for a library that is not instrumented and runs a function on a thread of its own. */
    @JmcIgnoreInstrumentation
    static final class Library {
        static void run(Runnable function) {
            Thread thread = new Thread(function, "library");
            // the refusal ends this thread; the check has its record
            thread.setUncaughtExceptionHandler((t, e) -> {});
            thread.start();
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The program. */
    static final class Program {
        int value;

        void writeOnALibraryThread() {
            Library.run(() -> value = 1);
        }

        void yieldOnALibraryThread() {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            Library.run(() -> pool.isTerminated());
            pool.shutdown();
        }

        void noEventOnALibraryThread() {
            Library.run(() -> Math.abs(1));
            value = 2;
        }
    }

    private static void check(String strategy, Runnable program) throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(5)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/jmc-report")
                                .build())
                .check(new JmcFunctionalTestTarget("unknownThread", program::run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void codeOnAnUnknownThreadIsRefused(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(strategy, () -> new Program().writeOnALibraryThread()));
        assertEquals(
                "not supported: code of the program on a thread that JMC does not control (java.lang.Thread \"library\")",
                e.getMessage());
    }

    /** Under random, isTerminated only yields: there is no event. */
    @Test
    @Timeout(60)
    void aYieldOnAnUnknownThreadIsRefused() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check("random", () -> new Program().yieldOnALibraryThread()));
        assertEquals(
                "not supported: code of the program on a thread that JMC does not control (java.lang.Thread \"library\")",
                e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void aThreadThatDoesNothingJmcSeesIsNot(String strategy) throws JmcCheckerException {
        check(strategy, () -> new Program().noEventOnALibraryThread());
    }
}
