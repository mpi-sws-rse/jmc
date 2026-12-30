package org.mpi_sws.jmc.test.jmt;

import java.util.Objects;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Two threads read and set a field, after the use of a class whose static initializer the JVM runs once. */
public class JmtEventsThatHappenOnceProgram {

    static class Cell {
        Object field;
    }

    /** Has the write of a field. */
    static Object make() {
        Cell c = new Cell();
        c.field = "x";
        return c;
    }

    @JmcIgnoreInstrumentation
    static final class Holder {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderThatAThreadUses {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class WithBlocked {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class WellBehaved {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderBeforeAFailure {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderBeforeAFailureWithBlocked {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderBeforeAFailureWellBehaved {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderBeforeADeadlock {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderBeforeADeadlockWithBlocked {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderBeforeADeadlockWellBehaved {
        static final Object VALUE = make();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderThatStartsAThread {
        static final Object VALUE = startAThread();

        static void use() {}
    }

    @JmcIgnoreInstrumentation
    static final class HolderBeforeARefusedCall {
        static final Object VALUE = make();

        static void use() {}
    }

    /** Makes a thread, and has no event. The agent does not change the type Object, so a holder can call it. */
    static Object idle() {
        return new Thread(() -> {});
    }

    @JmcIgnoreInstrumentation
    static final class HolderOfAThread {
        static final Object VALUE = idle();

        static void use() {}
    }

    interface Config {
        Object KEY = new Object();
    }

    enum Constants {
        ONE;

        static final Object VALUE = make();

        static void use() {}
    }

    /** The code of an enum has no events of its own. */
    enum Counters {
        ONE;

        final AtomicInteger count = new AtomicInteger();

        static void use() {}
    }

    private Object lazy;

    private Object get() {
        if (lazy == null) {
            lazy = this;
        }
        return lazy;
    }

    /** Fails in some executions: a thread can read null at the second read. */
    static void two(boolean fails) {
        JmtEventsThatHappenOnceProgram h = new JmtEventsThatHappenOnceProgram();
        boolean[] some = new boolean[2];
        Thread a = new Thread(() -> some[0] = h.get() != null);
        Thread b = new Thread(() -> some[1] = h.get() != null);
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (fails && !(some[0] && some[1])) {
            throw new AssertionError("null");
        }
    }

    static void use(String name) {
        switch (name) {
            case "class" -> Holder.use();
            case "jmt-blocked" -> WithBlocked.use();
            case "jmt-well-behaved" -> WellBehaved.use();
            case "thread that is not started" -> HolderOfAThread.use();
            case "interface" -> Objects.requireNonNull(Config.KEY);
            case "enum" -> Constants.use();
            case "enum without events" -> Counters.use();
            case "in a thread" -> {
                Thread t = new Thread(HolderThatAThreadUses::use);
                t.start();
                try {
                    t.join();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            default -> throw new IllegalArgumentException(name);
        }
    }

    static void deadlocksAfterIt(String strategy) {
        switch (strategy) {
            case "jmt" -> HolderBeforeADeadlock.use();
            case "jmt-blocked" -> HolderBeforeADeadlockWithBlocked.use();
            default -> HolderBeforeADeadlockWellBehaved.use();
        }
        Object lock = new Object();
        synchronized (lock) {
            try {
                lock.wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static int written;

    /** The events of the thread come from its own stack, which has no initializer. */
    static Object startAThread() {
        Thread t = new Thread(() -> written = 1);
        t.start();
        return t;
    }

    static void startsAThreadInIt() {
        HolderThatStartsAThread.use();
        try {
            ((Thread) HolderThatStartsAThread.VALUE).join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        two(true);
    }

    static void makesARefusedCallAfterIt() {
        HolderBeforeARefusedCall.use();
        new ConcurrentSkipListMap<Integer, Integer>().put(1, 1);
    }

    static void failsAfterIt(String strategy) {
        switch (strategy) {
            case "jmt" -> HolderBeforeAFailure.use();
            case "jmt-blocked" -> HolderBeforeAFailureWithBlocked.use();
            default -> HolderBeforeAFailureWellBehaved.use();
        }
        throw new AssertionError("of the program");
    }
}
