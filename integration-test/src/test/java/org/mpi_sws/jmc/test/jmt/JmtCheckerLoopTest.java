package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of the strategy {@code jmt} on paths of the checker's loop: a check with a timeout and no
 * iteration budget, a check that ends at its timeout, and a failure of the program that the
 * strategy reports when the next iteration starts.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtCheckerLoopTest {

    private static JmcModelCheckerReport check(
            JmcCheckerConfiguration.Builder config, Consumer<JmtCheckerLoopProgram> program)
            throws Exception {
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "checker-loop", () -> program.accept(new JmtCheckerLoopProgram()));
        JmcModelChecker checker = new JmcModelChecker(config.seed(1L).build());
        return assertTimeoutPreemptively(Duration.ofSeconds(60), () -> checker.check(target));
    }

    /**
     * The strategy ends a run in which every thread waits, and the checker executes again. With
     * a timeout and no iteration budget the checking must go on as it does with a budget, and
     * explore the same executions.
     */
    @Test
    public void timeoutOnlyExploresWhatABudgetExplores() throws Exception {
        JmcModelCheckerReport withBudget =
                check(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("jmt-blocked")
                                .numIterations(10000),
                        JmtCheckerLoopProgram::raceThenJoinWaiter);
        JmcModelCheckerReport withTimeout =
                check(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("jmt-blocked")
                                .timeout(600_000L),
                        JmtCheckerLoopProgram::raceThenJoinWaiter);
        assertEquals(2, withBudget.getTotalIterations());
        assertEquals(2, withTimeout.getTotalIterations());
    }

    /**
     * The strategy runs the program more often than it has executions. A check that ends at the
     * timeout must report the number of explored executions, as a check that ends at its budget
     * does, not the number of runs. Here the timeout is passed in the last run of the
     * exploration, so both checks have explored the same executions. The timeout leaves 15 s for
     * the runs before the last one, which take well under a second.
     */
    @Test
    public void timeoutReportsExecutionsNotRuns() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        JmcModelCheckerReport withBudget =
                check(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("jmt")
                                .numIterations(10000),
                        program -> {
                            runs.incrementAndGet();
                            program.race();
                        });
        int lastRun = runs.get();
        int executions = withBudget.getTotalIterations();
        assertEquals(2, executions);
        assertTrue(lastRun > executions, lastRun + " runs");
        runs.set(0);
        JmcModelCheckerReport withTimeout =
                check(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("jmt")
                                .timeout(15_000L),
                        program -> {
                            if (runs.incrementAndGet() == lastRun) {
                                sleep(16_000L);
                            }
                            program.race();
                        });
        assertEquals(lastRun, runs.get());
        assertTrue(
                String.valueOf(withTimeout.getErrorMessage()).contains("timeout"),
                String.valueOf(withTimeout.getErrorMessage()));
        assertEquals(executions, withTimeout.getTotalIterations());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The failure of the program has a cause that is an assertion failure itself. The strategy
     * reports the failure when the next iteration starts, and the checker must end with it, with
     * a budget that ends there and with a larger one.
     */
    @Test
    public void failureWithAnAssertionFailureAsCauseIsReported() throws Exception {
        for (int iterations : new int[] {2, 10000}) {
            JmcCheckerConfiguration.Builder config =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType("jmt")
                            .numIterations(iterations);
            JmcCheckerException thrown =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> check(config, JmtCheckerLoopProgram::failsWithCause),
                            iterations + " iterations");
            String message = String.valueOf(thrown.getMessage());
            assertTrue(message.contains("outer"), iterations + " iterations: " + thrown);
            // As the strategy reports it, not as a failure of the iteration that did not start.
            assertFalse(message.contains("in iteration"), iterations + " iterations: " + thrown);
        }
    }
}
