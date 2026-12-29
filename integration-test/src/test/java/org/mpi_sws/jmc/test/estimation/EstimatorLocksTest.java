package org.mpi_sws.jmc.test.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.estimation.EstimationCollector;
import org.mpi_sws.jmc.strategies.estimation.dag.DagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.dag.fjDag.FjDagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

import java.nio.file.Path;
import java.util.function.Supplier;

/** The estimators that count the steps of a lock wrong refuse it. Without locks they are right. */
@JmcIgnoreInstrumentation
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class EstimatorLocksTest {

    private static final int TRIALS = 20_000;

    @TempDir private Path reports;

    private JmcModelCheckerReport check(JmcCheckerConfiguration.Builder configuration, String program)
            throws JmcCheckerException {
        return new JmcModelChecker(configuration.seed(1L).reportPath(reports.toString()).build())
                .check(new JmcFunctionalTestTarget(program, () -> EstimatorLocksProgram.run(program)));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ReentrantLock", "tryLock", "synchronized", "AtomicInteger", "AtomicReference",
                "ConcurrentHashMap"
            })
    void aLockIsRefused(String program) {
        for (String estimator : new String[] {"pestor", "fj-pestor", "abs-dag-estimation"}) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    check(
                                            new JmcCheckerConfiguration.Builder()
                                                    .strategyType(estimator)
                                                    .numIterations(5),
                                            program),
                            estimator);
            assertEquals(
                    "not supported: a lock, a monitor or an atomic variable under pestor, fj-pestor or"
                            + " abs-dag-estimation: the estimate would be wrong",
                    e.getMessage(),
                    estimator);
        }
    }

    /** The mean of the trials is near the number of executions that trust explores. */
    @ParameterizedTest
    @CsvSource({
        "increment, 4", "store buffering, 3", "volatile field, 3", "three writers, 6"
    })
    void withoutLocksForkJoinPestorIsRight(String program, int executions) throws Exception {
        JmcModelCheckerReport exact =
                check(
                        new JmcCheckerConfiguration.Builder().strategyType("trust").numIterations(1000),
                        program);
        assertEquals(executions, exact.getTotalIterations());

        FjDagEstimationStrategy strategy = new FjDagEstimationStrategy(1L);
        assertEquals(executions, mean(program, strategy, strategy::getEstimationCollector), 0.1 * executions);
    }

    /** Its variance is large: 20,000 trials are not enough for the three writers. */
    @ParameterizedTest
    @CsvSource({"increment, 4", "store buffering, 3", "volatile field, 3"})
    void withoutLocksPestorIsRight(String program, int executions) throws Exception {
        DagEstimationStrategy strategy = new DagEstimationStrategy(1L);
        assertEquals(executions, mean(program, strategy, strategy::getEstimationCollector), 0.25 * executions);
    }

    /** Some walks of this estimator end in a graph of no execution, as in store buffering. */
    @ParameterizedTest
    @CsvSource({
        "increment, 4", "store buffering, 3", "volatile field, 3", "three writers, 6", "ReentrantLock, 2",
        "synchronized, 2", "AtomicInteger, 2", "ConcurrentHashMap, 2"
    })
    void trustEstimationIsRight(String program, int executions) throws Exception {
        TrustEstimationStrategy strategy =
                new TrustEstimationStrategy(1L, SchedulingPolicy.FIFO, false, reports.toString());
        check(
                new JmcCheckerConfiguration.Builder()
                        .strategyConstructor(configuration -> strategy)
                        .numIterations(5000),
                program);
        assertEquals(executions, strategy.getEstimationCollector().finalEstimate(), 0.1 * executions);
    }

    private double mean(String program, SchedulingStrategy strategy, Supplier<EstimationCollector> estimates)
            throws JmcCheckerException {
        check(
                new JmcCheckerConfiguration.Builder()
                        .strategyConstructor(configuration -> strategy)
                        .numIterations(TRIALS),
                program);
        assertEquals(TRIALS, estimates.get().trialCount());
        return estimates.get().finalEstimate();
    }
}
