package org.mpi_sws.jmc.runtime;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
 * <p>A worker of a pool runs many tasks and does not end with one: it is kept while it runs a task.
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

    /** How long a check waits for a thread for which an earlier one was refused after a time limit. */
    private static final long AGAIN_MILLIS = 1_000;

    /** How often a thread may go on after it was told to end. */
    static final int MAX_EXITS = 10_000;

    /**
     * How often such a thread is told to end once more while {@link #awaitEndBeforeNext()} waits, before it counts as
     * one that goes on: it can be on its way out when the wait begins.
     */
    private static final int MORE_EXITS = 100;

    /** How often the calling thread was told to end. */
    private static final ThreadLocal<AtomicInteger> EXITS = ThreadLocal.withInitial(AtomicInteger::new);

    /** The threads that were told {@link #MAX_EXITS} times to end, by identity, each with its {@link #EXITS}. */
    private static final Map<Thread, AtomicInteger> GO_ON = Collections.synchronizedMap(new IdentityHashMap<>());

    /** How long to look at the threads without a pause before {@link #awaitEndBeforeNext()} pauses. */
    private static final long SPIN_NANOS = TimeUnit.MICROSECONDS.toNanos(50);

    /** How long to wait before the locks are looked at. */
    private static final long LOCKS_AFTER_NANOS = TimeUnit.MILLISECONDS.toNanos(20);

    /** The time between two looks at the locks: a thread that was just woken may not have run yet. */
    private static final long LOCKS_AGAIN_NANOS = TimeUnit.MILLISECONDS.toNanos(200);

    /** The threads that had not ended after an earlier check, by identity. Guarded by {@link #THREADS}. */
    private static final Set<Thread> EARLIER = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Those of {@link #THREADS} that run a process of the message-passing API. Guarded by {@link #THREADS}. */
    private static final Set<Thread> PROCESSES = Collections.newSetFromMap(new IdentityHashMap<>());

    /** The threads for which a check was refused after a time limit, by identity. Guarded by {@link #THREADS}. */
    private static final Set<Thread> TOO_LATE = Collections.newSetFromMap(new IdentityHashMap<>());

    private StartedThreads() {}

    /** Counts that the calling thread is told to end. It can catch this and go on. */
    static void noteExit() {
        AtomicInteger exits = EXITS.get();
        if (exits.incrementAndGet() == MAX_EXITS) {
            GO_ON.put(Thread.currentThread(), exits);
        }
    }

    /** Keeps the calling thread if it is a worker of a pool, which is about to run a task. */
    static void noteWorker() {
        Thread t = Thread.currentThread();
        if (isWorker(t)) {
            keep(t);
        }
    }

    private static boolean isWorker(Thread t) {
        return t instanceof GenerationCarrier && !(t instanceof JmcThread);
    }

    /** Whether the thread runs no code of an execution any more. A worker has then ended its task, and lives on. */
    private static boolean hasEnded(Thread t) {
        return !t.isAlive()
                || isWorker(t) && ((GenerationCarrier) t).carriedGeneration() == GenerationCarrier.NONE;
    }

    /**
     * Waits until every thread kept has ended, before the next execution begins; called when the execution before
     * is over. A thread does not end if it
     *
     * <ul>
     *   <li>was told to end {@link #MAX_EXITS} times and still goes on;
     *   <li>waits without a time limit for a lock that is never given back: its owner is the calling thread, a
     *       thread that has ended, or one that waits for such a lock itself, in a circle for example;
     *   <li>still runs after {@link #nextWaitMillis}, or after the limit of {@link MpThread} for a process if that
     *       is longer. Only this one depends on time, and the text says so. A later check waits for it
     *       only for {@link #AGAIN_MILLIS}; for a process {@link MpThread} waits then.
     * </ul>
     *
     * <p>An interrupt of the calling thread does not shorten the wait. A thread that has not ended is kept.
     *
     * @return why the next execution cannot begin, or {@code null} if all threads have ended
     */
    static String awaitEndBeforeNext() {
        dropEnded();
        List<Thread> left;
        List<Thread> processes;
        List<Thread> tooLate;
        synchronized (THREADS) {
            if (THREADS.isEmpty() && EARLIER.isEmpty()) {
                return null;
            }
            left = new ArrayList<>(EARLIER);
            left.addAll(THREADS);
            left.removeIf(t -> t == Thread.currentThread());
            processes = new ArrayList<>(PROCESSES);
            tooLate = new ArrayList<>(TOO_LATE);
        }
        long begin = System.nanoTime();
        long pause = TimeUnit.MICROSECONDS.toNanos(20);
        boolean interrupted = false;
        long nextLook = LOCKS_AFTER_NANOS;
        Map<Thread, List<Long>> stuckBefore = Map.of();
        Map<Thread, Integer> exitsBefore = new IdentityHashMap<>();
        try {
            while (true) {
                left.removeIf(StartedThreads::hasEnded);
                if (left.isEmpty()) {
                    return null;
                }
                for (Thread t : left) {
                    AtomicInteger exits = GO_ON.get(t);
                    if (exits == null) {
                        continue;
                    }
                    int now = exits.get();
                    if (now - exitsBefore.computeIfAbsent(t, x -> now) >= MORE_EXITS) {
                        return text(t, "goes on after it was told " + MAX_EXITS + " times to end");
                    }
                }
                long waited = System.nanoTime() - begin;
                if (waited < SPIN_NANOS) {
                    Thread.onSpinWait();
                    continue;
                }
                if (waited >= nextLook) {
                    nextLook = waited + LOCKS_AGAIN_NANOS;
                    Map<Thread, List<Long>> stuck = stuckOnLocks(left);
                    for (Thread t : left) {
                        List<Long> waits = stuck.get(t);
                        if (waits != null && waits.equals(stuckBefore.get(t))) {
                            return text(t, "waits for a lock that is never given back");
                        }
                    }
                    stuckBefore = stuck;
                }
                for (Thread t : left) {
                    if (waited >= TimeUnit.MILLISECONDS.toNanos(Math.min(nextWaitMillis, AGAIN_MILLIS))
                            && tooLate.stream().anyMatch(l -> l == t)) {
                        return text(t, "still runs; an earlier check has waited for it");
                    }
                    boolean process = processes.stream().anyMatch(p -> p == t);
                    long limit = process ? Math.max(nextWaitMillis, MpThread.staleWaitMillis()) : nextWaitMillis;
                    if (waited >= TimeUnit.MILLISECONDS.toNanos(limit)) {
                        if (!process) {
                            synchronized (THREADS) {
                                TOO_LATE.add(t);
                            }
                        }
                        return text(
                                t,
                                "still runs after the time limit of "
                                        + limit
                                        + " ms"
                                        + (process ? "" : " (system property " + NEXT_WAIT_PROPERTY + ")"));
                    }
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

    private static String text(Thread t, String why) {
        boolean earlier;
        synchronized (THREADS) {
            earlier = EARLIER.contains(t);
        }
        return "a thread that main has not joined and that does not end with its execution: thread "
                + t.getName()
                + (earlier ? ", of an earlier check in this JVM, " : " ")
                + why;
    }

    /**
     * The threads that wait without a time limit for a lock that is never given back, each with the threads it
     * waits for and the number of their waits so far: a second look that finds the same has found the same waits.
     */
    private static Map<Thread, List<Long>> stuckOnLocks(List<Thread> threads) {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        Map<Thread, List<Long>> stuck = new IdentityHashMap<>();
        for (Thread t : threads) {
            if (!hasOwnId(t)) {
                continue;
            }
            List<Long> chain = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            ThreadInfo info = bean.getThreadInfo(t.getId());
            while (info != null
                    && (info.getThreadState() == Thread.State.BLOCKED
                            || info.getThreadState() == Thread.State.WAITING)
                    && info.getLockOwnerId() > 0) {
                chain.add(info.getThreadId());
                chain.add(info.getBlockedCount() + info.getWaitedCount());
                if (!seen.add(info.getThreadId())) {
                    stuck.put(t, chain);
                    break;
                }
                long owner = info.getLockOwnerId();
                info = bean.getThreadInfo(owner);
                if (owner == CHECKER_ID.get() || info == null && !MAY_BE_VIRTUAL) {
                    stuck.put(t, chain);
                    break;
                }
            }
        }
        return stuck;
    }

    /** From this version on the JVM has no data of an owner that is a virtual thread, also while it lives. */
    private static final boolean MAY_BE_VIRTUAL = Runtime.version().feature() >= 19;

    /** The number of the calling thread, or -1 if its class answers another one. */
    private static final ThreadLocal<Long> CHECKER_ID =
            ThreadLocal.withInitial(
                    () -> hasOwnId(Thread.currentThread()) ? Thread.currentThread().getId() : -1L);

    /** Whether {@code getId()} is that of the JDK: a class of the program can override it. */
    private static boolean hasOwnId(Thread t) {
        try {
            return t.getClass().getMethod("getId").getDeclaringClass() == Thread.class;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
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
            if (MpThread.runsAProcess()) {
                synchronized (THREADS) {
                    PROCESSES.add(t);
                }
            }
        }
    }

    /**
     * Whether the thread was made for one task. Any other thread, such as a worker of a pool of
     * JMC ({@link #noteWorker}) or of the JDK, can run the body of a task too, but need not end with it.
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

    /**
     * Forgets the calling thread, for tests only: they keep a thread into the next execution to see that it
     * is ended there.
     */
    static void forgetCaller() {
        synchronized (THREADS) {
            THREADS.removeIf(t -> t == Thread.currentThread());
        }
    }

    /** Forgets the threads that have ended. Does not wait. */
    static void dropEnded() {
        synchronized (THREADS) {
            THREADS.removeIf(StartedThreads::hasEnded);
            EARLIER.removeIf(StartedThreads::hasEnded);
            PROCESSES.removeIf(t -> !t.isAlive());
            TOO_LATE.removeIf(StartedThreads::hasEnded);
            GO_ON.keySet().removeIf(t -> !t.isAlive());
        }
    }

    /**
     * Waits until every thread kept has ended, for at most {@link #waitMillis} in all, and forgets
     * them, except that the next check waits for the rest before it begins. Looks at the threads instead
     * of joining them, because a join needs the monitor of the thread object, which a program may hold. An
     * interrupt of the calling thread does not shorten the wait; its interrupt flag is set when the method
     * returns.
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
            left.removeIf(t -> hasEnded(t) || t == Thread.currentThread());
            if (left.isEmpty() || System.nanoTime() - deadline >= 0) {
                break;
            }
            LockSupport.parkNanos(POLL_NANOS);
            interrupted |= Thread.interrupted();
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        synchronized (THREADS) {
            for (Thread t : left) {
                // For the processes of an earlier check MpThread waits when the next one is made.
                if (PROCESSES.stream().noneMatch(p -> p == t)) {
                    EARLIER.add(t);
                }
            }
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
