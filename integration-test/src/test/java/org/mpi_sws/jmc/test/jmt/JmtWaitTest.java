package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Tests of the strategies {@code jmt} and {@code jmt-blocked} on programs with {@code wait},
 * {@code notify} and {@code notifyAll}: the number of valid executions, derived by hand. A
 * wait unlocks the monitor and, after a notification, locks it again; the lock after a wait is
 * ordered like every lock of a monitor. A notification is an event that adds no happens-before
 * edge and is not ordered, and which notification ends which wait is not part of an execution.
 * A wait ends only by a notification. A task that waits without end, because it is not
 * notified or because the monitor is never unlocked, gives an execution in which the task has
 * no event for the lock after the wait.
 *
 * <p>In the comments, {@code l} is the lock of the notifying thread, {@code l1}, {@code l2}
 * are the first locks of the waiting threads and {@code r1}, {@code r2} their locks after the
 * wait.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtWaitTest {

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

    private static void await(Object monitor) {
        try {
            monitor.wait();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static Runnable waiter(Object monitor) {
        return () -> {
            synchronized (monitor) {
                await(monitor);
            }
        };
    }

    /**
     * One waiting thread and one notification. All threads finish in the order {@code l1 l
     * r1}. With {@code l} first the notification comes before the wait, and the waiting thread
     * waits without end.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void oneWaiterOneNotification() {
        Object m = new Object();
        JmtLitmus.run(
                waiter(m),
                () -> {
                    synchronized (m) {
                        m.notify();
                    }
                });
    }

    /**
     * Two waiting threads and one notification of one thread: never both finish. One
     * finishes: {@code l1 l r1} with four positions of {@code l2}, and the same with the
     * threads exchanged. None finishes: {@code l} first, two orders.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(10)
    public void twoWaitersOneNotification() {
        Object m = new Object();
        JmtLitmus.run(
                waiter(m),
                waiter(m),
                () -> {
                    synchronized (m) {
                        m.notify();
                    }
                });
    }

    /**
     * Two waiting threads and two notifications in one block. Both finish: {@code l1}, {@code
     * l2} before {@code l} before {@code r1}, {@code r2}, four orders; which notification ends
     * which wait makes no difference. One finishes: its lock before {@code l} before the lock
     * of the other, two orders each. None: {@code l} first, two orders.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(10)
    public void twoWaitersTwoNotifications() {
        Object m = new Object();
        JmtLitmus.run(
                waiter(m),
                waiter(m),
                () -> {
                    synchronized (m) {
                        m.notify();
                        m.notify();
                    }
                });
    }

    /** As {@link #twoWaitersTwoNotifications()} with one {@code notifyAll}. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(10)
    public void twoWaitersNotifyAll() {
        Object m = new Object();
        JmtLitmus.run(
                waiter(m),
                waiter(m),
                () -> {
                    synchronized (m) {
                        m.notifyAll();
                    }
                });
    }

    /**
     * The first thread writes {@code x} and waits. The second thread reads {@code x} in a data
     * race and notifies only if it reads 1. In every execution in which the read happens
     * before no write, it reads 0, and the first thread waits without end. The execution with
     * 1, in which all threads finish, is valid only because that execution is one.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void validOnlyWithWaitingStage() {
        Plain p = new Plain();
        Object m = new Object();
        JmtLitmus.run(
                () -> {
                    synchronized (m) {
                        p.x = 1;
                        await(m);
                    }
                },
                () -> {
                    if (p.x == 1) {
                        synchronized (m) {
                            m.notify();
                        }
                    }
                });
    }

    /**
     * A wait inside two blocks of its monitor unlocks it twice and locks it twice; the
     * executions are those of {@link #oneWaiterOneNotification()}.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void waitInsideTwoBlocks() {
        Object m = new Object();
        JmtLitmus.run(
                () -> {
                    synchronized (m) {
                        synchronized (m) {
                            await(m);
                        }
                    }
                },
                () -> {
                    synchronized (m) {
                        m.notify();
                    }
                });
    }

    /**
     * The notifying thread starts and joins, inside its block, a thread that needs the monitor,
     * so it never leaves the block. The waiting thread either has waited before, is notified
     * and cannot lock the monitor again, or it does not enter its block at all.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void notifiedInsideBlockWithoutUnlock() {
        Object m = new Object();
        Thread third =
                new Thread(
                        () -> {
                            synchronized (m) {
                                // Never reached.
                            }
                        });
        JmtLitmus.run(
                waiter(m),
                () -> {
                    synchronized (m) {
                        m.notify();
                        third.start();
                        join(third);
                    }
                });
    }

    /**
     * Two waiting threads and a thread with two blocks, with locks {@code la} before {@code
     * lb}, each with one notification. Both waiting threads finish iff one has {@code la} and
     * the other {@code lb} between its lock and its lock after the wait: 10 orders for each
     * assignment, 4 of them in both, so 16. Only the first finishes: 5 orders with {@code l2}
     * after {@code lb}, 2 orders {@code la, {l1, l2}, lb, r1}, and none with {@code l2} before
     * {@code la} (then the second could go on too); 7, and 7 with the threads exchanged. None
     * finishes: {@code la lb} first, two orders.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(32)
    public void twoWaitersNotificationsInTwoBlocks() {
        Object m = new Object();
        JmtLitmus.run(
                waiter(m),
                waiter(m),
                () -> {
                    synchronized (m) {
                        m.notify();
                    }
                    synchronized (m) {
                        m.notify();
                    }
                });
    }

    /**
     * Both threads enter a second monitor and inside it the first one; one waits on the first
     * monitor and keeps the second, the other notifies. Either the first thread waits and the
     * second cannot enter the second monitor, or the second thread runs first and its
     * notification is lost.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void waitKeepsTheOtherMonitor() {
        Object m = new Object();
        Object n = new Object();
        JmtLitmus.run(
                () -> {
                    synchronized (n) {
                        synchronized (m) {
                            await(m);
                        }
                    }
                },
                () -> {
                    synchronized (n) {
                        synchronized (m) {
                            m.notify();
                        }
                    }
                });
    }

    /**
     * A wait in a loop on a condition that is written inside the block: no thread waits
     * without end. Either the notifying thread comes first and the other does not wait, or the
     * other waits, is notified and reads the condition again.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void waitInLoopOnCondition() {
        Plain p = new Plain();
        Object m = new Object();
        JmtLitmus.run(
                () -> {
                    synchronized (m) {
                        while (p.x == 0) {
                            await(m);
                        }
                    }
                },
                () -> {
                    synchronized (m) {
                        p.x = 1;
                        m.notify();
                    }
                });
    }
}
