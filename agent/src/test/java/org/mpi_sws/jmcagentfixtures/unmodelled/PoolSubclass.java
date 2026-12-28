package org.mpi_sws.jmcagentfixtures.unmodelled;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A direct subclass of {@link ThreadPoolExecutor}, whose constructors JMC does not model. */
public class PoolSubclass extends ThreadPoolExecutor {

    /** Creates a one-thread pool. */
    public PoolSubclass() {
        super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
    }
}
