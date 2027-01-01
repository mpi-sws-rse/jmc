package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;

/**
 * Programs for {@link SwitchTableTest} with an enum that the JVM cannot initialise. The first use
 * of the enum is inside the initialiser of the table, which ends with that error and fails too.
 */
final class SwitchTableFailingEnum {

    private SwitchTableFailingEnum() {}

    enum Op {
        ONE,
        TWO;

        Op() {
            throw new IllegalStateException("no constants");
        }
    }

    private static int number(String name) {
        switch (Op.valueOf(name)) {
            case ONE:
                return 3;
            case TWO:
                return 4;
            default:
                return 9;
        }
    }

    /**
     * Main catches the error, and other threads run after that. Gives 112 if the error is that of
     * the first use in the JVM, and 212 if it is that of a later one.
     */
    static final class Caught implements Supplier<Integer> {
        @Override
        public Integer get() {
            int how;
            try {
                how = number("ONE");
            } catch (ExceptionInInitializerError e) {
                how = 1;
            } catch (NoClassDefFoundError e) {
                how = 2;
            }
            return 100 * how + SwitchTableThreads.numbers(() -> 1, () -> 2);
        }
    }

    /** The error ends main. */
    static final class Uncaught implements Supplier<Integer> {
        @Override
        public Integer get() {
            return number("ONE");
        }
    }
}
