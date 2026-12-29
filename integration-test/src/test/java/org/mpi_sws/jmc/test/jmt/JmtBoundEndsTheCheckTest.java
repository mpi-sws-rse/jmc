package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * The bound on iterations ends a check of the strategies jmt before the exploration is complete:
 * the report says so. The program has two executions; the read of the volatile field gives 0 or 1.
 */
@JmcIgnoreInstrumentation
public class JmtBoundEndsTheCheckTest {

    private static String[] strategies() {
        return new String[] {"jmt", "jmt-blocked", "jmt-well-behaved"};
    }

    private static JmcModelCheckerReport check(String strategy, int bound) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(bound)
                        .strategyType(strategy)
                        .reportPath("build/test-results/jmt-bound")
                        .build();
        return new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("bound", () -> new JmtBoundEndsTheCheckProgram().run()));
    }

    @Test
    public void aBoundOfOneRunLeavesExecutionsUnexplored() throws Exception {
        for (String strategy : strategies()) {
            JmcModelCheckerReport report = check(strategy, 1);
            assertEquals(
                    "the bound of 1 iterations ended the exploration",
                    report.getIncomplete(),
                    strategy);
            assertNull(report.getErrorMessage(), strategy);
        }
    }

    @Test
    public void aBoundThatIsNotReachedLeavesNothing() throws Exception {
        for (String strategy : strategies()) {
            JmcModelCheckerReport report = check(strategy, 100);
            assertNull(report.getIncomplete(), strategy);
            assertEquals(2, report.getTotalIterations(), strategy);
        }
    }

    /** The second run is the last of the program and the last of the bound: nothing is left. */
    @Test
    public void aBoundThatIsTheNumberOfRunsLeavesNothing() throws Exception {
        JmcModelCheckerReport report = check("jmt-well-behaved", 2);
        assertNull(report.getIncomplete());
        assertEquals(2, report.getTotalIterations());
    }
}
