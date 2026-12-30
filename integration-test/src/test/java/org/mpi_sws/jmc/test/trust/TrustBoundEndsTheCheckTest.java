package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

import java.nio.file.Files;
import java.nio.file.Path;

/** The report of trust says when the bound on iterations has ended the exploration, and only then. */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TrustBoundEndsTheCheckTest {

    private static final String[] PROGRAMS = {
        "store buffering", "reads in other threads", "deadlock", "assumption", "symbolic"
    };

    private static JmcModelCheckerReport check(JmcCheckerConfiguration.Builder configuration, String program)
            throws Exception {
        return new JmcModelChecker(
                        configuration.seed(1L).reportPath("build/test-results/trust-bound").build())
                .check(
                        new JmcFunctionalTestTarget(
                                "bound", () -> TrustBoundEndsTheCheckProgram.run(program)));
    }

    private static JmcCheckerConfiguration.Builder configuration(
            String strategy, SchedulingPolicy policy, int bound) {
        return new JmcCheckerConfiguration.Builder()
                .strategyType(strategy)
                .schedulingPolicy(policy)
                .numIterations(bound);
    }

    private static JmcCheckerConfiguration.Builder trust(SchedulingPolicy policy, int bound, String solver) {
        return configuration("trust", policy, bound).solver(solver);
    }

    /** With each bound up to the number of executions; only the last one leaves nothing. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void eachBound(SchedulingPolicy policy) throws Exception {
        for (String program : PROGRAMS) {
            eachBound(policy, program, "z3");
            if (!program.equals("symbolic")) {
                eachBound(policy, program, "off");
            }
        }
    }

    private static void eachBound(SchedulingPolicy policy, String program, String solver) throws Exception {
        String name = program + ", solver " + solver;
        JmcModelCheckerReport complete = check(trust(policy, 1000, solver), program);
        int executions = complete.getTotalIterations();
        assertTrue(executions > 1 && executions < 20, name + " has " + executions);
        if (program.equals("symbolic")) {
            assertEquals(12, executions, "three executions, two results of each comparison");
        }
        assertNull(complete.getIncomplete(), name);
        assertEquals(
                program.equals("deadlock") || program.equals("assumption"),
                complete.getBlockedIterations() > 0,
                name);
        for (int bound = 1; bound <= executions; bound++) {
            String row = name + ", bound " + bound + " of " + executions;
            JmcModelCheckerReport report = check(trust(policy, bound, solver), program);
            assertEquals(bound, report.getTotalIterations(), row);
            assertNull(report.getErrorMessage(), row);
            assertEquals(
                    bound == executions
                            ? null
                            : "the bound of " + bound + (bound == 1 ? " iteration" : " iterations")
                                    + " ended the exploration",
                    report.getIncomplete(),
                    row);
            if (bound == executions) {
                assertEquals(complete.getBlockedIterations(), report.getBlockedIterations(), row);
            }
        }
    }

    /** What is searched after the last iteration is no part of the log of the tree. */
    @Test
    void theTreeLogEndsWithTheLastIteration(@TempDir Path reports) throws Exception {
        for (int bound = 1; bound <= 3; bound++) {
            check(
                    new JmcCheckerConfiguration.Builder()
                            .strategyConstructor(
                                    c ->
                                            new TrustStrategy(
                                                    1L, SchedulingPolicy.FIFO, false, reports.toString(), true, "off"))
                            .numIterations(bound),
                    "reads in other threads");
            String log = Files.readString(reports.resolve("trust-tree-logger.txt"));
            String leaves = log.substring(log.indexOf("$LEAF SIZE LOG:"));
            assertEquals(bound, leaves.split("\\)", -1).length - 1, log);
            assertFalse(log.contains("$INCONSISTENT GRAPH:"), log);
        }
    }

    /** Here the bound is the number of trials. */
    @ParameterizedTest
    @ValueSource(strings = {"trust-estimation", "wg-trust-estimation", "testor"})
    void anEstimateIsNotIncomplete(String estimator) throws Exception {
        assertNull(check(configuration(estimator, SchedulingPolicy.FIFO, 2), "store buffering").getIncomplete());
    }
}
