package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.test.unmodelled.FieldAccessReadValues;

/** Reads and writes by reflection where the strategy gives the values of reads. */
@JmcIgnoreInstrumentation
public class JmtFieldAccessTest {

    @ParameterizedTest
    @ValueSource(strings = {"jmt", "jmt-blocked"})
    void reflection(String strategy) throws Exception {
        assertEquals("", FieldAccessReadValues.differences(strategy));
    }

    @ParameterizedTest
    @ValueSource(strings = {"jmt", "jmt-blocked"})
    void refused(String strategy) {
        FieldAccessReadValues.refusals(strategy);
    }
}
