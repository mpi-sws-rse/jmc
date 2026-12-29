package org.mpi_sws.jmc.test.statics;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Programs that change their static fields, for {@link InitOrderBetweenChecksTest}.
 *
 * <p>Each program is a class of its own, which only one test uses and only inside a check. A
 * program first reads its static fields, so that the test can compare them with the values the
 * static initialiser gives, and then changes them.
 */
final class InitOrderStatePrograms {

    private InitOrderStatePrograms() {}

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
    static void runInThreadAndMain(Runnable body) {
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

    /** A static field from which {@link LaterDerived} computes its own. */
    static final class EarlierSource {
        static int value;

        static {
            value = 10;
        }

        private EarlierSource() {}
    }

    /** Its initialiser reads {@link EarlierSource}, which the program uses before it. */
    static final class LaterDerived {
        static int value;

        static {
            value = EarlierSource.value + 1;
        }

        private LaterDerived() {}
    }

    /** A static field from which {@link EarlierDerived} computes its own. */
    static final class LaterSource {
        static int value;

        static {
            value = 10;
        }

        private LaterSource() {}
    }

    /** Its initialiser reads {@link LaterSource}, which the program uses after it. */
    static final class EarlierDerived {
        static int value;

        static {
            value = LaterSource.value + 1;
        }

        private EarlierDerived() {}
    }

    /**
     * Uses a source and a class derived from it, in either order. Each order has two classes of
     * its own: the JVM initialises a class once, so only the first use of a pair sets its order.
     */
    static final class Pair {
        private Pair() {}

        /** Returns the source and the derived field as this execution finds them, changes both. */
        static String sourceFirst() {
            int source = EarlierSource.value;
            int derived = LaterDerived.value;
            runInThreadAndMain(
                    () -> {
                        EarlierSource.value = EarlierSource.value + 10;
                        LaterDerived.value = 50;
                    });
            return source + " " + derived;
        }

        /** As {@link #sourceFirst}, but the derived class is used before its source. */
        static String derivedFirst() {
            int derived = EarlierDerived.value;
            int source = LaterSource.value;
            runInThreadAndMain(
                    () -> {
                        LaterSource.value = LaterSource.value + 10;
                        EarlierDerived.value = 50;
                    });
            return source + " " + derived;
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
     * Uses a class whose initialiser throws, and a class with a counter. The JVM runs an
     * initialiser that throws only once, so that there is one such class for each strategy.
     */
    static final class FailingInitialiser {
        private FailingInitialiser() {}

        /**
         * Returns whether the class of the strategy can be used, and the counter as this execution
         * finds it. Then changes the counter. The first use of the class in the JVM throws an
         * {@link ExceptionInInitializerError}, each later one a {@link NoClassDefFoundError}.
         */
        static String run(String strategy) {
            String use;
            try {
                use(strategy);
                use = "usable";
            } catch (ExceptionInInitializerError | NoClassDefFoundError e) {
                use = "unusable";
            }
            String first = use + " " + BesideFailing.value;
            runInThreadAndMain(() -> BesideFailing.value = BesideFailing.value + 1);
            return first;
        }

        private static void use(String strategy) {
            switch (strategy) {
                case "random":
                    FailsUnderRandom.use();
                    break;
                case "pct":
                    FailsUnderPct.use();
                    break;
                case "trust":
                    FailsUnderTrust.use();
                    break;
                default:
                    throw new IllegalArgumentException(strategy);
            }
        }

        private static void fail() {
            throw new IllegalStateException("planned failure of an initialiser");
        }

        /** Used under the strategy {@code random}. */
        static final class FailsUnderRandom {
            static {
                fail();
            }

            private FailsUnderRandom() {}

            static void use() {}
        }

        /** Used under the strategy {@code pct}. */
        static final class FailsUnderPct {
            static {
                fail();
            }

            private FailsUnderPct() {}

            static void use() {}
        }

        /** Used under the strategy {@code trust}. */
        static final class FailsUnderTrust {
            static {
                fail();
            }

            private FailsUnderTrust() {}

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
