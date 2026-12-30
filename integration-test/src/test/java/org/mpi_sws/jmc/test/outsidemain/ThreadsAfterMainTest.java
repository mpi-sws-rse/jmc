package org.mpi_sws.jmc.test.outsidemain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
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
 * An execution begins when the threads of the execution before have ended, or the check says that it cannot. With the
 * agent option {@code jmcManagedStatics} most of the late writes do not happen: such a thread ends at the start of the
 * lambda that would write. The task {@code test} has them.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ThreadsAfterMainTest {

    private static final List<String> STRATEGIES = List.of("random", "pct", "fair-pct");

    private static JmcModelCheckerReport check(String strategy, int iterations, String how) throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(iterations)
                                .seed(1L)
                                .reportPath("build/test-results/jmc-report")
                                .build())
                .check(new JmcFunctionalTestTarget("after main", () -> ThreadsAfterMainPrograms.run(how)));
    }

    /** Lets the threads end that a refused check has left: a later check would be refused for them. */
    @AfterEach
    void interruptTheRest() {
        PlainLocks.endAll();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getClass().getName().startsWith("org.mpi_sws.jmc.api.util.concurrent.")) {
                thread.interrupt();
            }
        }
    }

    /** Under trust the task goes on after main, until it waits for the lock that main has kept. */
    @Test
    void aTaskOfAPoolUnderTrust() throws Exception {
        int executions = check("trust", 20, "task waits for main").getTotalIterations();
        assertTrue(executions > 1, "one execution only");
    }

    /** The write falls into the next check. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void theNextCheckDoesNotSeeTheirWrites(String strategy) throws Exception {
        for (int i = 0; i < 4; i++) {
            check(strategy, 1, "ends after the check");
        }
    }

    /** The strategies for processes refuse the static field of the programs if the agent manages static fields. */
    private static boolean refusedForItsStaticField(String strategy, String how) {
        if (!"on".equals(System.getProperty("jmc.managedStatics"))) {
            return false;
        }
        String message = assertThrows(JmcCheckerException.class, () -> check(strategy, 20, how)).getMessage();
        assertTrue(
                message.startsWith("not supported: class ")
                        && message.endsWith(" is initialized at its first use, not supported by this strategy"),
                message);
        return true;
    }

    /** The clean-up of a process still runs when its check has failed. */
    @Test
    void theNextCheckDoesNotSeeTheWriteOfAProcess() throws Exception {
        if (refusedForItsStaticField("must", "looks twice")) {
            return;
        }
        PlainLocks.forgetCleanUps();
        String message =
                assertThrows(JmcCheckerException.class, () -> check("must", 20, "process of a failed check"))
                        .getMessage();
        assertTrue(message.contains("had not ended"), message);
        check("must", 20, "looks twice");
        assertEquals("ended", PlainLocks.seenByMain());
    }

    @Test
    void theNextExecutionDoesNotSeeTheWriteOfADaemon() throws Exception {
        if (refusedForItsStaticField("mp-random", "daemon writes late")) {
            return;
        }
        assertEquals(20, check("mp-random", 20, "daemon writes late").getTotalIterations());
    }

    /** Only the first check waits until the time limit. */
    @Test
    void aLaterCheckIsRefusedAfterAShortWait() {
        assertThrows(JmcCheckerException.class, () -> check("random", 2, "computes"));
        long start = System.nanoTime();
        String message = assertThrows(JmcCheckerException.class, () -> check("random", 1, "writes")).getMessage();
        assertTrue(message.endsWith("still runs; an earlier check has waited for it"), message);
        assertTrue(System.nanoTime() - start < 8_000_000_000L, "it has waited");
    }

    @ParameterizedTest
    @CsvSource({"writes, 200", "ends late, 10", "gives the lock back late, 10",
        "lock of a parked thread in a pool, 10", "own number, 10", "process ends late, 10"})
    void theNextExecutionDoesNotSeeTheirWrites(String how, int iterations) throws Exception {
        for (String strategy : STRATEGIES) {
            assertEquals(iterations, check(strategy, iterations, how).getTotalIterations(), strategy);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "process goes on, goes on after it was told 10000 times to end",
        "goes on in a pool, goes on after it was told 10000 times to end",
        "goes on in a scheduled pool, goes on after it was told 10000 times to end",
        "lock of main in a pool, waits for a lock that is never given back",
        "goes on, goes on after it was told 10000 times to end",
        "lock of main, waits for a lock that is never given back",
        "circle, waits for a lock that is never given back",
        "computes, still runs after the time limit of 10000 ms (system property jmc.reset.threadWaitMillis)",
        "waits, still runs after the time limit of 10000 ms (system property jmc.reset.threadWaitMillis)"
    })
    void aThreadThatDoesNotEndIsNamed(String how, String why) throws Exception {
        for (String strategy : STRATEGIES) {
            // No execution follows the only one.
            check(strategy, 1, how);
            interruptTheRest();
            String message = assertThrows(JmcCheckerException.class, () -> check(strategy, 2, how)).getMessage();
            assertTrue(
                    message.startsWith(
                                    "not supported: a thread that main has not joined and that does not end with its"
                                            + " execution: thread ")
                            && message.endsWith(why),
                    strategy + ": " + message);
            interruptTheRest();
        }
    }
}
