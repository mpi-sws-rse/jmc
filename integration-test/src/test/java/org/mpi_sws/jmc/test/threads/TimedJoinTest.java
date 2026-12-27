package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A join with a time limit is refused: a check would miss the executions in which the time runs out.
 */
@JmcIgnoreInstrumentation
public class TimedJoinTest {

    private static final String REFUSED =
            "not supported: java.lang.Thread.join with a time limit";

    /** A program of {@link TimedJoinProgram}. */
    private interface Program {
        int run(TimedJoinProgram program) throws InterruptedException;
    }

    private static Set<Integer> results(String strategy, Program program) throws Exception {
        Set<Integer> results = new TreeSet<>();
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(50)
                                .seed(1L)
                                .reportPath(Files.createTempDirectory("jmc-timed-join").toString())
                                .debug(false)
                                .build());
        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () ->
                        checker.check(
                                new JmcFunctionalTestTarget(
                                        "timed-join",
                                        () -> {
                                            try {
                                                results.add(program.run(new TimedJoinProgram()));
                                            } catch (InterruptedException e) {
                                                throw new IllegalStateException(e);
                                            }
                                        })));
        return results;
    }

    private static void refused(String strategy, Program program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> results(strategy, program));
        assertTrue(e.toString().contains(REFUSED), e.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aTimeIsRefused(String strategy) {
        refused(strategy, TimedJoinProgram::millis);
        refused(strategy, TimedJoinProgram::nanos);
        refused(strategy, TimedJoinProgram::millisInAWorker);
        refused(strategy, TimedJoinProgram::millisOnJmcThread);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void zeroIsNoLimit(String strategy) throws Exception {
        assertEquals(Set.of(11), results(strategy, TimedJoinProgram::zero));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outOfRange(String strategy) throws Exception {
        assertEquals(Set.of(3), results(strategy, TimedJoinProgram::outOfRange));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void otherMethodsNamedJoin(String strategy) throws Exception {
        assertEquals(Set.of(325), results(strategy, TimedJoinProgram::noThread));
    }
}
