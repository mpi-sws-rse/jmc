package org.mpi_sws.jmctests.libraries;

import com.codahale.metrics.ReservoirHarness;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

/**
 * Metrics 4.2.40: {@code ExponentiallyDecayingReservoir}. Two first updates can leave more samples than the size allows
 * (issue 5501).
 */
public class MetricsTest {
    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void twoUpdatesTrust() throws Throwable {
        new ReservoirHarness.TwoUpdates().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void twoUpdatesRandom() throws Throwable {
        new ReservoirHarness.TwoUpdates().run();
    }

    @Test
    public void fill() throws Exception {
        Check.trust(ReservoirHarness.Fill.class, 4, 0, Set.of("held=2"));
    }
}
