package org.mpi_sws.jmc.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;

/**
 * The threads that run the tasks of a check, so that the end of the check can wait until they have
 * ended. The tear-down releases every parked thread; the thread then unwinds on its own, and the
 * {@code finally} blocks of the program run on it.
 *
 * <p>A worker of a pool is not kept here: it runs many tasks and does not end with one.
 */
final class StartedThreads {

    /** The system property that sets {@link #waitMillis}, in milliseconds. */
    static final String WAIT_PROPERTY = "jmc.teardown.threadWaitMillis";

    /** The default of {@link #waitMillis}: 1 s. */
    static final long DEFAULT_WAIT_MILLIS = 1000;

    /** How long {@link #awaitEnd()} waits for all threads together; 0 or less means no wait. */
    private static volatile long waitMillis =
            Math.max(0, Long.getLong(WAIT_PROPERTY, DEFAULT_WAIT_MILLIS));

    /** The time between two looks at the threads. */
    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(1);

    /**
     * The threads kept, those that have ended since the last {@link #dropEnded()} included. Compared
     * by identity: {@code equals} and {@code hashCode} of a thread may be code of the program.
     */
    private static final Set<Thread> THREADS =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private StartedThreads() {}

    /**
     * Loads and initialises this class, so that the first {@link #note} need not do it inside a
     * delivery. Called from the static initialiser of {@link JmcRuntime}.
     */
    static void init() {
        dropEnded();
    }

    /**
     * Keeps the calling thread if the event is the start of a task and the thread ends with that task.
     * The main task is left out: it runs on the thread that ends the check.
     *
     * @param event an event that the calling thread reports
     */
    static void note(JmcRuntimeEvent event) {
        if (event.getType() != JmcRuntimeEvent.Type.START_EVENT
                || event.getTaskId() == null
                || event.getTaskId() == 1L) {
            return;
        }
        Thread t = Thread.currentThread();
        if (endsWithItsTask(t)) {
            keep(t);
        }
    }

    /**
     * Whether the thread was made for one task. Any other thread, such as a worker of a pool of
     * JMC or of the JDK, can run the body of a task too, but need not end with it.
     */
    private static boolean endsWithItsTask(Thread t) {
        return t instanceof JmcThread
                || t instanceof MpThread
                // a virtual thread; the method isVirtual() is newer than the oldest JDK supported
                || t.getClass().getName().equals("java.lang.VirtualThread");
    }

    /** Keeps the thread. */
    static void keep(Thread t) {
        synchronized (THREADS) {
            THREADS.add(t);
        }
    }

    /** Forgets the threads that have ended. Does not wait. */
    static void dropEnded() {
        synchronized (THREADS) {
            THREADS.removeIf(t -> !t.isAlive());
        }
    }

    /**
     * Waits until every thread kept has ended, for at most {@link #waitMillis} in all, and forgets
     * them. Looks at the threads instead of joining them, because a join needs the monitor of the
     * thread object, which a program may hold. An interrupt of the calling thread does not shorten
     * the wait; its interrupt flag is set when the method returns.
     *
     * @return the threads that have not ended
     */
    static List<Thread> awaitEnd() {
        List<Thread> left;
        synchronized (THREADS) {
            left = new ArrayList<>(THREADS);
            THREADS.clear();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        boolean interrupted = false;
        while (true) {
            left.removeIf(t -> !t.isAlive() || t == Thread.currentThread());
            if (left.isEmpty() || System.nanoTime() - deadline >= 0) {
                break;
            }
            LockSupport.parkNanos(POLL_NANOS);
            interrupted |= Thread.interrupted();
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return left;
    }

    /** The current limit of {@link #awaitEnd()}, in milliseconds. */
    static long waitMillis() {
        return waitMillis;
    }

    /**
     * Sets the limit of {@link #awaitEnd()}.
     *
     * @param millis the new limit in milliseconds; a negative one counts as 0
     */
    static void setWaitMillis(long millis) {
        waitMillis = Math.max(0, millis);
    }
}
