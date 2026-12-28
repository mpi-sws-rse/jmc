package org.mpi_sws.jmcagentfixtures.statics;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** An interface whose fields have types the instrumentation replaces, read by its own methods. */
public interface RetypedIface {
    /** An atomic. */
    AtomicInteger X = null;

    /** A lock. */
    ReentrantLock L = null;

    /** A thread. */
    Thread T = null;

    /** Read in the initializer. */
    Object Y = X;

    /** A static field of another class, read in the initializer. */
    Object Z = RetypedFinalsClass.X;

    /** A future. */
    CompletableFuture<Object> F = null;

    /** A scheduled pool. */
    ScheduledThreadPoolExecutor S = null;

    /** An array of threads. */
    Thread[] TA = null;

    /** Another atomic. */
    AtomicLong AL = null;

    /**
     * Reads the other retyped fields.
     *
     * @return their values
     */
    static Object[] readOthers() {
        return new Object[] {F, S, TA, AL};
    }

    /**
     * Reads X.
     *
     * @return X
     */
    static Object readX() {
        return X;
    }

    /**
     * Reads L.
     *
     * @return L
     */
    default Object readL() {
        return L;
    }

    /**
     * Reads T.
     *
     * @return T
     */
    static Object readT() {
        return T;
    }

    /** A plain interface field, read by a static method. */
    interface Plain {
        /** Not a constant. */
        Object O = new Object();

        /**
         * Reads O.
         *
         * @return O
         */
        static Object readO() {
            return O;
        }
    }
}
