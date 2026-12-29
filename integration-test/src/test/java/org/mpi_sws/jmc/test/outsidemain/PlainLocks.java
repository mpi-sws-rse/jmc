package org.mpi_sws.jmc.test.outsidemain;

import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Stands for a library that JMC does not see: its locks are those of the JDK. What never ends in a program ends after
 * {@link #endAll()} and an interrupt, so that a later test finds no thread of an earlier one.
 */
@JmcIgnoreInstrumentation
final class PlainLocks {

    private static volatile int round = 0;

    private final ReentrantLock[] locks = {new ReentrantLock(), new ReentrantLock()};
    private final Object monitor = new Object();
    private final int mine = round;

    static void endAll() {
        round++;
    }

    boolean goesOn() {
        return mine == round;
    }

    /** Waits as {@code lock()} does: an interrupt alone does not end it. */
    void lock(int number) {
        while (goesOn()) {
            try {
                locks[number].lockInterruptibly();
                return;
            } catch (InterruptedException e) {
                // waits on
            }
        }
    }

    void unlock(int number) {
        locks[number].unlock();
    }

    static void sleep(long millis) {
        long end = System.nanoTime() + millis * 1_000_000;
        while (System.nanoTime() < end) {
            LockSupport.parkNanos(1_000_000);
        }
    }

    void compute() {
        while (goesOn()) {
            Thread.onSpinWait();
        }
    }

    void waitForNobody() {
        synchronized (monitor) {
            while (goesOn()) {
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    // waits on
                }
            }
        }
    }
}
