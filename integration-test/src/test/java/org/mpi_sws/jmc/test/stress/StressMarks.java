package org.mpi_sws.jmc.test.stress;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.TaskManager;

/**
 * Reach indicators of the stress programs: counters that show, per check, that a program took the
 * off-turn path it was written for. Not instrumented, so its calls make no events, and its static
 * state is not re-initialised between iterations (only instrumented classes are); it lives as long as
 * the JVM, which runs one check (two for the two-check program).
 *
 * <p>"Parked" is read from one {@link ThreadInfo} sample (state and stack together): the thread is
 * {@code WAITING} with a {@code TaskManager.wait} frame (a task waits for its turn only there) and no
 * {@code Scheduler.runBody} frame (which excludes a thread queued on the scheduler lock, and a step
 * that waits inside {@code nextTask}).
 *
 * <p>It also holds the mark of the programs whose thread outlives a check (set by a later check's
 * main, awaited outside instrumented code), the pools a program asks to have shut down after the last
 * check, and every registered program thread, so that the launcher can require them to end.
 *
 * <p>A worker parked at main's end is released by the tear-down and leaves inside the task
 * manager's wait, at its check under the lock, without returning to program code; programs that
 * count this install the task manager's wake hook ({@link #watchLeftoverWakes()}).
 */
@JmcIgnoreInstrumentation
public final class StressMarks {

    private StressMarks() {}

    /** The counters, by name, in the order of first use. */
    private static final Map<String, AtomicLong> COUNTERS = new LinkedHashMap<>();

    /** The worker threads registered in the current iteration and whether each has finished. */
    private static final Map<Thread, Boolean> WORKERS = new LinkedHashMap<>();

    /** The check number, set by the launcher before each check (1, 2). */
    private static volatile int check = 1;

    /** The check a registered thread belongs to. */
    private static final Map<Thread, Integer> CHECK_OF = new LinkedHashMap<>();

    /** Whether main has passed its end mark in the current iteration. */
    private static volatile boolean mainEnded;

    /** Every program thread registered in this JVM, in order. */
    private static final List<Thread> ALL_THREADS = new ArrayList<>();

    /** Pools to shut down after the last check. */
    private static final List<ExecutorService> POOLS = new ArrayList<>();

    /** The mark set by a later check's main. */
    private static final CountDownLatch MARK = new CountDownLatch(1);

    /** Counts down once per attempt that ended (returned or threw). */
    private static final CountDownLatch ATTEMPTS = new CountDownLatch(4);

    /** Whether a later check of the JVM is running (set by its main through {@link #setMark()}). */
    private static volatile boolean laterCheckRunning;

    /**
     * Whether the second check of a two-check launcher is running; set and cleared by that launcher
     * around the check.
     */
    public static volatile boolean check2Running;

    /** Iterations started (calls of {@link #iterationStart()}). */
    private static final AtomicLong ITERATIONS = new AtomicLong();

    private static AtomicLong counter(String name) {
        synchronized (COUNTERS) {
            return COUNTERS.computeIfAbsent(name, k -> new AtomicLong());
        }
    }

    /**
     * Adds one to a counter.
     *
     * @param name the counter
     */
    public static void count(String name) {
        counter(name).incrementAndGet();
    }

    /**
     * Sets a counter to the larger of its value and {@code v}.
     *
     * @param name the counter
     * @param v the value
     */
    public static void max(String name, long v) {
        counter(name).accumulateAndGet(v, Math::max);
    }

    /**
     * Marks the start of an iteration of a program: forgets the workers of the last one.
     *
     * @return the number of iterations started before this one
     */
    public static long iterationStart() {
        synchronized (WORKERS) {
            WORKERS.clear();
        }
        mainEnded = false;
        iterationCheck = check;
        return ITERATIONS.getAndIncrement();
    }

    /** Registers the calling thread as a worker of the current iteration. */
    public static void register() {
        Thread t = Thread.currentThread();
        synchronized (WORKERS) {
            WORKERS.put(t, Boolean.FALSE);
            CHECK_OF.put(t, check);
            if (!ALL_THREADS.contains(t)) {
                ALL_THREADS.add(t);
            }
        }
        count("registered");
    }

    /**
     * Registers a worker thread before it is started (by the thread that starts it), so that a
     * started thread that was never scheduled is counted too. The parameter is an {@code Object}:
     * the agent rewrites {@code Thread} in the descriptors of calls from instrumented code, so a
     * {@code Thread} parameter would not be found.
     *
     * @param worker the worker thread
     */
    public static void registerThread(Object worker) {
        Thread t = (Thread) worker;
        synchronized (WORKERS) {
            WORKERS.putIfAbsent(t, Boolean.FALSE);
            CHECK_OF.put(t, check);
            if (!ALL_THREADS.contains(t)) {
                ALL_THREADS.add(t);
            }
        }
    }

    /** Whether a worker woken while left over waits for the next check before it goes on. */
    private static volatile boolean linger;

