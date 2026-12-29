package org.mpi_sws.jmc.test.statics;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Programs for {@link NewWithBranchTest}: a branch in the arguments of a constructor, so between
 * the instruction {@code new} and the call of the constructor. The same methods are in an enum, a
 * class with a finalizer, a class that is not to be instrumented and an instrumented class.
 */
final class NewWithBranchPrograms {

    private NewWithBranchPrograms() {}

    /** An object with a field that two threads change. */
    static final class Cell {
        int value;
    }

    /** Runs two threads and waits for both. */
    private static void inTwoThreads(Runnable first, Runnable second) {
        Thread one = new Thread(first);
        Thread two = new Thread(second);
        one.start();
        two.start();
        try {
            one.join();
            two.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Has two threads add one to a new object: several executions up to equivalence. */
    private static void race() {
        Cell cell = new Cell();
        Runnable add = () -> cell.value = cell.value + 1;
        inTwoThreads(add, add);
    }

    /** Its constructors read the field that its initialiser sets to 10. */
    static final class X {
        static int base = 10;
        final int value;

        X(int n) {
            value = base + n;
        }

        X(Y y) {
            value = base + y.value;
        }
    }

    /** As {@link X}, with 100. */
    static final class Y {
        static int base = 100;
        final int value;

        Y(int n) {
            value = base + n;
        }
    }

    /** Gives increasing numbers, from 1 on. */
    static final class Numbers {
        static int last = 0;

        private Numbers() {}

        static int next() {
            last = last + 1;
            return last;
        }
    }

    /** Its initialiser takes a number. */
    static final class Numbered {
        static int number = Numbers.next();
        final int value;

        Numbered(int n) {
            value = 100 * number + n;
        }
    }

    /** The JVM initialises it. */
    enum OfEnum {
        ONE;

        static int conditional(boolean c) {
            return new X(c ? 1 : 2).value;
        }

        static int nested(boolean c) {
            return new X(new Y(c ? 1 : 2)).value;
        }

        static int inLoop(boolean c) {
            int sum = 0;
            for (int i = 0; i < 3; i++) {
                sum += new X((i == 1) == c ? 1 : 2).value;
            }
            return sum;
        }

        static int inTry(boolean c) {
            try {
                return new X(c ? 1 : Integer.parseInt("none")).value;
            } catch (NumberFormatException e) {
                return new X(c ? 3 : 4).value;
            }
        }

        static int numbered(boolean c) {
            return new Numbered(c ? Numbers.next() : -Numbers.next()).value;
        }

        static String all() {
            return conditional(true)
                    + " "
                    + conditional(false)
                    + " "
                    + nested(true)
                    + " "
                    + nested(false)
                    + " "
                    + inLoop(true)
                    + " "
                    + inLoop(false)
                    + " "
                    + inTry(true)
                    + " "
                    + inTry(false)
                    + " "
                    + numbered(true)
                    + " "
                    + numbered(false);
        }
    }

    /** The JVM initialises it. */
    static class OfFinalizer {

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}

        static int conditional(boolean c) {
            return new X(c ? 1 : 2).value;
        }

        static int nested(boolean c) {
            return new X(new Y(c ? 1 : 2)).value;
        }

        static int inLoop(boolean c) {
            int sum = 0;
            for (int i = 0; i < 3; i++) {
                sum += new X((i == 1) == c ? 1 : 2).value;
            }
            return sum;
        }

        static int inTry(boolean c) {
            try {
                return new X(c ? 1 : Integer.parseInt("none")).value;
            } catch (NumberFormatException e) {
                return new X(c ? 3 : 4).value;
            }
        }

        static int numbered(boolean c) {
            return new Numbered(c ? Numbers.next() : -Numbers.next()).value;
        }

        static String all() {
            return conditional(true)
                    + " "
                    + conditional(false)
                    + " "
                    + nested(true)
                    + " "
                    + nested(false)
                    + " "
                    + inLoop(true)
                    + " "
                    + inLoop(false)
                    + " "
                    + inTry(true)
                    + " "
                    + inTry(false)
                    + " "
                    + numbered(true)
                    + " "
                    + numbered(false);
        }
    }

    /** Is not to be instrumented. */
    @JmcIgnoreInstrumentation
    static final class OfIgnored {

        private OfIgnored() {}

        static int conditional(boolean c) {
            return new X(c ? 1 : 2).value;
        }

        static int nested(boolean c) {
            return new X(new Y(c ? 1 : 2)).value;
        }

        static int inLoop(boolean c) {
            int sum = 0;
            for (int i = 0; i < 3; i++) {
                sum += new X((i == 1) == c ? 1 : 2).value;
            }
            return sum;
        }

        static int inTry(boolean c) {
            try {
                return new X(c ? 1 : Integer.parseInt("none")).value;
            } catch (NumberFormatException e) {
                return new X(c ? 3 : 4).value;
            }
        }

        static int numbered(boolean c) {
            return new Numbered(c ? Numbers.next() : -Numbers.next()).value;
        }

        static String all() {
            return conditional(true)
                    + " "
                    + conditional(false)
                    + " "
                    + nested(true)
                    + " "
                    + nested(false)
                    + " "
                    + inLoop(true)
                    + " "
                    + inLoop(false)
                    + " "
                    + inTry(true)
                    + " "
                    + inTry(false)
                    + " "
                    + numbered(true)
                    + " "
                    + numbered(false);
        }
    }

    /** Is instrumented. */
    static final class OfInstrumented {

        private OfInstrumented() {}

        static int conditional(boolean c) {
            return new X(c ? 1 : 2).value;
        }

        static int nested(boolean c) {
            return new X(new Y(c ? 1 : 2)).value;
        }

        static int inLoop(boolean c) {
            int sum = 0;
            for (int i = 0; i < 3; i++) {
                sum += new X((i == 1) == c ? 1 : 2).value;
            }
            return sum;
        }

        static int inTry(boolean c) {
            try {
                return new X(c ? 1 : Integer.parseInt("none")).value;
            } catch (NumberFormatException e) {
                return new X(c ? 3 : 4).value;
            }
        }

        static int numbered(boolean c) {
            return new Numbered(c ? Numbers.next() : -Numbers.next()).value;
        }

        static String all() {
            return conditional(true)
                    + " "
                    + conditional(false)
                    + " "
                    + nested(true)
                    + " "
                    + nested(false)
                    + " "
                    + inLoop(true)
                    + " "
                    + inLoop(false)
                    + " "
                    + inTry(true)
                    + " "
                    + inTry(false)
                    + " "
                    + numbered(true)
                    + " "
                    + numbered(false);
        }
    }

    static String inEnum() {
        String found = OfEnum.all();
        race();
        return found;
    }

    static String inFinalizerClass() {
        String found = OfFinalizer.all();
        race();
        return found;
    }

    static String inIgnoredClass() {
        String found = OfIgnored.all();
        race();
        return found;
    }

    static String inInstrumentedClass() {
        String found = OfInstrumented.all();
        race();
        return found;
    }

    /** Two threads are the first to use {@link X}, each to make an object. Returns 11 + 12. */
    static int twoThreadsMakeOne() {
        Cell first = new Cell();
        Cell second = new Cell();
        inTwoThreads(
                () -> first.value = OfIgnored.conditional(true),
                () -> second.value = OfIgnored.conditional(false));
        return first.value + second.value;
    }

    /** Its initialiser throws, and the default method has the JVM run it at the first object. */
    interface Throwing {
        int N = Integer.parseInt("none");

        /** Returns 1. */
        default int one() {
            return 1;
        }
    }

    /** Inherits the default method. */
    static final class InheritsThrowing implements Throwing {
        InheritsThrowing(int argument) {}
    }

    /**
     * The JVM initialises it. Its methods tell whether making an object ends with the error of the
     * initialiser.
     */
    enum MakesInheritsThrowing {
        ONE;

        static boolean plainArgument() {
            try {
                return new InheritsThrowing(1).one() == 0;
            } catch (ExceptionInInitializerError e) {
                return true;
            }
        }

        static boolean branchInArgument(boolean c) {
            try {
                return new InheritsThrowing(c ? 1 : 2).one() == 0;
            } catch (ExceptionInInitializerError e) {
                return true;
            }
        }
    }

    /** Keeps a number. Is not to be instrumented, so JMC does not set the number back. */
    @JmcIgnoreInstrumentation
    static final class Memory {
        private static int number;

        private Memory() {}

        static int set(int n) {
            number = n;
            return n;
        }

        static int get() {
            return number;
        }
    }

    /** Its initialiser, which JMC runs in every execution, sets the number to 5. */
    static class SetsMemory {
        static int x = Memory.set(5);
    }

    /** Its initialiser, which the JVM runs once, reads the number. Is made by an enum only. */
    @JmcIgnoreInstrumentation
    static final class ReadsMemoryForEnum extends SetsMemory {
        static final int SEEN = Memory.get();

        ReadsMemoryForEnum(int argument) {}
    }

    /** As {@link ReadsMemoryForEnum}, but is made with a branch in the argument only. */
    @JmcIgnoreInstrumentation
    static final class ReadsMemoryForBranch extends SetsMemory {
        static final int SEEN = Memory.get();

        ReadsMemoryForBranch(int argument) {}
    }

    /** As {@link ReadsMemoryForEnum}, but is made by an instrumented class only. */
    @JmcIgnoreInstrumentation
    static final class ReadsMemoryForInstrumented extends SetsMemory {
        static final int SEEN = Memory.get();
    }

    /**
     * The JVM initialises it. Its methods make an object, and return what the initialiser of its
     * class has read.
     */
    enum MakesReadsMemory {
        ONE;

        static int plainArgument() {
            new ReadsMemoryForEnum(1);
            return ReadsMemoryForEnum.SEEN;
        }

        static int branchInArgument(boolean c) {
            new ReadsMemoryForBranch(c ? 1 : 2);
            return ReadsMemoryForBranch.SEEN;
        }
    }

    /** Makes an object, and returns what the initialiser of its class has read. */
    static int makesReadsMemory() {
        new ReadsMemoryForInstrumented();
        return ReadsMemoryForInstrumented.SEEN;
    }

    /** Returns whether making the object ends with the error of the initialiser. */
    static boolean initialiserOfInterfaceFails() {
        try {
            return new InheritsThrowing(1).one() == 0;
        } catch (ExceptionInInitializerError e) {
            return true;
        }
    }
}
