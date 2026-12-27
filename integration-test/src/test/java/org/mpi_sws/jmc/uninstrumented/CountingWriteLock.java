package org.mpi_sws.jmc.uninstrumented;

import java.util.concurrent.locks.ReentrantReadWriteLock;

/** A write lock of a library that overrides {@code lock}. */
public class CountingWriteLock extends ReentrantReadWriteLock.WriteLock {

    private int locked;

    public CountingWriteLock() {
        super(new ReentrantReadWriteLock());
    }

    @Override
    public void lock() {
        super.lock();
        locked++;
    }
}
