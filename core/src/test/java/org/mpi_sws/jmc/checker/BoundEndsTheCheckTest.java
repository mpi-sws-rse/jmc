package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/** What the report says if the bound on iterations ends the check while the strategy has executions left. */
class BoundEndsTheCheckTest {

    private static JmcModelCheckerReport check(boolean unexplored) throws Exception {
        RandomSchedulingStrategy strategy =
                new RandomSchedulingStrategy(1L, "build/test-results/jmc-report") {
                    @Override
                    public boolean hasUnexplored() {
                        return unexplored;
                    }
                };
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(3)
                                .strategyConstructor(c -> strategy)
                                .build())
                .check(new JmcFunctionalTestTarget("bound", () -> {}));
    }

    @Test
    void theReportNamesTheBound() throws Exception {
        JmcModelCheckerReport report = check(true);
        assertEquals("the bound of 3 iterations ended the exploration", report.getIncomplete());
        assertEquals(3, report.getTotalIterations());
        assertNull(report.getErrorMessage());
    }

    @Test
    void nothingIsLeftToExplore() throws Exception {
        assertNull(check(false).getIncomplete());
    }
}
