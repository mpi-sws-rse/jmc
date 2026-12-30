package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.strategies.must.HeapStopJvm;

import java.nio.file.Path;

/**
 * An obligation whose check JMC stops because the heap is nearly full ({@link HeapStopJvm}).
 *
 * <p>What must hold: the answer is never "proved". The rest pins today's answer, which does not name the cause and
 * looks like a defect of the tool; that is due to change by 8 January 2027 (UNKNOWN, with the text of the checker), and
 * then only the constants {@code TODAY} change.
 */
class HeapStopObligationTest {

    private static final String RESULT = "HEAP-OBLIGATION ";
    /** Today's answer, and what its reason begins with. */
    private static final Answer TODAY = Answer.INTERNAL_ERROR;
    private static final String TODAY_REASON = "the exploration was not complete: exhausted=false";

    @TempDir
    private Path directory;

    /** The process chooses one of two values in its one step, so an execution is left when JMC stops the check. */
    @Test
    void workIsLeft_isNeverProved() throws Exception {
        String line = HeapStopJvm.line(HeapStopJvm.run(Child.class, HeapStopJvm.STOPPED, directory), RESULT);
        assertFalse(line.contains("PROVED"), line);
        assertTrue(line.startsWith(RESULT + TODAY.name() + " " + TODAY_REASON), line);
    }

    /** The control: without the look at the heap it is proved, so the test above is about the heap. */
    @Test
    void withoutTheLookAtTheHeap_isProved() throws Exception {
        String line = HeapStopJvm.line(HeapStopJvm.run(Child.class, HeapStopJvm.OFF, directory), RESULT);
        assertEquals(RESULT + "PROVED_UNDER_THE_ASSUMPTIONS null", line);
    }

    /** The program of the child JVM. */
    static final class Child {
        private Child() {}

        public static void main(String[] args) {
            Report r = S5ScanTest.run(new S5ScanPrograms.Clean(), 1);
            Result first = r.results().stream().filter(x -> x.answer() == r.answer()).findFirst().orElseThrow();
            System.out.println(RESULT + r.answer().name() + " " + first.reason());
        }
    }
}
