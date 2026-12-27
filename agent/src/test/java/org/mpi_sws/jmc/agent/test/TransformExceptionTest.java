package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.instrument.IllegalClassFormatException;
import java.lang.instrument.Instrumentation;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/**
 * An exception during a transformation. The JVM keeps the first class that is recorded, so this
 * class needs a JVM of its own to show that the record is made here.
 */
class TransformExceptionTest {

    /**
     * A class out of scope is returned as it is and not recorded. In scope, the exception becomes
     * one that names the class, and the class is recorded by its dotted name.
     */
    @Test
    void onlyAClassInScopeIsRecorded() throws Exception {
        byte[] input = FailingPipeline.classFile();
        RuntimeException failure = new IllegalStateException("deliberate");
        Instrumentation throwing = FailingPipeline.throwing(failure);

        String before = JmcRefusal.notInstrumented();
        assertArrayEquals(
                input,
                FailingPipeline.transform("excludedPackages=com.example", throwing, input));
        assertEquals(before, JmcRefusal.notInstrumented());

        IllegalClassFormatException thrown =
                assertThrows(
                        IllegalClassFormatException.class,
                        () -> FailingPipeline.transform(null, throwing, input));
        assertTrue(thrown.getMessage().contains(FailingPipeline.NAME), thrown.getMessage());
        assertTrue(thrown.getMessage().contains(failure.toString()), thrown.getMessage());
        assertEquals(FailingPipeline.NAME, JmcRefusal.notInstrumented());
    }
}
