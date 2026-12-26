package org.mpi_sws.jmc.test.locks;

/**
 * The programs of {@link NotifyCountTest} (instrumented: their monitors and threads are rewritten
 * by the agent). Threads wait on one monitor and are notified; in every execution all of them
 * finish. An object runs one program once.
 */
public class NotifyCountProgram {

    /** How often the notifier looks whether all waiters wait, before it notifies anyway. */
    private static final int ATTEMPTS = 10;

    /** The monitor on which the waiters wait. */
    private final Object monitor = new Object();
    /** The monitor on which the main thread waits for {@link #arrived}; nobody else waits on it. */
    private final Object arrival = new Object();
    /** The number of waiting threads. */
    private final int waiters;
    /** How many waiters have entered {@link #monitor}; guarded by {@link #monitor}. */
    private int registered;
    /** Whether the waiters may leave their waiting loop; guarded by {@link #monitor}. */
    private boolean go;
    /** How many waiters have returned from their wait; guarded by {@link #monitor}. */
    private int finished;
    /** The message of a {@code wait()} that failed, or null; guarded by {@link #monitor}. */
    private String failure;
    /**
     * How many threads of {@link #laterWaitersAfterANotify} are about to wait; guarded by {@link
     * #arrival} and incremented by a thread that also holds {@link #monitor}.
     */
    private int arrived;

    /**
     * Creates the program.
     *
     * @param waiters the number of waiting threads, at most 9
     */
    public NotifyCountProgram(int waiters) {
        this.waiters = waiters;
    }

    /**
     * One {@code notifyAll} releases all waiters.
     *
     * @param seen {@code seen[0]} receives the number of threads that waited when the notifier
     *     notified, {@code seen[1]} the numbers of the waiters as digits, in the order in which
     *     they left the waiting loop
     */
    public void oneNotifyAll(int[] seen) throws InterruptedException {
        run(true, seen);
    }

    /**
     * One {@code notify} for each waiter, all in one critical section, releases all waiters.
     *
     * @param seen as in {@link #oneNotifyAll}
     */
    public void oneNotifyPerWaiter(int[] seen) throws InterruptedException {
        run(false, seen);
    }

    /**
     * Three threads, whatever the number given to the constructor. The first waits alone and is
     * notified; then the other two wait and one {@code notify} is made. The first notify can only
     * wake the first thread, so the join of that thread returns; the second wakes at most one of
     * the other two. A {@code notifyAll} then releases the rest.
     *
     * <p>The bound on the woken threads assumes that no {@code wait()} returns without a
     * notification; the checker has no such returns.
     */
    public void laterWaitersAfterANotify() throws InterruptedException {
        Thread first = new Thread(() -> waitOnce());
        first.start();
        awaitArrivals(1);
        synchronized (monitor) {
            monitor.notify();
        }
        Thread second = new Thread(() -> waitOnce());
        Thread third = new Thread(() -> waitOnce());
        second.start();
        third.start();
        awaitArrivals(3);
        synchronized (monitor) {
            monitor.notify();
        }
        first.join();
        int wokenByTwoNotifies;
        synchronized (monitor) {
            wokenByTwoNotifies = finished;
            monitor.notifyAll();
        }
        second.join();
        third.join();
        requireAllFinished(3);
        if (wokenByTwoNotifies > 2) {
            throw new AssertionError(wokenByTwoNotifies + " threads woken by two notifies");
        }
    }

    /**
     * Returns when the given number of threads have announced themselves in {@link #waitOnce}. They
     * did so inside {@link #monitor}, which they leave only by waiting: when the caller enters
     * {@link #monitor} next, each of them is in its wait set or has been there.
     */
    private void awaitArrivals(int count) throws InterruptedException {
        synchronized (arrival) {
            while (arrived < count) {
                arrival.wait();
            }
        }
    }

    /** Announces the calling thread and waits on {@link #monitor} once, without a condition. */
    private void waitOnce() {
        synchronized (monitor) {
            synchronized (arrival) {
                arrived++;
                arrival.notify();
            }
            try {
                monitor.wait();
            } catch (InterruptedException e) {
                failure = String.valueOf(e.getMessage());
                return;
            }
            finished++;
        }
    }

    /** Runs the waiters and one notifier to their end and checks that all waiters finished. */
    private void run(boolean all, int[] seen) throws InterruptedException {
        Thread[] threads = new Thread[waiters];
        for (int i = 0; i < threads.length; i++) {
            int number = i + 1;
            threads[i] = new Thread(() -> await(number, seen));
            threads[i].start();
        }
        Thread notifier = new Thread(() -> release(all, seen));
        notifier.start();
        for (int i = 0; i < threads.length; i++) {
            threads[i].join();
        }
        notifier.join();
        requireAllFinished(waiters);
    }

    /**
     * Fails if a wait failed or a waiter did not finish. Called after the join of all waiters, so
     * it reads the fields without the monitor.
     */
    private void requireAllFinished(int expected) {
        if (failure != null) {
            throw new AssertionError("wait() failed: " + failure);
        }
        if (finished != expected) {
            throw new AssertionError(finished + " of " + expected + " waiters finished");
        }
    }

    /** A waiter: waits until {@link #go} is set, then appends its number to {@code seen[1]}. */
    private void await(int number, int[] seen) {
        synchronized (monitor) {
            registered++;
            while (!go) {
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    failure = String.valueOf(e.getMessage());
                    return;
                }
            }
            finished++;
            seen[1] = seen[1] * 10 + number;
        }
    }

    /**
     * The notifier: sets {@link #go} and notifies in one critical section, when all waiters wait
     * or at the last attempt. {@code seen[0]} receives the number of threads that wait then.
     */
    private void release(boolean all, int[] seen) {
        boolean done = false;
        for (int i = 1; !done; i++) {
            synchronized (monitor) {
                // A registered thread has given the monitor back, so it waits.
                if (registered == waiters || i == ATTEMPTS) {
                    seen[0] = registered;
                    go = true;
                    if (all) {
                        monitor.notifyAll();
                    } else {
                        for (int n = 0; n < waiters; n++) {
                            monitor.notify();
                        }
                    }
                    done = true;
                }
            }
        }
    }
}
