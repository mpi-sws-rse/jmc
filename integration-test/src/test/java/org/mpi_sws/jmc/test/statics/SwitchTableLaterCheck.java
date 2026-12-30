package org.mpi_sws.jmc.test.statics;

/** A program without a switch for {@link SwitchTableTest}, for a check that follows another. */
final class SwitchTableLaterCheck {

    private SwitchTableLaterCheck() {}

    /** Holds an object that its own initialiser makes. */
    static final class Shared {
        static int[] numbers = {1};
    }

    /** Its initialiser reads the object of {@link Shared}. */
    static final class Late {
        static int first = Shared.numbers[0];
    }

    /** Main reads the object, and then uses the other class. Java gives 11. */
    static int get() {
        int before = Shared.numbers[0];
        return 10 * before + Late.first;
    }
}
