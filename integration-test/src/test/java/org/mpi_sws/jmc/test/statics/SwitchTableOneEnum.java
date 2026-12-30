package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;
import org.mpi_sws.jmc.test.statics.SwitchTableThreads.Cell;

/** Programs for {@link SwitchTableTest} that switch on one enum of their own. */
final class SwitchTableOneEnum {

    private SwitchTableOneEnum() {}

    /** Has several constants, so that filling the table takes several steps. */
    enum Op {
        ONE,
        TWO,
        THREE,
        FOUR,
        FIVE,
        SIX,
        SEVEN
    }

    /** Gives 9 if the table has no number for the constant. */
    static int number(Op op) {
        switch (op) {
            case ONE:
                return 1;
            case TWO:
                return 2;
            case THREE:
                return 3;
            case FOUR:
                return 4;
            case FIVE:
                return 5;
            case SIX:
                return 6;
            case SEVEN:
                return 7;
            default:
                return 9;
        }
    }

    /** The first switch is in one of two threads. Java gives 12. */
    static final class InThreads implements Supplier<Integer> {
        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(() -> number(Op.ONE), () -> number(Op.TWO));
        }
    }

    /** The first switch is in main, before the threads. Java gives 712. */
    static final class FirstInMain implements Supplier<Integer> {
        @Override
        public Integer get() {
            int before = number(Op.SEVEN);
            return 100 * before
                    + SwitchTableThreads.numbers(() -> number(Op.ONE), () -> number(Op.TWO));
        }
    }

    /** Only one of the threads has a switch. Java gives 15. */
    static final class InOneThread implements Supplier<Integer> {
        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(() -> number(Op.ONE), () -> 5);
        }
    }

    /** As {@link InThreads}, with a switch expression. Java gives 21. */
    static final class Arrows implements Supplier<Integer> {
        private static int parity(Op op) {
            return switch (op) {
                case ONE, THREE, FIVE, SEVEN -> 1;
                case TWO, FOUR, SIX -> 2;
            };
        }

        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(() -> parity(Op.SIX), () -> parity(Op.SEVEN));
        }
    }

    /**
     * Each thread adds the number of its switch to one field, without a lock. Java gives 3, or 1 or
     * 2 if an addition is lost.
     */
    static final class Racy implements Supplier<Integer> {
        private static void add(Cell cell, Op op) {
            int number = number(op);
            cell.value = cell.value + number;
        }

        @Override
        public Integer get() {
            Cell cell = new Cell();
            SwitchTableThreads.inTwo(() -> add(cell, Op.ONE), () -> add(cell, Op.TWO));
            return cell.value;
        }
    }

    /** As {@link Racy}, without a switch. */
    static final class RacyWithoutSwitch implements Supplier<Integer> {
        private static void add(Cell cell, Op op) {
            int number = op == Op.ONE ? 1 : 2;
            cell.value = cell.value + number;
        }

        @Override
        public Integer get() {
            Cell cell = new Cell();
            SwitchTableThreads.inTwo(() -> add(cell, Op.ONE), () -> add(cell, Op.TWO));
            return cell.value;
        }
    }
}
