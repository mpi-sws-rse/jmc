package org.mpi_sws.jmc.test.statics;

/**
 * Programs for {@link EnumInitialiserTest}, with enums whose initialiser uses other classes, or
 * nothing.
 *
 * <p>The JVM initialises an enum once, also if several checks use it. So there is an enum for each
 * strategy, and each is used by one check only: an enum whose initialiser has failed cannot be used
 * again in the JVM. This class has no static field.
 */
final class EnumInitialiserPrograms {

    private EnumInitialiserPrograms() {}

    /** An object with a field that two tasks use. */
    static final class Cell {
        int value;
    }

    /** Waits for the end of a thread. */
    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Has a thread and main add one to a new object: several executions up to equivalence.
     *
     * @return 2, or 1 if both have read 0
     */
    private static int race() {
        Cell cell = new Cell();
        Runnable add = () -> cell.value = cell.value + 1;
        Thread thread = new Thread(add);
        thread.start();
        add.run();
        join(thread);
        return cell.value;
    }

    /** Has a static field that the enums below write. */
    static final class Target {
        static int x = 1;

        private Target() {}
    }

    /** Written by the constructor of a constant. Used under {@code random} only. */
    enum ConstructorWritesRandom {
        ONE;

        ConstructorWritesRandom() {
            Target.x = 5;
        }
    }

    /** Written by the static initialiser. Used under {@code pct} only. */
    enum InitialiserWritesPct {
        ONE;

        static {
            Target.x = 5;
        }
    }

    /** Written by the constructor of a constant. Used under {@code trust} only. */
    enum ConstructorWritesTrust {
        ONE;

        ConstructorWritesTrust() {
            Target.x = 5;
        }
    }

    /**
     * Uses the enum of the strategy, and then reads the field that its initialiser has written.
     * The JVM gives 5.
     */
    static int readsWhatTheEnumWrote(String strategy) {
        Enum<?> constant;
        switch (strategy) {
            case "random":
                constant = ConstructorWritesRandom.ONE;
                break;
            case "pct":
                constant = InitialiserWritesPct.ONE;
                break;
            default:
                constant = ConstructorWritesTrust.ONE;
                break;
        }
        int found = Target.x + constant.ordinal();
        race();
        return found;
    }

    /** Its initialiser reads and writes its field many times. */
    static final class LongInitialiser {
        static int x = 0;

        static {
            for (int i = 0; i < 20; i++) {
                x = x + 1;
            }
        }

        private LongInitialiser() {}

        static void use() {}
    }

    /** Its static method reads and writes its field many times. */
    static final class LongMethod {
        static int x = 0;

        private LongMethod() {}

        static void run() {
            for (int i = 0; i < 20; i++) {
                x = x + 1;
            }
        }
    }

    /** Has no static state. Its method reads and writes a field of a new object many times. */
    static final class LongWork {
        private LongWork() {}

        /** Returns 20. */
        static int run() {
            Cell cell = new Cell();
            for (int i = 0; i < 20; i++) {
                cell.value = cell.value + 1;
            }
            return cell.value;
        }
    }

    /** Makes the first use of a class with a static initialiser. Used under {@code random} only. */
    enum InitialisesClassRandom {
        ONE;

        InitialisesClassRandom() {
            LongInitialiser.use();
        }
    }

    /** Makes the first use of a class with a static initialiser. Used under {@code pct} only. */
    enum InitialisesClassPct {
        ONE;

        InitialisesClassPct() {
            LongInitialiser.use();
        }
    }

    /** Makes the first use of a class with a static initialiser. Used under {@code trust} only. */
    enum InitialisesClassTrust {
        ONE;

        InitialisesClassTrust() {
            LongInitialiser.use();
        }
    }

    /** Calls a method of a class with static state. Used under {@code random} only. */
    enum CallsMethodRandom {
        ONE;

        CallsMethodRandom() {
            LongMethod.run();
        }
    }

    /** Calls a method of a class with static state. Used under {@code pct} only. */
    enum CallsMethodPct {
        ONE;

        CallsMethodPct() {
            LongMethod.run();
        }
    }

    /** Calls a method of a class with static state. Used under {@code trust} only. */
    enum CallsMethodTrust {
        ONE;

