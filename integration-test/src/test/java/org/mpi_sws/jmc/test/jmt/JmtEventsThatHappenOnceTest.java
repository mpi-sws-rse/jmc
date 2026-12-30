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

    private static final String FAILURE = "Assertion error: null";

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
    @CsvSource({"class, Holder", "in a thread, HolderThatAThreadUses", "enum, Constants"})
    void theFirstCheckIsRefused(String name, String type) throws Exception {
        Runnable program = () -> {
            JmtEventsThatHappenOnceProgram.use(name);
            JmtEventsThatHappenOnceProgram.two(true);
        };
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("jmt", program));
        String text = "not supported: accesses to shared memory, new threads or other events in the static"
                + " initializer of "
                + JmtEventsThatHappenOnceProgram.class.getName() + "$" + type + ", which the JVM runs"
                + " only once";
        assertEquals(text, e.getMessage());
        assertEquals(1, runs.get());
        assertEquals(FAILURE, assertThrows(JmcCheckerException.class, () -> check("jmt", program)).getMessage());
    }

    @Test
    void anEnumWithoutEventsIsNot() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("jmt", () -> {
            JmtEventsThatHappenOnceProgram.use("enum without events");
            JmtEventsThatHappenOnceProgram.two(true);
        }));
        assertEquals(FAILURE, e.getMessage());
        assertTrue(runs.get() > 1);
    }

    /** The other strategies of the family compute executions again too. */
    @ParameterizedTest
    @CsvSource({"jmt-blocked, WithBlocked", "jmt-well-behaved, WellBehaved"})
    void theWholeFamily(String strategy, String type) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check(strategy, () -> JmtEventsThatHappenOnceProgram.use(strategy)));
        assertTrue(e.getMessage().contains("$" + type + ", which the JVM runs"), e.getMessage());
    }

    /** The failure comes after the events, and is certain: the refusal does not take its place. */
    @ParameterizedTest
    @ValueSource(strings = {"jmt", "jmt-blocked", "jmt-well-behaved"})
    void aCertainFailureOfTheSameExecutionIsReported(String strategy) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check(strategy, () -> JmtEventsThatHappenOnceProgram.failsAfterIt(strategy)));
        assertTrue(e.getMessage().startsWith("Assertion error") && e.getMessage().endsWith(": of the program"),
                e.getMessage());
        assertEquals(1, runs.get());
    }

    @Test
    void anInitializerThatStartsAThread() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check("jmt", JmtEventsThatHappenOnceProgram::startsAThreadInIt));
        assertTrue(e.getMessage().startsWith("not supported: accesses to shared memory, new threads or other events in the"
                + " static initializer of " + JmtEventsThatHappenOnceProgram.class.getName() + "$HolderThatStartsAThread,"),
                e.getMessage());
    }

    /** Nothing but the number of the task, which the next one gets in the other executions. */
    @Test
    void anInitializerThatOnlyMakesAThread() {
        Runnable program = () -> {
            JmtEventsThatHappenOnceProgram.use("thread that is not started");
            JmtEventsThatHappenOnceProgram.two(true);
        };
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("jmt", program));
        assertTrue(e.getMessage().contains("$HolderOfAThread, which the JVM runs only once"), e.getMessage());
        assertEquals(FAILURE, assertThrows(JmcCheckerException.class, () -> check("jmt", program)).getMessage());
    }

    /** JMC repeats the events of an interface that is initialized already in every execution. */
    @Test
    void anInterfaceThatIsInitializedBefore() {
        JmtEventsThatHappenOnceProgram.use("interface");
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("jmt", () -> {
            JmtEventsThatHappenOnceProgram.use("interface");
            JmtEventsThatHappenOnceProgram.two(true);
        }));
        assertEquals(FAILURE, e.getMessage());
        assertTrue(runs.get() > 1);
    }

    /** The refusal of the call ends the execution: it is the one that the check reports. */
    @Test
    void aRefusedCallInTheSameExecution() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check("jmt", JmtEventsThatHappenOnceProgram::makesARefusedCallAfterIt));
        assertTrue(e.getMessage().contains("ConcurrentSkipListMap"), e.getMessage());
    }

    /** The second check has no such events. For jmt-blocked a deadlock is no failure, so there the refusal stays. */
    @ParameterizedTest
    @ValueSource(strings = {"jmt", "jmt-blocked", "jmt-well-behaved"})
    void aDeadlockOfTheSameExecutionIsReported(String strategy) throws Exception {
        Runnable program = () -> JmtEventsThatHappenOnceProgram.deadlocksAfterIt(strategy);
        String first = assertThrows(JmcCheckerException.class, () -> check(strategy, program)).getMessage();
        if (strategy.equals("jmt-blocked")) {
            assertTrue(first.startsWith("not supported: accesses to shared memory"), first);
            check(strategy, program);
            return;
        }
        String second = assertThrows(JmcCheckerException.class, () -> check(strategy, program)).getMessage();
        assertTrue(first.toLowerCase().contains("deadlock"), first);
        assertEquals(second, first);
    }
}
