package org.mpi_sws.jmcagentfixtures.statics;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** The same field types as {@link RetypedIface}, as static finals of a class, read by its own methods. */
public class RetypedFinalsClass {
    /** An atomic. */
    public static final AtomicInteger X = null;

    /** A lock. */
    public static final ReentrantLock L = null;

    /** A thread. */
    public static final Thread T = null;

    /** A future. */
    public static final CompletableFuture<Object> F = null;

    /** A scheduled pool. */
    public static final ScheduledThreadPoolExecutor S = null;

    /** An array of threads. */
    public static final Thread[] TA = null;

    /** Another atomic. */
    public static final AtomicLong AL = null;

    /**
     * Reads the other retyped fields.
     *
     * @return their values
     */
    public static Object[] readOthers() {
        return new Object[] {F, S, TA, AL};
    }

    /**
     * Reads X.
     *
     * @return X
     */
    public static Object readX() {
        return X;
    }

    /**
     * Reads L.
     *
     * @return L
     */
    public static Object readL() {
        return L;
    }

    /**
     * Reads T.
     *
     * @return T
     */
    public static Object readT() {
        return T;
    }
}
