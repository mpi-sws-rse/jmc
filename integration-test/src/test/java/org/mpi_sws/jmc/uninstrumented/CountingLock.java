package org.mpi_sws.jmc.uninstrumented;

import java.util.concurrent.locks.ReentrantLock;

/** A lock of a library that overrides {@code lock}. */
public class CountingLock extends ReentrantLock {

    private int locked;

    @Override
    public void lock() {
        super.lock();
        locked++;
    }
}
