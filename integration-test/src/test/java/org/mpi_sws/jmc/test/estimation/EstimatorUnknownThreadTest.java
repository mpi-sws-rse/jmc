package org.mpi_sws.jmc.test.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Path;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimator;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.Testor;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.TestorStrategy;

/**
 * An estimator of {@code trust} ignores the events of an execution that it has given up for another one.
 * A thread that JMC does not control is refused there too: the runtime does that before the strategy.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class EstimatorUnknownThreadTest {

    @TempDir Path reports;

    /** Stands for a library that is not instrumented and runs a function on a thread of its own. */
    @JmcIgnoreInstrumentation
    private static final class Library {

        /** Whether the estimator had given up the execution in which the function was run last. */
        static volatile boolean givenUp;

        static void run(Runnable function) {
            givenUp = hasGivenUp();
            Thread thread = new Thread(function, "library");
            thread.start();
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        private static boolean hasGivenUp() {
            try {
                if (JmcRuntime.strategy() instanceof TestorStrategy testor) {
                    Field field = TestorStrategy.class.getDeclaredField("testor");
                    field.setAccessible(true);
                    return ((Testor) field.get(testor)).isReExecutionNeeded();
                }
                Field field = TrustEstimationStrategy.class.getDeclaredField("tEst");
                field.setAccessible(true);
                return ((TrustEstimator) field.get(JmcRuntime.strategy())).isReExecutionNeeded();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** One of two threads that take a lock gives work to the library while it holds the lock. */
    private static final class Program {
        private final Object lock = new Object();
        private int x;

        void run() {
            Thread first = new Thread(() -> both(true));
            Thread second = new Thread(() -> both(false));
            first.start();
            second.start();
            try {
                first.join();
                second.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        private void both(boolean library) {
            synchronized (lock) {
                if (library) {
                    Library.run(() -> x = 1);
                }
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"trust-estimation", "wg-trust-estimation", "testor"})
    void aThreadOfALibraryIsRefusedInEveryExecution(String strategy) {
        int givenUp = 0;
        int checks = 0;
        // The estimators draw their samples without the seed, so the number of checks until both cases have come varies.
        for (long seed = 1; seed <= 40 || (givenUp == 0 || givenUp == checks) && seed <= 2000; seed++) {
            JmcCheckerConfiguration.Builder config =
                    new JmcCheckerConfiguration.Builder()
                            .numIterations(5)
                            .strategyType(strategy)
                            .seed(seed)
                            .reportPath(reports.toString());
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    new JmcModelChecker(config.build())
                                            .check(
                                                    new JmcFunctionalTestTarget(
                                                            "library", () -> new Program().run())),
                            strategy + ", seed " + seed);
            assertEquals(
                    "not supported: code of the program on a thread that JMC does not control"
                            + " (java.lang.Thread \"library\")",
                    e.getMessage());
            givenUp += Library.givenUp ? 1 : 0;
            checks++;
        }
        assertTrue(givenUp > 0, "no check has the case that this test is for");
        assertTrue(givenUp < checks, "every check has it: the other case is not tested");
    }
}
