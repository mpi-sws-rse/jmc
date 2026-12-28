package org.mpi_sws.jmc.test.statics;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Programs for {@link OtherTypesTest}: with interfaces that have fields, with classes that JMC
 * does not instrument otherwise, and with classes that have no static state of their own.
 *
 * <p>This class has no static field.
 */
final class OtherTypesPrograms {

    private OtherTypesPrograms() {}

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

    /** Runs a body in two threads and waits for both. */
    private static void inTwoThreads(Runnable first, Runnable second) {
        Thread one = new Thread(first);
        Thread two = new Thread(second);
        one.start();
        two.start();
        join(one);
        join(two);
    }

    /** Its field is an object. */
    interface WithObject {
        Object LOCK = new Object();
    }

    /** Its field is an array. */
    interface WithArray {
        int[] ARRAY = {1};
    }

    /** Inherits the field of {@link WithObject}. */
    static final class InheritsObject implements WithObject {}

    /** Its field is an object, which only its static method uses. */
    interface WithStaticMethod {
        Object LOCK = new Object();

        /** Returns the field. */
        static Object lock() {
            return LOCK;
        }
    }

    /** Reads the object of an interface. */
    static void readsObject() {
        use(WithObject.LOCK);
    }

    /** Reads the array of an interface. */
    static void readsArray() {
        use(WithArray.ARRAY);
    }

    /** Reads the object of an interface through a class that implements it. */
    static void readsInheritedObject() {
        use(InheritsObject.LOCK);
    }

    /** Calls the static method of an interface that reads its field. */
    static void readsThroughStaticMethod() {
        use(WithStaticMethod.lock());
    }

    private static void use(Object object) {
        if (object == null) {
            throw new AssertionError("the field of an interface is null");
        }
    }

    /** Has compile-time constants only, and a default method. */
    interface Constants {
        int NUMBER = 5;
        String TEXT = "a";

        /** Returns one more than the constant. */
        default int next() {
            return NUMBER + 1;
        }
    }

    /** Implements {@link Constants} and has static state. */
    static final class UsesConstants implements Constants {
        static int x = 1;

        /** Returns the constants, the static field as found, and what the default method gives. */
        static String run() {
            String found = NUMBER + TEXT + " " + x + " " + new UsesConstants().next();
            x = 2;
            race();
            return found;
        }
    }

    /** Has a field that is no constant, and a default method that does not use it. */
    interface WithDefault {
        Object LOCK = new Object();

        /** Returns 1. */
        default int one() {
            return 1;
        }
    }

    /** Inherits the default method of {@link WithDefault}. */
    interface ExtendsWithDefault extends WithDefault {}

    /** Has static state. */
    static final class StatefulWithDefault implements WithDefault {
        static int x = 1;

        static void use() {}
    }

    /** Has static state, and implements the interface with the default method indirectly. */
    static final class StatefulExtendsWithDefault implements ExtendsWithDefault {
        static int x = 1;
    }

    /** Has no static state. */
    static final class StatelessWithDefault implements WithDefault {}

    /** Creates an object of a class with static state. */
    static void createsStatefulWithDefault() {
        new StatefulWithDefault();
    }

    /** Calls a static method of a class with static state. */
    static void callsStatefulWithDefault() {
        StatefulWithDefault.use();
    }

    /** Creates an object of a class that implements the interface through another one. */
    static void createsStatefulExtendsWithDefault() {
        new StatefulExtendsWithDefault();
    }

    /** Creates an object of a class without static state. */
    static void createsStatelessWithDefault() {
        new StatelessWithDefault();
    }

    /** Has a field that is no constant, and no default method. */
    interface WithoutDefault {
        Object LOCK = new Object();

        /** Returns a number. */
        int number();
    }

    /** Has static state, and never uses the field of the interface. */
    static final class StatefulWithoutDefault implements WithoutDefault {
        static int x = 1;

        @Override
        public int number() {
            return x;
        }
    }

    /** Has no static state, and never uses the field of the interface. */
    static final class StatelessWithoutDefault implements WithoutDefault {
        @Override
        public int number() {
            return 2;
        }
    }

    /** Uses the two classes that implement the interface without a default method. */
    static String implementsWithoutDefault() {
        String found =
                new StatefulWithoutDefault().number()
                        + " "
                        + new StatelessWithoutDefault().number();
        StatefulWithoutDefault.x = 9;
        race();
        return found;
    }

    /** No check uses this interface. */
    interface ReadOutside {
        Object LOCK = new Object();
    }

    /** The static field that the classes below read. */
    static final class Source {
        static int n = 4;

