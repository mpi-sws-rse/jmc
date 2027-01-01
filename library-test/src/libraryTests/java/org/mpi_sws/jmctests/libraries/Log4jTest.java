package org.mpi_sws.jmctests.libraries;

import java.util.Set;
import org.apache.log4j.helpers.AppenderHarness;
import org.apache.log4j.spi.ThrowableHarness;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

/**
 * log4j 1.2.15: two races of the JaConTeBe suite, in {@code AppenderAttachableImpl} and {@code ThrowableInformation}.
 */
public class Log4jTest {
    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void removeAllTrust() throws Throwable {
        new AppenderHarness.RemoveAll().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void removeAllRandom() throws Throwable {
        new AppenderHarness.RemoveAll().run();
    }

    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void removeAllIndexTrust() throws Throwable {
        new AppenderHarness.RemoveAllIndex().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void removeAllIndexRandom() throws Throwable {
        new AppenderHarness.RemoveAllIndex().run();
    }

    @JmcCheckConfiguration(numIterations = 10000, seed = 1)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void linesTrust() throws Throwable {
        new ThrowableHarness.Lines().run();
    }

    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void linesRandom() throws Throwable {
        new ThrowableHarness.Lines().run();
    }

    /** One execution for each order of the two threads. */
    @Test
    public void removeAllLocked() throws Exception {
        Check.trust(AppenderHarness.RemoveAllLocked.class, 2, 0, Set.of("none"));
    }
}
