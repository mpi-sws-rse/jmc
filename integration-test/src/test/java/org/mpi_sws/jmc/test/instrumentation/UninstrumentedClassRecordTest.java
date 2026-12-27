package org.mpi_sws.jmc.test.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/** The agent records a class that it could not instrument, and the JVM loads the class. */
@JmcIgnoreInstrumentation
public class UninstrumentedClassRecordTest {

    /** The name of the class that the agent cannot instrument. */
    private static final String CLASS_NAME =
            "org.mpi_sws.jmc.test.instrumentation.TooLargeWhenInstrumented";

    /** The load succeeds, and the class is recorded by its name with dots. */
    @Test
    void theClassIsRecordedWhenItIsLoaded() throws Exception {
        assertNull(JmcRefusal.notInstrumented());
        Class<?> loaded = Class.forName(CLASS_NAME);
        assertEquals(CLASS_NAME, loaded.getName());
        assertEquals(CLASS_NAME, JmcRefusal.notInstrumented());
    }
}
