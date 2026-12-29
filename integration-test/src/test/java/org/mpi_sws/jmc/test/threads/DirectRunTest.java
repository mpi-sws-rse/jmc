package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * A direct call of {@link Thread#run()} is an ordinary call: the body runs as a part of the caller,
 * as in Java, and not as a task of its own.
 */
@JmcIgnoreInstrumentation
public class DirectRunTest {

    /** Of a check under random and pct; enough for the rare results of the programs here. */
    private static final int ITERATIONS = 300;

    private static void check(String strategy, Runnable program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                        .numIterations(strategy.equals("trust") ? 1000 : ITERATIONS)
                        .seed(1L)
                        .reportPath(Files.createTempDirectory("jmc-direct-run").toString())
                        .debug(false)
                        .build();
        JmcModelChecker checker = new JmcModelChecker(config);
        JmcCheckerException[] failure = new JmcCheckerException[1];
        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () -> {
                    try {
                        checker.check(new JmcFunctionalTestTarget("direct-run", program::run));
                    } catch (JmcCheckerException e) {
                        failure[0] = e;
                    }
                });
        if (failure[0] != null) {
            throw failure[0];
        }
    }

    private static int run(String program, boolean direct) {
        DirectRunProgram p = new DirectRunProgram(direct);
        return switch (program) {
            case "alone" -> p.alone();
            case "beside a worker" -> p.besideAWorker();
            case "in workers" -> p.inWorkers();
            case "started later" -> p.startedLater();
            case "runs itself" -> p.runsItself();
            case "runs its superclass" -> p.runsItsSuperclass();
            case "in a pool" -> p.inAPool();
            case "scheduled" -> p.scheduled();
            default -> throw new IllegalArgumentException(program);
        };
    }

    /** The results of all executions, in the order of their values. */
    private static List<Integer> results(String strategy, String program, boolean direct)
            throws Exception {
        List<Integer> results = new ArrayList<>();
        check(strategy, () -> results.add(run(program, direct)));
        return results.stream().sorted().toList();
    }

    /** Trust explores the same executions as for a method call, with these results among them. */
    @ParameterizedTest
    @CsvSource({
        "alone, 3, 3", "beside a worker, 1, 2", "in workers, 1, 2", "started later, 1, 3",
        "runs itself, 1, 3", "runs its superclass, 2, 4", "in a pool, 1, 2",
        "scheduled, 1, 2"
    })
    void sameExecutionsAsAMethodCall(String program, int least, int most) throws Exception {
        List<Integer> call = results("trust", program, false);
        assertEquals(least, call.get(0));
        assertEquals(most, call.get(call.size() - 1));
        assertEquals(call, results("trust", program, true));
    }

    /** Random and pct reach the same results as trust, and no others, in iterations that all end. */
    @ParameterizedTest
    @CsvSource({
        "random, alone", "random, beside a worker", "random, in workers", "random, started later",
        "random, runs itself", "random, runs its superclass", "random, in a pool",
        "random, scheduled",
        "pct, alone", "pct, beside a worker", "pct, in workers", "pct, started later",
        "pct, runs itself", "pct, runs its superclass", "pct, in a pool",
        "pct, scheduled"
    })
    void sameResultsAsUnderTrust(String strategy, String program) throws Exception {
        List<Integer> results = results(strategy, program, true);
        assertEquals(ITERATIONS, results.size());
        assertEquals(
                new TreeSet<>(results("trust", program, false)), new TreeSet<>(results));
    }

    @Test
    void superclassWithoutABody() throws Exception {
        check("trust", DirectRunProgram::superclassWithoutABody);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void exceptionReachesTheCaller(String strategy) throws Exception {
        List<Boolean> reached = new ArrayList<>();
        check(strategy, () -> reached.add(DirectRunProgram.exceptionReachesTheCaller()));
        assertTrue(!reached.isEmpty() && !reached.contains(false), "reached: " + reached);
    }

    /** What follows a refused operation is not explored: the check fails also if it is caught. */
    @ParameterizedTest
    @CsvSource({
        "random, false", "random, true", "pct, false", "pct, true", "trust, false", "trust, true"
    })
    void caughtRefusalFailsTheCheck(String strategy, boolean inAWorker) {
        int[] caught = new int[1];
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        strategy,
                                        () ->
                                                DirectRunProgram.catchesARefusal(
                                                        inAWorker, () -> caught[0]++)));
        assertEquals(1, caught[0], "refusals caught by the caller");
        assertTrue(e.getMessage().contains("ND_EVENT"), e.getMessage());
    }

    /** The error is a failure of the worker that made the call. */
    @Test
    void errorInAWorkerFailsTheCheck() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check("trust", DirectRunProgram::failsInAWorker));
        assertTrue(DirectRunProgram.failingWorker > 1);
        assertTrue(
                e.getMessage()
                        .startsWith(
                                "Task " + DirectRunProgram.failingWorker + " failed in iteration 0"),
                e.getMessage());
    }
}
