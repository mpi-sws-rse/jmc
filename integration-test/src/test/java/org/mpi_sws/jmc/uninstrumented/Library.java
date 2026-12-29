package org.mpi_sws.jmc.uninstrumented;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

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

    /** Calls a factory as the JDK's pools do. */
    public static Object newThread(ThreadFactory factory, Runnable r) {
        return factory.newThread(r);
    }

    /** Makes threads of the JDK's own class. */
    public static ThreadFactory plainFactory() {
        return r -> new Thread(r, "plain");
    }

    public static String of(TakesThread f, Object thread) {
        return f.of((Thread) thread);
    }

    /** Calls a lambda whose method takes an Object. */
    @SuppressWarnings("unchecked")
    public static void accept(Consumer<?> consumer, Object value) {
        ((Consumer<Object>) consumer).accept(value);
    }

    /** Passes an object of the JDK's own class. */
    public static int passAtomic(TakesAtomic f) {
        return f.of(new AtomicInteger(1));
    }

    /** Calls a handler as the JVM does. */
    public static void handle(Thread.UncaughtExceptionHandler handler, Object thread) {
        handler.uncaughtException((Thread) thread, new Error());
    }

    /** A class to extend; {@code start} calls the method that a subclass can override. */
    public abstract static class Worker {
        protected Thread create(Runnable r, long unused, Thread parent) {
            return new Thread(r, "library");
        }

        public final Object start(Runnable r, Object parent) {
            return create(r, 1L, (Thread) parent);
        }

        public static String nameOf(Thread t) {
            return t.getName();
        }

        public static int count(Thread... threads) {
            return threads.length;
        }

        public static int valueOf(AtomicInteger i) {
            return i.get();
        }
    }

    /** An array of the JDK's own class, with a null. */
    public static Object plainThreads() {
        return new Thread[1];
    }

    /** Stores with the instruction of the JVM. */
    public static void store(Object[] array, Object value) {
        array[0] = value;
    }

    /** Objects of other classes of the JDK. */
    public static List<Object> plainOthers() {
        return List.of(new ReentrantLock(), new AtomicInteger(), new ConcurrentHashMap<>());
    }

    /** A thread of the JDK's own class. */
    public static Object plainThread() {
        return new Thread(() -> {}, "plain");
    }
}
