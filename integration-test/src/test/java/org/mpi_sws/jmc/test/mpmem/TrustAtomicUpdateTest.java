package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.estimation.dag.DagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.dag.DagEstimator;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;

/** With the agent option {@code readValues}, trust explores the orders of atomic updates. */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TrustAtomicUpdateTest {

    /** An update by main and by another thread: each of them can be the first. */
    private static Supplier<Object> update(String type) {
        switch (type) {
            case "increment":
                AtomicInteger number = new AtomicInteger();
                return number::incrementAndGet;
            case "add":
                AtomicLong sum = new AtomicLong();
                return () -> sum.getAndAdd(2);
            case "compareAndSet":
                AtomicInteger cell = new AtomicInteger();
                return () -> cell.compareAndSet(0, 1);
            case "field":
                int[] field = {0};
                return () -> ++field[0];
            case "boolean":
                AtomicBoolean flag = new AtomicBoolean();
                return () -> flag.compareAndSet(false, true);
            default:
                AtomicReference<String> reference = new AtomicReference<>("none");
                return () -> reference.getAndSet("some");
        }
    }

    @ParameterizedTest
    @CsvSource({
        "increment, FIFO", "increment, LIFO", "increment, RANDOM", "add, FIFO", "add, LIFO",
        "compareAndSet, FIFO", "compareAndSet, LIFO", "boolean, FIFO", "boolean, LIFO",
        "reference, FIFO", "reference, LIFO"
    })
    void eachUpdateCanBeTheFirst(String type, SchedulingPolicy policy) throws Exception {
        assertEquals("true", System.getProperty("jmc.agent.readValues"));
        Set<String> seen = new TreeSet<>();
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(1000)
                                .seed(1L)
                                .reportPath("build/test-results/trust-atomic-update")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "update",
                                () -> {
                                    Supplier<Object> update = update(type);
                                    Thread other = new Thread(update::get);
                                    other.start();
                                    seen.add(String.valueOf(update.get()));
                                    try {
                                        other.join();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }));
        assertEquals(2, seen.size(), seen.toString());
    }

    /** The estimate of each execution; two updates conflict. This estimator refuses the atomic classes. */
    private static List<Float> estimates() throws Exception {
        List<Float> estimates = new ArrayList<>();
        DagEstimator estimator = new DagEstimator();
        run(
                new DagEstimationStrategy(1L, estimator) {
                    @Override
                    public void recordEstimation() {
                        estimates.add(estimator.getExpectedValue());
                        super.recordEstimation();
                    }
                },
                "field");
        return estimates;
    }

    /** The number of different graphs that random executions have. */
    private static String coverage(Path directory) throws Exception {
        run(
                new MeasureGraphCoverageStrategy(
                        new RandomSchedulingStrategy(1L, directory.toString()),
                        MeasureGraphCoverageStrategyConfig.builder()
                                .recordPath(directory.toString())
                                .recordPerIteration()
                                .build()),
                "increment");
        String json = Files.readString(directory.resolve("coverage.json"));
        return json.substring(json.indexOf("\"coverage\""));
    }

    private static void run(SchedulingStrategy strategy, String type) throws Exception {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyConstructor(config -> strategy)
                                .numIterations(50)
                                .reportPath("build/test-results/trust-atomic-update")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "update",
                                () -> {
                                    Supplier<Object> update = update(type);
                                    Thread other = new Thread(update::get);
                                    other.start();
                                    update.get();
                                    try {
                                        other.join();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }));
    }

    /** Made in a check under trust, used in another thread under jmt, which needs the values. */
    @Test
    void anArrayFromAnotherCheckIsRefused() throws Exception {
        List<AtomicReferenceArray<String>> kept = new ArrayList<>();
        check("trust", () -> kept.add(new AtomicReferenceArray<>(1)));
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "jmt",
                                        () -> {
                                            Thread other =
                                                    new Thread(() -> kept.get(0).set(0, "a"));
                                            other.start();
                                            try {
                                                other.join();
                                            } catch (InterruptedException x) {
                                                throw new IllegalStateException(x);
                                            }
                                        }));
        assertTrue(e.getMessage().contains("AtomicReferenceArray"), e.getMessage());
    }

    private static void check(String strategy, JmcFunctionalTestTarget.Target program)
            throws Exception {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(100)
                                .reportPath("build/test-results/trust-atomic-update")
                                .build())
                .check(new JmcFunctionalTestTarget("array", program));
    }

    /** The strategies that build the graph of trust see the same with and without the option. */
    @Test
    void theOptionChangesNoEstimateAndNoCoverage(@TempDir Path with, @TempDir Path without)
            throws Exception {
        List<Float> estimates = estimates();
        String coverage = coverage(with);
        System.setProperty("jmc.agent.readValues", "false");
        try {
            assertEquals(estimates(), estimates);
            assertEquals(coverage(without), coverage);
        } finally {
            System.setProperty("jmc.agent.readValues", "true");
        }
        assertTrue(new HashSet<>(estimates).stream().anyMatch(e -> e > 1), estimates.toString());
        assertTrue(coverage.contains(",2]"), coverage);
    }
}
