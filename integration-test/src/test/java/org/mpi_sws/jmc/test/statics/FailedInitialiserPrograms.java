package org.mpi_sws.jmc.test.statics;

import java.util.ArrayList;
import java.util.List;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Programs in which a static initialiser throws, or catches what is thrown in it.
 *
 * <p>The JVM runs an initialiser that throws once. So each strategy has classes of its own, in a
 * subclass, and a static method is for one test only.
 *
 * <p>An initialiser that throws leaves its start event without an end event, and JMC then runs no
 * other task in that execution. So the programs end their thread before they use the class, unless
 * the name says otherwise.
 */
abstract class FailedInitialiserPrograms {

    /** Returns the programs with the classes of the strategy. */
    static FailedInitialiserPrograms of(String strategy) {
        switch (strategy) {
            case "random":
                return new UnderRandom();
            case "pct":
                return new UnderPct();
            case "trust":
                return new UnderTrust();
            default:
                throw new IllegalArgumentException(strategy);
        }
    }

    /** The class whose failure {@link #catchesTheError} catches. */
    abstract Class<?> bad();

    /** Its initialiser sets a table to 7 and throws; the program catches that. Java gives 7. */
    abstract int catchesTheError();

    /** As {@link #catchesTheError}, with the thread after the use of the class. */
    abstract int catchesTheErrorThenRaces();

    /** Reads the table and does not use the class that sets it. Java gives 0. */
    abstract int readsTable();

    /** The class whose failure {@link #doesNotCatchTheError} does not catch. */
    abstract Class<?> uncaught();

    /** As {@link #catchesTheError}, with other classes, and the error ends the program. */
    abstract int doesNotCatchTheError();

    /** Reads the table that the class of {@link #uncaught} sets. Java gives 0. */
    abstract int readsTableOfUncaught();

    /** An outer initialiser catches the error of an inner one and completes. Java gives 5. */
    abstract int outerCatches();

    /** An inner initialiser fails and the outer one with it. Java gives 3. */
    abstract int bothFail();

    /** The class whose initialiser reads a field of another class and then throws. */
    abstract Class<?> onlyReads();

    /** Catches the error of {@link #onlyReads} and reads the same field. Java gives 10. */
    abstract int catchesAfterRead();

    /** Reads the field without the class that fails. Java gives 10. */
    abstract int readsSource();

    /** The class whose initialiser adds to the list of another class and then throws. */
    abstract Class<?> adds();

    /** Catches the error of {@link #adds} and returns the size of the list. Java gives 1. */
    abstract int catchesAfterAdd();

    /** Returns the size of the list without the class that fails. Java gives 0. */
    abstract int readsList();

    /** An object with a field that two threads change. */
    static final class Cell {
        int value;
    }

