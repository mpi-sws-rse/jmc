package org.mpi_sws.jmc.runtime;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;

/**
 * The threads that run the tasks of a check, so that the next execution and the end of the check can wait
 * until they have ended. The reset and the tear-down release every parked thread; the thread then unwinds on
 * its own, and the {@code finally} blocks of the program run on it. In the next execution they would write what
 * no execution of Java writes there, so the check refuses to go on if such a thread does not end
 * ({@link #awaitEndBeforeNext()}).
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

    /** The system property that sets {@link #nextWaitMillis}, in milliseconds. */
    static final String NEXT_WAIT_PROPERTY = "jmc.reset.threadWaitMillis";

    /** The default of {@link #nextWaitMillis}: 10 s. */
    static final long DEFAULT_NEXT_WAIT_MILLIS = 10_000;

    /** How long {@link #awaitEndBeforeNext()} waits if nothing else decides. */
    private static volatile long nextWaitMillis =
            Math.max(0, Long.getLong(NEXT_WAIT_PROPERTY, DEFAULT_NEXT_WAIT_MILLIS));

    /** How often a thread may go on after it was told to end. */
    static final int MAX_EXITS = 10_000;

    /** How often the calling thread was told to end. */
    private static final ThreadLocal<int[]> EXITS = ThreadLocal.withInitial(() -> new int[1]);

    /** The threads that were told {@link #MAX_EXITS} times to end, by identity. */
    private static final Set<Thread> GO_ON =
            Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

    /** How long to look at the threads without a pause before {@link #awaitEndBeforeNext()} pauses. */
    private static final long SPIN_NANOS = TimeUnit.MICROSECONDS.toNanos(50);

    /** How long to wait before the locks are looked at. */
    private static final long LOCKS_AFTER_NANOS = TimeUnit.MILLISECONDS.toNanos(20);

    private StartedThreads() {}

    /** Counts that the calling thread is told to end. It can catch this and go on. */
    static void noteExit() {
        if (++EXITS.get()[0] == MAX_EXITS) {
            GO_ON.add(Thread.currentThread());
        }
    }

    /**
     * Waits until every thread kept has ended, before the next execution begins. A thread does not end if it
     *
     * <ul>
     *   <li>was told to end {@link #MAX_EXITS} times and went on;
     *   <li>waits without a time limit for a lock that is never given back: its owner is the calling thread, a
     *       thread that has ended, or one that waits for such a lock itself, in a circle for example;
     *   <li>still runs after {@link #nextWaitMillis}. Only this one depends on time, and the text says so.
     * </ul>
     *
     * <p>An interrupt of the calling thread does not shorten the wait.
     *
     * @return why the next execution cannot begin, or {@code null} if all threads have ended
     */
    static String awaitEndBeforeNext() {
        List<Thread> left;
        synchronized (THREADS) {
            THREADS.removeIf(t -> !t.isAlive() || t == Thread.currentThread());
            if (THREADS.isEmpty()) {
                return null;
            }
            left = new ArrayList<>(THREADS);
        }
        long begin = System.nanoTime();
        long limit = TimeUnit.MILLISECONDS.toNanos(nextWaitMillis);
        long pause = TimeUnit.MICROSECONDS.toNanos(20);
        boolean interrupted = false;
        Map<Long, Long> stuckBefore = Map.of();
        try {
            while (true) {
                left.removeIf(t -> !t.isAlive());
                if (left.isEmpty()) {
                    return null;
                }
                for (Thread t : left) {
                    if (GO_ON.contains(t)) {
                        return "thread " + t.getName() + " goes on after it was told " + MAX_EXITS + " times to end";
                    }
                }
                long waited = System.nanoTime() - begin;
                if (waited < SPIN_NANOS) {
                    Thread.onSpinWait();
                    continue;
                }
                if (waited >= LOCKS_AFTER_NANOS) {
                    Map<Long, Long> stuck = stuckOnLocks(left);
                    for (Thread t : left) {
                        Long waits = stuck.get(t.getId());
                        if (waits != null && waits.equals(stuckBefore.get(t.getId()))) {
                            return "thread " + t.getName() + " waits for a lock that is never given back";
                        }
                    }
                    stuckBefore = stuck;
                }
                if (waited >= limit) {
                    return "thread "
                            + left.get(0).getName()
                            + " still runs after the time limit of "
                            + nextWaitMillis
                            + " ms (system property "
                            + NEXT_WAIT_PROPERTY
                            + ")";
                }
                LockSupport.parkNanos(pause);
                interrupted |= Thread.interrupted();
                pause = Math.min(2 * pause, POLL_NANOS * 5);
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * The threads that wait without a time limit for a lock that is never given back, each with the number of
     * its waits so far: a second look that finds the same number has found the same wait.
     */
    private static Map<Long, Long> stuckOnLocks(List<Thread> threads) {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        Map<Long, Long> stuck = new HashMap<>();
        for (Thread t : threads) {
            ThreadInfo info = bean.getThreadInfo(t.getId());
            if (info == null) {
                continue;
            }
            long waits = info.getBlockedCount() + info.getWaitedCount();
            Set<Long> seen = new HashSet<>();
            boolean never = false;
            while (info != null
                    && (info.getThreadState() == Thread.State.BLOCKED
                            || info.getThreadState() == Thread.State.WAITING)
                    && info.getLockOwnerId() != -1) {
                if (!seen.add(info.getThreadId())) {
                    never = true;
                    break;
                }
                long owner = info.getLockOwnerId();
                info = bean.getThreadInfo(owner);
                if (info == null || owner == Thread.currentThread().getId()) {
                    never = true;
                    break;
                }
            }
            if (never) {
                stuck.put(t.getId(), waits);
            }
        }
        return stuck;
    }

    /**
     * Sets the limit of {@link #awaitEndBeforeNext()}.
     *
     * @param millis the new limit in milliseconds; a negative one counts as 0
     */
    static void setNextWaitMillis(long millis) {
        nextWaitMillis = Math.max(0, millis);
    }

    /** The current limit of {@link #awaitEndBeforeNext()}, in milliseconds. */
    static long nextWaitMillis() {
        return nextWaitMillis;
    }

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
