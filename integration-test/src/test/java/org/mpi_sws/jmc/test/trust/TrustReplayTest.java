package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/** A replay of a failure that trust has found runs the failing execution again, once. */
@JmcIgnoreInstrumentation
public class TrustReplayTest {

    /** The failing execution of a program, recorded in a directory. */
    private record Failure(String reports, String end) {}

    /** Checks a program that fails; the failing execution is the last one. */
    private static Failure check(String program, TrustStrategy.SchedulingPolicy policy)
            throws Exception {
        String reports = Files.createTempDirectory("jmc-trust-replay").toString();
        List<String> ends = new ArrayList<>();
        JmcModelChecker checker = checker(program, policy, reports);
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "check",
                        () ->
                                TrustReplayProgram.execute(
                                        program,
                                        end -> {
                                            ends.add(end);
                                            return true;
                                        }));
        assertThrows(JmcCheckerException.class, () -> checker.check(target));
        return new Failure(reports, ends.get(ends.size() - 1));
    }

    @ParameterizedTest
    @CsvSource({
        "main only, FIFO", "main only, LIFO",
        "two threads, FIFO", "two threads, LIFO",
        "message, FIFO", "message, LIFO",
        "locks, FIFO", "locks, LIFO",
        "monitors, FIFO", "monitors, LIFO",
        "notification before, FIFO", "notification before, LIFO",
        "unjoined threads, LIFO",
        "unfinished thread, FIFO", "unfinished thread, LIFO",
        "main holds a lock, FIFO", "main holds a lock, LIFO",
        "symbolic in main, FIFO", "symbolic in main, LIFO",
        "reads before the assertion, FIFO", "reads before the assertion, LIFO",
        "symbolic, FIFO", "symbolic, LIFO",
        "threads that start threads, FIFO", "threads that start threads, LIFO"
    })
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replayRepeatsTheFailure(String program, TrustStrategy.SchedulingPolicy policy)
            throws Exception {
        Failure failure = check(program, policy);
        for (int i = 0; i < 2; i++) {
            List<String> ends = new ArrayList<>();
            List<AssertionError> errors = new ArrayList<>();
            JmcFunctionalTestTarget target =
                    new JmcFunctionalTestTarget(
                            "replay",
                            () -> {
                                try {
                                    TrustReplayProgram.execute(
                                            program,
                                            end -> {
                                                ends.add(end);
                                                return true;
                                            });
                                } catch (AssertionError e) {
                                    errors.add(e);
                                    throw e;
                                }
                            });
            checker(program, policy, failure.reports()).replay(target);
            assertEquals(List.of(failure.end()), ends);
            assertEquals(1, errors.size());
        }
    }

    /** Without the failed assertion, the program goes on after the end of the recorded trace. */
    @ParameterizedTest
    @CsvSource({
        "main only, FIFO", "two threads, FIFO", "two threads, LIFO", "locks, FIFO",
        "unfinished thread, FIFO", "main holds a lock, FIFO", "symbolic, FIFO"
    })
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replayGoesOnAfterTheTrace(String program, TrustStrategy.SchedulingPolicy policy)
            throws Exception {
        Failure failure = check(program, policy);
        List<String> ends = new ArrayList<>();
        List<String> finished = new ArrayList<>();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "replay",
                        () -> {
                            TrustReplayProgram.execute(
                                    program,
                                    end -> {
                                        ends.add(end);
                                        return false;
                                    });
                            finished.add("main");
                        });
        checker(program, policy, failure.reports()).replay(target);
        assertEquals(List.of(failure.end()), ends);
        assertEquals(List.of("main"), finished);
    }

    private static JmcModelChecker checker(
            String program, TrustStrategy.SchedulingPolicy policy, String reports)
            throws JmcCheckerException {
        return new JmcModelChecker(
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .schedulingPolicy(policy)
                        .solver(program.startsWith("symbolic") ? "z3" : "off")
                        .seed(1L)
                        .numIterations(1000)
                        .reportPath(reports)
                        .debug(true)
                        .build());
    }
}
