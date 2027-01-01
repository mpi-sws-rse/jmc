package org.mpi_sws.jmctests.libraries;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmctests.libraries.failsafe.BreakerHarness;

/**
 * Failsafe 3.3.2: {@code CircuitBreaker}. A success can close the breaker again after a failure has opened it (issue
 * 408).
 */
public class FailsafeTest {
    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void closedAfterOpenTrust() throws Throwable {
        new BreakerHarness.ClosedAfterOpen().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void closedAfterOpenRandom() throws Throwable {
        new BreakerHarness.ClosedAfterOpen().run();
    }

    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void halfOpenMustOpenTrust() throws Throwable {
        new BreakerHarness.HalfOpenMustOpen().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void halfOpenMustOpenRandom() throws Throwable {
        new BreakerHarness.HalfOpenMustOpen().run();
    }

    @Test
    public void halfOpen() throws Exception {
        Check.trust(BreakerHarness.HalfOpen.class, 4, 0, Set.of("CLOSED", "OPEN"));
    }

    @Test
    public void serial() throws Exception {
        Check.trust(BreakerHarness.Serial.class, 1, 0, Set.of("OPEN OPEN"));
    }
}
