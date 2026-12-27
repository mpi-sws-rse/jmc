package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/**
 * An {@link Error} during a transformation whose own text cannot be read. The JVM keeps the first
 * class that is recorded, so this class needs a JVM of its own to show that the record is made
 * here.
 */
class TransformErrorWithFailingTextTest {

    /** An error whose methods that return a text throw. */
    private static final class ErrorWithoutText extends Error {

        private static final long serialVersionUID = 1L;

        @Override
        public String getMessage() {
            throw new IllegalStateException("no message");
        }

        @Override
        public String toString() {
            throw new IllegalStateException("no text");
        }
    }

    /**
     * The error itself leaves the transformer, not the exception of its methods; the class is
     * recorded, and a check that starts later is refused because of it.
     */
    @Test
    void theErrorIsPassedOnAndALaterCheckIsRefused() {
        byte[] input = FailingPipeline.classFile();
        Error error = new ErrorWithoutText();
        Throwable thrown =
                assertThrows(
                        Throwable.class,
                        () ->
                                FailingPipeline.transform(
                                        null, FailingPipeline.throwing(error), input));
        assertSame(error, thrown);
        assertEquals(FailingPipeline.NAME, JmcRefusal.notInstrumented());

        JmcRefusal.begin();
        try {
            assertEquals(
                    "not supported: class "
                            + FailingPipeline.NAME
                            + " could not be instrumented",
                    JmcRefusal.refused());
        } finally {
            JmcRefusal.end();
        }
    }
}
