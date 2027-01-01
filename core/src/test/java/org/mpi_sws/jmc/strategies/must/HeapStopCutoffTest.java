package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;

import java.nio.file.Path;

/**
 * A cutoff run whose check JMC stops because the heap is nearly full ({@link HeapStopJvm}).
 *
 * <p>What must hold: with work left the verdict is never SAFE. The rest pins today's answer, which does not name the
 * cause; that is due to change by 8 January 2027, and then only the constants {@code TODAY} change.
 */
class HeapStopCutoffTest {

    /** Today's reason and detail, for both cases. */
    private static final String TODAY_REASON = "INCOMPLETE";
    private static final String TODAY_DETAIL = "missing: exhausted, processes";

    @TempDir
    private Path directory;

    /** The process chooses one of two values, so an execution is left when JMC stops the check. */
    @Test
    void workIsLeft_isNeverSafe() throws Exception {
        String text = HeapStopJvm.run(Child.class, HeapStopJvm.STOPPED, directory, "2");
        String line = HeapStopJvm.line(text, "CUTOFF-RESULT ");
        assertFalse(line.contains("verdict=SAFE"), line);
        assertFalse(line.contains("assuming"), line);
        notNamed(text, line);
    }

    /**
     * The process has one execution, and nothing is left when JMC stops the check. SAFE would be right here. Today the
     * run is incomplete, since the run does not tell the checker that no work is left ({@code hasUnexplored}).
     */
    @Test
    void nothingIsLeft_isNotSafeToday() throws Exception {
        String text = HeapStopJvm.run(Child.class, HeapStopJvm.STOPPED, directory, "1");
        notNamed(text, HeapStopJvm.line(text, "CUTOFF-RESULT "));
    }

    private static void notNamed(String text, String line) {
        assertTrue(line.startsWith("CUTOFF-RESULT verdict=UNKNOWN reason=" + TODAY_REASON + " "), line);
        assertTrue(line.contains(" complete=1 "), line);
        assertTrue(line.endsWith(" detail=" + TODAY_DETAIL), line);
        assertTrue(text.contains(CutoffRun.ASSUMPTIONS + "\n" + line), "the premises are printed above: " + text);
    }

    /** The control: without the look at the heap both programs are SAFE, so the tests above are about the heap. */
    @Test
    void withoutTheLookAtTheHeap_isSafe() throws Exception {
        for (String values : new String[] {"1", "2"}) {
            String line = HeapStopJvm.line(HeapStopJvm.run(Child.class, HeapStopJvm.OFF, directory, values),
                    "CUTOFF-RESULT ");
            assertTrue(line.startsWith("CUTOFF-RESULT verdict=SAFE "), line);
            assertTrue(line.contains(" complete=" + values + " "), line);
        }
    }

    /** The program of the child JVM. */
    static final class Child {
        private Child() {}

        public static void main(String[] args) {
            int values = Integer.parseInt(args[1]);
            CutoffRun.reportAndHalt(CutoffRun.run(() -> MpProcess.spawn("p", () -> Nondet.chooseIndex(values)),
                    CutoffRun.Options.defaults().withReportPath(args[0])));
        }
    }
}
