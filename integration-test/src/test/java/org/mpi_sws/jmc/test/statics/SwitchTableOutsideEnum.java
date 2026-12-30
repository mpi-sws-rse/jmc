package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;
import org.mpi_sws.jmc.uninstrumented.SwitchTableOutsideOp;

/**
 * Programs for {@link SwitchTableTest} with an enum outside the instrumented packages, whose
 * constructor calls {@link SwitchTableWork}.
 */
final class SwitchTableOutsideEnum {

    private SwitchTableOutsideEnum() {}

    /** Reads the table before it makes the first use of the enum. */
    private static int number(String name) {
        switch (SwitchTableOutsideOp.valueOf(name)) {
            case ONE:
                return 1;
            case TWO:
                return 2;
            default:
                return 9;
        }
    }

    /** Two threads come to their first switch. Java gives 12. */
    static final class InThreads implements Supplier<Integer> {
        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(() -> number("ONE"), () -> number("TWO"));
        }
    }

    /** Each thread does the work itself. Java gives 12. */
    static final class WithoutEnum implements Supplier<Integer> {
        private static int worked(int number) {
            SwitchTableWork.run();
            return number;
        }

        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(() -> worked(1), () -> worked(2));
        }
    }
}
