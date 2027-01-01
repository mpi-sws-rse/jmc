package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;

/** An enum for {@link SwitchTableTest} whose own method switches on the constant. */
enum SwitchTableInEnum {
    ONE,
    TWO;

    int number() {
        switch (this) {
            case ONE:
                return 1;
            case TWO:
                return 2;
            default:
                return 9;
        }
    }

    /** Two threads call the method. Java gives 12. */
    static final class InThreads implements Supplier<Integer> {
        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(() -> ONE.number(), () -> TWO.number());
        }
    }
}
