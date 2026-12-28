package org.mpi_sws.jmc.test.statics;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Programs that change their static fields, for {@link StaticStateBetweenChecksTest}.
 *
 * <p>Each program is a class of its own, which only one test uses and only inside a check. A
 * program first reads its static fields, so that the test can compare them with the values the
 * static initialiser gives, and then changes them.
 */
final class StaticStatePrograms {

    private StaticStatePrograms() {}

    /** Starts a thread with the given body and waits for its end. */
    private static void runInThread(Runnable body) {
        Thread thread = new Thread(body);
        thread.start();
        join(thread);
    }

    /**
     * Runs the given body in a thread and in main concurrently, and waits for the thread. If the
     * body adds to a static field, the program has more than one execution up to equivalence.
     */
    private static void runInThreadAndMain(Runnable body) {
        Thread thread = new Thread(body);
        thread.start();
        body.run();
        join(thread);
    }

    /** Waits for the end of a thread. */
    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A counter to which a thread adds one. The program has one execution up to equivalence. */
    static final class Counter {
        static int x = 0;

        private Counter() {}

        /** Returns the counter as this execution finds it, after a thread has added one to it. */
        static int run() {
            int first = x;
            runInThread(() -> x = x + 1);
            return first;
        }
    }

    /** As {@link Counter}, for the test in which the strategy changes between the checks. */
    static final class MixedCounter {
        static int x = 0;

        private MixedCounter() {}

        /** Returns the counter as this execution finds it, after a thread has added one to it. */
        static int run() {
            int first = x;
            runInThread(() -> x = x + 1);
            return first;
        }
    }

    /** A counter to which main and a thread add one concurrently: more than one execution. */
    static final class RacyCounter {
        static int x = 0;

        private RacyCounter() {}

        /** Returns the counter as this execution finds it, after both have added one to it. */
        static int run() {
            int first = x;
            Thread thread = new Thread(() -> x = x + 1);
            thread.start();
            x = x + 1;
            join(thread);
            return first;
        }
    }

    /** A correct program: its assertions hold in every execution that starts from zero. */
    static final class Correct {
        static int x = 0;

        private Correct() {}

        /** Asserts zero at the start and one after a thread has added one. */
        static void run() {
            int first = x;
            if (first != 0) {
                throw new AssertionError("x is " + first + " at the start");
            }
            runInThread(() -> x = x + 1);
            int last = x;
            if (last != 1) {
                throw new AssertionError("x is " + last + " at the end");
            }
        }
    }

    /** A wrong program: its assertion fails in every execution that starts from zero, only. */
    static final class Wrong {
        static int x = 0;

        private Wrong() {}

        /** Asserts that the counter is not one after a thread has added one to it. */
        static void run() {
            runInThread(() -> x = x + 1);
            if (x == 1) {
                throw new AssertionError("x is 1 at the end");
            }
        }
    }

    /** A program that can fail after it has changed its static field. */
    static final class FailsHalfway {
        static int x = 0;

        private FailsHalfway() {}

        /** Changes the counter in a thread, and then fails if asked to. */
        static int run(boolean fail) {
            int first = x;
            runInThread(() -> x = x + 1);
            if (fail) {
                throw new AssertionError("planned failure");
            }
            x = x + 1;
            return first;
        }
    }

    /** Static final fields whose objects are changed. */
    static final class FinalObjects {
        static final AtomicInteger ATOMIC = new AtomicInteger(7);
        static final List<Integer> LIST = new ArrayList<>();
        static final int[] ARRAY = {1, 2};

        static {
            LIST.add(3);
        }

        private FinalObjects() {}

        /** Returns the state of the objects as this execution finds them, and changes them. */
        static String run() {
            String first = ATOMIC.get() + " " + LIST + " " + ARRAY[0] + "," + ARRAY[1];
            runInThread(
                    () -> {
                        ATOMIC.incrementAndGet();
                        LIST.add(4);
                        ARRAY[0] = 5;
                    });
            return first;
        }
    }

    /** A static lock and a static monitor, each of which protects a counter. */
    static final class Locks {
        static final ReentrantLock LOCK = new ReentrantLock();
        static final Object MONITOR = new Object();
        static int underLock = 0;
        static int underMonitor = 0;

