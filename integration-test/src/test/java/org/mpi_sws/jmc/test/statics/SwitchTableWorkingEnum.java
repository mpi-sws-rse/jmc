package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;
import org.mpi_sws.jmc.test.statics.SwitchTableThreads.Cell;

/**
 * A program for {@link SwitchTableTest} and {@link SwitchTableNewEnumTest} with an enum whose
 * constructor makes many steps. The first use of the enum is inside the initialiser of the table:
 * the compiled switch reads the table before it evaluates its operand. Java gives 12.
 */
final class SwitchTableWorkingEnum implements Supplier<Integer> {

    /** Has no static state. */
    static final class Work {
        private Work() {}

        static void run() {
            Cell cell = new Cell();
            for (int i = 0; i < 20; i++) {
                cell.value = cell.value + 1;
            }
        }
    }

    enum Op {
        ONE,
        TWO;

        Op() {
            Work.run();
        }
    }

    private static int number(String name) {
        switch (Op.valueOf(name)) {
            case ONE:
                return 1;
            case TWO:
                return 2;
            default:
                return 9;
        }
    }

    @Override
    public Integer get() {
        return SwitchTableThreads.numbers(() -> number("ONE"), () -> number("TWO"));
    }
}
