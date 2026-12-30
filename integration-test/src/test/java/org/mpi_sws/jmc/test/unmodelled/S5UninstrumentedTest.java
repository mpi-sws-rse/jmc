package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.mp.obligation.Report;

/**
 * A class that the agent cannot rewrite is a refusal for the whole JVM: plan/ind/cav/S5-TESTS.md 18 (RR3). It ends
 * every later check of its JVM, so this class has one method and needs a JVM of its own.
 */
@JmcIgnoreInstrumentation
class S5UninstrumentedTest {
    private static final String NAME = "org.mpi_sws.jmc.test.instrumentation.TooLargeWhenInstrumented";

    @Test
    void rr3_everyLaterObligation() throws ClassNotFoundException {
        assertEquals("PROVED_UNDER_THE_ASSUMPTIONS", S5RecordedRefusalTest.run(true, new S5RefusalPrograms.Clean()).answer().name());
        Class.forName(NAME);
        for (boolean scan : new boolean[] {true, false}) {
            for (int call = 1; call <= 2; call++) {
                Report r = S5RecordedRefusalTest.run(scan, new S5RefusalPrograms.Clean());
                System.out.println("S5 TEXT RR3 " + r.toString().replace('\n', ' '));
                assertEquals("UNSUPPORTED", r.answer().name(), r.toString());
                assertFalse(r.toString().contains("PROVED"), r.toString());
                for (String t : new String[] {"a", "b"}) {
                    assertEquals("UNSUPPORTED", r.result(t, 1).answer().name(), r.toString());
                    String reason = r.result(t, 1).reason();
                    assertTrue(reason.contains(NAME) || reason.contains("JVM"), reason);
                }
            }
        }
    }
}
