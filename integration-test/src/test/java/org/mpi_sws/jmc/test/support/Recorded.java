package org.mpi_sws.jmc.test.support;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Thread-safe collections of the JDK for programs under check.
 *
 * <p>JMC does not model them, so a program under check cannot create them itself. This class is not
 * instrumented. An operation on these collections is no event: the check does not explore the orders
 * of two operations, also where the program goes on to use what it finds in the collection.
 */
@JmcIgnoreInstrumentation
public final class Recorded {

    private Recorded() {}

    /** An empty queue. */
    public static <E> Queue<E> queue() {
        return new ConcurrentLinkedQueue<>();
    }

    /** A future of the JDK that has a value. */
    public static <V> Future<V> future(V value) {
        return CompletableFuture.completedFuture(value);
    }

    /** A thread pool of the JDK. */
    public static ExecutorService pool() {
        return Executors.newSingleThreadExecutor();
    }

    /** An empty map. */
    public static <K, V> Map<K, V> map() {
        return new ConcurrentHashMap<>();
    }
}
