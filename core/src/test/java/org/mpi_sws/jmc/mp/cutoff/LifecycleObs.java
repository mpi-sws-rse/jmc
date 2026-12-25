package org.mpi_sws.jmc.mp.cutoff;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

/**
 * What the programs of the lifecycle tests observed. Static, since a child JVM runs one case. An observation that
 * starts with {@link #BAD} fails the test in every case.
 */
final class LifecycleObs {

    static final String BAD = "BAD-";
    /** Begins an observation that is allowed only in a run without a conclusive verdict. */
    static final String TOUCHED = "touched-";

    /** The longest time of a {@link #hold}. */
    static final long HOLD_MS = 8_000;

    private static final Queue<String> SEEN = new ConcurrentLinkedQueue<>();
    private static final Queue<Thread> THREADS = new ConcurrentLinkedQueue<>();

    private LifecycleObs() {}

    static void obs(String what) {
        if (SEEN.size() < 200 || what.startsWith(BAD) || what.startsWith(TOUCHED)) {
            SEEN.add(what);
        }
    }

    static List<String> seen() {
        return List.copyOf(SEEN);
    }

    /** Notes the calling process thread. */
    static void processThread() {
        THREADS.add(Thread.currentThread());
    }

    static long processThreads() {
        return THREADS.size();
    }

    static long aliveProcessThreads() {
        return THREADS.stream().filter(Thread::isAlive).count();
    }

    /** Waits without JMC, at most {@link #HOLD_MS}, until the condition holds. */
    static void hold(String what, BooleanSupplier until) {
        long deadline = System.nanoTime() + HOLD_MS * 1_000_000;
        while (!until.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                obs(BAD + "hold-expired-" + what);
                return;
            }
            sleep(5);
        }
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            obs("sleep-interrupted");
        }
    }

    /** Never returns, and does not react to an interrupt. */
    static void loopForever() {
        while (true) {
            Thread.onSpinWait();
        }
    }
}
