package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/**
 * An {@link Error} during a transformation. The JVM keeps the first class that is recorded, so
 * this class needs a JVM of its own to show that the record is made here.
 */
class TransformErrorTest {

    /** The error itself leaves the transformer, and the class is recorded by its dotted name. */
    @Test
    void theErrorIsPassedOnAndTheClassIsRecorded() throws Exception {
        byte[] input = FailingPipeline.classFile();

        // Without the error the class is transformed, and nothing is recorded.
        String before = JmcRefusal.notInstrumented();
        FailingPipeline.transform(null, null, input);
        assertEquals(before, JmcRefusal.notInstrumented());

        Error error = new Error("deliberate");
        Error thrown =
                assertThrows(
                        Error.class,
                        () ->
                                FailingPipeline.transform(
                                        null, FailingPipeline.throwing(error), input));
        assertSame(error, thrown);
        assertEquals(FailingPipeline.NAME, JmcRefusal.notInstrumented());
    }
}
