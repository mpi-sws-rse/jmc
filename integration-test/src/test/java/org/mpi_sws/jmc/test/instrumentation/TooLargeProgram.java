package org.mpi_sws.jmc.test.instrumentation;

/**
 * A program that uses {@link TooLargeWhenInstrumented}. The class is loaded when the program first
 * runs, not when this class is loaded.
 */
public final class TooLargeProgram {

    private TooLargeProgram() {}

    /**
     * Two threads increment one field without a lock, so an increment can be lost and the assertion
     * can fail. Without instrumentation the increments are no events: each thread makes all of its
     * increments in one step, and the assertion holds in every execution that JMC runs.
     */
    static void twoThreads() {
        TooLargeWhenInstrumented counter = new TooLargeWhenInstrumented();
        Thread first = new Thread(counter::add);
        Thread second = new Thread(counter::add);
        first.start();
        second.start();
        try {
            first.join();
            second.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (counter.value() != 2 * TooLargeWhenInstrumented.INCREMENTS) {
            throw new AssertionError("lost increment");
        }
    }
}
