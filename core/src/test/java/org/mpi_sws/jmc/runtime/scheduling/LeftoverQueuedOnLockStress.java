package org.mpi_sws.jmc.runtime.scheduling;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

/**
 * A stress program, run as its own JVM ({@link #main(String[])}), for a thread that ends a task after
 * the check of its task-manager call and before it takes the scheduler lock, while the iteration
 * ends: it must then leave at the check that the scheduling step makes under that lock.
 *
 * <p>Two workers loop on {@link JmcRuntime#yield()}; main starts them and then, while it holds the
 * turn, interrupts the first. The first worker's wait fails, its thread ends its task off-turn
 * ({@code JmcRuntime.join}) and runs a scheduling step. The strategy holds that step, inside {@code
 * nextTask}, until the generation moves on (at most 3 s). Main then interrupts the second worker,
 * which ends its task the same way and asks for the scheduler lock, and returns once that worker is
 * queued on the lock (at most 2 s). Main's return ends the check: the generation moves on, the held
 * step sees it, records whether the second worker is still queued on the lock inside the step's
 * entry, and leaves. A worker still queued then takes the lock as a left-over thread, so its first
 * act under the lock is the leftover check, which ends it.
 *
 * <p>Where the step does not run on a program thread (a dedicated scheduler thread), the strategy
 * holds nothing and the program only interrupts two parked workers.
 *
 * <p>Printed: {@code CHECK 1 RESULT pass | <counters>} or {@code CHECK 1 RESULT fail <class>
 * <message> | <counters>}, then {@code THREADS registered=2 alive=<n> <name:state> ...} after
 * joining the workers for at most 10 s. Counters: {@code held} (the step was held), {@code queued}
 * (main saw the second worker queued on the lock), {@code advanced} (the held step saw the generation
 * move on), {@code queuedAtAdvance} (the second worker was still queued on the lock when the held
 * step saw that: the reach indicator), {@code secondSteppedAfterAdvance} (the strategy was asked
 * for a decision on the second worker's thread after the generation moved on: the failure
 * indicator, which must stay absent). Not a JUnit test, so the test stages do not run it.
 */
public final class LeftoverQueuedOnLockStress {

    private LeftoverQueuedOnLockStress() {}

    /** The counters, by name. */
    private static final Map<String, Integer> COUNTERS = new LinkedHashMap<>();

    /** The thread whose scheduling step the strategy holds. */
    private static volatile Thread holdThread;

    /** The second worker. */
    private static volatile Thread second;

    /** Whether the step of {@link #holdThread} is being held. */
    private static volatile boolean held;

    /** The generation in which the step of {@link #holdThread} was held, or -1 before. */
    private static volatile long heldGeneration = -1L;

    /** Whether the workers loop on. */
    private static volatile boolean loop = true;

    /** The two workers, for the final join. */
    private static final Thread[] WORKERS = new Thread[2];

    private static synchronized void count(String name) {
        COUNTERS.merge(name, 1, Integer::sum);
    }

