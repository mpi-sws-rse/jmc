package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;

/**
 * A program for {@link SwitchTableTest} that switches on two enums: the compiler puts two
 * arrays into one class. The threads use one enum only, so the other one is used for the first time
 * when the first switch fills both arrays. Java gives 132.
 */
final class SwitchTableTwoEnums implements Supplier<Integer> {

    enum Color {
        RED,
        GREEN,
        BLUE
    }

    enum Size {
        SMALL,
        MIDDLE,
        LARGE
    }

    private static int number(Color color) {
        switch (color) {
            case BLUE:
                return 1;
            case GREEN:
                return 3;
            default:
                return 9;
        }
    }

    private static int number(Size size) {
        switch (size) {
            case LARGE:
                return 2;
            case MIDDLE:
                return 4;
            default:
                return 9;
        }
    }

    @Override
    public Integer get() {
        int colors =
                SwitchTableThreads.numbers(() -> number(Color.BLUE), () -> number(Color.GREEN));
        return 10 * colors + number(Size.LARGE);
    }

    /** Main uses both enums before it starts the threads. Java gives 12. */
    static final class InUse implements Supplier<Integer> {
        @Override
        public Integer get() {
            Color color = Color.BLUE;
            Size size = Size.LARGE;
            return SwitchTableThreads.numbers(() -> number(color), () -> number(size));
        }
    }
}
