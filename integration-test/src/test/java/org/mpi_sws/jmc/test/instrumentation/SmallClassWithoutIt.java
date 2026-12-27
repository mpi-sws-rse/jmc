package org.mpi_sws.jmc.test.instrumentation;

/**
 * The program of {@link LargeClassWithUnusedMethod} without its large method. The agent instruments
 * this class, so a check finds the lost update.
 */
public final class SmallClassWithoutIt {

    /** The field that both threads increment. */
    static int count;

    /** Not used here; it keeps the fields of the two classes the same. */
    static int other;

    private SmallClassWithoutIt() {}

    /** Increments the field: a read and a write. */
    static void increment() {
        count++;
    }

    /**
     * Two threads call {@link #increment} without a lock, so an increment can be lost, and the
     * assertion fails then.
     */
    static void run() {
        count = 0;
        Thread second = new Thread(SmallClassWithoutIt::increment);
        second.start();
        increment();
        try {
            second.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (count != 2) {
            throw new AssertionError("lost update");
        }
    }
}
