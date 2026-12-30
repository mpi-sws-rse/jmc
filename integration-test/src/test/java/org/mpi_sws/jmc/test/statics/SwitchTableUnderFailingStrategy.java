package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;

/**
 * A program for one test of {@link SwitchTableTest}, in which the initialiser of the table fails.
 * No other test may use it.
 */
final class SwitchTableUnderFailingStrategy implements Supplier<Integer> {

    enum Op {
        ONE,
        TWO
    }

    private static int number(Op op) {
        switch (op) {
            case ONE:
                return 1;
            case TWO:
                return 2;
            default:
                return 9;
        }
    }

    /** Main has the only switch. Java gives 2. */
    @Override
    public Integer get() {
        return number(Op.TWO);
    }
}
