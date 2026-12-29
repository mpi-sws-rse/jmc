package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/** The report of must says if the bound on iterations has ended the check with executions left. */
class MustBoundEndsTheCheckTest {

    /** The program has four executions. */
    @ParameterizedTest
    @CsvSource({
        "1, 1, the bound of 1 iteration ended the exploration",
        "3, 3, the bound of 3 iterations ended the exploration",
        "4, 4,",
        "9, 4,"
    })
    void theReportNamesTheBound(int bound, int iterations, String incomplete) throws Exception {
        String path = "build/test-results/must-bound";
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType("must")
                                        .strategyConstructor(c -> new MustStrategy(1L, path))
                                        .numIterations(bound)
                                        .seed(1L)
                                        .reportPath(path)
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "bound",
                                        () ->
                                                MpProcess.runMain(
                                                        () -> {
                                                            Nondet.bool();
                                                            Nondet.bool();
                                                        })));
        assertEquals(incomplete, report.getIncomplete());
        assertEquals(iterations, report.getTotalIterations());
    }
}
