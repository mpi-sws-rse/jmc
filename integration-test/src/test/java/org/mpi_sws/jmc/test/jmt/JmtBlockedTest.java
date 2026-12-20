package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Tests of the strategy {@code jmt-blocked} on programs with runs in which tasks wait without
 * end for a monitor or at a join: the number of valid executions, where such a run gives an
 * execution like every other run. A waiting task has no event for the lock or the join it
 * waits at, and a monitor that is never unlocked is the last one locked. The expected numbers
 * are derived by hand. The strategy {@code jmt} reports the first of these executions as a
 * deadlock instead of counting it.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtBlockedTest {

    /** One plain location. */
    static class Plain {
        int x;
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * The first thread reads {@code x}; if it reads 0, it starts and joins the second thread
     * inside a block that the second thread needs, and both wait without end. If it reads 1,
     * which the third thread writes in a data race, all threads finish. In every execution in
     * which the read happens before no write, it reads 0; so the execution with 1 is valid
     * only because the execution with the waiting threads is one.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void validOnlyWithWaitingStage() {
        Plain m = new Plain();
        ReentrantLock lock = new ReentrantLock();
        Thread second =
                new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        });
        JmtLitmus.run(
                () -> {
                    if (m.x == 0) {
                        lock.lock();
                        second.start();
                        join(second);
                        lock.unlock();
                    }
                },
                () -> m.x = 1);
    }

    /**
     * Two threads lock two monitors in opposite orders: one thread runs before the other (two
     * executions), or each waits for the monitor of the other, with two orders of the two
     * locks.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void twoMonitorsInOppositeOrders() {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        JmtLitmus.run(
                () -> {
                    a.lock();
                    b.lock();
                    b.unlock();
                    a.unlock();
                },
                () -> {
                    b.lock();
                    a.lock();
                    a.unlock();
                    b.unlock();
                });
    }

    /** A thread is joined inside a block that it needs: one execution, in which both wait. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void joinInsideTheBlockTheJoinedThreadNeeds() {
        Plain m = new Plain();
        ReentrantLock lock = new ReentrantLock();
        Thread other =
                new Thread(
                        () -> {
                            lock.lock();
                            m.x = 1;
                            lock.unlock();
                        });
        lock.lock();
        other.start();
        join(other);
        lock.unlock();
    }

    /** As before with an attempt in the joined thread: it fails, and all threads finish. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void attemptNeverWaits() {
        ReentrantLock lock = new ReentrantLock();
        Thread other =
                new Thread(
                        () -> {
                            if (lock.tryLock()) {
                                lock.unlock();
                            }
                        });
        lock.lock();
        other.start();
        join(other);
        lock.unlock();
    }

    /**
     * An attempt beside a block that is never left: the attempt locks before the block, or it
     * fails inside the block.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void attemptBesideBlockWithoutUnlock() {
        ReentrantLock lock = new ReentrantLock();
        Thread second =
                new Thread(
                        () -> {
                            lock.lock();
                            lock.unlock();
                        });
        JmtLitmus.run(
                () -> {
                    lock.lock();
                    second.start();
                    join(second);
                    lock.unlock();
                },
                () -> {
                    if (lock.tryLock()) {
                        lock.unlock();
                    }
                });
    }
}
