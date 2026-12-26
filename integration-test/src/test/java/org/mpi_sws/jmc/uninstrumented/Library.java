package org.mpi_sws.jmc.uninstrumented;

import java.util.concurrent.atomic.AtomicInteger;

/** A library outside the packages that the agent instruments: its methods keep the JDK's types. */
public final class Library {
    private Library() {}

    public interface MakesThread {
        Thread make(Runnable r);
    }

    public interface Makes<T> {
        T make(Runnable r);
    }

    /** Has the method with two signatures; a lambda gets the one that returns an Object as a bridge. */
    public interface MakesBoth extends Makes<Thread>, MakesThread {}

    /** As above; the bridge is the one that returns a Thread. */
    public interface MakesBothReversed extends MakesThread, Makes<Thread> {}

    public interface TakesThread {
        String of(Thread t);
    }

    public interface TakesAtomic {
        int of(AtomicInteger i);
    }

    /** Calls the method that returns a Thread. */
    public static Object make(MakesThread m, Runnable r) {
        return m.make(r);
    }

    /** Calls the method that returns an Object. */
    public static Object makeAny(Makes<?> m, Runnable r) {
        return m.make(r);
    }

    public static String of(TakesThread f, Object thread) {
        return f.of((Thread) thread);
    }

    /** Calls a handler as the JVM does. */
    public static void handle(Thread.UncaughtExceptionHandler handler, Object thread) {
        handler.uncaughtException((Thread) thread, new Error());
    }

    /** A thread of the JDK's own class. */
    public static Object plainThread() {
        return new Thread(() -> {}, "plain");
    }
}
