package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The agent does not start without the packages to instrument, and says so. */
class MissingPackagesTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "",
                "debug",
                "instrumentingPackages",
                "instrumentingPackages=",
                "instrumentingPackages=;",
                "instrumentingPackages=;com.example",
                "instrumentingPackages=com.a;;com.b"
            })
    void theMessageNamesTheOption(String arguments) {
        // The check comes before the first use of the Instrumentation object.
        IllegalArgumentException e =
                assertThrows(
                        IllegalArgumentException.class, () -> InstrumentationAgent.premain(arguments, null));
        assertEquals(InstrumentationAgent.MISSING_PACKAGES, e.getMessage());
    }
}
