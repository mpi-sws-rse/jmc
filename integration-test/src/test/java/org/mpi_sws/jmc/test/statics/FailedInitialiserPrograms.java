package org.mpi_sws.jmc.test.statics;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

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

    /**
     * An initialiser reads a number of another class and then throws. Catches the error and reads
     * the same number. Java gives 10.
     */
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

    /** As {@link OncePerJvm}, for {@link Registers}. */
    @JmcIgnoreInstrumentation
    static final class OnceForRegisters {
        private static boolean called;

        private OnceForRegisters() {}

        static void call() {
            if (called) {
                throw new IllegalStateException("called before");
            }
            called = true;
        }
    }

    /** Has a list that another class adds to. */
    static final class Registry {
        static final List<String> LIST = new ArrayList<>();
    }

    /** Its initialiser adds to the list in the JVM, and throws before that when run again. */
    static final class Registers {
        static {
            OnceForRegisters.call();
            Registry.LIST.add("a");
        }

        private Registers() {}

        static void use() {}
    }

    /** Uses the class that adds to the list and returns the size of the list. Java gives 1. */
    static int registersOnce() {
        Registers.use();
        return Registry.LIST.size();
    }

    /** Returns the size of the list without the class that adds to it. Java gives 0. */
    static int readsRegistry() {
        return Registry.LIST.size();
    }

    /** Its own initialiser gives "ab", and nothing changes it. */
    static final class Text {
        static String text = "a".concat("b");
    }

    /** Its initialiser reads the field of {@link Text}, which is no number, and throws. */
    static final class ReadsText {
        static int number = Integer.parseInt(Text.text);
    }

    /** Catches the error of {@link ReadsText} and returns the text. Java gives "ab". */
    static String catchesAfterReadOfText() {
        try {
            return "usable: " + ReadsText.number;
        } catch (LinkageError e) {
            return Text.text;
        }
    }

    /** Returns the text without the class that fails. Java gives "ab". */
    static String readsText() {
        return Text.text;
    }

    /** As {@link OncePerJvm}, for {@link ReadsWidth}. */
    @JmcIgnoreInstrumentation
    static final class OnceForReadsWidth {
        private static boolean called;

        private OnceForReadsWidth() {}

        static void call() {
            if (called) {
                throw new IllegalStateException("called before");
            }
            called = true;
        }
    }

    /** Its own initialiser gives 4, and nothing changes it. */
    static final class Width {
        static int value = Integer.parseInt("4");
    }

    /** Its initialiser reads the field of {@link Width}, and throws after that when run again. */
    static final class ReadsWidth {
        static int value;

        static {
            int found = Width.value;
            OnceForReadsWidth.call();
            value = found;
        }
    }

    /** Returns the field that is copied from {@link Width}. Java gives 4. */
    static int readsWidthOnce() {
        return ReadsWidth.value;
    }

    /** Returns the field of {@link Width} without the class that copies it. Java gives 4. */
    static int readsWidth() {
        return Width.value;
    }

    /** Set by the initialiser of {@link OuterOfRefused}. */
    static final class TableOfOuter {
        static int value = Integer.parseInt("0");
    }

    /** JMC ends its initialiser at a call that is not supported. */
    static final class InnerIsRefused {
        static int number;

        static {
            new Semaphore(1);
            number = 1;
        }
    }

    /** Its initialiser sets the field of {@link TableOfOuter} and then uses the refused class. */
    static final class OuterOfRefused {
        static int value;

        static {
            TableOfOuter.value = 7;
            value = InnerIsRefused.number;
        }
    }

    /** Uses the outer class. Java gives 1. */
    static int usesOuterOfRefused() {
        return OuterOfRefused.value;
    }

    /** Returns the field of {@link TableOfOuter} without the class that sets it. Java gives 0. */
    static int readsTableOfOuter() {
        return TableOfOuter.value;
    }

    /** Set by the initialiser of {@link ThrowsWhenHalted}. */
    static final class TableOfHalted {
        static int value = Integer.parseInt("0");
    }

    /** JMC halts its initialiser, whose {@code finally} block then throws another exception. */
    static final class ThrowsWhenHalted {
        static int number;

        static {
            TableOfHalted.value = 7;
            try {
                JmcAssume.assume(false);
            } finally {
                number = Integer.parseInt("none");
            }
        }
    }

    /** Catches the error of {@link ThrowsWhenHalted} and returns 0 without a further step. */
    static int haltedInAnInitialiser() {
        try {
            return ThrowsWhenHalted.number;
        } catch (LinkageError e) {
            return 0;
        }
    }

    /** Returns the field of {@link TableOfHalted} without the class that sets it. Java gives 0. */
    static int readsTableOfHalted() {
        return TableOfHalted.value;
    }

    /**
     * Holds back a thread of execution 1 until a later execution or the test lets it go
     * on, and has it then use a class. The agent leaves it as it is: it reports no event, which
     * would end the thread, and its waits are those of the JDK.
     */
    @JmcIgnoreInstrumentation
    static final class LeftBehind {
        private final CountDownLatch goOn = new CountDownLatch(1);
        private final CountDownLatch ended = new CountDownLatch(1);
        private final Runnable use;
        private boolean started;

        LeftBehind(Runnable use) {
            this.use = use;
        }

        /** Whether {@link #isFirst} was not called yet. */
        boolean isNew() {
            return !started;
        }

        /** Whether this is the first call. */
        boolean isFirst() {
            boolean first = !started;
            started = true;
            return first;
        }

        /** Called by the thread when JMC ends it. */
        void useLater() {
            await(goOn);
            try {
                use.run();
            } finally {
                ended.countDown();
            }
        }

        /**
         * Lets the thread go on once the caller, which runs the check, waits for the threads of the
         * execution or check before. To be called when that wait has not begun.
         */
        void finishWhenWaitedFor() {
            Thread checker = Thread.currentThread();
            Thread watcher =
                    new Thread(
                            () -> {
                                while (!isWaiting(checker) && goOn.getCount() > 0) {
                                    LockSupport.parkNanos(1_000_000);
                                }
                                goOn.countDown();
                            });
            watcher.setDaemon(true);
            watcher.start();
        }

        private static boolean isWaiting(Thread checker) {
            for (StackTraceElement frame : checker.getStackTrace()) {
                if (frame.getMethodName().equals("awaitEndBeforeNext")) {
                    return true;
                }
            }
            return false;
        }

        /** Lets the thread go on and waits until it has used the class. */
        void finish() {
            goOn.countDown();
            await(ended);
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("waited for 30 seconds");
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Would be used first by a thread that an earlier execution of the same check left behind. */
    static final class UsedBySameCheck {
        static int value = Integer.parseInt("1");

        private UsedBySameCheck() {}

        static void use() {}
    }

    /** Would be used first by a thread that an earlier check left behind. */
    static final class UsedByEarlierCheck {
        static int value = Integer.parseInt("1");

        private UsedByEarlierCheck() {}

        static void use() {}
    }

    /** Is used first by such a thread while execution 2 waits for it. */
    static final class UsedDuringTheWait {
        static int value = Integer.parseInt("1");

        private UsedDuringTheWait() {}

        static void use() {}
    }

    /** Is used first by a thread of an earlier check while the next check waits for it. */
    static final class UsedDuringTheWaitOfACheck {
        static int value = Integer.parseInt("1");

        private UsedDuringTheWaitOfACheck() {}

        static void use() {}
    }

    /** As {@link UsedBySameCheck}, and then by main in the same execution. */
    static final class UsedAtOnce {
        static int value = Integer.parseInt("1");

        private UsedAtOnce() {}

        static void use() {}
    }

    /**
     * In the first execution, main ends while a thread is inside its loop. JMC ends the thread
     * at its next event, and its {@code finally} block stays until a later execution.
     *
     * @return 0 in the first execution, 1 in a later one, after the thread has used the class
     */
    static int leavesAThreadBehind(LeftBehind behind) {
        if (!behind.isFirst()) {
            behind.finish();
            return 1;
        }
        Cell cell = new Cell();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                while (true) {
                                    cell.value = 1;
                                }
                            } finally {
                                behind.useLater();
                            }
                        });
        thread.start();
        while (cell.value == 0) {
            // until the thread is inside its loop
        }
        return 0;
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

    /** Its initialiser completes. Is used before the first check, and then in one. */
    static final class UsedOutside {
        static int value = Integer.parseInt("1");
    }

    /** Reads the field of {@link UsedOutside}. Java gives 1. */
    static int readsUsedOutside() {
        return UsedOutside.value;
    }
}
