package org.mpi_sws.jmc.test.statics;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Stack;
import java.util.TreeSet;
import java.util.Vector;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.test.statics.EnumConstantStateTest.CalledFromOutside;
import org.mpi_sws.jmc.uninstrumented.LibraryMode;
import org.mpi_sws.jmc.uninstrumented.StepCaller;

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

    /** Has a final array of such counters. */
    enum WithCounters {
        ONE;

        final AtomicInteger[] counters = {new AtomicInteger()};
    }

    /** Java gives 1. */
    static int countsInArray() {
        return WithCounters.ONE.counters[0].incrementAndGet();
    }

    /** Calls the methods of a constant. The agent leaves it as it is. */
    @JmcIgnoreInstrumentation
    static final class IgnoredCaller {
        private IgnoredCaller() {}

        static int next(CalledFromOutside constant) {
            return constant.next();
        }

        static int nextInCell(CalledFromOutside constant) {
            return constant.nextInCell();
        }
    }

    /** Java gives 1. */
    static int countsFromOutside() {
        return StepCaller.next(CalledFromOutside.ONE);
    }

    /** Java gives 1. */
    static int countsInCellFromOutside() {
        return StepCaller.nextInCell(CalledFromOutside.ONE);
    }

    /** Java gives 1. */
    static int countsFromIgnoredClass() {
        return IgnoredCaller.next(CalledFromOutside.ONE);
    }

    /** Java gives 1. */
    static int countsInCellFromIgnoredClass() {
        return IgnoredCaller.nextInCell(CalledFromOutside.ONE);
    }

    /** As {@link WithCounter}, and uses the counter in its own method only. */
    enum WithOwnCounter {
        ONE;

        private final AtomicInteger counter = new AtomicInteger();

        int next() {
            return counter.incrementAndGet();
        }
    }

    /** Java gives 1. */
    static int countsInOwnMethod() {
        return WithOwnCounter.ONE.next();
    }

    /** Has a function that uses a parameter of the constructor. */
    enum WithCapture {
        ADD(1);

        final IntUnaryOperator function;

        WithCapture(int by) {
            function = a -> a + by;
        }
    }

    /** Java gives 3. */
    static int callsCapturingFunction() {
        return WithCapture.ADD.function.applyAsInt(2);
    }

    /** Has references to a method, one with its receiver and one without. */
    enum WithReferences {
        ONE;

        final Supplier<String> bound = "a "::trim;
        final IntBinaryOperator free = Math::max;
    }

    /** Java gives "a". */
    static String callsBoundReference() {
        return WithReferences.ONE.bound.get();
    }

    /** Java gives 3. */
    static int callsFreeReference() {
        return WithReferences.ONE.free.applyAsInt(2, 3);
    }

    /** Has a table that no code writes. */
    enum WithTable {
        ONE;

        final int[] table = {4, 5};
    }

    /** Java gives 5. */
    static int readsTable() {
        return WithTable.ONE.table[1];
    }

    /** Counts in an array. */
    enum WithCell {
        ONE;

        private final int[] cell = {0};

        int next() {
            return ++cell[0];
        }
    }

    /** Java gives 1. */
    static int countsInCell() {
        return WithCell.ONE.next();
    }

    /** Has collections that cannot be changed themselves or that no code changes. */
    enum WithCollections {
        ONE;

        final List<List<String>> ofChangeable = List.of(new ArrayList<>());
        final List<String> view = Collections.unmodifiableList(new ArrayList<>(List.of("a")));
        final List<String> onlyRead = new ArrayList<>(List.of("a"));
        final Map<String, String> names = Map.of("a", "b", "c", "d");
        final List<Object> values = List.of("a", 1, new BigDecimal("5"), Other.X, List.of("b"));
    }

    /** Java gives 1. */
    static int changesElementOfList() {
        WithCollections.ONE.ofChangeable.get(0).add("a");
        return WithCollections.ONE.ofChangeable.get(0).size();
    }

    /** Java gives 1. */
    static int readsView() {
        return WithCollections.ONE.view.size();
    }

    /** Java gives 1. */
    static int readsArrayList() {
        return WithCollections.ONE.onlyRead.size();
    }

    /** Java gives "b". */
    static String readsMap() {
        return WithCollections.ONE.names.get("a");
    }

    /** Java gives 5. */
    static int readsListOfValues() {
        return WithCollections.ONE.values.size();
    }

    /** Has entries of maps, an iterator and a factory of threads. */
    enum WithParts {
        ONE;

        final List<Map.Entry<String, Integer>> entries =
                List.of(new AbstractMap.SimpleEntry<>("a", 0));
        final List<Map.Entry<String, Integer>> fixedEntries = List.of(Map.entry("a", 0));
        final Map<String, Integer> map = Map.of("a", 1);
        final Iterator<String> iterator = List.of("a", "b").iterator();
        final ThreadFactory factory = Thread::new;
    }

    /** Java gives 1. */
    static int changesEntryOfList() {
        Map.Entry<String, Integer> entry = WithParts.ONE.entries.get(0);
        entry.setValue(entry.getValue() + 1);
        return entry.getValue();
    }

    /** Java gives 0. */
    static int readsFixedEntry() {
        return WithParts.ONE.fixedEntries.get(0).getValue();
    }

    /** Java gives 1. */
    static int readsNumberInMap() {
        return WithParts.ONE.map.get("a");
    }

    /** Java gives "a". */
    static String movesIterator() {
        return WithParts.ONE.iterator.next();
    }

    /** Java gives true. */
    static boolean readsFactory() {
        return WithParts.ONE.factory != null;
    }

    /** Has fields whose type does not tell what they hold. */
    enum WithObjects {
        ONE;

        final Object text = "a";
        final Object counter = new AtomicInteger();
        final Number number = new BigDecimal("5");
        final BigDecimal decimal = new BigDecimal("6");
        final BigDecimal counted = new Counted();
        final Object nothing = null;
        final Point point = new Point(1, 2);
        final Pair pair = new Pair(3, 4);
    }

    /** A number of the program that has state. */
    static final class Counted extends BigDecimal {
        private static final long serialVersionUID = 1L;
        private int uses;

        Counted() {
            super("7");
        }

        int next() {
            return ++uses;
        }
    }

    /** A class of the program whose objects cannot be changed. */
    static final class Point {
        final int x;
        final int y;

        Point(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    /** A record of the program whose objects cannot be changed. */
    record Pair(int x, int y) {}

    /** Java gives "a". */
    static String readsText() {
        return WithObjects.ONE.text.toString();
    }

    /** Java gives true. */
    static boolean readsCounterAsObject() {
        return WithObjects.ONE.counter != null;
    }

    /** Java gives 5. */
    static int readsNumber() {
        return WithObjects.ONE.number.intValue();
    }

    /** Java gives 6. */
    static int readsDecimal() {
        return WithObjects.ONE.decimal.intValue();
    }

    /** Java gives 1. */
    static int usesCountedNumber() {
        return ((Counted) WithObjects.ONE.counted).next();
    }

    /** Java gives true. */
    static boolean readsNothing() {
        return WithObjects.ONE.nothing == null;
    }

    /** Java gives 1. */
    static int readsPoint() {
        return WithObjects.ONE.point.x;
    }

    /** Java gives 3. */
    static int readsPair() {
        return WithObjects.ONE.pair.x();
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

    /** Java gives 5. */
    static int readsConstructed() {
        return SetByConstructorsMethod.ONE.n;
    }

    /** Runs a lambda in its constructor, which sets 5, and one in its static initialiser. */
    enum SetByLambdas {
        ONE;

        private int n;

        static {
            Runnable add = () -> ONE.n++;
            add.run();
        }

        SetByLambdas() {
            Runnable set = () -> n = 5;
            set.run();
        }
    }

    /** Uses the constant without its field. Java gives "ONE". */
    static String usesNameOfSetByLambdas() {
        return SetByLambdas.ONE.name();
    }

    /** Java gives 6. */
    static int readsSetByLambdas() {
        return SetByLambdas.ONE.n;
    }

    /** Its constructor calls a method that sets the field; then its initialiser throws. */
    enum FailsAfterSetting {
        ONE;

        private int n;

        static {
            Integer.parseInt("none");
        }

        FailsAfterSetting() {
            set();
        }

        private void set() {
            n = 5;
        }
    }

    /** Is used after the failure of {@link FailsAfterSetting}. */
    enum AfterFailure {
        ONE;

        int n;
    }

    /** Catches the error of the first enum and changes the second one. Java gives 1. */
    static int writesAfterAFailure() {
        try {
            throw new AssertionError("usable: " + FailsAfterSetting.ONE.name());
        } catch (LinkageError e) {
            return ++AfterFailure.ONE.n;
        }
    }

    /** Has no field; the class of its constant has one, which the constructor has set. */
    enum BodySetByConstructor {
        ONE {
            int n;

            @Override
            void set() {
                n = 5;
            }
        };

        BodySetByConstructor() {
            set();
        }

        abstract void set();
    }

    /** Uses the constant without its field. Java gives "ONE". */
    static String usesNameOfBodySetByConstructor() {
        return BodySetByConstructor.ONE.name();
    }

    /** Java gives 0. */
    static int setsFieldOfBody() {
        BodySetByConstructor.ONE.set();
        return 0;
    }

    /** Is read by the constructor of {@link ReadsAnother}. */
    enum ReadByConstructor {
        ONE;

        int n = 3;
    }

    /** Has no field; its constructor calls a method that reads one of another enum. */
    enum ReadsAnother {
        ONE;

        ReadsAnother() {
            check();
        }

        private void check() {
            if (ReadByConstructor.ONE.n != 3) {
                throw new IllegalStateException("not the initial value");
            }
        }
    }

    /** Uses the constant only. Java gives "ONE". */
    static String usesNameOfReader() {
        return ReadsAnother.ONE.name();
    }

    /** Java gives 3. */
    static int readsReadByConstructor() {
        return ReadByConstructor.ONE.n;
    }

    /** Runs code on a thread of the JDK and waits for it. The agent leaves it as it is. */
    @JmcIgnoreInstrumentation
    static final class OtherThread {
        private OtherThread() {}

        static void run(Runnable code) {
            Thread thread = new Thread(code);
            thread.start();
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Its constructor has another thread set the field, and waits for that. */
    enum SetByOtherThread {
        ONE;

        private int n;

        SetByOtherThread() {
            OtherThread.run(this::set);
        }

        void set() {
            n = 5;
        }
    }

    /** Uses the constant without its field. Java gives "ONE". */
    static String usesNameOfSetByOtherThread() {
        return SetByOtherThread.ONE.name();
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

    /** Finds its constants by a map that its static initialiser fills and no other code changes. */
    enum WithIndex {
        A("a"),
        B("b");

        private static final Map<String, WithIndex> BY_TEXT = new HashMap<>();

        static {
            for (WithIndex constant : values()) {
                BY_TEXT.put(constant.text, constant);
            }
        }

        private final String text;

        WithIndex(String text) {
            this.text = text;
        }

        static WithIndex of(String text) {
            return BY_TEXT.get(text);
        }
    }

    /** Java gives "B". */
    static String findsByText() {
        return WithIndex.of("b").name();
    }

    /** Its static initialiser fills a map through a method. */
    enum FilledByMethod {
        ONE;

        private static final Map<String, FilledByMethod> BY_NAME = new HashMap<>();

        static {
            ONE.register();
        }

        private void register() {
            BY_NAME.put(name(), this);
        }

        static int size() {
            return BY_NAME.size();
        }
    }

    /** Uses the constant without the map. Java gives "ONE". */
    static String usesNameOfRegistered() {
        return FilledByMethod.ONE.name();
    }

    /** Java gives 1. */
    static int readsSizeOfFilledMap() {
        return FilledByMethod.size();
    }

    /** Keeps its constants in an array and in a list that cannot be changed. */
    enum WithAll {
        A,
        B;

        static final WithAll[] ALL = values();
        static final List<WithAll> LIST = List.of(values());
    }

    /** Java gives 2. */
    static int readsArrayOfConstants() {
        return WithAll.ALL.length;
    }

    /** Java gives "B". */
    static String readsListOfConstants() {
        return WithAll.LIST.get(1).name();
    }

    /** Has final static fields whose values cannot be changed. */
    enum WithStaticValues {
        ONE;

        static final String TEXT = String.valueOf(5);
        static final int NUMBER = Integer.parseInt("6");
        static final int LIMIT = 7;
        static final WithStaticValues FIRST = ONE;
    }

    /** Java gives "567ONE". */
    static String readsStaticValues() {
        FailedInitialiserPrograms.race();
        return WithStaticValues.TEXT
                + WithStaticValues.NUMBER
                + WithStaticValues.LIMIT
                + WithStaticValues.FIRST;
    }

    /** Has static fields that are not final. */
    enum WithStaticCount {
        ONE;

        private static int count;
        static int start = 3;

        static int next() {
            return ++count;
        }
    }

    /** Java gives 1. */
    static int countsInStaticField() {
        return WithStaticCount.next();
    }

    /** Java gives 3. */
    static int readsStaticField() {
        return WithStaticCount.start;
    }

    /** Has a static counter of a class that JMC replaces in the classes that it instruments. */
    enum WithStaticCounter {
        ONE;

        static final AtomicInteger NEXT = new AtomicInteger();

        static int next() {
            return NEXT.incrementAndGet();
        }
    }

    /** Java gives 1. */
    static int countsInStaticCounter() {
        return WithStaticCounter.next();
    }

    /** Java gives 1. */
    static int countsInStaticCounterItself() {
        return WithStaticCounter.NEXT.incrementAndGet();
    }

    /** The constant has a class of its own, which uses a static field of the enum. */
    enum StaticUsedInBody {
        ONE {
            @Override
            int next() {
                return ++count;
            }
        };

        static int count;

        abstract int next();
    }

    /** Java gives 1. */
    static int countsInStaticFieldFromBody() {
        return StaticUsedInBody.ONE.next();
    }

    /** The constant has a class of its own, which declares a static field. */
    enum StaticInBody {
        ONE {
            static int own;

            @Override
            int next() {
                return ++own;
            }
        };

        abstract int next();
    }

    /** Java gives 1. */
    static int countsInStaticFieldOfBody() {
        return StaticInBody.ONE.next();
    }

    /** Is used in a switch. */
    enum Direction {
        LEFT,
        RIGHT
    }

    /** Java gives 11. */
    static int switchesOverAllConstants() {
        int sum = 0;
        for (Direction direction : Direction.values()) {
            switch (direction) {
                case LEFT:
                    sum += 1;
                    break;
                case RIGHT:
                    sum += 10;
                    break;
                default:
                    throw new IllegalStateException(direction.name());
            }
        }
        return sum;
    }

    /** Counts in a map of a class beside it. */
    enum WithHolder {
        ONE;

        int next() {
            int next = Counts.COUNTS.getOrDefault(this, 0) + 1;
            Counts.COUNTS.put(this, next);
            return next;
        }
    }

    /** Holds the state of {@link WithHolder}. */
    static final class Counts {
        static final Map<WithHolder, Integer> COUNTS = new HashMap<>();

        private Counts() {}
    }

    /** Java gives 1. */
    static int countsBesideTheEnum() {
        return WithHolder.ONE.next();
    }

    /** Its objects have no field. */
    static class Doubler {
        int apply(int a) {
            return 2 * a;
        }
    }

    /** Its objects have a field, which is not final. */
    static class Tally {
        private int uses;

        int next() {
            return ++uses;
        }
    }

    /** Declares no field and inherits one. */
    static final class NamedTally extends Tally {}

    /** Has objects with and without fields. */
    enum WithPlainObjects {
        ONE;

        final Doubler doubler = new Doubler();
        final Tally tally = new Tally();
        final Tally named = new NamedTally();
        final Object lock = new Object();
        static final Tally SHARED = new Tally();
        static final Object LOCK = new Object();
    }

    /** Java gives 8. */
    static int usesObjectWithoutFields() {
        return WithPlainObjects.ONE.doubler.apply(4);
    }

    /** Java gives 1. */
    static int usesTally() {
        return WithPlainObjects.ONE.tally.next();
    }

    /** Java gives 1. */
    static int usesNamedTally() {
        return WithPlainObjects.ONE.named.next();
    }

    /** Java gives 1. */
    static int usesSharedTally() {
        return WithPlainObjects.SHARED.next();
    }

    /** Java gives true. */
    static boolean readsLock() {
        return WithPlainObjects.ONE.lock != null;
    }

    /** Java gives true. */
    static boolean readsSharedLock() {
        return WithPlainObjects.LOCK != null;
    }

    /** Has an object for the methods of the enum, as the compiler of Kotlin makes it. */
    enum WithCompanion {
        A,
        B;

        static final Companion COMPANION = new Companion();

        static final class Companion {
            int count() {
                return values().length;
            }
        }
    }

    /** Java gives 2. */
    static int usesCompanion() {
        return WithCompanion.COMPANION.count();
    }

    /** Has objects of anonymous classes that use nothing from around them. */
    enum WithAnonymous {
        ONE(
                new IntUnaryOperator() {
                    @Override
                    public int applyAsInt(int a) {
                        return 2 * a;
                    }
                });

        static final IntUnaryOperator TRIPLE =
                new IntUnaryOperator() {
                    @Override
                    public int applyAsInt(int a) {
                        return 3 * a;
                    }
                };

        final IntUnaryOperator function;

        WithAnonymous(IntUnaryOperator function) {
            this.function = function;
        }
    }

    /** Java gives 8. */
    static int callsAnonymous() {
        return WithAnonymous.ONE.function.applyAsInt(4);
    }

    /** Java gives 12. */
    static int callsSharedAnonymous() {
        return WithAnonymous.TRIPLE.applyAsInt(4);
    }

    /** Has objects of an anonymous class that uses a parameter of the method around it. */
    enum WithCapturingAnonymous {
        ONE;

        final IntUnaryOperator function = adding(1);
        static final IntUnaryOperator TWO = adding(2);

        private static IntUnaryOperator adding(int by) {
            return new IntUnaryOperator() {
                @Override
                public int applyAsInt(int a) {
                    return a + by;
                }
            };
        }
    }

    /** Java gives 5. */
    static int callsCapturingAnonymous() {
        return WithCapturingAnonymous.ONE.function.applyAsInt(4);
    }

    /** Java gives 6. */
    static int callsSharedCapturingAnonymous() {
        return WithCapturingAnonymous.TWO.applyAsInt(4);
    }

    /** Has an object of an anonymous class that uses the constant. */
    enum WithAnonymousOfConstant {
        ONE;

        final IntUnaryOperator function =
                new IntUnaryOperator() {
                    @Override
                    public int applyAsInt(int a) {
                        return a + ordinal();
                    }
                };
    }

    /** Java gives 4. */
    static int callsAnonymousOfConstant() {
        return WithAnonymousOfConstant.ONE.function.applyAsInt(4);
    }

    /** Has loggers of the JDK. */
    enum WithLoggers {
        ONE;

        private final System.Logger own = System.getLogger("jmc.test.own");
        private static final Logger SHARED = Logger.getLogger("jmc.test.shared");

        String nameOfOwn() {
            return own.getName();
        }

        static String nameOfShared() {
            return SHARED.getName();
        }
    }

    /** Java gives "jmc.test.own". */
    static String readsNameOfLogger() {
        return WithLoggers.ONE.nameOfOwn();
    }

    /** Java gives "jmc.test.shared". */
    static String readsNameOfSharedLogger() {
        return WithLoggers.nameOfShared();
    }

    /** Has a static field that every execution sets again. */
    static final class Config {
        static int x = 1;

        private Config() {}
    }

    /** Its static initialiser reads that field. */
    enum Configured {
        ONE;

        static final int START = Config.x;
    }

    /**
     * Returns what it finds in the class and in the enum. Java gives "1 5" if the write comes
     * first and else "1 1".
     */
    static String readsConfigured(boolean writesFirst) {
        int found = Config.x;
        if (writesFirst) {
            Config.x = 5;
        }
        int start = Configured.START;
        Config.x = 5;
        return found + " " + start;
    }

    /** The object of a constant is a vector. */
    enum WithVector {
        ONE;

        final Vector<Integer> v = new Vector<>();
    }

    /** Java gives 1. */
    static int addsToVector() {
        WithVector.ONE.v.addElement(5);
        return WithVector.ONE.v.size();
    }

    /** The object of a static field is a stack. */
    enum WithStaticStack {
        ONE;

        static final Stack<Integer> S = new Stack<>();
    }

    /** Java gives 1. */
    static int pushesOnStaticStack() {
        WithStaticStack.S.push(5);
        return WithStaticStack.S.size();
    }

    /** Its fields are declared as lists and hold vectors. */
    enum WithVectorAsList {
        ONE;

        static final List<String> ALL = new Vector<>();

        final List<String> names = new Vector<>();
    }

    /** Java gives 1. */
    static int addsToVectorAsList() {
        WithVectorAsList.ONE.names.add("a");
        return WithVectorAsList.ONE.names.size();
    }

    /** Java gives 1. */
    static int addsToStaticVectorAsList() {
        WithVectorAsList.ALL.add("a");
        return WithVectorAsList.ALL.size();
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

    /** Is used by reflection only; each program has a field of its own. */
    enum Reflected {
        ONE("a", 5);

        static int count;
        static final List<String> ALL = new ArrayList<>();

        int written;
        final List<String> names = new ArrayList<>();
        final String label;
        final Integer number;
        final String replaced;

        Reflected(String label, Integer number) {
            this.label = label;
            this.number = number;
            this.replaced = label;
        }
    }

    private static Object read(Class<?> type, String name, Object object) {
        try {
            return type.getDeclaredField(name).get(object);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Java gives 0. */
    static Object readsStaticByReflection() {
        return read(Reflected.class, "count", null);
    }

    /** Java gives an empty list. */
    static Object readsStaticListByReflection() {
        return read(Reflected.class, "ALL", null);
    }

    /** Java gives an empty list. */
    static Object readsListByReflection() {
        return read(Reflected.class, "names", Reflected.ONE);
    }

    /** Java gives "a 5". */
    static String readsValuesByReflection() {
        return read(Reflected.class, "label", Reflected.ONE)
                + " "
                + read(Reflected.class, "number", Reflected.ONE);
    }

    /** Java lets the program write the final field, since it is not static, and gives "b". */
    static Object writesFinalByReflection() {
        try {
            Field field = Reflected.class.getDeclaredField("replaced");
            field.setAccessible(true);
            field.set(Reflected.ONE, "b");
            return field.get(Reflected.ONE);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Only writes. Java gives 7. */
    static int setsIntByReflection() {
        try {
            Reflected.class.getDeclaredField("written").setInt(Reflected.ONE, 7);
            return 7;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The class of the constant declares the field. */
    enum ReflectedBody {
        ONE {
            int own;
        }
    }

    /** Java gives 0. */
    static Object readsFieldOfBodyByReflection() {
        return read(ReflectedBody.ONE.getClass(), "own", ReflectedBody.ONE);
    }

    /** Java gives 0. */
    static Object readsLibraryModeByReflection() {
        return read(LibraryMode.class, "uses", LibraryMode.ONE);
    }

    /** Java gives "ONE SECONDS". */
    static String readsConstantsOfOthersByReflection() {
        return read(LibraryMode.class, "ONE", null) + " " + read(TimeUnit.class, "SECONDS", null);
    }

    /** Nothing in it can change. */
    enum Harmless {
        ONE,
        TWO;

        final int number = ordinal() + 1;
    }

    /** As {@link Harmless}, with a text. */
    enum HarmlessWithText {
        ONE,
        TWO;

        final int number = ordinal() + 1;
        final String text = name() + "!";
    }

    /** Reads every field, and gives those that no compiler adds with their values, sorted. */
    private static String fieldsOf(Enum<?> constant) {
        TreeSet<String> found = new TreeSet<>();
        try {
            for (Field field : constant.getDeclaringClass().getDeclaredFields()) {
                field.setAccessible(true);
                Object value = field.get(constant);
                if (!field.isSynthetic()) {
                    found.add(field.getName() + "=" + value);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return found.toString();
    }

    /** Java gives "[ONE=ONE, TWO=TWO, number=2]". */
    static String readsAllFieldsOfHarmless() {
        return fieldsOf(Harmless.TWO);
    }

    /** Java gives "[ONE=ONE, TWO=TWO, number=2, text=TWO!]". */
    static String readsAllFieldsOfHarmlessWithText() {
        return fieldsOf(HarmlessWithText.TWO);
    }

    /** Is changed by reflection outside a check; the program of the check uses its name only. */
    enum ReflectedOutside {
        ONE;

        int n;
    }

    /** Java gives 6. */
    static int writesReflectedOutside() {
        try {
            Field field = ReflectedOutside.class.getDeclaredField("n");
            field.set(ReflectedOutside.ONE, 5);
            field.setInt(ReflectedOutside.ONE, field.getInt(ReflectedOutside.ONE) + 1);
            return (Integer) field.get(ReflectedOutside.ONE);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static String usesNameOfReflectedOutside() {
        return ReflectedOutside.ONE.name();
    }
}
