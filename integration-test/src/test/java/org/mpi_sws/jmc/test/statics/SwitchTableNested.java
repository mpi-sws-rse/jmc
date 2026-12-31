package org.mpi_sws.jmc.test.statics;

import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * A program for {@link SwitchTableTest} in which a nested, an inner and an anonymous class have a
 * switch and the class around them has none. The anonymous class takes the first number, so the
 * class with the table has a later one. Java gives 123.
 */
final class SwitchTableNested implements Supplier<Integer> {

    enum Op {
        ONE,
        TWO,
        THREE
    }

    static final class Nested {
        private Nested() {}

        static int number(Op op) {
            switch (op) {
                case ONE:
                    return 1;
                default:
                    return 9;
            }
        }
    }

    final class Inner {
        int number(Op op) {
            switch (op) {
                case TWO:
                    return 2;
                default:
                    return 9;
            }
        }
    }

    private static IntSupplier anonymous(Op op) {
        return new IntSupplier() {
            @Override
            public int getAsInt() {
                switch (op) {
                    case THREE:
                        return 3;
                    default:
                        return 9;
                }
            }
        };
    }

    @Override
    public Integer get() {
        Inner inner = new Inner();
        IntSupplier third = anonymous(Op.THREE);
        int two =
                SwitchTableThreads.numbers(
                        () -> Nested.number(Op.ONE), () -> inner.number(Op.TWO));
        return 10 * two + third.getAsInt();
    }
}
