package org.mpi_sws.jmc.test.trust;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * Threads that enter one critical section: trust explores each order once. A read of a field that
 * nobody has written does not change this; it reads the same initial event as the lock of a monitor.
 */
public class MonitorOrderTest {

    /** The fields of the program, initially 0. */
    private static final class Cell {
        int unrelated;
        int inside;
    }

    private static void enter(int threads, boolean read) throws Exception {
        Cell c = new Cell();
        Object monitor = new Object();
        if (read) {
            int ignored = c.unrelated;
        }
        Thread[] others = new Thread[threads - 1];
        for (int i = 0; i < others.length; i++) {
            others[i] =
                    new Thread(
                            () -> {
                                synchronized (monitor) {
                                    c.inside++;
                                }
                            });
            others[i].start();
        }
        synchronized (monitor) {
            c.inside++;
        }
        for (Thread other : others) {
            other.join();
        }
    }

    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(2)
    public void monitorOnly() throws Exception {
        enter(2, false);
    }

    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(2)
    public void monitorAfterAnUnrelatedRead() throws Exception {
        enter(2, true);
    }

    @JmcCheck
    @JmcCheckConfiguration(
            numIterations = 1000,
            strategy = "trust",
            schedulingPolicy = SchedulingPolicy.FIFO)
    @JmcExpectExecutions(6)
    public void threeThreadsAfterAnUnrelatedRead() throws Exception {
        enter(3, true);
    }
}
