package org.mpi_sws.jmc.test.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** An estimator draws from the seed of the check: the same seed gives the same estimate in every trial. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class EstimatorSeedTest {

    private static final int TRIALS = 20;

    /** Three threads that write and then read one variable without a lock: every estimator takes it. */
    private static final class Program {
        private int x;

        void run() {
            Thread[] threads = new Thread[3];
            for (int i = 0; i < threads.length; i++) {
                int value = i + 1;
                threads[i] = new Thread(() -> writeAndRead(value));
            }
            for (Thread thread : threads) {
                thread.start();
            }
            for (Thread thread : threads) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        private int writeAndRead(int value) {
            x = value;
            return x;
        }
    }

    /** The estimators write their results into this directory, whatever the configuration says. */
    private static final String REPORTS = "build/test-results/jmc-report";

    /** The estimates of the trials of one check, in their order. */
    private static List<String> estimates(String strategy, String file, long seed)
            throws JmcCheckerException, IOException {
        Path results = Path.of(REPORTS, file);
        Files.deleteIfExists(results);
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(TRIALS)
                                .seed(seed)
                                .reportPath(REPORTS)
                                .build())
                .check(new JmcFunctionalTestTarget("seed", () -> new Program().run()));
        return Files.readAllLines(results);
    }

    @ParameterizedTest
    @CsvSource({
        "trust-estimation, trust-estimation-result.txt",
        "wg-trust-estimation, wg-trust-estimation-result.txt",
        "testor, testor-estimation-result.txt",
        "pestor, pestor-result.txt",
        "fj-pestor, fj-pestor-result.txt"
    })
    void theSameSeedGivesTheSameEstimates(String strategy, String file) throws Exception {
        Set<List<String>> different = new HashSet<>();
        for (long seed = 1; seed <= 5; seed++) {
            List<String> first = estimates(strategy, file, seed);
            assertEquals(first, estimates(strategy, file, seed), strategy + ", seed " + seed);
            different.add(first);
            assertTrue(
                    new HashSet<>(first).size() > 1,
                    strategy + ", seed " + seed + ": every trial has the same estimate: " + first);
        }
        assertTrue(different.size() > 1, strategy + ": the seed has no effect: " + different);
    }
}
