package org.mpi_sws.jmc.test.statics;

/**
 * Programs for {@link FirstUseTest} in which two threads are the first to use a class.
 *
 * <p>This class has no static field and no anonymous class. The compiler makes one class for its
 * switch over an enum.
 */
final class LateUsePrograms {

    private LateUsePrograms() {}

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

    /** Has a static field without an initial value, so it has no initialiser. */
    static final class Shared {
        static int count;

        private Shared() {}
    }

    /** Two threads add one to the static field, in two steps each. Returns the field. */
    static int twoThreadsCount() {
        Runnable add = () -> Shared.count = Shared.count + 1;
        inTwoThreads(add, add);
        return Shared.count;
    }

    /** Has a static field that the initialiser below sets, and that main uses first. */
    static final class Other {
        static int flag;

        private Other() {}
    }

    /** Has an initialiser. */
    static class InheritedBase {
        static {
            Other.flag = 1;
        }
    }

    /** Has a static field without an initial value, and inherits the initialiser. */
    static final class InheritedSub extends InheritedBase {
        static int c;
    }

    /**
     * Two threads write a static field of the subclass, each as its first use. The JVM has run
     * the initialiser of the superclass after either write.
     *
     * @return what the second thread then finds the initialiser to have set: 1 in Java
     */
    static int twoThreadsUseSubclass() {
        Other.flag = 0;
        Cell found = new Cell();
        inTwoThreads(
                () -> InheritedSub.c = 1,
                () -> {
                    InheritedSub.c = 2;
                    found.value = Other.flag;
                });
        return found.value;
    }

    /** What the switch below distinguishes. */
    enum Kind {
        FIRST,
        SECOND
    }

    private static int code(Kind kind) {
        switch (kind) {
            case FIRST:
                return 1;
            case SECOND:
                return 2;
            default:
                return 0;
        }
    }

    /** An object with a field. */
    static final class Cell {
        int value;
    }

    /** Two threads switch over a constant that main has read. The JVM gives 4. */
    static int twoThreadsSwitch() {
        Kind kind = Kind.SECOND;
        Cell first = new Cell();
        Cell second = new Cell();
        inTwoThreads(() -> first.value = code(kind), () -> second.value = code(kind));
        return first.value + second.value;
    }
}