        private Locks() {}

        /**
         * Returns the counters as this execution finds them. Main and then a thread take the lock
         * and the monitor, and release them.
         */
        static String run() {
            String first = addOne();
            runInThread(Locks::addOne);
            return first;
        }

        private static String addOne() {
            int lockValue;
            LOCK.lock();
            try {
                lockValue = underLock;
                underLock = lockValue + 1;
            } finally {
                LOCK.unlock();
            }
            int monitorValue;
            synchronized (MONITOR) {
                monitorValue = underMonitor;
                underMonitor = monitorValue + 1;
            }
            return lockValue + " " + monitorValue;
        }
    }

    /** A static field from which {@link DerivedFromBase} computes its own. */
    static final class BaseFirst {
        static int base;

        static {
            base = 10;
        }

        private BaseFirst() {}

        /** Returns the fields of both classes as this execution finds them, and changes them. */
        static String run() {
            int firstBase = base;
            String first = firstBase + " " + DerivedFromBase.derived;
            runInThread(
                    () -> {
                        base = 20;
                        DerivedFromBase.derived = 0;
                    });
            return first;
        }
    }

    /** Its initialiser reads {@link BaseFirst}, which the program has initialised before it. */
    static final class DerivedFromBase {
        static int derived;

        static {
            derived = BaseFirst.base + 1;
        }

        private DerivedFromBase() {}
    }

    /** A static field from which {@link DerivedFirst} computes its own. */
    static final class DerivedFirstSource {
        static int base;

        static {
            base = 10;
        }

        private DerivedFirstSource() {}
    }

    /** Its initialiser reads another class, and is what initialises that class. */
    static final class DerivedFirst {
        static int derived;

        static {
            derived = DerivedFirstSource.base + 1;
        }

        private DerivedFirst() {}

        /** Returns both fields as this execution finds them, and changes them. */
        static String run() {
            int firstDerived = derived;
            String first = DerivedFirstSource.base + " " + firstDerived;
            runInThread(
                    () -> {
                        DerivedFirstSource.base = 20;
                        derived = 0;
                    });
            return first;
        }
    }

    /** The last value of a chain: no other class is read by its initialiser. */
    static final class ChainEnd {
        static int value;

        static {
            value = 10;
        }

        private ChainEnd() {}
    }

    /** Its initialiser reads {@link ChainEnd}. */
    static final class ChainMiddle {
        static int value;

        static {
            value = ChainEnd.value + 1;
        }

        private ChainMiddle() {}
    }

    /** Its initialiser reads {@link ChainMiddle}. The program uses this class first. */
    static final class ChainStart {
        static int value;

        static {
            value = ChainMiddle.value + 1;
        }

        private ChainStart() {}

        /** Returns the fields of the chain from its start to its end, and changes them. */
        static String run() {
            int start = value;
            int middle = ChainMiddle.value;
            String first = start + " " + middle + " " + ChainEnd.value;
            runInThreadAndMain(
                    () -> {
                        ChainEnd.value = ChainEnd.value + 10;
                        ChainMiddle.value = 50;
                        value = 60;
                    });
            return first;
        }
    }

    /** A static field from which {@link PairDerived} computes its own. */
    static final class PairSource {
        static int value;

        static {
            value = 10;
        }

        private PairSource() {}
    }

    /** Its initialiser reads {@link PairSource}. */
    static final class PairDerived {
        static int value;

        static {
            value = PairSource.value + 1;
        }

        private PairDerived() {}
    }

    /** Uses a source and a class derived from it, in either order. */
    static final class Pair {
        private Pair() {}

        /** Returns the source and the derived field as this execution finds them, changes both. */
        static String sourceFirst() {
            int source = PairSource.value;
            int derived = PairDerived.value;
            change();
            return source + " " + derived;
        }

        /** As {@link #sourceFirst}, but the derived class is used before its source. */
        static String derivedFirst() {
            int derived = PairDerived.value;
            int source = PairSource.value;
            change();
            return source + " " + derived;
        }

