package org.mpi_sws.jmc.test.statics;

import java.util.function.IntSupplier;

/** Runs parts of the programs for {@link SwitchTableTest} in threads. It has no static field. */
final class SwitchTableThreads {

    private SwitchTableThreads() {}

    /** An object with a field that two tasks use. */
    static final class Cell {
        int value;
    }

    /** Runs two bodies in a thread each and waits for both. */
    static void inTwo(Runnable first, Runnable second) {
        Thread one = new Thread(first);
        Thread two = new Thread(second);
        one.start();
        two.start();
        try {
            one.join();
            two.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Asks for two numbers in a thread each. The threads then race on another object, so that there
     * are several executions up to equivalence.
     *
     * @return the two numbers as the digits of one: 12 for 1 and 2
     */
    static int numbers(IntSupplier first, IntSupplier second) {
        Cell one = new Cell();
        Cell two = new Cell();
        Cell shared = new Cell();
        inTwo(
                () -> {
                    one.value = first.getAsInt();
                    shared.value = shared.value + 1;
                },
                () -> {
                    two.value = second.getAsInt();
                    shared.value = shared.value + 1;
                });
        return 10 * one.value + two.value;
    }
}
