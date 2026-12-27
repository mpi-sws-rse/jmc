package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.TestorStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * Trust does not explore the executions in which a join comes before the start of the thread, so a
 * check ends with an error if there can be one, and explores the others as before.
 */
@JmcIgnoreInstrumentation
public class JoinBeforeStartUnderTrustTest {

    private static final String REFUSED =
            "not supported: joining a thread whose start is not ordered before the join";

    private static JmcCheckerConfiguration.Builder trust(SchedulingPolicy policy)
            throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .schedulingPolicy(policy)
                .numIterations(1000)
                .seed(1L)
                .reportPath(Files.createTempDirectory("jmc-trust-join").toString())
                .debug(false);
    }

    /** The results of all iterations, in increasing order. */
    private static List<Integer> results(
            JmcCheckerConfiguration.Builder config, ToIntFunction<JoinBeforeStartProgram> program)
            throws Exception {
        List<Integer> results = new ArrayList<>();
        JmcModelChecker checker = new JmcModelChecker(config.build());
        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () ->
                        checker.check(
                                new JmcFunctionalTestTarget(
                                        "join-before-start",
                                        () ->
                                                results.add(
                                                        program.applyAsInt(
                                                                new JoinBeforeStartProgram())))));
        return results.stream().sorted().toList();
    }

    private static void refused(
            JmcCheckerConfiguration.Builder config, ToIntFunction<JoinBeforeStartProgram> program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> results(config, program));
        assertTrue(e.toString().contains(REFUSED), e.toString());
    }

    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void neverStarted(SchedulingPolicy policy) throws Exception {
        refused(trust(policy), JoinBeforeStartProgram::neverStarted);
        refused(trust(policy), JoinBeforeStartProgram::neverStartedInAWorker);
        refused(trust(policy), JoinBeforeStartProgram::neverStartedTriedAgain);
        refused(trust(policy), JoinBeforeStartProgram::startedAfterTheJoin);
    }

    /** The pool runs the task, but the thread is not started. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void threadRunByAPool(SchedulingPolicy policy) throws Exception {
        refused(trust(policy), JoinBeforeStartProgram::threadRunByAPool);
    }

    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void startedByAnother(SchedulingPolicy policy) throws Exception {
        refused(trust(policy), JoinBeforeStartProgram::startedByAnother);
    }

    /** The join is not in every execution. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void startedByAnotherAfterARead(SchedulingPolicy policy) throws Exception {
        refused(trust(policy), JoinBeforeStartProgram::startedByAnotherAfterARead);
    }

    /** The start is ordered before the join: every execution is explored, and once. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void orderedStarts(SchedulingPolicy policy) throws Exception {
        assertEquals(
                List.of(1), results(trust(policy), JoinBeforeStartProgram::startedByAnotherBefore));
        assertEquals(
                List.of(1, 2),
                results(trust(policy), JoinBeforeStartProgram::startedByAnotherAndTold));
        assertEquals(
                List.of(1), results(trust(policy), JoinBeforeStartProgram::joinedByTheNextStarted));
        assertEquals(
                List.of(1, 2),
                results(trust(policy), JoinBeforeStartProgram::startedByAnotherUnderALock));
    }

    /** The tasks of a pool are no threads that the program starts. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void tasksOfAPool(SchedulingPolicy policy) throws Exception {
        List<Integer> results = results(trust(policy), JoinBeforeStartProgram::inAPool);
        assertEquals(Set.of(11), Set.copyOf(results));
    }

    private static JmcCheckerConfiguration.Builder estimator(boolean single) throws Exception {
        SchedulingPolicy fifo = SchedulingPolicy.FIFO;
        return trust(fifo)
                .numIterations(20)
                .strategyConstructor(
                        c ->
                                single
                                        ? new TrustEstimationStrategy(
                                                c.getSeed(), fifo, false, c.getReportPath())
                                        : new TestorStrategy(
                                                c.getSeed(), fifo, false, c.getReportPath(), 2));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void underTheEstimators(boolean single) throws Exception {
        refused(estimator(single), JoinBeforeStartProgram::startedByAnother);
        List<Integer> results =
                results(estimator(single), JoinBeforeStartProgram::startedByAnotherBefore);
        assertEquals(Set.of(1), Set.copyOf(results));
    }
}
