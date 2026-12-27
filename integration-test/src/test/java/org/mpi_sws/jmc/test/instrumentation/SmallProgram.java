package org.mpi_sws.jmc.test.instrumentation;

/** Programs that the agent instruments and that do not use {@link TooLargeWhenInstrumented}. */
public final class SmallProgram {

    /** A shared field: its accesses are events. */
    private int x;

    private SmallProgram() {}

    /** A thread writes the field, and main reads it after the join: there is no failure. */
    static void passes() {
        SmallProgram shared = new SmallProgram();
        Thread writer = new Thread(() -> shared.x = 1);
        writer.start();
        try {
            writer.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (shared.x != 1) {
            throw new AssertionError("lost write");
        }
    }

    /** Main fails in every execution. */
    static void fails() {
        passes();
        throw new AssertionError("deliberate");
    }
}
