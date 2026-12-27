package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A target that leaves the checker's thread interrupted, under a strategy that runs on after main. */
class JmcModelCheckerInterruptedMainTest {

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theIterationEnds(@TempDir Path reportPath) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .numIterations(1)
                        .reportPath(reportPath.toString())
                        .build();
        JmcModelCheckerReport report =
                new JmcModelChecker(config)
                        .check(
                                new JmcFunctionalTestTarget(
                                        "interrupted", () -> Thread.currentThread().interrupt()));
        assertEquals(1, report.getTotalIterations());
    }
}
