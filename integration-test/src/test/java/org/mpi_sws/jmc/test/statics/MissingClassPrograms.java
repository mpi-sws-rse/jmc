package org.mpi_sws.jmc.test.statics;

import java.util.function.Supplier;

/**
 * Programs for {@link MissingClassTest}, which loads them so that {@link Missing} is not found.
 * No program uses that class; the methods of other classes name it. This class has no static
 * field.
 */
final class MissingClassPrograms {

    private MissingClassPrograms() {}

    /** Is absent when the programs run. */
    static final class Missing {}

    /** An object with a field that two tasks use. */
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

    /** Has static state, and a method that names the absent class. */
    static final class HasOptional {
        static int x = 5;

        private HasOptional() {}

        static void optional(Missing missing) {}
    }

    /** Returns the static field as an execution finds it, and changes it. */
    static final class ReadsField implements Supplier<Integer> {
        @Override
        public Integer get() {
            int found = HasOptional.x;
            HasOptional.x = 9;
            race();
            return found;
        }
    }

    /** Has static state, and a static field of the absent class. */
    static final class HasOptionalField {
        static Missing optional;
        static int x = 5;

        private HasOptionalField() {}
    }

    private static void failUnlessSix() {
        if (HasOptionalField.x != 6) {
            throw new AssertionError("not 6");
        }
    }

    private static void inAThread(Runnable body) {
        Thread thread = new Thread(body);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A thread fails, because the static field is 5 and not 6. */
    static final class ThreadFails implements Supplier<Integer> {
        @Override
        public Integer get() {
            inAThread(() -> failUnlessSix());
            return 0;
        }
    }

    /** As {@link ThreadFails}; the thread catches exceptions, but not the error. */
    static final class ThreadFailsAndCatches implements Supplier<Integer> {
        @Override
        public Integer get() {
            inAThread(
                    () -> {
                        try {
                            failUnlessSix();
                        } catch (RuntimeException e) {
                            // An exception is no failure of the program.
                        }
                    });
            return 0;
        }
    }

    /** Has a field that is no constant, a default method, and one that names the absent class. */
    interface WithOptional {
        Object LOCK = new Object();

        /** Names the absent class. */
        void optional(Missing missing);

        /** Returns 1. */
        default int one() {
            return 1;
        }
    }

    /** Inherits the default method. */
    static final class ImplementsWithOptional implements WithOptional {
        @Override
        public void optional(Missing missing) {}
    }

    /** Creates an object of the class that implements the interface. */
    static final class CreatesObject implements Supplier<Integer> {
        @Override
        public Integer get() {
            return new ImplementsWithOptional().one();
        }
    }
}
