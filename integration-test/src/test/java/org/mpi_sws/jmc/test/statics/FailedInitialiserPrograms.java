package org.mpi_sws.jmc.test.statics;

/**
 * Programs in which a static initialiser throws, or catches what is thrown in it.
 *
 * <p>The JVM runs an initialiser that throws once. Each method of {@link FailedInitialiserTest}
 * has a JVM of its own, so its programs can share classes.
 *
 * <p>An initialiser that throws leaves its start event without an end event, and JMC then runs no
 * other task in that execution. So the programs end their thread before they use the class, unless
 * the name says otherwise.
 */
final class FailedInitialiserPrograms {

    private FailedInitialiserPrograms() {}

    /** An object with a field that two threads change. */
    static final class Cell {
        int value;
    }

    /** Has a thread and main add one to a new object: several executions up to equivalence. */
    private static void race() {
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
            // The first use in a JVM gives an ExceptionInInitializerError, a later one a
            // NoClassDefFoundError; both are linkage errors.
        }
    }

    /** Catches the error of {@link Bad}. Java gives 7. */
    static int catchesTheError() {
        race();
        useBad();
        return Table.value;
    }

    /** As {@link #catchesTheError}, with the thread after the use of the class. */
    static int catchesTheErrorThenRaces() {
        useBad();
        int found = Table.value;
        race();
        return found;
    }

    /** Does not catch the error of {@link Bad}. */
    static int doesNotCatchTheError() {
        return Bad.number;
    }

    /** Its initialiser throws. */
    static final class InnerFails {
        static int number = Integer.parseInt("none");
    }

    /** Its initialiser catches the error of the one of {@link InnerFails}, and gives 5. */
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

    /** Uses the class whose initialiser completes. Java gives 5. */
    static int outerCatches() {
        race();
        return OuterCatches.value;
    }

    /** Its initialiser does not catch the error of the one of {@link InnerFails}. */
    static final class OuterFails {
        static int value = InnerFails.number;
    }

    /** Catches the error of the outer initialiser. Java gives 3. */
    static int bothFail() {
        race();
        try {
            return OuterFails.value;
        } catch (LinkageError e) {
            return 3;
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
}