        private static void change() {
            runInThreadAndMain(
                    () -> {
                        PairSource.value = PairSource.value + 10;
                        PairDerived.value = 50;
                    });
        }
    }

    /** An array that {@link Alias} refers to as well. */
    static final class Box {
        static final int[] BOX = new int[] {7};
        static int writes = 0;

        private Box() {}
    }

    /** Its static field is the array of {@link Box}. */
    static final class Alias {
        static final int[] ALIAS = Box.BOX;

        private Alias() {}

        /** Returns whether both fields are one array, and its element, and changes the element. */
        static String run() {
            int[] alias = ALIAS;
            String first = (alias == Box.BOX) + " " + alias[0];
            runInThreadAndMain(
                    () -> {
                        Box.writes = Box.writes + 1;
                        Box.BOX[0] = 1;
                    });
            return first;
        }
    }

    /** Its initialiser reads its nested class. The program uses the outer class first. */
    static final class OuterReadsNested {
        static int outer;

        static {
            outer = Nested.nested + 1;
        }

        private OuterReadsNested() {}

        /** Returns the nested and the outer field as this execution finds them, changes both. */
        static String run() {
            int firstOuter = outer;
            String first = Nested.nested + " " + firstOuter;
            runInThreadAndMain(
                    () -> {
                        Nested.nested = Nested.nested + 10;
                        outer = 50;
                    });
            return first;
        }

        /** The class that the initialiser of the outer class reads. */
        static final class Nested {
            static int nested;

            static {
                nested = 10;
            }

            private Nested() {}
        }
    }

    /** The initialiser of its nested class reads it. The program uses the nested class first. */
    static final class OuterReadByNested {
        static int outer;

        static {
            outer = 10;
        }

        private OuterReadByNested() {}

        /** Its initialiser reads the outer class. */
        static final class Nested {
            static int nested;

            static {
                nested = outer + 1;
            }

            private Nested() {}

            /** Returns the outer and the nested field as found, and changes both. */
            static String run() {
                int firstNested = nested;
                String first = outer + " " + firstNested;
                runInThreadAndMain(
                        () -> {
                            outer = outer + 10;
                            nested = 50;
                        });
                return first;
            }
        }
    }

    /** A superclass with an initialiser of its own. */
    static class Parent {
        static int base;

        static {
            base = 10;
        }

        private Parent() {}
    }

    /** Its initialiser reads its superclass, which the JVM initialises before it. */
    static final class Child extends Parent {
        static int derived;

        static {
            derived = Parent.base + 1;
        }

        private Child() {}

        /** Returns the fields of both classes as this execution finds them, and changes them. */
        static String run() {
            int firstDerived = derived;
            String first = Parent.base + " " + firstDerived;
            runInThreadAndMain(
                    () -> {
                        Parent.base = Parent.base + 10;
                        derived = 50;
                    });
            return first;
        }
    }

    /** A class with a compile-time constant only, and so without a static initialiser. */
    static final class Constant {
        static final int K = 5;

        private Constant() {}
    }

    /** Its initialiser reads the constant of {@link Constant}. */
    static final class ConstantReader {
        static int value;

        static {
            value = Constant.K + 1;
        }

        private ConstantReader() {}

        /** Returns the constant and the field as this execution finds them, changes the field. */
        static String run() {
            String first = Constant.K + " " + value;
            runInThreadAndMain(() -> value = value + 10);
            return first;
        }
    }

    /**
     * Its initialiser reads {@link CycleOther}, whose initialiser reads this class. The program
     * uses this class first. The JVM then runs the initialiser of the other class inside the one
     * of this class, where {@code value} still has its default value 0: the other class gets 1,
     * and this one 11.
     */
    static final class CycleStart {
        static int value;

        static {
            value = CycleOther.value + 10;
        }

        private CycleStart() {}

        /** Returns the fields of both classes as this execution finds them, and changes them. */
        static String run() {
            int firstValue = value;
            String first = firstValue + " " + CycleOther.value;
            runInThreadAndMain(
                    () -> {
                        value = value + 100;
                        CycleOther.value = 50;
                    });
            return first;
        }
    }

