package org.mpi_sws.jmc.test.outsidemain;

import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Stands for a library that JMC does not see: its locks are those of the JDK. */
@JmcIgnoreInstrumentation
final class PlainLocks {

    private final ReentrantLock[] locks = {new ReentrantLock(), new ReentrantLock()};
    private final Object monitor = new Object();

    void lock(int number) {
        locks[number].lock();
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

    static void compute() {
        while (!Thread.interrupted()) {
            Thread.onSpinWait();
        }
    }

    void waitForNobody() {
        synchronized (monitor) {
            while (true) {
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }
}
