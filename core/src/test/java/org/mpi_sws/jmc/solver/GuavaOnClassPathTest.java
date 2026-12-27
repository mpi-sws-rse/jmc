package org.mpi_sws.jmc.solver;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.sosy_lab.common.configuration.Configuration;

/** The Guava of the dependencies comes before the old one inside the jar of kotlin-compiler. */
class GuavaOnClassPathTest {

    /** Every start of a solver does this. It uses a method that the old Guava does not have. */
    @Test
    void theConfigurationOfASolverCanBeMade() {
        assertNotNull(Configuration.defaultConfiguration());
    }
}
