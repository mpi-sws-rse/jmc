package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/** The report of trust says when the bound on iterations has ended the exploration, and only then. */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TrustBoundEndsTheCheckTest {

    private static final int EXECUTIONS = 3;

    private static JmcModelCheckerReport check(String strategy, SchedulingPolicy policy, int bound)
            throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .schedulingPolicy(policy)
                                .numIterations(bound)
                                .seed(1L)
                                .reportPath("build/test-results/trust-bound")
                                .build())
                .check(new JmcFunctionalTestTarget("bound", TrustBoundEndsTheCheckProgram::run));
    }

    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void executionsAreLeft(SchedulingPolicy policy) throws Exception {
        for (int bound = 1; bound < EXECUTIONS; bound++) {
            JmcModelCheckerReport report = check("trust", policy, bound);
            assertEquals(bound, report.getTotalIterations());
            assertEquals(
                    "the bound of " + bound + (bound == 1 ? " iteration" : " iterations")
                            + " ended the exploration",
                    report.getIncomplete());
            assertNull(report.getErrorMessage());
        }
    }

    /** After the last execution an inconsistent graph can be left, which is no execution. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void nothingIsLeft(SchedulingPolicy policy) throws Exception {
        for (int bound : new int[] {EXECUTIONS, EXECUTIONS + 1}) {
            JmcModelCheckerReport report = check("trust", policy, bound);
            assertEquals(EXECUTIONS, report.getTotalIterations(), "bound " + bound);
            assertNull(report.getIncomplete(), "bound " + bound);
        }
    }

    /** Here the bound is the number of trials. */
    @ParameterizedTest
    @ValueSource(strings = {"trust-estimation", "wg-trust-estimation", "testor"})
    void anEstimateIsNotIncomplete(String estimator) throws Exception {
        assertNull(check(estimator, SchedulingPolicy.FIFO, 2).getIncomplete());
    }
}