    /** Whether {@link #watchLeftoverWakes()} has installed the wake hook. */
    private static volatile boolean watchWakes;

    /** The threads seen by the wake hook while left over. */
    private static final List<Thread> WOKEN_LEFTOVER = new ArrayList<>();

    /** The check whose main started the latest iteration (0 before the first). */
    private static volatile int iterationCheck;

    /**
     * Makes a worker that the wake hook sees left over wait there (at most 3 s, outside instrumented
     * code, before the task manager's check under its lock) until a later check of the JVM has
     * started an iteration. Installs the wake hook ({@link #watchLeftoverWakes()}).
     *
     * @param on whether to linger
     */
    public static void lingerIntoNextCheck(boolean on) {
        linger = on;
        watchLeftoverWakes();
    }

    /**
     * Installs, once per JVM, the task manager's wake hook ({@link
     * TaskManager#setWakeHookForTesting}), which runs on a thread whose wait for its turn has just
     * ended and before the task manager checks, under its lock, whether that thread is left over. A
     * thread that is left over at the hook is left over at that check too (the generation only moves
     * on), so it leaves there with a {@link org.mpi_sws.jmc.runtime.LeftoverThreadExit}. The hook
     * counts such a thread in {@code leftoverWake}; with {@link #lingerIntoNextCheck(boolean)} it
     * first waits for a later check and counts {@code leftoverWakeInLaterCheck} if that check's main
     * is between its iteration start and its end mark when the wait ends.
     */
    public static void watchLeftoverWakes() {
        synchronized (WORKERS) {
            if (watchWakes) {
                return;
            }
            watchWakes = true;
        }
        TaskManager.setWakeHookForTesting(StressMarks::woke);
    }

