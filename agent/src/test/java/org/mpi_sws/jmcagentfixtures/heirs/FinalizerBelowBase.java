package org.mpi_sws.jmcagentfixtures.heirs;

/** Has a finalizer, so the JVM initializes it, but the class above it is managed. */
public class FinalizerBelowBase extends Base {
    /** Set to six by the initializer. */
    public static int six = 6;

    /** Does nothing; a class with a finalizer keeps the initializer of the JVM. */
    @Override
    protected void finalize() {}
}
