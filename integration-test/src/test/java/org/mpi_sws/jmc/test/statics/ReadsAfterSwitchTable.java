package org.mpi_sws.jmc.test.statics;

/**
 * A program without a switch for one test of {@link SwitchTableTest}, for a check that follows
 * another. The JVM initialises its classes once, so no other test may use it. Its name does not
 * begin as those of the programs that the test takes from new loaders.
 */
final class ReadsAfterSwitchTable {

    private ReadsAfterSwitchTable() {}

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
