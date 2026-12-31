package org.mpi_sws.jmcagentfixtures.heirs;

/** Has a finalizer, so the JVM initializes it, once. No class above it has static state. */
public class FinalizerBase {
    /** Set to six by the initializer. */
    public static int six = 6;

    /** Does nothing; a class with a finalizer keeps the initializer of the JVM. */
    @Override
    protected void finalize() {}
}