    /**
     * The wake hook.
     *
     * @param taskId the id of the task whose wait ended
     */
    private static void woke(long taskId) {
        if (!Generation.isLeftover()) {
            return;
        }
        Thread t = Thread.currentThread();
        // Counted before the thread is marked as seen, so that a snapshot that waited for the mark
        // reads the count.
        count("leftoverWake");
        Integer c;
        synchronized (WORKERS) {
            c = CHECK_OF.get(t);
            WOKEN_LEFTOVER.add(t);
        }
        if (linger && c != null) {
            long end = System.nanoTime() + 3_000_000_000L;
            while (iterationCheck <= c && System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            if (iterationCheck > c && !mainEnded) {
                count("leftoverWakeInLaterCheck");
            }
        }
    }

    /**
     * A worker made one loop step: counted after main's end mark and after a later check began.
     */
    public static void step() {
        Integer c;
        synchronized (WORKERS) {
            c = CHECK_OF.get(Thread.currentThread());
        }
        if (mainEnded) {
            count("progressAfterEnd");
        }
        if (c != null && c < check) {
            count("strayStepInLaterCheck");
        }
    }

    /** The calling worker has finished its loop. */
    public static void finished() {
        synchronized (WORKERS) {
            WORKERS.put(Thread.currentThread(), Boolean.TRUE);
        }
    }

    /**
     * Main's end mark: counts the registered workers that have not finished and are parked, and the
     * waiting ones that the frame test excluded.
     *
     * @param counterName the counter that keeps the largest number of parked workers seen
     */
    public static void mainEnd(String counterName) {
        List<Thread> open = new ArrayList<>();
        synchronized (WORKERS) {
            for (Map.Entry<Thread, Boolean> e : WORKERS.entrySet()) {
                if (!e.getValue()) {
                    open.add(e.getKey());
                }
            }
        }
        long parked = 0;
        for (Thread t : open) {
            int p = parkedState(t);
            if (p == 1) {
                parked++;
            } else if (p == 2) {
                count("waitingNotParked");
            }
        }
        max(counterName, parked);
        mainEnded = true;
    }

    /**
     * Returns whether a thread is parked waiting for its turn.
     *
     * @param t the thread
     * @return whether it is parked
     */
    public static boolean parked(Thread t) {
        return parkedState(t) == 1;
    }

    /**
     * Classifies a thread from one sample of state and stack.
     *
     * @param t the thread
     * @return 1 parked for its turn, 2 waiting but excluded by the frame test, 0 otherwise
     */
    private static int parkedState(Thread t) {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        ThreadInfo info = mx.getThreadInfo(t.getId(), Integer.MAX_VALUE);
        if (info == null || info.getThreadState() != Thread.State.WAITING) {
            return 0;
        }
        boolean wait = false;
        boolean body = false;
        for (StackTraceElement f : info.getStackTrace()) {
            if (f.getClassName().equals("org.mpi_sws.jmc.runtime.TaskManager")
                    && f.getMethodName().equals("wait")) {
                wait = true;
            }
            if (f.getClassName().equals("org.mpi_sws.jmc.runtime.scheduling.Scheduler")
                    && f.getMethodName().equals("runBody")) {
                body = true;
            }
        }
        return wait && !body ? 1 : 2;
    }

    /**
     * Sets the mark (by a later check's main): releases a thread waiting in {@link #awaitMark()}.
     * Later calls do nothing more.
     */
    public static void setMark() {
        laterCheckRunning = true;
        MARK.countDown();
    }

    /**
     * Waits, outside instrumented code and without spinning, for the mark, at most 30 s.
     *
     * @return whether the mark was set in time
     */
    public static boolean awaitMark() {
        try {
            boolean set = MARK.await(30, TimeUnit.SECONDS);
            if (!set) {
                count("markNotSet");
            }
            return set;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Records one attempt of a thread made after the mark (counted before the attempt is made).
     *
     * @param name the attempt
     */
    public static void attempt(String name) {
        count("attempt." + name);
        if (laterCheckRunning) {
            count("attemptsAfterMark");
        }
        if (check2Running) {
            count("attemptsInCheck2");
        }
    }

    /**
     * Records how an attempt ended.
     *
     * @param name the attempt
     * @param outcome "returned" or the simple name of what it threw
     */
    public static void attemptOutcome(String name, String outcome) {
        count("outcome." + name + "." + outcome);
        ATTEMPTS.countDown();
    }

    /**
     * Waits, outside instrumented code, until four attempts have ended, at most 30 s.
     *
     * @return whether they were made in time
     */
    public static boolean awaitAttempts() {
        try {
            boolean made = ATTEMPTS.await(30, TimeUnit.SECONDS);
            if (!made) {
                count("attemptsNotMade");
            }
            return made;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Adds a pool to be shut down after the last check. The parameter is an {@code Object}, as for
     * {@link #registerThread(Object)}.
     *
     * @param pool the pool (an {@link ExecutorService})
     */
    public static void addPool(Object pool) {
        synchronized (POOLS) {
            POOLS.add((ExecutorService) pool);
        }
    }

    /**
     * Shuts every added pool down, in one helper thread joined at most {@code millis} ms.
     *
     * @param millis the bound
     * @return "POOLS n=&lt;pools&gt;", with " timeout" if the bound was reached
     */
    public static String shutdownPools(long millis) {
        List<ExecutorService> pools;
        synchronized (POOLS) {
            pools = new ArrayList<>(POOLS);
        }
        Thread helper = new Thread(() -> {
            for (ExecutorService p : pools) {
                p.shutdown();
            }
        }, "stress-pool-shutdown");
        helper.setDaemon(true);
        helper.start();
        try {
            helper.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "POOLS n=" + pools.size() + (helper.isAlive() ? " pool shutdown timeout" : "");
    }

    /**
     * Waits until every registered program thread has ended, at most {@code millis} ms in all.
     *
     * @param millis the bound
     * @return "THREADS alive=&lt;n&gt;" followed by the names of the threads still alive
     */
    public static String joinThreads(long millis) {
        List<Thread> threads;
        synchronized (WORKERS) {
            threads = new ArrayList<>(ALL_THREADS);
        }
        long deadline = System.currentTimeMillis() + millis;
        StringBuilder names = new StringBuilder();
        int alive = 0;
        for (Thread t : threads) {
            long left = deadline - System.currentTimeMillis();
            if (left > 0) {
                try {
                    t.join(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (t.isAlive()) {
                alive++;
                names.append(' ').append(t.getName().replace(' ', '_')).append(':').append(t.getState());
            }
        }
        return "THREADS registered=" + threads.size() + " alive=" + alive + names;
    }

    /**
     * Sets the check number (by the launcher).
     *
     * @param n the check, from 1
     */
    public static void setCheck(int n) {
        check = n;
    }

    /**
     * Returns the number of iterations started so far.
     *
     * @return the number
     */
    public static long iterations() {
        return ITERATIONS.get();
    }

    /**
     * With the wake hook installed, waits (at most 2 s) until every registered program thread has
     * finished its loop, ended, or been seen by the hook, so that a worker released by the check's
     * tear-down is counted before the counters are read. Does nothing otherwise.
     */
    private static void settleWakes() {
        if (!watchWakes) {
            return;
        }
        long end = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < end) {
            boolean open = false;
            synchronized (WORKERS) {
                for (Thread t : ALL_THREADS) {
                    boolean done = Boolean.TRUE.equals(WORKERS.get(t));
                    if (t.isAlive() && !done && !WOKEN_LEFTOVER.contains(t)) {
                        open = true;
                        break;
                    }
                }
            }
            if (!open) {
                return;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        count("settleTimeout");
    }

    /**
     * Returns a snapshot of every counter, "name=value" separated by spaces.
     *
     * @return the snapshot
     */
    public static String snapshot() {
        settleWakes();
        StringBuilder b = new StringBuilder();
        synchronized (COUNTERS) {
            for (Map.Entry<String, AtomicLong> e : COUNTERS.entrySet()) {
                b.append(e.getKey()).append('=').append(e.getValue().get()).append(' ');
            }
        }
        b.append("iterations=").append(ITERATIONS.get());
        return b.toString();
    }
}
