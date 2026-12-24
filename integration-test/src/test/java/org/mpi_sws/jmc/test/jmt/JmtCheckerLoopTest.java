package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * Tests of the strategy {@code jmt} on a path of the checker's loop: a check with a timeout and
 * no iteration budget.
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
        return assertTimeoutPreemptively(Duration.ofSeconds(30), () -> checker.check(target));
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
}
