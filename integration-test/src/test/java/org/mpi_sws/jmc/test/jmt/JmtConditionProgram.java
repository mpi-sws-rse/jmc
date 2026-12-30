package org.mpi_sws.jmc.test.jmt;

import java.util.List;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** The program of {@link JmtConditionTest}: threads that wait at one condition, and one signal. */
public class JmtConditionProgram {

    /**
     * Runs the program once.
     *
     * @param waiters the number of waiting threads
     * @param all whether the signal is for all
     * @param logs receives the order of the blocks of the lock: {@code w} and the number of the
     *     thread for the block that ends with a wait, {@code r} for the block after it, {@code s} for
     *     the block of the signal
     */
    public static void run(int waiters, boolean all, List<StringBuffer> logs) {
        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        StringBuffer log = new StringBuffer();
        logs.add(log);
        Runnable[] bodies = new Runnable[waiters + 1];
        for (int i = 1; i <= waiters; i++) {
            int id = i;
            bodies[i - 1] =
                    () -> {
                        lock.lock();
                        log.append("w").append(id).append(" ");
                        try {
                            condition.await();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                        log.append("r").append(id).append(" ");
                        lock.unlock();
                    };
        }
        bodies[waiters] =
                () -> {
                    lock.lock();
                    log.append("s ");
                    if (all) {
                        condition.signalAll();
                    } else {
                        condition.signal();
                    }
                    lock.unlock();
                };
        JmtLitmus.run(bodies);
    }
}
