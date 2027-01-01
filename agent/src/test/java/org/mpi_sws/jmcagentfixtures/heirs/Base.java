package org.mpi_sws.jmcagentfixtures.heirs;

/** Has static state: its initializer writes one into {@link Written}. */
public class Base {
    static {
        Written.set(1);
    }
}
