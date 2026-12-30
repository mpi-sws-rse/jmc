package org.mpi_sws.jmc.test.statics;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntBinaryOperator;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Programs that use fields of enum constants. Each program has an enum of its own. In Java every
 * run of a program begins with new constants; in a JVM with several executions they stay.
 */
final class EnumConstantStatePrograms {

    private EnumConstantStatePrograms() {}

    /** Has a field that is not final, which a program writes. */
    enum Written {
        ONE;

        int n;
    }

    /** Java gives 1. */
    static int writes() {
        Written.ONE.n = Written.ONE.n + 1;
        return Written.ONE.n;
    }

    /** Has a field that is not final, which no code writes. */
    enum OnlyRead {
        ONE;

        int n;
    }

    /** Java gives 0. */
    static int reads() {
        return OnlyRead.ONE.n;
    }

    /** Has a final list, which a program changes. */
    enum WithList {
        ONE;

        final List<String> list = new ArrayList<>();
    }

    /** Java gives 1. */
    static int addsToList() {
        WithList.ONE.list.add("a");
        return WithList.ONE.list.size();
    }

    /** Has a final list that cannot be changed. */
    enum WithFixedList {
        ONE;

        final List<String> list = List.of("a", "b");
    }

    /** Java gives 2. */
    static int readsList() {
        return WithFixedList.ONE.list.size();
    }

    /** Has a final function without state, as many enums of operations do. */
    enum WithFunction {
        PLUS((a, b) -> a + b);

        final IntBinaryOperator function;

        WithFunction(IntBinaryOperator function) {
            this.function = function;
        }

        int apply(int a, int b) {
            return function.applyAsInt(a, b);
        }
    }

    /** Java gives 5. */
    static int callsFunction() {
        return WithFunction.PLUS.apply(2, 3);
    }

    /** Has a final counter of a class that JMC replaces in the classes that it instruments. */
    enum WithCounter {
        ONE;

        final AtomicInteger counter = new AtomicInteger();
    }

    /** Java gives 1. */
    static int counts() {
        return WithCounter.ONE.counter.incrementAndGet();
    }

    /** The type of a field of {@link WithValues}. */
    enum Other {
        X
    }

    /** Has final fields whose values cannot be changed. */
    enum WithValues {
        ONE(5, "a", 7, Other.X);

        final int number;
        final String text;
        final Integer boxed;
        final Other other;

        WithValues(int number, String text, Integer boxed, Other other) {
            this.number = number;
            this.text = text;
            this.boxed = boxed;
            this.other = other;
        }
    }

    /** Java gives "5a7X". */
    static String readsValues() {
        FailedInitialiserPrograms.race();
        WithValues one = WithValues.ONE;
        return one.number + one.text + one.boxed + one.other;
    }

    /** Uses its field in its own method only. */
    enum OwnMethod {
        ONE;

        private int n;

        int next() {
            return ++n;
        }
    }

    /** Java gives 1. */
    static int callsOwnMethod() {
        return OwnMethod.ONE.next();
    }

    /** The constant has a class of its own, which declares the field. */
    enum FieldInBody {
        ONE {
            int n;

            @Override
            int next() {
                return ++n;
            }
        };

        abstract int next();
    }

    /** Java gives 1. */
    static int callsBodyWithField() {
        return FieldInBody.ONE.next();
    }

    /** The constant has a class of its own, which inherits the field of the enum. */
    enum FieldInherited {
        ONE {
            @Override
            int next() {
                return ++n;
            }
        };

        int n;

        abstract int next();
    }

    /** Java gives 1. */
    static int callsBodyThatInherits() {
        return FieldInherited.ONE.next();
    }

    /** Has a field that no program here uses. */
    enum Untouched {
        ONE;

        int n = 3;
        final List<String> list = new ArrayList<>();
    }

    /** Java gives "ONE". */
    static String usesOnlyTheName() {
        FailedInitialiserPrograms.race();
        return Untouched.ONE.name();
    }

    /** Is changed before the check. */
    enum SetBefore {
        ONE;

        int n;
    }

    /** Changes the constant and returns the new value. */
    static int setsBefore() {
        return ++SetBefore.ONE.n;
    }

    /** Uses the constant without its field. Java gives "ONE". */
    static String usesNameOfSetBefore() {
        return SetBefore.ONE.name();
    }

    /** Reads what the set-up has left. */
    static int readsSetBefore() {
        return SetBefore.ONE.n;
    }

    /** Is changed by a thread that is not main. */
    enum InThread {
        ONE;

        int n;
    }

    /** Java gives 0. */
    static int writesInThread() {
        InThread constant = InThread.ONE;
        Thread thread = new Thread(() -> constant.n = 1);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return 0;
    }

    /** Names no enum. */
    interface Step {
        int next();
    }

    /** Is used through the interface. */
    enum ByInterface implements Step {
        ONE;

        private int n;

        @Override
        public int next() {
            return ++n;
        }
    }

    /** Java gives 1. */
    static int callsThroughInterface() {
        Step step = ByInterface.ONE;
        return step.next();
    }

    /** Its constructor calls a method that sets the field, which nothing changes later. */
    enum SetByConstructorsMethod {
        ONE;

        private int n;

        SetByConstructorsMethod() {
            set();
        }

        private void set() {
            n = 5;
        }
    }

    /** Uses the constant without its field. Java gives "ONE". */
    static String usesNameOfConstructed() {
        return SetByConstructorsMethod.ONE.name();
    }

    /** Keeps its state in a static map. */
    enum WithStaticMap {
        ONE;

        private static final Map<WithStaticMap, Integer> COUNTS = new HashMap<>();

        int next() {
            int next = COUNTS.getOrDefault(this, 0) + 1;
            COUNTS.put(this, next);
            return next;
        }
    }

    /** Java gives 1. */
    static int countsInStaticMap() {
        return WithStaticMap.ONE.next();
    }

    /** Is changed by a class that the agent leaves out. */
    enum ByIgnoredClass {
        ONE;

        int n;
    }

    /** The agent leaves it as it is. */
    @JmcIgnoreInstrumentation
    static final class Ignored {
        private Ignored() {}

        static int next() {
            return ++ByIgnoredClass.ONE.n;
        }
    }

    /** Java gives 1. */
    static int writesInIgnoredClass() {
        return Ignored.next();
    }

    /** Is changed by reflection. */
    enum ByReflection {
        ONE;

        int n;
    }

    /** Java gives 1. */
    static int writesByReflection() {
        try {
            Field field = ByReflection.class.getDeclaredField("n");
            int next = field.getInt(ByReflection.ONE) + 1;
            field.setInt(ByReflection.ONE, next);
            return next;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
