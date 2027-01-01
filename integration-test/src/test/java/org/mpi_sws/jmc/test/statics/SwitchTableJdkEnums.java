package org.mpi_sws.jmc.test.statics;

import java.time.DayOfWeek;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Programs for {@link SwitchTableTest} that switch on enums of the JDK. */
final class SwitchTableJdkEnums {

    private SwitchTableJdkEnums() {}

    private static int number(DayOfWeek day) {
        switch (day) {
            case SUNDAY:
                return 1;
            case MONDAY:
                return 2;
            default:
                return 9;
        }
    }

    private static int number(TimeUnit unit) {
        switch (unit) {
            case SECONDS:
                return 3;
            case DAYS:
                return 4;
            default:
                return 9;
        }
    }

    /** Both threads switch on a day. Java gives 12. */
    static final class Days implements Supplier<Integer> {
        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(
                    () -> number(DayOfWeek.SUNDAY), () -> number(DayOfWeek.MONDAY));
        }
    }

    /** Both threads switch on a unit of time. Java gives 34. */
    static final class Units implements Supplier<Integer> {
        @Override
        public Integer get() {
            return SwitchTableThreads.numbers(
                    () -> number(TimeUnit.SECONDS), () -> number(TimeUnit.DAYS));
        }
    }
}
