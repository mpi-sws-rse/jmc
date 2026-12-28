package org.mpi_sws.jmc.test.jmt;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.util.JmcRandom;

/**
 * The programs of {@link JmtRefusalTest} (instrumented). All but the last use something
 * that is not supported under the strategy {@code jmt}.
 */
public class JmtRefusalProgram {

    private volatile int v;
    private volatile int w;
    private volatile int u;
    private int y;

    private static void joined(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The main thread asks for a random value. The program fails for one of the two values,
     * so a check that passes has not tried both.
     */
    public void randomValueInTheMainThread() {
        if (new JmcRandom().nextInt(2) == 1) {
            throw new AssertionError("the value 1");
        }
        v = 2;
    }

    /** A thread other than the main thread asks for a random value. */
    public void randomValueInAnotherThread() {
        Thread t =
                new Thread(
                        () -> {
                            if (new JmcRandom().nextInt(2) == 1) {
                                throw new AssertionError("the value 1");
                            }
                            v = 2;
                        });
        t.start();
        joined(t);
    }

    /** As {@link #randomValueInAnotherThread()}; the thread catches what the request throws. */
    public void randomValueInAnotherThreadThatCatches() {
        Thread t =
                new Thread(
                        () -> {
                            int value;
                            try {
                                value = new JmcRandom().nextInt(2);
                            } catch (Throwable e) {
                                value = 0;
                            }
                            v = value;
                        });
        t.start();
        joined(t);
    }

    /** The main thread joins a thread that is never started. */
    public void joinInTheMainThread() {
        Thread never = new Thread(() -> v = 1);
        joined(never);
        v = 2;
    }

    /** A thread other than the main thread joins a thread that is never started. */
    public void joinInAnotherThread() {
        Thread never = new Thread(() -> v = 1);
        Thread t =
                new Thread(
                        () -> {
                            joined(never);
                            v = 2;
                        });
        t.start();
        joined(t);
    }

    /** As {@link #joinInAnotherThread()}; the thread catches what the join throws and goes on. */
    public void joinInAnotherThreadThatCatches() {
        Thread never = new Thread(() -> v = 1);
        Thread t =
                new Thread(
                        () -> {
                            try {
                                never.join();
                            } catch (Exception e) {
                                v = 3;
                            }
                            v = 2;
                        });
        t.start();
        joined(t);
    }

    /** A thread other than the main thread attempts a lock with a time. */
    public void timedLockAttemptInAnotherThread() {
        ReentrantLock lock = new ReentrantLock();
        Thread t =
                new Thread(
                        () -> {
                            boolean locked;
                            try {
                                locked = lock.tryLock(1, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                            if (locked) {
                                lock.unlock();
                            }
                            v = 1;
                        });
        t.start();
        joined(t);
    }

    /**
     * A thread other than the main thread joins a thread that is never started, and unlocks a
     * lock that it does not hold in a {@code finally} block. It catches what the join throws.
     */
    public void joinThenUnlockInAnotherThread() {
        Thread never = new Thread(() -> v = 1);
        ReentrantLock lock = new ReentrantLock();
        Thread t =
                new Thread(
                        () -> {
                            try {
                                never.join();
                            } catch (Exception e) {
                                // No access here: the task has to reach the unlock.
                            } finally {
                                lock.unlock();
                            }
                        });
        t.start();
        joined(t);
    }

    /**
     * The main thread catches what the join of a thread that is never started throws, and then
     * fails an assertion, while another thread has not finished.
     */
    public void mainCatchesTheRefusalAndFails() {
        Thread never = new Thread(() -> v = 1);
        Thread t =
                new Thread(
                        () -> {
                            int a = v;
                            u = a;
                        });
        t.start();
        try {
            never.join();
        } catch (Exception e) {
            throw new AssertionError("the join failed");
        }
        joined(t);
    }

    /**
     * Nothing is refused here. The second thread fails if it reads 1 from {@code y} and 2 from
     * {@code w}. No execution has both: the first thread writes {@code y} only if it reads 0
     * from {@code v}, and then it writes 1 to {@code w}.
     */
    public void threadFailsInNoExecution() {
        Thread first =
                new Thread(
                        () -> {
                            int a = v;
                            if (a == 0) {
                                y = 1;
                            }
                            w = a + 1;
                            u = 1;
                        });
        Thread second =
                new Thread(
                        () -> {
                            int r = y;
                            v = 1;
                            int b = w;
                            if (r == 1 && b == 2) {
                                JmtRefusalTest.countFailedRun();
                                throw new AssertionError("read y = 1 and w = 2");
                            }
                        });
        first.start();
        second.start();
        joined(first);
        joined(second);
    }
}
