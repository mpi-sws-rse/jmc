package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;

/** An enum for {@link SwitchTableTest} whose static initialiser runs a switch on its constants. */
enum SwitchTableInInitialiser {
    ONE,
    TWO;

    static final int BOTH;

    static {
        BOTH = 10 * ONE.number() + TWO.number();
    }

    private int number() {
        switch (this) {
            case ONE:
                return 1;
            case TWO:
                return 2;
            default:
                return 9;
        }
    }

    /** Two threads use the enum for the first time. Java gives 132: ten times 12, and 12. */
    static final class InThreads implements Supplier<Integer> {
        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(() -> BOTH, () -> BOTH);
        }
    }
}
