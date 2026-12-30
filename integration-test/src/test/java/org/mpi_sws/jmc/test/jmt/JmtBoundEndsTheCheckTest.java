package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
                    "the bound of 1 iteration ended the exploration",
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

    /**
     * The variants whose bound counts runs and not executions: there is a smallest bound that
     * leaves nothing. Every smaller bound ends the exploration and says so, and the bound
     * itself and the next one give the complete result. The number of runs is not fixed here;
     * for this program, which has only accesses of volatile fields, it is the number of
     * executions.
     */
    @Test
    public void theSmallestBoundThatLeavesNothingIsExact() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            int bound = 1;
            while (check(strategy, bound).getIncomplete() != null) {
                assertEquals(
                        "the bound of "
                                + bound
                                + (bound == 1 ? " iteration" : " iterations")
                                + " ended the exploration",
                        check(strategy, bound).getIncomplete(),
                        strategy);
                bound++;
                assertTrue(bound <= 20, strategy + ": no bound up to 20 leaves nothing");
            }
            assertTrue(bound >= 2, strategy);
            for (int enough : new int[] {bound, bound + 1}) {
                JmcModelCheckerReport report = check(strategy, enough);
                assertNull(report.getIncomplete(), strategy + " " + enough);
                assertEquals(2, report.getTotalIterations(), strategy + " " + enough);
            }
        }
    }
}
