package org.mpi_sws.jmc.test.outsidemain;

import java.util.concurrent.atomic.AtomicInteger;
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

    /** The clean-ups that have begun and ended, and whether main of a later check began between the two. */
    private static final AtomicInteger BEGUN = new AtomicInteger();

    private static final AtomicInteger ENDED = new AtomicInteger();
    private static volatile String seenByMain = "main has not run";

    static void forgetCleanUps() {
        BEGUN.set(0);
        ENDED.set(0);
        seenByMain = "main has not run";
    }

    static void cleanUpBegins() {
        BEGUN.incrementAndGet();
    }

    static void cleanUpEnds() {
        ENDED.incrementAndGet();
    }

    static void mainBegins() {
        int begun = BEGUN.get();
        seenByMain = begun == 0 ? "no clean-up" : ENDED.get() == begun ? "ended" : "not ended";
    }

    static String seenByMain() {
        return seenByMain;
    }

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

    /**
     * As {@code lock(0)}. With {@code jmcManagedStatics} the agent puts a call of JMC at the start of a static method, so
     * also at that of a lambda, and a thread of an execution that is over ends there. A reference to this method has none.
     */
    void lockFirst() {
        lock(0);
    }

    /** As {@code lock(1)}; see {@link #lockFirst}. */
    void lockSecond() {
        lock(1);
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