    /** Has a thread and main add one to a new object: several executions up to equivalence. */
    static void race() {
        Cell cell = new Cell();
        Runnable add = () -> cell.value = cell.value + 1;
        Thread thread = new Thread(add);
        thread.start();
        add.run();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Uses no class with a static initialiser. Returns 1. */
    static int harmless() {
        race();
        return 1;
    }

    /** The classes for the strategy {@code random}. */
    static final class UnderRandom extends FailedInitialiserPrograms {

        /** Its own initialiser gives 0. */
        static final class Table {
            static int value = Integer.parseInt("0");
        }

        /** Its initialiser sets the field of {@link Table} to 7 and then throws. */
        static final class Bad {
            static int number;

            static {
                Table.value = 7;
                number = Integer.parseInt("none");
            }
        }

        private static void useBad() {
            try {
                int number = Bad.number;
                throw new AssertionError("usable: " + number);
            } catch (LinkageError e) {
                // the first use in a JVM and the later ones give different linkage errors
            }
        }

        @Override
        Class<?> bad() {
            return Bad.class;
        }

        @Override
        int catchesTheError() {
            race();
            useBad();
            return Table.value;
        }

        @Override
        int catchesTheErrorThenRaces() {
            useBad();
            int found = Table.value;
            race();
            return found;
        }

        @Override
        int readsTable() {
            return Table.value;
        }

        /** Its own initialiser gives 0. */
        static final class UncaughtTable {
            static int value = Integer.parseInt("0");
        }

        /** As {@link Bad}, with another table. */
        static final class Uncaught {
            static int number;

            static {
                UncaughtTable.value = 7;
                number = Integer.parseInt("none");
            }
        }

        @Override
        Class<?> uncaught() {
            return Uncaught.class;
        }

        @Override
        int doesNotCatchTheError() {
            return Uncaught.number;
        }

        @Override
        int readsTableOfUncaught() {
            return UncaughtTable.value;
        }

        /** Its initialiser throws. */
        static final class InnerFails {
            static int number = Integer.parseInt("none");
        }

        /** Its initialiser catches any error of the one of {@link InnerFails}, and gives 5. */
        static final class OuterCatches {
            static int value;

            static {
                int found;
                try {
                    found = InnerFails.number;
                } catch (LinkageError e) {
                    found = 5;
                }
                value = found;
            }
        }

        @Override
        int outerCatches() {
            race();
            return OuterCatches.value;
        }

        /** Its initialiser throws. */
        static final class InnerOfTwo {
            static int number = Integer.parseInt("none");
        }

        /** Its initialiser does not catch the error of the one of {@link InnerOfTwo}. */
        static final class OuterOfTwo {
            static int value = InnerOfTwo.number;
        }

        @Override
        int bothFail() {
            race();
            try {
                return OuterOfTwo.value;
            } catch (LinkageError e) {
                return 3;
            }
        }

        /** Its own initialiser gives 10, and nothing changes it. */
        static final class Source {
            static int value = Integer.parseInt("10");
        }

        /** Its initialiser reads the field of {@link Source} and then throws. */
        static final class OnlyReads {
            static int number = Integer.parseInt("none" + Source.value);
        }

        @Override
        Class<?> onlyReads() {
            return OnlyReads.class;
        }

        @Override
        int catchesAfterRead() {
            try {
                return OnlyReads.number;
            } catch (LinkageError e) {
                return Source.value;
            }
        }

        @Override
        int readsSource() {
            return Source.value;
        }

        /** Its own initialiser gives an empty list. */
        static final class Keeper {
            static final List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser adds to the list of {@link Keeper} and then throws. */
        static final class Adds {
            static int number;

            static {
                Keeper.LIST.add("a");
                number = Integer.parseInt("none");
            }
        }

        @Override
        Class<?> adds() {
            return Adds.class;
        }

        @Override
        int catchesAfterAdd() {
            try {
                return Adds.number;
            } catch (LinkageError e) {
                return Keeper.LIST.size();
            }
        }

        @Override
        int readsList() {
            return Keeper.LIST.size();
        }
    }

    /** The classes for the strategy {@code pct}. */
    static final class UnderPct extends FailedInitialiserPrograms {

        /** Its own initialiser gives 0. */
        static final class Table {
            static int value = Integer.parseInt("0");
        }

        /** Its initialiser sets the field of {@link Table} to 7 and then throws. */
        static final class Bad {
            static int number;

            static {
                Table.value = 7;
                number = Integer.parseInt("none");
            }
        }

        private static void useBad() {
            try {
                int number = Bad.number;
                throw new AssertionError("usable: " + number);
            } catch (LinkageError e) {
                // the first use in a JVM and the later ones give different linkage errors
            }
        }

        @Override
        Class<?> bad() {
            return Bad.class;
        }

        @Override
        int catchesTheError() {
            race();
            useBad();
            return Table.value;
        }

        @Override
        int catchesTheErrorThenRaces() {
            useBad();
            int found = Table.value;
            race();
            return found;
        }

        @Override
        int readsTable() {
            return Table.value;
        }

        /** Its own initialiser gives 0. */
        static final class UncaughtTable {
            static int value = Integer.parseInt("0");
        }

        /** As {@link Bad}, with another table. */
        static final class Uncaught {
            static int number;

            static {
                UncaughtTable.value = 7;
                number = Integer.parseInt("none");
            }
        }

        @Override
        Class<?> uncaught() {
            return Uncaught.class;
        }

        @Override
        int doesNotCatchTheError() {
            return Uncaught.number;
        }

        @Override
        int readsTableOfUncaught() {
            return UncaughtTable.value;
        }

        /** Its initialiser throws. */
        static final class InnerFails {
            static int number = Integer.parseInt("none");
        }

        /** Its initialiser catches any error of the one of {@link InnerFails}, and gives 5. */
        static final class OuterCatches {
            static int value;

            static {
                int found;
                try {
                    found = InnerFails.number;
                } catch (LinkageError e) {
                    found = 5;
                }
                value = found;
            }
        }

        @Override
        int outerCatches() {
            race();
            return OuterCatches.value;
        }

        /** Its initialiser throws. */
        static final class InnerOfTwo {
            static int number = Integer.parseInt("none");
        }

        /** Its initialiser does not catch the error of the one of {@link InnerOfTwo}. */
        static final class OuterOfTwo {
            static int value = InnerOfTwo.number;
        }

        @Override
        int bothFail() {
            race();
            try {
                return OuterOfTwo.value;
            } catch (LinkageError e) {
                return 3;
            }
        }

        /** Its own initialiser gives 10, and nothing changes it. */
        static final class Source {
            static int value = Integer.parseInt("10");
        }

        /** Its initialiser reads the field of {@link Source} and then throws. */
        static final class OnlyReads {
            static int number = Integer.parseInt("none" + Source.value);
        }

        @Override
        Class<?> onlyReads() {
            return OnlyReads.class;
        }

        @Override
        int catchesAfterRead() {
            try {
                return OnlyReads.number;
            } catch (LinkageError e) {
                return Source.value;
            }
        }

        @Override
        int readsSource() {
            return Source.value;
        }

        /** Its own initialiser gives an empty list. */
        static final class Keeper {
            static final List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser adds to the list of {@link Keeper} and then throws. */
        static final class Adds {
            static int number;

            static {
                Keeper.LIST.add("a");
                number = Integer.parseInt("none");
            }
        }

        @Override
        Class<?> adds() {
            return Adds.class;
        }

        @Override
        int catchesAfterAdd() {
            try {
                return Adds.number;
            } catch (LinkageError e) {
                return Keeper.LIST.size();
            }
        }

        @Override
        int readsList() {
            return Keeper.LIST.size();
        }
    }

    /** The classes for the strategy {@code trust}. */
    static final class UnderTrust extends FailedInitialiserPrograms {

        /** Its own initialiser gives 0. */
        static final class Table {
            static int value = Integer.parseInt("0");
        }

        /** Its initialiser sets the field of {@link Table} to 7 and then throws. */
        static final class Bad {
            static int number;

            static {
                Table.value = 7;
                number = Integer.parseInt("none");
            }
        }

        private static void useBad() {
            try {
                int number = Bad.number;
                throw new AssertionError("usable: " + number);
            } catch (LinkageError e) {
                // the first use in a JVM and the later ones give different linkage errors
            }
        }

        @Override
        Class<?> bad() {
            return Bad.class;
        }

        @Override
        int catchesTheError() {
            race();
            useBad();
            return Table.value;
        }

        @Override
        int catchesTheErrorThenRaces() {
            useBad();
            int found = Table.value;
            race();
            return found;
        }

        @Override
        int readsTable() {
            return Table.value;
        }

        /** Its own initialiser gives 0. */
        static final class UncaughtTable {
            static int value = Integer.parseInt("0");
        }

        /** As {@link Bad}, with another table. */
        static final class Uncaught {
            static int number;

            static {
                UncaughtTable.value = 7;
                number = Integer.parseInt("none");
            }
        }

        @Override
        Class<?> uncaught() {
            return Uncaught.class;
        }

        @Override
        int doesNotCatchTheError() {
            return Uncaught.number;
        }

        @Override
        int readsTableOfUncaught() {
            return UncaughtTable.value;
        }

        /** Its initialiser throws. */
        static final class InnerFails {
            static int number = Integer.parseInt("none");
        }

        /** Its initialiser catches any error of the one of {@link InnerFails}, and gives 5. */
        static final class OuterCatches {
            static int value;

            static {
                int found;
                try {
                    found = InnerFails.number;
                } catch (LinkageError e) {
                    found = 5;
                }
                value = found;
            }
        }

        @Override
        int outerCatches() {
            race();
            return OuterCatches.value;
        }

        /** Its initialiser throws. */
        static final class InnerOfTwo {
            static int number = Integer.parseInt("none");
        }

        /** Its initialiser does not catch the error of the one of {@link InnerOfTwo}. */
        static final class OuterOfTwo {
            static int value = InnerOfTwo.number;
        }

        @Override
        int bothFail() {
            race();
            try {
                return OuterOfTwo.value;
            } catch (LinkageError e) {
                return 3;
            }
        }

        /** Its own initialiser gives 10, and nothing changes it. */
        static final class Source {
            static int value = Integer.parseInt("10");
        }

        /** Its initialiser reads the field of {@link Source} and then throws. */
        static final class OnlyReads {
            static int number = Integer.parseInt("none" + Source.value);
        }

        @Override
        Class<?> onlyReads() {
            return OnlyReads.class;
        }

        @Override
        int catchesAfterRead() {
            try {
                return OnlyReads.number;
            } catch (LinkageError e) {
                return Source.value;
            }
        }

        @Override
        int readsSource() {
            return Source.value;
        }

        /** Its own initialiser gives an empty list. */
        static final class Keeper {
            static final List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser adds to the list of {@link Keeper} and then throws. */
        static final class Adds {
            static int number;

            static {
                Keeper.LIST.add("a");
                number = Integer.parseInt("none");
            }
        }

        @Override
        Class<?> adds() {
            return Adds.class;
        }

        @Override
        int catchesAfterAdd() {
            try {
                return Adds.number;
            } catch (LinkageError e) {
                return Keeper.LIST.size();
            }
        }

        @Override
        int readsList() {
            return Keeper.LIST.size();
        }
    }

    /** Set by the initialiser of {@link FailsBeforeLate}. */
    static final class EarlyTable {
        static int value = Integer.parseInt("0");
    }

    /** Its initialiser sets the field of {@link EarlyTable} to 7 and then throws. */
    static final class FailsBeforeLate {
        static int number;

        static {
            EarlyTable.value = 7;
            number = Integer.parseInt("none");
        }
    }

    /** Is initialised after the failure and copies what it left. */
    static final class Late {
        static int copy = EarlyTable.value;
    }

    /** Catches the error, then uses the class that copies. Java gives 7. */
    static int copiesAfterTheError() {
        try {
            return FailsBeforeLate.number;
        } catch (LinkageError e) {
            return Late.copy;
        }
    }

    /** Its initialiser throws and uses no other class. */
    static final class Lone {
        static int number = Integer.parseInt("none");
    }

    /** Tells the two errors apart. Java gives the first one at the first use of a program. */
    static String whichError() {
        try {
            return "usable: " + Lone.number;
        } catch (ExceptionInInitializerError e) {
            return "first";
        } catch (NoClassDefFoundError e) {
            return "later";
        }
    }

    /** Its initialiser throws. */
    static final class InnerOnce {
        static int number = Integer.parseInt("none");
    }

    /** Its initialiser catches only the error of the first use of {@link InnerOnce}: 5. */
    static final class OuterOnce {
        static int value;

        static {
            int found;
            try {
                found = InnerOnce.number;
            } catch (ExceptionInInitializerError e) {
                found = 5;
            }
            value = found;
        }
    }

    /** Returns the field and adds one to it. Java gives 5. */
    static int outerCatchesTheFirstErrorOnly() {
        int found = OuterOnce.value;
        OuterOnce.value = found + 1;
        return found;
    }

    /** Its initialiser throws. */
    static final class OptionalPart {
        static int number = Integer.parseInt("none");
    }

    /** Its initialiser does without {@link OptionalPart}, whatever the error is. */
    static final class WithFallback {
        static int value;

        static {
            int found;
            try {
                found = OptionalPart.number;
            } catch (LinkageError e) {
                found = 5;
            }
            value = found;
        }
    }

    /** Uses the fallback. Java gives 5. */
    static int fallback() {
        return WithFallback.value;
    }

    /** Remembers over all executions that it was called. The agent leaves it as it is. */
    @JmcIgnoreInstrumentation
    static final class OncePerJvm {
        private static boolean called;

        private OncePerJvm() {}

        static void call() {
            if (called) {
                throw new IllegalStateException("called before");
            }
            called = true;
        }
    }

    /** Its initialiser completes in the JVM and throws when it is run again. */
    static final class CallsOnce {
        static int value;

        static {
            OncePerJvm.call();
            value = 5;
        }
    }

    /** Returns the field and adds one to it. Java gives 5. */
    static int callsOnce() {
        int found = CallsOnce.value;
        CallsOnce.value = found + 1;
        return found;
    }

    /** Hands over a list. The agent leaves it as it is, so its accesses are not seen. */
    @JmcIgnoreInstrumentation
    static final class Slot {
        private static List<String> list;

        private Slot() {}

        static void give(List<String> given) {
            list = given;
        }

        static void addOne() {
            list.add("a");
        }
    }

    /** Its own initialiser gives an empty list. */
    static final class Given {
        static final List<String> LIST = new ArrayList<>();
    }

    /** Its initialiser adds to a list whose class it does not name, and then throws. */
    static final class AddsToGiven {
        static int number;

        static {
            Slot.addOne();
            number = Integer.parseInt("none");
        }
    }

    /** Gives a list away, catches the error and returns the size of the list. Java gives 1. */
    static int addsToGivenList() {
        Slot.give(Given.LIST);
        try {
            return AddsToGiven.number;
        } catch (LinkageError e) {
            return Given.LIST.size();
        }
    }

    /** Set to 7 and then to 8 by the initialiser of {@link Careful}. */
    static final class CarefulTable {
        static int value = Integer.parseInt("0");
    }

    /** Its initialiser catches the exception that is thrown in it, and completes. */
    static final class Careful {
        static {
            CarefulTable.value = 7;
            try {
                CarefulTable.value = Integer.parseInt("none");
            } catch (NumberFormatException e) {
                CarefulTable.value = 8;
            }
        }

        private Careful() {}

        static void use() {}
    }

    /** Uses a class whose initialiser completes. Java gives 8. */
    static int completes() {
        Careful.use();
        int found = CarefulTable.value;
        race();
        return found;
    }

    /** Set by the initialiser of {@link EnumFails}. */
    static final class TableOfEnum {
        static int value = Integer.parseInt("0");
    }

    /** An enum whose initialiser sets the field of another class and then throws. */
    enum EnumFails {
        ONE;

        static {
            TableOfEnum.value = 7;
            Integer.parseInt("none");
        }
    }

    /** Catches the error of the enum. Java gives 7. */
    static int enumFails() {
        try {
            throw new AssertionError("usable: " + EnumFails.ONE.ordinal());
        } catch (LinkageError e) {
            return TableOfEnum.value;
        }
    }

    /** Set by the initialiser of {@link InterfaceFails}. */
    static final class TableOfInterface {
        static int value = Integer.parseInt("0");
    }

    /** An interface whose initialiser sets the field of another class and then throws. */
    interface InterfaceFails {
        int NUMBER = fail();

        /** Does what the initialiser does. */
        static int fail() {
            TableOfInterface.value = 7;
            return Integer.parseInt("none");
        }
    }

    /** Catches the error of the interface. Java gives 7. */
    static int interfaceFails() {
        try {
            throw new AssertionError("usable: " + InterfaceFails.NUMBER);
        } catch (LinkageError e) {
            return TableOfInterface.value;
        }
    }

    /** Its initialiser does nothing that throws. */
    static final class Healthy {
        static int value = Integer.parseInt("1");
    }

    /** Reads the field of {@link Healthy}. Java gives 1. */
    static int readsHealthy() {
        return Healthy.value;
    }

    /** Its initialiser does nothing that throws. For a use outside a check only. */
    static final class UsedOutside {
        static int value = Integer.parseInt("1");
    }

    /** Reads the field of {@link UsedOutside}. Java gives 1. */
    static int readsUsedOutside() {
        return UsedOutside.value;
    }
}