        private Source() {}

        /** Changes the field, and lets main and a thread race on an object. */
        private static void change() {
            n = 9;
            race();
        }
    }

    /** An enum with a method that reads a static field of another class. */
    enum EnumReader {
        ONE;

        int read() {
            return Source.n;
        }
    }

    /** A class with a finalizer and a method that reads a static field of another class. */
    static class FinalizerReader {
        int read() {
            return Source.n;
        }

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}
    }

    /** A class that is not to be instrumented, and reads a static field of another class. */
    @JmcIgnoreInstrumentation
    static final class IgnoredReader {
        private IgnoredReader() {}

        static int read() {
            return Source.n;
        }
    }

    /** Returns the field as the enum finds it, before anything else uses it; changes it. */
    static int readByEnum() {
        int found = EnumReader.ONE.read();
        Source.change();
        return found;
    }

    /** As {@link #readByEnum}, for the class with a finalizer. */
    static int readByClassWithFinalizer() {
        int found = new FinalizerReader().read();
        Source.change();
        return found;
    }

    /** As {@link #readByEnum}, for the class that is not to be instrumented. */
    static int readByIgnoredClass() {
        int found = IgnoredReader.read();
        Source.change();
        return found;
    }

    /** The static field that the initialisers of the types below read. */
    static final class ConstructorSource {
        static int n = 4;

        private ConstructorSource() {}
    }

    /** Its constant keeps what the constructor has read. Used under {@code random} only. */
    enum EnumWithStateRandom {
        ONE;

        final int seen;

        EnumWithStateRandom() {
            seen = ConstructorSource.n;
        }
    }

    /** Its constant keeps what the constructor has read. Used under {@code pct} only. */
    enum EnumWithStatePct {
        ONE;

        final int seen;

        EnumWithStatePct() {
            seen = ConstructorSource.n;
        }
    }

    /** Its constant keeps what the constructor has read. Used under {@code trust} only. */
    enum EnumWithStateTrust {
        ONE;

        final int seen;

        EnumWithStateTrust() {
            seen = ConstructorSource.n;
        }
    }

    /** Returns what the constructor of an enum constant has read. The JVM gives 4. */
    static int enumWithState(String strategy) {
        switch (strategy) {
            case "random":
                return EnumWithStateRandom.ONE.seen;
            case "pct":
                return EnumWithStatePct.ONE.seen;
            default:
                return EnumWithStateTrust.ONE.seen;
        }
    }

    /** A class with a finalizer whose static initialiser reads the field of another class. */
    static class FinalizerWithState {
        static int seen = ConstructorSource.n;

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}
    }

    /** A class that is not to be instrumented, whose static initialiser reads the field. */
    @JmcIgnoreInstrumentation
    static final class IgnoredWithState {
        static int seen = ConstructorSource.n;

        private IgnoredWithState() {}
    }

    /** An interface whose static initialiser reads the field, and whose method does not. */
    interface InterfaceWithState {
        int SEEN = ConstructorSource.n;

        /** Returns 1. */
        static int one() {
            return 1;
        }
    }

    /** Initialises the class with a finalizer. */
    static void readsStateOfClassWithFinalizer() {
        use(FinalizerWithState.seen);
    }

    /** Initialises the class that is not to be instrumented. */
    static void readsStateOfIgnoredClass() {
        use(IgnoredWithState.seen);
    }

    /** Initialises the interface by a call of its static method. */
    static void callsMethodOfInterfaceWithState() {
        use(InterfaceWithState.one());
    }

    /** Its field is an array, which the classes below read by its simple name. */
    interface WithCounter {
        int[] N = {0};
    }

    /** Counts in the array, in a static method, a constructor and a method. */
    static final class CountsInInheritedArray implements WithCounter {
        final int seen;

        CountsInInheritedArray(boolean count) {
            seen = count ? ++N[0] : 0;
        }

        static int inStaticMethod() {
            return ++N[0];
        }

        int inMethod() {
            return ++N[0];
        }
    }

    /** An enum that counts in the array. */
    enum EnumCounts implements WithCounter {
        ONE;

        static int run() {
            return ++N[0];
        }
    }

    /** A class with a finalizer that counts in the array. */
    static class FinalizerCounts implements WithCounter {
        static int run() {
            return ++N[0];
        }

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}
    }

    /** A class that is not to be instrumented and counts in the array. */
    @JmcIgnoreInstrumentation
    static final class IgnoredCounts implements WithCounter {
        private IgnoredCounts() {}

        static int run() {
            return ++N[0];
        }
    }

    /** Counts in a constructor. */
    static int countsInConstructor() {
        return new CountsInInheritedArray(true).seen;
    }

    /** Counts in a method of an object. */
    static int countsInMethod() {
        return new CountsInInheritedArray(false).inMethod();
    }

    /** Its field is changed by the initialisers of the subclasses below. */
    static class CountBase {
        static int n = 5;
    }

    /** A subclass that adds one to the inherited field in its initialiser. */
    static final class ManagedIncrements extends CountBase {
        static int seen = ++n;
    }

    /** Creates the object that initialises the subclass. Java gives 6 and 6. */
    static String managedIncrements() {
        new ManagedIncrements();
        String found = CountBase.n + " " + ManagedIncrements.seen;
        race();
        return found;
    }

    /** Has a finalizer, and adds one to the inherited field. Used under {@code random} only. */
    static class FinalizerIncrementsRandom extends CountBase {
        static int seen = ++n;

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}
    }

    /** Has a finalizer, and adds one to the inherited field. Used under {@code pct} only. */
    static class FinalizerIncrementsPct extends CountBase {
        static int seen = ++n;

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}
    }

    /** Has a finalizer, and adds one to the inherited field. Used under {@code trust} only. */
    static class FinalizerIncrementsTrust extends CountBase {
        static int seen = ++n;

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}
    }

    /** Not to be instrumented; adds one to the field. Used under {@code random} only. */
    @JmcIgnoreInstrumentation
    static final class IgnoredIncrementsRandom extends CountBase {
        static int seen = ++n;
    }

    /** Not to be instrumented; adds one to the field. Used under {@code pct} only. */
    @JmcIgnoreInstrumentation
    static final class IgnoredIncrementsPct extends CountBase {
        static int seen = ++n;
    }

    /** Not to be instrumented; adds one to the field. Used under {@code trust} only. */
    @JmcIgnoreInstrumentation
    static final class IgnoredIncrementsTrust extends CountBase {
        static int seen = ++n;
    }

    /** Creates an object of a class with a finalizer. Java gives 6. */
    static int finalizerIncrements(String strategy) {
        switch (strategy) {
            case "random":
                new FinalizerIncrementsRandom();
                break;
            case "pct":
                new FinalizerIncrementsPct();
                break;
            default:
                new FinalizerIncrementsTrust();
                break;
        }
        return CountBase.n;
    }

    /** Creates an object of a class that is not to be instrumented. Java gives 6. */
    static int ignoredIncrements(String strategy) {
        switch (strategy) {
            case "random":
                new IgnoredIncrementsRandom();
                break;
            case "pct":
                new IgnoredIncrementsPct();
                break;
            default:
                new IgnoredIncrementsTrust();
                break;
        }
        return CountBase.n;
    }

    /** A superclass with static state. */
    static class Base {
        static int n = initial();

        Base() {}

        private static int initial() {
            InitialiserLog.note("initialiser");
            return 7;
        }
    }

    /** Has no static state of its own. */
    static final class Sub extends Base {
        Sub() {}
    }

    /** Has no static state, and neither has its superclass. */
    static class Plain {
        Plain() {}
    }

    /** Two threads create an object of {@link Sub}, the first use of its superclass. */
    static int twoThreadsCreateSub() {
        Cell first = new Cell();
        Cell second = new Cell();
        inTwoThreads(
                () -> {
                    new Sub();
                    first.value = 1;
                },
                () -> {
                    new Sub();
                    second.value = 1;
                });
        return first.value + second.value;
    }

    /** As {@link #twoThreadsCreateSub}, but main has used the superclass before. */
    static int twoThreadsCreateSubAfterMainUsedBase() {
        if (Base.n != 7) {
            throw new AssertionError("superclass not initialised");
        }
        return twoThreadsCreateSub();
    }

    /** As {@link #twoThreadsCreateSub}, for a class without any static state. */
    static int twoThreadsCreatePlain() {
        Cell first = new Cell();
        Cell second = new Cell();
        inTwoThreads(
                () -> {
                    new Plain();
                    first.value = 1;
                },
                () -> {
                    new Plain();
                    second.value = 1;
                });
        return first.value + second.value;
    }

    /**
     * One thread creates an object of {@link Sub} and writes the field of the superclass to an
     * object. Main reads the object, and joins.
     *
     * @return what main has read
     */
    static int oneThreadCreatesSub() {
        Cell cell = new Cell();
        Thread thread =
                new Thread(
                        () -> {
                            new Sub();
                            cell.value = Base.n;
                        });
        thread.start();
        int read = cell.value;
        join(thread);
        return read;
    }
}
