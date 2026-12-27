package org.mpi_sws.jmc.test.stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.file.Files;
import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/**
 * A check with {@code debug(true)} writes every event to a log. It calls no method of the program for that:
 * a {@code hashCode()} or {@code toString()} that reads a field would be an event itself, and so on until the
 * stack is full.
 */
@JmcIgnoreInstrumentation
public class DebugLogTest {

    private static final AtomicInteger CALLS = new AtomicInteger();

    /** Called by the methods of the program that nobody but the log would call. */
    static void called() {
        CALLS.incrementAndGet();
    }

    /** The checks have replaced the configuration of the loggers for the whole JVM. */
    @AfterEach
    void restoreTheLoggers() {
        ((LoggerContext) LogManager.getContext(false)).reconfigure();
    }

    private static void check(String strategy, IntSupplier program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(20)
                        .seed(1L)
                        .debug(true)
                        .reportPath(Files.createTempDirectory("jmc-debug-log").toString())
                        .build();
        Set<Integer> results = Collections.synchronizedSet(new TreeSet<>());
        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () ->
                        new JmcModelChecker(config)
                                .check(
                                        new JmcFunctionalTestTarget(
                                                "debug-log",
                                                () -> results.add(program.getAsInt()))));
        assertEquals(Set.of(0, 1), results);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void methodsThatReadAField(String strategy) throws Exception {
        check(strategy, DebugLogProgram::keyed);
        check(strategy, DebugLogProgram::keyedChild);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void noMethodIsCalled(String strategy) throws Exception {
        CALLS.set(0);
        check(strategy, DebugLogProgram::counting);
        assertEquals(0, CALLS.get(), "calls of hashCode() and toString()");
    }
}
