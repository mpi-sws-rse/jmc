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
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.estimation.EstimationCollector;
import org.mpi_sws.jmc.strategies.estimation.dag.DagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.dag.fjDag.FjDagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.TestorStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

import java.nio.file.Path;
import java.util.function.Supplier;

/** Three estimators count the steps of a lock wrong and refuse it. pestor and fj-pestor are right without locks. */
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
                    "not supported: a lock under pestor, fj-pestor or abs-dag-estimation, also that of a monitor,"
                            + " an atomic variable or a concurrent collection: the estimate would be wrong",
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

    /** Some walks of trust-estimation end in a graph of no execution, as in store buffering. */
    @ParameterizedTest
    @CsvSource({
        "increment, 4", "store buffering, 3", "volatile field, 3", "three writers, 6", "ReentrantLock, 2",
        "synchronized, 2", "AtomicInteger, 2", "ConcurrentHashMap, 2", "one thread, 1", "a lock each, 1",
        "waits for a lock, 4"
    })
    void theEstimatorsOfTrustAreRight(String program, int executions) throws Exception {
        for (SchedulingPolicy policy : new SchedulingPolicy[] {SchedulingPolicy.FIFO, SchedulingPolicy.LIFO}) {
            Trust trust = new Trust(policy, reports);
            assertEquals(executions, estimate(program, trust, trust::getEstimationCollector), 0.1 * executions);
            assertEquals(0, trust.replaced, "revisits that took the place of the chosen one");
            Testor testor = new Testor(policy, reports);
            assertEquals(executions, estimate(program, testor, testor::getEstimationCollector), 0.1 * executions);
            assertEquals(0, testor.replaced, "revisits that took the place of the chosen one");
        }
    }

    private double estimate(String program, SchedulingStrategy strategy, Supplier<EstimationCollector> estimates)
            throws JmcCheckerException {
        check(
                new JmcCheckerConfiguration.Builder()
                        .strategyConstructor(configuration -> strategy)
                        .numIterations(1500),
                program);
        return estimates.get().finalEstimate();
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

    /** Counts the events after which more than the chosen revisit is left. */
    @JmcIgnoreInstrumentation
    private static final class Trust extends TrustEstimationStrategy {
        private int replaced;

        Trust(SchedulingPolicy policy, Path reports) {
            super(1L, policy, false, reports.toString());
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            super.updateEvent(event);
            if (!algoInstance.isStackEmpty() && algoInstance.getExplorationStack().size() > 1) {
                replaced++;
            }
        }
    }

    /** As {@link Trust}. */
    @JmcIgnoreInstrumentation
    private static final class Testor extends TestorStrategy {
        private int replaced;

        Testor(SchedulingPolicy policy, Path reports) {
            super(1L, policy, false, reports.toString(), 2);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            super.updateEvent(event);
            if (!algoInstance.isStackEmpty() && algoInstance.getExplorationStack().size() > 1) {
                replaced++;
            }
        }
    }
}