    private static synchronized String snapshot() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> e : COUNTERS.entrySet()) {
            b.append(e.getKey()).append('=').append(e.getValue()).append(' ');
        }
        return b.toString().trim();
    }

    /**
     * Whether a thread is waiting inside the scheduler's step entry for the scheduler lock: one
     * sample of state and stack with a {@code Scheduler.runBody} frame and a lock frame above it.
     *
     * @param t the thread
     * @return whether it is queued on the scheduler lock
     */
    static boolean queuedOnLock(Thread t) {
        ThreadInfo info =
                ManagementFactory.getThreadMXBean().getThreadInfo(t.getId(), Integer.MAX_VALUE);
        if (info == null || info.getThreadState() != Thread.State.WAITING) {
            return false;
        }
        boolean lock = false;
        for (StackTraceElement f : info.getStackTrace()) {
            if (f.getClassName().equals("java.util.concurrent.locks.ReentrantLock")
                    && f.getMethodName().equals("lock")) {
                lock = true;
            }
            if (f.getClassName().equals("org.mpi_sws.jmc.runtime.scheduling.Scheduler")
                    && f.getMethodName().equals("runBody")) {
                return lock;
            }
        }
        return false;
    }

    /** A strategy that holds the step of {@link #holdThread} and delegates every decision. */
    static final class HoldingStrategy implements SchedulingStrategy {

        private final SchedulingStrategy delegate;

        HoldingStrategy(SchedulingStrategy delegate) {
            this.delegate = delegate;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report)
                throws HaltCheckerException {
            delegate.initIteration(iteration, report);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event)
                throws HaltTaskException, HaltExecutionException {
            delegate.updateEvent(event);
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            long hg = heldGeneration;
            if (Thread.currentThread() == second && hg != -1L && Generation.current() != hg) {
                count("secondSteppedAfterAdvance");
            }
            if (Thread.currentThread() == holdThread) {
                holdThread = null;
                long g = Generation.current();
                heldGeneration = g;
                held = true;
                count("held");
                long end = System.nanoTime() + 3_000_000_000L;
                while (Generation.current() == g && System.nanoTime() < end) {
                    Thread.onSpinWait();
                }
                if (Generation.current() != g) {
                    count("advanced");
                    Thread s = second;
                    if (s != null && queuedOnLock(s)) {
                        count("queuedAtAdvance");
                    }
                    Generation.exitIfLeftover();
                }
            }
            return delegate.nextTask();
        }

        @Override
        public void resetIteration(int iteration) {
            delegate.resetIteration(iteration);
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            delegate.teardown(report);
        }
    }

    private static void awaitTrue(BooleanSupplier cond, long millis) {
        long end = System.nanoTime() + millis * 1_000_000L;
        while (!cond.getAsBoolean() && System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }

    private static void program() {
        Runnable body = () -> {
            for (int i = 0; i < 100_000 && loop; i++) {
                JmcRuntime.yield();
            }
        };
        JmcThread w1 = new JmcThread(body);
        JmcThread w2 = new JmcThread(body);
        WORKERS[0] = w1;
        WORKERS[1] = w2;
        w1.start();
        w2.start();
        // Main holds the turn here: both workers wait for theirs.
        second = w2;
        holdThread = w1;
        w1.interrupt();
        awaitTrue(() -> held, 2_000L);
        w2.interrupt();
        awaitTrue(() -> queuedOnLock(w2), 2_000L);
        if (queuedOnLock(w2)) {
            count("queued");
        }
        loop = false;
    }

    /**
     * Runs one check of one iteration under the random strategy (seed 0) wrapped by the holding
     * strategy, and prints the result and thread lines.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        String result;
        try {
            JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                    .strategyType("random")
                    .strategyConstructor(
                            c -> new HoldingStrategy(new RandomSchedulingStrategy(0L, "build/jmc-report")))
                    .numIterations(1)
                    .seed(0L)
                    .reportPath("build/jmc-report")
                    .build();
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(
                    "LeftoverQueuedOnLockStress", LeftoverQueuedOnLockStress::program));
            result = "pass";
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null && c.getCause() != c) {
                c = c.getCause();
            }
            result = "fail " + c.getClass().getName() + " "
                    + String.valueOf(c.getMessage()).replace('\n', ' ');
        }
        System.out.println("CHECK 1 RESULT " + result + " | " + snapshot());
        long end = System.currentTimeMillis() + 10_000L;
        StringBuilder names = new StringBuilder();
        int alive = 0;
        for (Thread t : WORKERS) {
            if (t == null) {
                continue;
            }
            try {
                t.join(Math.max(1L, end - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (t.isAlive()) {
                alive++;
                names.append(' ').append(t.getName()).append(':').append(t.getState());
            }
        }
        System.out.println("THREADS registered=2 alive=" + alive + names);
        System.out.flush();
        System.exit(result.equals("pass") ? 0 : 1);
    }
}
