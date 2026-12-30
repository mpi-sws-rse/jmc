package org.mpi_sws.jmc.test.statics;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/**
 * Programs for {@link FirstUseTest}, which look at when a class is initialised, and by which use.
 *
 * <p>This class and its classes without static fields need no initialisation, so the threads that
 * they start are the only tasks besides main, and a class that is used after such a thread was
 * created is used late.
 */
final class FirstUsePrograms {

    private FirstUsePrograms() {}

    /** Waits for the end of a thread. */
    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An object with a field that two tasks use. */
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
        join(thread);
    }

    /**
     * Its initialiser creates a lock and then an object of {@link LockWorker}, whose initialiser
     * copies the reference to the lock.
     */
    static final class SharedLockOuter {
        static final ReentrantLock LOCK = new ReentrantLock();
        static int total = 0;
        static final LockWorker WORKER = new LockWorker();

        private SharedLockOuter() {}

        /**
         * Main and a worker add one to a field, each under what it takes for the lock.
         *
         * @return whether both classes have one lock, the field and the counter of the worker as
         *     this execution finds them, and the field at the end
         */
        static String run() {
            int firstTotal = total;
            int firstRuns = LockWorker.runs;
            boolean sameLock = LOCK == LockWorker.SHARED;
            Thread thread = new Thread(WORKER);
            thread.start();
            LOCK.lock();
            try {
                total = total + 1;
            } finally {
                LOCK.unlock();
            }
            join(thread);
            return sameLock + " " + firstTotal + " " + firstRuns + " " + total;
        }
    }

    /** A worker that uses the lock of {@link SharedLockOuter}. */
    static final class LockWorker implements Runnable {
        static final ReentrantLock SHARED = SharedLockOuter.LOCK;
        static int runs = 0;

        @Override
        public void run() {
            SHARED.lock();
            try {
                SharedLockOuter.total = SharedLockOuter.total + 1;
                runs = runs + 1;
            } finally {
                SHARED.unlock();
            }
        }
    }

    /** A class without a static initialiser, whose field the program writes. */
    static final class OnlyDefault {
        static int y;

        OnlyDefault() {}

        /** Returns the field as this execution finds it, after main and a thread added one. */
        static int run() {
            int first = y;
            Thread thread = new Thread(() -> y = y + 1);
            thread.start();
            y = y + 1;
            join(thread);
            return first;
        }
    }

    /** Gives increasing numbers, from 1 on. */
    static final class Clock {
        static int last = 0;

        private Clock() {}

        static int next() {
            last = last + 1;
            return last;
        }
    }

    /** Notes when it is initialised, and has a constructor with an argument. */
    static final class Constructed {
        static int initialisedAt = Clock.next();

        Constructed(int argument) {}
    }

    /** Notes when it is initialised, and has the field that is the argument. */
    static final class Argument {
        static int initialisedAt = Clock.next();
        static int x = 5;

        private Argument() {}
    }

    /**
     * Creates an object with a static field of another class as the argument. The JVM initialises
     * the class of the object at the instruction {@code new}, before it evaluates the argument.
     *
     * @return the numbers of the two initialisations: of the object's class, of the argument's
     */
    static String newWithArgument() {
        new Constructed(Argument.x);
        String order = Constructed.initialisedAt + " " + Argument.initialisedAt;
        race();
        return order;
    }

    /** Whether the initialiser of {@link Inheriting} has run in this execution. */
    static final class SubclassFlag {
        static int initialised = 0;

        private SubclassFlag() {}
    }

    /** Declares a static field. */
    static class Declaring {
        static int x;

        static {
            x = 10;
        }

        Declaring() {}
    }

    /** Inherits the static field, and has an initialiser. */
    static final class Inheriting extends Declaring {
        static {
            SubclassFlag.initialised = 1;
        }

        Inheriting() {}
    }

    /**
     * Reads the inherited field through the subclass, which initialises the superclass only, and
     * then creates an object of the subclass, which initialises it.
     *
     * @return the field, and whether the subclass is initialised after the read and at the end
     */
    static String inheritedField() {
        int x = Inheriting.x;
        int afterRead = SubclassFlag.initialised;
        new Inheriting();
        String found = x + " " + afterRead + " " + SubclassFlag.initialised;
        Declaring.x = 20;
        race();
        return found;
    }

    /** A class whose initialiser leaves a note. */
    static final class Noted {
        static int x = initial();

        private Noted() {}

        private static int initial() {
            InitialiserLog.note("initialiser");
            return 3;
        }

        /** Returns the field as this execution finds it, and sets it to 8. */
        static int run() {
            int first = x;
            x = 8;
            race();
            return first;
        }
    }

    /** A class whose initialiser leaves a note, for a first check. */
    static final class UsedByFirstCheck {
        static int x = initial();

        private UsedByFirstCheck() {}

        private static int initial() {
            InitialiserLog.note("class of the first check");
            return 3;
        }

        /** Changes the field, and runs two tasks. */
        static void run() {
            x = x + 1;
            race();
        }
    }

    /** As {@link UsedByFirstCheck}, for a second check, which does not use that class. */
    static final class UsedBySecondCheck {
        static int x = initial();

        private UsedBySecondCheck() {}

        private static int initial() {
            InitialiserLog.note("class of the second check");
            return 3;
        }

        /** Changes the field, and runs two tasks. */
        static void run() {
            x = x + 1;
            race();
        }
    }

    /** A program that uses no class with a note in its initialiser: its events stay the same. */
    static final class Quiet {
        static int x = 1;

        private Quiet() {}

        /** Returns the field as this execution finds it, and changes it in two tasks. */
        static int run() {
            int first = x;
            Thread thread = new Thread(() -> x = x + 1);
            thread.start();
            x = x + 1;
            join(thread);
            return first;
        }
    }

    /** Writes a value to an object. */
    static final class WritesFive implements Runnable {
        private final Cell cell;

        WritesFive(Cell cell) {
            this.cell = cell;
        }

        @Override
        public void run() {
            cell.value = 5;
        }
    }

    /** Its initialiser starts a thread, which does not use the class. */
    static final class StartsThread {
        static final Cell CELL = new Cell();
        static final Thread THREAD = new Thread(new WritesFive(CELL));
        static int value;

        static {
            THREAD.start();
            value = 3;
        }

        private StartsThread() {}

        /** Returns the static field, and what the thread has written before its end. */
        static String run() {
            int first = value;
            value = 4;
            join(THREAD);
            return first + " " + CELL.value;
        }
    }

    /** Its initialiser waits for the end of a thread, which does not use the class. */
    static final class JoinsThread {
        static int value;

        static {
            Cell cell = new Cell();
            Thread thread = new Thread(new WritesFive(cell));
            thread.start();
            join(thread);
            value = cell.value;
        }

        private JoinsThread() {}

        /** Returns what the thread has written. */
        static int run() {
            return value;
        }
    }

    /** Reads the static field of {@link JoinsItsUser}. */
    static final class ReadsJoinsItsUser implements Runnable {
        @Override
        public void run() {
            new Cell().value = JoinsItsUser.value;
        }
    }

    /**
     * Its initialiser waits for the end of a thread that uses the class. The JVM lets the thread
     * wait until the initialiser has ended, so neither ends.
     */
    static final class JoinsItsUser {
        static int value;

        static {
            value = 1;
            Thread thread = new Thread(new ReadsJoinsItsUser());
            thread.start();
            join(thread);
        }

        private JoinsItsUser() {}

        /** Returns the field. */
        static int run() {
            return value;
        }
    }

    /** A thread pool in a static field. */
    static final class Pool {
        static final ExecutorService POOL = Executors.newFixedThreadPool(1);

        private Pool() {}

        /**
         * Runs a task in the pool and shuts the pool down, so that a later execution cannot use it.
         *
         * @return the pool and the result of the task
         */
        static Object[] run() {
            Future<Integer> task = POOL.submit(() -> 42);
            POOL.shutdown();
            try {
                Object result = task.get();
                return new Object[] {POOL, result};
            } catch (InterruptedException | ExecutionException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** A program without threads that uses a class in the middle, and notes its steps. */
    static final class OneTask {
        private OneTask() {}

        /** Makes one step before and one after the first use of {@link Noted}. */
        static void run() {
            Cell cell = new Cell();
            cell.value = 1;
            InitialiserLog.note("before");
            Noted.x = Noted.x + cell.value;
            InitialiserLog.note("after " + Noted.x);
        }
    }

    private static void fail() {
        InitialiserLog.note("initialiser");
        throw new IllegalStateException("planned");
    }

    private static void failWithError() {
        InitialiserLog.note("initialiser");
        throw new LinkageError("planned");
    }

    /** Its initialiser throws an exception. */
    static final class ThrowsException {
        static {
            fail();
        }

        private ThrowsException() {}

        static void use() {}
    }

    /** Its initialiser throws an error. */
    static final class ThrowsError {
        static {
            failWithError();
        }

        private ThrowsError() {}

        static void use() {}
    }

    /** Uses {@link ThrowsException} twice and returns what each use throws. */
    static String usesThrowsExceptionTwice() {
        String thrown = thrownBy(ThrowsException::use) + ", " + thrownBy(ThrowsException::use);
        race();
        return thrown;
    }

    /** Uses {@link ThrowsError} twice and returns what each use throws. */
    static String usesThrowsErrorTwice() {
        String thrown = thrownBy(ThrowsError::use) + ", " + thrownBy(ThrowsError::use);
        race();
        return thrown;
    }

    private static String thrownBy(Runnable use) {
        try {
            use.run();
            return "nothing";
        } catch (ExceptionInInitializerError e) {
            return "ExceptionInInitializerError of " + e.getCause().getMessage();
        } catch (LinkageError e) {
            return e.getClass().getSimpleName();
        }
    }

    /** A class that the programs below use only after a thread was created. */
    static final class Late {
        static int marker = initial();

        private Late() {}

        private static int initial() {
            InitialiserLog.note("initialiser");
            return 7;
        }

        static int get() {
            return marker;
        }
    }

    /**
     * A thread writes 1 to an object. Main reads the object, uses {@link Late}, and joins.
     *
     * @return what main has read
     */
    static int lateInMain() {
        Cell cell = new Cell();
        Thread thread = new Thread(() -> cell.value = 1);
        thread.start();
        int read = cell.value;
        if (Late.get() != 7) {
            throw new AssertionError("late class not initialised");
        }
        join(thread);
        return read;
    }

    /**
     * A thread uses {@link Late}, and then writes the value it got to an object. Main reads the
     * object, and joins.
     *
     * @return what main has read
     */
    static int lateInThread() {
        Cell cell = new Cell();
        Thread thread = new Thread(() -> cell.value = Late.get());
        thread.start();
        int read = cell.value;
        join(thread);
        return read;
    }

    /**
     * Two threads use {@link Late}, each between its read of an object and its write of the value
     * plus one.
     *
     * @return the value at the end
     */
    static int lateInTwoThreads() {
        Cell cell = new Cell();
        Runnable body =
                () -> {
                    int read = cell.value;
                    if (Late.get() != 7) {
                        throw new AssertionError("late class not initialised");
                    }
                    cell.value = read + 1;
                };
        Thread first = new Thread(body);
        Thread second = new Thread(body);
        first.start();
        second.start();
        join(first);
        join(second);
        return cell.value;
    }

    /** Its initialiser creates an object of the subclass, and then fails. */
    static class FailsAfterSubclass {
        static {
            new InitialisedBeforeFailure();
            fail();
        }

        private static void fail() {
            throw new IllegalStateException("fails");
        }
    }

    /** Has a static field without an initial value. */
    static final class InitialisedBeforeFailure extends FailsAfterSubclass {
        static int c;
    }

    /**
     * Uses the superclass, which fails, and then the static field of the subclass. In Java the
     * subclass has been initialised before the failure, so its field can be used.
     *
     * @return the error, the field as found, and the field after a write of 1
     */
    static String usesSubclassAfterFailure() {
        String error = "none";
        try {
            new FailsAfterSubclass();
        } catch (ExceptionInInitializerError e) {
            error = "ExceptionInInitializerError";
        }
        int found = InitialisedBeforeFailure.c;
        InitialisedBeforeFailure.c = 1;
        String result = error + " " + found + " " + InitialisedBeforeFailure.c;
        race();
        return result;
    }

    /** JMC stops its initialiser, by an assumption that does not hold. */
    static final class Stopped {
        static int x = 1;

        static {
            JmcAssume.assume(false);
        }

        private Stopped() {}

        static void use() {}
    }

    /** A thread is stopped in the initialiser of {@link Stopped}. Main joins it, which never ends. */
    static void usesStoppedClass() {
        Thread thread = new Thread(() -> Stopped.use());
        thread.start();
        join(thread);
        Stopped.use();
    }

    /** A program without a static field: main writes and reads an object. */
    static int noStatics() {
        Cell cell = new Cell();
        cell.value = 3;
        return cell.value;
    }

    /** Used before, in and after a check under the strategy {@code random}. */
    static final class OutsideRandom {
        static int x = 5;

        OutsideRandom() {}

        /** Returns the field as this execution finds it, and adds 2 to it. */
        static int run() {
            int first = x;
            x = first + 2;
            return first;
        }
    }

    /** Used before, in and after a check under the strategy {@code pct}. */
    static final class OutsidePct {
        static int x = 5;

        OutsidePct() {}

        /** As {@link OutsideRandom#run}. */
        static int run() {
            int first = x;
            x = first + 2;
            return first;
        }
    }

    /** Used before, in and after a check under the strategy {@code trust}. */
    static final class OutsideTrust {
        static int x = 5;

        OutsideTrust() {}

        /** As {@link OutsideRandom#run}. */
        static int run() {
            int first = x;
            x = first + 2;
            return first;
        }
    }
}
