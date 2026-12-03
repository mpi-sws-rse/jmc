package org.mpi_sws.jmc.checker;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcTimeout;

/**
 * A JMC test without any configuration annotation: it uses the default report directory, which the test framework
 * owns and cleans as before, also when it holds files from before JMC marked its report directories.
 */
public class JmcNoConfigurationTest {

    @JmcCheck
    @JmcTimeout(value = 30)
    public void runsWithoutConfigurationAnnotation() {
        int x = 1;
        x++;
    }
}
