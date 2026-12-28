package org.mpi_sws.jmcagentfixtures.statics.pool;

import java.util.concurrent.ThreadPoolExecutor;

/** A static field of type {@code ThreadPoolExecutor}, written by the initializer and read by a method. */
public class RetypedPool {
    /** A thread pool. */
    public static final ThreadPoolExecutor P = null;

    /**
     * Reads P.
     *
     * @return P
     */
    public static Object readP() {
        return P;
    }

    /** The same field in an interface. */
    public interface Iface {
        /** A thread pool. */
        ThreadPoolExecutor P = null;

        /**
         * Reads P.
         *
         * @return P
         */
        static Object readP() {
            return P;
        }
    }
}
