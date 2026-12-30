package org.mpi_sws.jmc.test.jmt;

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
    static final class HolderBeforeAFailure {
        static final Object VALUE = make();

        static void use() {}
    }

    /** The constructor of the replacement of the counter has an event. */
    enum Counters {
        ONE;

        final AtomicInteger count = new AtomicInteger();

        static void use() {}
    }

    /** No events in the initializer. */
    enum Plain {
        ONE;

        static void use() {}
    }

    /** Runs again in every execution. */
    static final class Instrumented {
        static Object value = make();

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
            case "enum" -> Counters.use();
            case "enum without events" -> Plain.use();
            case "instrumented" -> Instrumented.use();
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

    static void failsAfterIt() {
        HolderBeforeAFailure.use();
        throw new AssertionError("of the program");
    }
}
