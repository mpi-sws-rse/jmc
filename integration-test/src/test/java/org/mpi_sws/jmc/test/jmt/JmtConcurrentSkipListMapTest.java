package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.ConcurrentSkipListMap;

/** The strategy {@code jmt} refuses a {@link ConcurrentSkipListMap}. */
public class JmtConcurrentSkipListMapTest {

    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 1000)
    @JmcExpectExecutions(1)
    public void refused() {
        String found = "no exception";
        try {
            new ConcurrentSkipListMap<Integer, Integer>();
        } catch (RuntimeException e) {
            found = e.getMessage();
        }
        assertEquals("JMC does not support ConcurrentSkipListMap under jmt", found);
    }
}
