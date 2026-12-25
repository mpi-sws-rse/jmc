package org.mpi_sws.jmc.test.jmt;

/** Programs that fail with a failure whose text is code of the program. */
public class JmtFailureTextProgram {
    volatile int y;
    volatile int z;

    /** An assertion failure whose text reads a volatile field of the program. */
    static final class ReadingFailure extends AssertionError {
        private final transient JmtFailureTextProgram program;

        ReadingFailure(JmtFailureTextProgram program) {
            this.program = program;
        }

        @Override
        public String getMessage() {
            return "text with z = " + program.z;
        }
    }

    /**
     * The main thread joins the only other thread and then fails in every execution. Every run
     * is complete when the failure is raised.
     */
    public void failsAfterTheJoin() {
        Thread t = new Thread(() -> y = 1);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        z = 1;
        throw new ReadingFailure(this);
    }
}
