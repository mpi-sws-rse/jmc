package org.mpi_sws.jmc.test.outsidemain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/** Prints how a check ends when a thread of a library comes back late. */
@JmcIgnoreInstrumentation
class LatePlainTest {

    @ParameterizedTest
    @CsvSource({
        "random, 0, false", "random, 300, false", "random, 3000, false", "random, 300, true", "random, 3000, true",
        "trust, 0, false", "trust, 300, false", "trust, 3000, false", "trust, 300, true", "trust, 3000, true"
    })
    void probe(String strategy, long delay, boolean before) throws Exception {
        if (before) {
            LateLibrary.callLater(delay, LatePlainPrograms::write);
        }
        String how;
        try {
            var report =
                    new JmcModelChecker(
                                    new JmcCheckerConfiguration.Builder()
                                            .strategyType(strategy)
                                            .numIterations(1)
                                            .seed(1L)
                                            .reportPath("build/test-results/jmc-report")
                                            .build())
                            .check(new JmcFunctionalTestTarget("late", () -> LatePlainPrograms.run(delay, before)));
            how = "PASSED incomplete=" + report.getIncomplete();
        } catch (Throwable t) {
            how = "FAILED " + t.getMessage();
        }
        long end = System.nanoTime();
        boolean lives = LateLibrary.lives();
        LateLibrary.join();
        long at = LateLibrary.returnedAt();
        System.out.println(
                "LATE " + strategy + " delay=" + delay + " before=" + before + " alive at the result=" + lives
                        + " callback after the result=" + (at == 0 ? "never" : String.valueOf(at > end)) + " -> " + how);
    }
}
