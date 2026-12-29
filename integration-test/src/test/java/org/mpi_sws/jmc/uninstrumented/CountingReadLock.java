package org.mpi_sws.jmc.uninstrumented;

import java.util.concurrent.locks.ReentrantReadWriteLock;

/** A read lock of a library that overrides {@code lock}. */
public class CountingReadLock extends ReentrantReadWriteLock.ReadLock {

    private int locked;

    public CountingReadLock() {
        super(new ReentrantReadWriteLock());
    }

    @Override
    public void lock() {
        super.lock();
        locked++;
    }
}
