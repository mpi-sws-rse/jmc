package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * The record of a class that could not be instrumented, and what it makes of the refusal of a
 * running check. JMC never clears the record, so one method makes all the steps in order, and the
 * test clears it at the end: every later check in this JVM would be refused.
 */
class JmcRefusalNotInstrumentedTest {

    /** What a check says about the first class recorded. */
    private static final String REFUSAL = "not supported: class a.First could not be instrumented";

    /** Makes a refused call, as a program does that catches the exception. */
    private static void refusedCall() {
        JmcUnsupportedFeatureException e =
                assertThrows(
                        JmcUnsupportedFeatureException.class, () -> JmcRefusal.refuse("the call"));
        assertEquals("not supported: the call", e.getMessage());
    }

    /** The running check is refused because of the class. */
    private static void refusedForTheClass() {
        assertEquals(REFUSAL, JmcRefusal.refused());
        JmcUnsupportedFeatureException e =
                assertThrows(JmcUnsupportedFeatureException.class, JmcRefusal::throwIfRefused);
        assertEquals(REFUSAL, e.getMessage());
    }

    /** Nothing is refused. */
    private static void notRefused() {
        assertNull(JmcRefusal.refused());
        JmcRefusal.throwIfRefused();
    }

    /** Later tests in this JVM run checks of their own. */
    @AfterEach
    void clearTheRecord() throws ReflectiveOperationException {
        var record = JmcRefusal.class.getDeclaredField("NOT_INSTRUMENTED");
        record.setAccessible(true);
        ((AtomicReference<?>) record.get(null)).set(null);
        assertNull(JmcRefusal.notInstrumented());
    }

    /** Before the first record, during a check, between two checks and in the second one. */
    @Test
    void theRecordRefusesEveryCheck() {
        assertNull(JmcRefusal.notInstrumented());
        notRefused();

        // A check without such a class: only a refused call counts.
        JmcRefusal.begin();
        try {
            notRefused();
            refusedCall();
            assertEquals("not supported: the call", JmcRefusal.refused());

            // The class is recorded during the check, after the call, and comes before it.
            JmcRefusal.classNotInstrumented("a.First");
            refusedForTheClass();

            // The first class is kept.
            JmcRefusal.classNotInstrumented("b.Second");
            assertEquals("a.First", JmcRefusal.notInstrumented());
            refusedForTheClass();
        } finally {
            JmcRefusal.end();
        }

        // Outside a check nothing is refused, and the record stays.
        notRefused();
        JmcRefusal.classNotInstrumented("c.Third");
        notRefused();
        assertEquals("a.First", JmcRefusal.notInstrumented());

        // A later check is refused from its start, also if a call or an event is refused in it.
        JmcRefusal.begin();
        try {
            refusedForTheClass();
            JmcRefusal.recorded(
                    new JmcUnsupportedEventException(JmcRuntimeEvent.Type.ND_EVENT, "the test"));
            refusedForTheClass();
            refusedCall();
            refusedForTheClass();
        } finally {
            JmcRefusal.end();
        }
        notRefused();
    }
}
