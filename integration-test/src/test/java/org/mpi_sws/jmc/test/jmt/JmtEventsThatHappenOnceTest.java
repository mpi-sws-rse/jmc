package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * An execution with events in a static initializer that the JVM runs once cannot be repeated. Without the refusal the
 * strategy jmt follows no other execution then and reports a complete check.
 */
@JmcIgnoreInstrumentation
class JmtEventsThatHappenOnceTest {

    private final AtomicInteger runs = new AtomicInteger();

    private JmcModelCheckerReport check(String strategy, Runnable program) throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(10_000)
                                .seed(1L)
                                .build())
                .check(new JmcFunctionalTestTarget("once", () -> {
                    runs.incrementAndGet();
                    program.run();
                }));
    }

    /** The initializer has run to its end, so the second check is one of a class that the program has used before. */
    @ParameterizedTest
    @CsvSource({"class, Holder", "in a thread, HolderThatAThreadUses", "enum, Counters"})
    void theFirstCheckIsRefused(String name, String type) throws Exception {
        Runnable program = () -> {
            JmtEventsThatHappenOnceProgram.use(name);
            JmtEventsThatHappenOnceProgram.two(true);
        };
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("jmt", program));
        assertTrue(e.getMessage().startsWith("not supported: accesses to shared memory or other events in the static"
                + " initializer of org.mpi_sws.jmc.test.jmt.JmtEventsThatHappenOnceProgram$" + type + ","), e.getMessage());
        assertEquals(1, runs.get());
        assertEquals("null", assertThrows(Throwable.class, () -> check("jmt", program)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"enum without events", "instrumented"})
    void othersAreNot(String name) {
        assertEquals("null", assertThrows(Throwable.class, () -> check("jmt", () -> {
            JmtEventsThatHappenOnceProgram.use(name);
            JmtEventsThatHappenOnceProgram.two(true);
        })).getMessage());
        assertTrue(runs.get() > 1);
    }

    /** jmt reports a failure only if it is certain, and it is not here. The refusal must not say "passed". */
    @Test
    void aFailureInTheSameExecution() {
        Throwable e = assertThrows(Throwable.class, () -> check("jmt", JmtEventsThatHappenOnceProgram::failsAfterIt));
        System.out.println("ONCE " + e.getMessage());
    }
}
