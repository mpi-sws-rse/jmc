package org.mpi_sws.jmctests.libraries;

import ch.qos.logback.core.util.CowHarness;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

/**
 * logback-core 1.6.10: {@code COWArrayList}. A reader can leave a cached array without the last change (issue 1098).
 */
public class LogbackTest {
    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void addIfAbsentTrust() throws Throwable {
        new CowHarness.AddIfAbsent().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void addIfAbsentRandom() throws Throwable {
        new CowHarness.AddIfAbsent().run();
    }

    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void clearTrust() throws Throwable {
        new CowHarness.Clear().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void clearRandom() throws Throwable {
        new CowHarness.Clear().run();
    }

    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void twoWritersTrust() throws Throwable {
        new CowHarness.TwoWriters().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void twoWritersRandom() throws Throwable {
        new CowHarness.TwoWriters().run();
    }

    /** One execution for each order of the two threads. */
    @Test
    public void addIfAbsentLocked() throws Exception {
        Check.trust(CowHarness.AddIfAbsentLocked.class, 2, 0, Set.of("cached=1 size=1"));
    }
}
