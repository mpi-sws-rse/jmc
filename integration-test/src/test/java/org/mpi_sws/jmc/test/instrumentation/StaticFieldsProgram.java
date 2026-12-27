package org.mpi_sws.jmc.test.instrumentation;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/** Programs that increment a static field once and return its value. */
public final class StaticFieldsProgram {

    private StaticFieldsProgram() {}

    /** A class with a static initializer. */
    static final class WithInitializer {
        static int x = 10;
    }

    /** A class whose static initializer assigns one of its two fields. */
    static final class Mixed {
        static int x;
        static int y = 1;
    }

    /** A class with a static field and no static initializer. */
    static final class WithoutInitializer {
        static int x;
    }

    /** An enum. It has a static initializer, which creates the constants. */
    enum Constants {
        ONE;

        static int x;
    }

    /** An interface with a static initializer, which creates the array. */
    interface WithConstant {
        int[] COUNT = new int[1];
    }

    /** A class whose static initializer uses a field of its subclass. */
    static class Base {
        static int seen = Child.x;

        static {
            Answers.whileBaseIsInitialised();
        }
    }

    /** The first use of this class initialises {@link Base} before this class. */
    static final class Child extends Base {
        static int x = 1;
    }

    /** What {@link JmcRuntimeUtils#isRegisteredWithStaticInitializer} says of {@link Child}. */
    @JmcIgnoreInstrumentation
    static final class Answers {

        /** The first answer while Base is initialised, or null. */
        static Boolean duringBase;

        /** The first answer after a use of Child, or null. */
        static Boolean afterChild;

        private Answers() {}

        /** Asks without a reference to the class Child. */
        private static boolean ask() {
            return JmcRuntimeUtils.isRegisteredWithStaticInitializer(
                    "org/mpi_sws/jmc/test/instrumentation/StaticFieldsProgram$Child");
        }

        /** Called by the initializer of Base, which runs again in later executions. */
        static void whileBaseIsInitialised() {
            if (duringBase == null) {
                duringBase = ask();
            }
        }

        /** Called when Child has been used. */
        static void childHasBeenUsed() {
            if (afterChild == null) {
                afterChild = ask();
            }
        }
    }

    /** Increments the element of the array that the interface creates. */
    static int ofAnInterface() {
        WithConstant.COUNT[0]++;
        return WithConstant.COUNT[0];
    }

    /** Increments the field of the subclass. */
    static int ofASubclass() {
        Child.x++;
        Answers.childHasBeenUsed();
        return Child.x;
    }

    /** Increments the field of the class with a static initializer. */
    static int withInitializer() {
        WithInitializer.x++;
        return WithInitializer.x;
    }

    /** Increments the field that the static initializer of its class does not assign. */
    static int mixedNotAssigned() {
        ++Mixed.x;
        return Mixed.x;
    }

    /** Increments the field that the static initializer of its class assigns. */
    static int mixedAssigned() {
        ++Mixed.y;
        return Mixed.y;
    }

    /** Increments the field of the class without a static initializer. */
    static int withoutInitializer() {
        WithoutInitializer.x++;
        return WithoutInitializer.x;
    }

    /** Increments the field of the enum. */
    static int ofAnEnum() {
        Constants.x++;
        return Constants.x;
    }
}