        CallsMethodTrust() {
            LongMethod.run();
        }
    }

    /** Calls a method of a class without static state. Used under {@code random} only. */
    enum WorksRandom {
        ONE;

        WorksRandom() {
            LongWork.run();
        }
    }

    /** Calls a method of a class without static state. Used under {@code pct} only. */
    enum WorksPct {
        ONE;

        WorksPct() {
            LongWork.run();
        }
    }

    /** Calls a method of a class without static state. Used under {@code trust} only. */
    enum WorksTrust {
        ONE;

        WorksTrust() {
            LongWork.run();
        }
    }

    /** Keeps the result of {@link LongWork#run}. Used under {@code random} only. */
    enum WorksInMainRandom {
        ONE;

        final int seen;

        WorksInMainRandom() {
            seen = LongWork.run();
        }
    }

    /** Keeps the result of {@link LongWork#run}. Used under {@code pct} only. */
    enum WorksInMainPct {
        ONE;

        final int seen;

        WorksInMainPct() {
            seen = LongWork.run();
        }
    }

    /** Keeps the result of {@link LongWork#run}. Used under {@code trust} only. */
    enum WorksInMainTrust {
        ONE;

        final int seen;

        WorksInMainTrust() {
            seen = LongWork.run();
        }
    }

    /** Its initialiser uses nothing of the program. Used under {@code random} only. */
    enum QuietRandom {
        ONE
    }

    /** Its initialiser uses nothing of the program. Used under {@code pct} only. */
    enum QuietPct {
        ONE
    }

    /** Its initialiser uses nothing of the program. Used under {@code trust} only. */
    enum QuietTrust {
        ONE
    }

    /** Its initialiser uses nothing of the program. Used under {@code random} only. */
    enum QuietInMainRandom {
        ONE
    }

    /** Its initialiser uses nothing of the program. Used under {@code pct} only. */
    enum QuietInMainPct {
        ONE
    }

    /** Its initialiser uses nothing of the program. Used under {@code trust} only. */
    enum QuietInMainTrust {
        ONE
    }

    /** As {@link WorksInMainTrust}, for another check under {@code trust}. */
    enum WorksInMainExplored {
        ONE;

        final int seen;

        WorksInMainExplored() {
            seen = LongWork.run();
        }
    }

    /** Two threads use an enum whose constructor makes the first use of a class. */
    static int enumThatInitialisesAClass(String strategy) {
        switch (strategy) {
            case "random":
                return inTwoThreads(() -> InitialisesClassRandom.ONE.ordinal());
            case "pct":
                return inTwoThreads(() -> InitialisesClassPct.ONE.ordinal());
            default:
                return inTwoThreads(() -> InitialisesClassTrust.ONE.ordinal());
        }
    }

    /** As above; the constructor calls a method of a class that main has used before. */
    static int enumThatCallsAMethod(String strategy) {
        if (LongMethod.x != 0) {
            throw new AssertionError("class not initialised");
        }
        switch (strategy) {
            case "random":
                return inTwoThreads(() -> CallsMethodRandom.ONE.ordinal());
            case "pct":
                return inTwoThreads(() -> CallsMethodPct.ONE.ordinal());
            default:
                return inTwoThreads(() -> CallsMethodTrust.ONE.ordinal());
        }
    }

    /** As above; the constructor calls a method of a class without static state. */
    static int enumThatWorks(String strategy) {
        switch (strategy) {
            case "random":
                return inTwoThreads(() -> WorksRandom.ONE.ordinal());
            case "pct":
                return inTwoThreads(() -> WorksPct.ONE.ordinal());
            default:
                return inTwoThreads(() -> WorksTrust.ONE.ordinal());
        }
    }

    /** Two threads use an enum whose initialiser uses nothing of the program. */
    static int quietEnum(String strategy) {
        switch (strategy) {
            case "random":
                return inTwoThreads(() -> QuietRandom.ONE.ordinal());
            case "pct":
                return inTwoThreads(() -> QuietPct.ONE.ordinal());
            default:
                return inTwoThreads(() -> QuietTrust.ONE.ordinal());
        }
    }

