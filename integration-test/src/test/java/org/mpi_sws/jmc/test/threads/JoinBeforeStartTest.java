package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToIntFunction;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/** A join of a thread that is not started returns at once, as in Java. */
@JmcIgnoreInstrumentation
public class JoinBeforeStartTest {

    private static final int ITERATIONS = 200;

    /** The results that occur; every iteration has one. */
    private static Set<Integer> results(
            String strategy, ToIntFunction<JoinBeforeStartProgram> program) throws Exception {
        List<Integer> results = new ArrayList<>();
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .reportPath(Files.createTempDirectory("jmc-join").toString())
                                .debug(false)
                                .build());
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
        assertEquals(ITERATIONS, results.size());
        return new TreeSet<>(results);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void neverStarted(String strategy) throws Exception {
        assertEquals(Set.of(0), results(strategy, JoinBeforeStartProgram::neverStarted));
        assertEquals(Set.of(0), results(strategy, JoinBeforeStartProgram::neverStartedInAWorker));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void startedAfterTheJoin(String strategy) throws Exception {
        assertEquals(Set.of(1), results(strategy, JoinBeforeStartProgram::startedAfterTheJoin));
    }

    /** Both orders of the start and the join occur. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void startedByAnother(String strategy) throws Exception {
        assertEquals(Set.of(1, 11), results(strategy, JoinBeforeStartProgram::startedByAnother));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void startedByAnotherBefore(String strategy) throws Exception {
        assertEquals(Set.of(1), results(strategy, JoinBeforeStartProgram::startedByAnotherBefore));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void neverStartedByAnInterrupted(String strategy) throws Exception {
        assertEquals(Set.of(1),
                results(strategy, JoinBeforeStartProgram::neverStartedByAnInterrupted));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void threadRunByAPool(String strategy) throws Exception {
        assertEquals(Set.of(0, 1), results(strategy, JoinBeforeStartProgram::threadRunByAPool));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void tasksOfAPoolAreWaitedFor(String strategy) throws Exception {
        assertEquals(Set.of(11), results(strategy, JoinBeforeStartProgram::inAPool));
    }
}