    /** The other class of the cycle, see {@link CycleStart}. */
    static final class CycleOther {
        static int value;

        static {
            value = CycleStart.value + 1;
        }

        private CycleOther() {}
    }

    /**
     * Its initialiser assigns a field and then creates an object of its nested class, whose
     * initialiser reads that field. The program uses the outer class first. The JVM then sets
     * {@code outer} to 10, and runs the initialiser of the nested class inside the one of this
     * class, where {@code outer} is 10 already: {@code nested} gets 11.
     */
    static final class OuterCreatesNested {
        static int outer;
        static Nested created;

        static {
            outer = 10;
            created = new Nested();
        }

        private OuterCreatesNested() {}

        /** Returns the outer and the nested field as this execution finds them, changes both. */
        static String run() {
            int firstOuter = outer;
            String first = firstOuter + " " + Nested.nested;
            runInThreadAndMain(
                    () -> {
                        outer = outer + 10;
                        Nested.nested = 50;
                    });
            return first;
        }

        /** Its initialiser reads the outer class, whose initialiser is still running. */
        static final class Nested {
            static int nested;

            static {
                nested = outer + 1;
            }

            Nested() {}
        }
    }

    /**
     * A superclass whose initialiser assigns a field and then creates an object of its subclass,
     * whose initialiser reads that field. The program uses the superclass first. The JVM then sets
     * {@code base} to 10, and runs the initialiser of the subclass inside the one of this class,
     * where {@code base} is 10 already: {@code derived} gets 11.
     */
    static class CreatingParent {
        static int base;
        static CreatingParent created;

        static {
            base = 10;
            created = new CreatedChild();
        }

        CreatingParent() {}

        /** Returns the fields of both classes as this execution finds them, and changes them. */
        static String run() {
            int firstBase = base;
            String first = firstBase + " " + CreatedChild.derived;
            runInThreadAndMain(
                    () -> {
                        base = base + 10;
                        CreatedChild.derived = 50;
                    });
            return first;
        }
    }

    /** Its initialiser reads its superclass, whose initialiser is still running. */
    static final class CreatedChild extends CreatingParent {
        static int derived;

        static {
            derived = CreatingParent.base + 1;
        }

        CreatedChild() {}
    }

    /**
     * Its initialiser creates a lock and then an object of {@link LockSharer}, whose initialiser
     * reads the lock. The program uses this class first. The JVM then runs the initialiser of the
     * other class inside the one of this class, where {@code LOCK} is assigned already: both
     * fields refer to one object.
     */
    static final class LockOwner {
        static final Object LOCK = new Object();
        static final LockSharer SHARER = new LockSharer();
        static int writes = 0;

        private LockOwner() {}

        /** Returns whether both fields are one object in this execution, and changes a counter. */
        static boolean run() {
            Object lock = LOCK;
            boolean first = lock == LockSharer.SHARED;
            runInThreadAndMain(() -> writes = writes + 1);
            return first;
        }
    }

    /** Its static field is the lock of {@link LockOwner}, whose initialiser is still running. */
    static final class LockSharer {
        static final Object SHARED = LockOwner.LOCK;

        LockSharer() {}
    }

    /** Uses a class whose initialiser throws, and a class with a counter. */
    static final class FailingInitialiser {
        private FailingInitialiser() {}

        /**
         * Returns whether the class with the failing initialiser can be used, and the counter as
         * this execution finds it. Then changes the counter.
         */
        static String run() {
            String use;
            try {
                Fails.use();
                use = "usable";
            } catch (ExceptionInInitializerError e) {
                use = "unusable";
            }
            String first = use + " " + BesideFailing.value;
            runInThreadAndMain(() -> BesideFailing.value = BesideFailing.value + 1);
            return first;
        }

        private static void fail() {
            throw new IllegalStateException("planned failure of an initialiser");
        }

        /** Its initialiser throws. */
        static final class Fails {
            static {
                fail();
            }

            private Fails() {}

            static void use() {}
        }
    }

    /** The counter that {@link FailingInitialiser} uses beside the class that fails. */
    static final class BesideFailing {
        static int value;

        static {
            value = 3;
        }

        private BesideFailing() {}
    }
}