    /** Main uses the enum before there is a thread. The JVM gives 20. */
    static int enumThatWorksInMain(String strategy) {
        switch (strategy) {
            case "random":
                return thenRace(WorksInMainRandom.ONE.seen);
            case "pct":
                return thenRace(WorksInMainPct.ONE.seen);
            default:
                return thenRace(WorksInMainTrust.ONE.seen);
        }
    }

    /** As above, for the enum that uses nothing of the program. The JVM gives 0. */
    static int quietEnumInMain(String strategy) {
        switch (strategy) {
            case "random":
                return thenRace(QuietInMainRandom.ONE.ordinal());
            case "pct":
                return thenRace(QuietInMainPct.ONE.ordinal());
            default:
                return thenRace(QuietInMainTrust.ONE.ordinal());
        }
    }

    /** Its constructor does not end within a small bound. Used under {@code random} only. */
    enum HaltedRandom {
        ONE;

        HaltedRandom() {
            LongWork.run();
        }
    }

    /** Its constructor does not end within a small bound. Used under {@code pct} only. */
    enum HaltedPct {
        ONE;

        HaltedPct() {
            LongWork.run();
        }
    }

    /** Main uses an enum whose constructor reports more than ten events. */
    static int longEnumInMain(String strategy) {
        return strategy.equals("random")
                ? HaltedRandom.ONE.ordinal()
                : HaltedPct.ONE.ordinal();
    }

    /** Uses a class with static state, without any enum. Every execution finds 1. */
    static int usesTarget() {
        int found = Target.x;
        Target.x = 7;
        return thenRace(found);
    }

    /** Calls a method of a class without static state. Used under {@code random} only. */
    enum WorksLaterRandom {
        ONE;

        WorksLaterRandom() {
            LongWork.run();
        }
    }

    /** Calls a method of a class without static state. Used under {@code pct} only. */
    enum WorksLaterPct {
        ONE;

        WorksLaterPct() {
            LongWork.run();
        }
    }

    /** Two threads do the long work, or use an enum whose constructor does it. */
    static int worksInTwoThreads(String strategy, boolean inEnum) {
        if (!inEnum) {
            return inTwoThreads(() -> LongWork.run());
        }
        return strategy.equals("random")
                ? inTwoThreads(() -> WorksLaterRandom.ONE.ordinal())
                : inTwoThreads(() -> WorksLaterPct.ONE.ordinal());
    }

    /** Returns the value after two tasks have raced. */
    private static int thenRace(int value) {
        race();
        return value;
    }

    /** Main does the work of an enum's constructor by using the enum, and then races. */
    static int worksInEnumAndRaces() {
        int seen = WorksInMainExplored.ONE.seen;
        return seen + race();
    }

    /** Main does the same work itself, and then races. */
    static int worksAndRaces() {
        int seen = LongWork.run();
        return seen + race();
    }

    /** Has a static field without an initial value, so it has no initialiser. */
    static final class OutsideTarget {
        static int x;

        private OutsideTarget() {}
    }

    /** Writes a static field of another class. Used outside a check only. */
    enum WritesOutside {
        ONE;

        WritesOutside() {
            OutsideTarget.x = 6;
        }
    }

    /** Has a static initialiser. No check uses it. */
    static final class OutsideInitialiser {
        static final Object OBJECT;

        static {
            OBJECT = new Object();
        }

        private OutsideInitialiser() {}
    }

    /** Reads the field of {@link OutsideInitialiser}. Used outside a check only. */
    enum InitialisesOutside {
        ONE;

        final Object seen;

        InitialisesOutside() {
            seen = OutsideInitialiser.OBJECT;
        }
    }

    /** Uses the enum, and so a class with an initialiser that no check has used. */
    static Object initialisesOutside() {
        return InitialisesOutside.ONE.seen;
    }

    /** Runs a body in two threads and returns how many of them came to its end. */
    private static int inTwoThreads(Runnable body) {
        Cell first = new Cell();
        Cell second = new Cell();
        Thread one =
                new Thread(
                        () -> {
                            body.run();
                            first.value = 1;
                        });
        Thread two =
                new Thread(
                        () -> {
                            body.run();
                            second.value = 1;
                        });
        one.start();
        two.start();
        join(one);
        join(two);
        return first.value + second.value;
    }
}
