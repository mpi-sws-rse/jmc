package org.mpi_sws.jmc.test.jmt;

import java.util.concurrent.locks.ReentrantLock;

/** The programs of {@link JmtMainFailureTest} (instrumented). */
public class JmtMainFailureProgram {

    private static void raise(Throwable failure) {
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        throw (RuntimeException) failure;
    }

    /** Main throws {@code failure}, an error or an unchecked exception. */
    public void mainThrows(Throwable failure) {
        raise(failure);
    }

    /**
     * A thread locks a lock and ends without releasing it. Main joins it and waits for the lock
     * without end; its {@code finally} block throws {@code failure}, an error or an unchecked
     * exception. No execution reaches that block.
     */
    public void mainBlocksAndThrowsWhenStopped(Throwable failure) {
        ReentrantLock lock = new ReentrantLock();
        JmtLitmus.run(lock::lock);
        try {
            lock.lock();
        } finally {
            raise(failure);
        }
    }
}
