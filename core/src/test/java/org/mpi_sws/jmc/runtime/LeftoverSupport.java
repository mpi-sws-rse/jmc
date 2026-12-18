package org.mpi_sws.jmc.runtime;

import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;
import org.mpi_sws.jmc.strategies.tracker.Tracker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntConsumer;

/**
 * Shared support for the tests of leftover threads: a recording strategy with a fixed schedule, a
 * runner that runs a check on a daemon thread with a bound, and bounded waits.
 *
 * <p>The strategy picks the task with the highest id, except while {@link RecStrategy#preferMain} is
 * set, when it picks the main task (id 1). A test body sets that flag right before the access at
 * which a thread is to stay parked when the iteration ends, so that main resumes and ends the
 * iteration while the thread is parked there.
 */
public final class LeftoverSupport {

    /** Bound of every wait of the tests, in milliseconds. */
    public static final long BOUND_MS = 10_000L;

    /** Owner name of the explicit read and write events the tests make. */
    public static final String OWNER = "org/mpi_sws/jmc/runtime/LeftoverSupport";

    /** Object whose field the explicit events access. */
    public static final Object FIELD_HOLDER = new Object();

    private LeftoverSupport() {}

    /**
     * Makes a yielding read event: the calling task parks until it is scheduled again.
     */
    public static void parkedRead() {
        JmcRuntimeUtils.readEvent(OWNER, "x", "I", FIELD_HOLDER);
    }

    /**
     * Waits for a latch within the bound.
     *
     * @param l the latch
     * @return {@code true} if the latch was released within the bound
     */
    public static boolean await(CountDownLatch l) {
        try {
            return l.await(BOUND_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Joins a thread within the bound (the JVM's join, not a JMC join).
     *
     * @param t the thread
     * @return {@code true} if the thread ended within the bound
     */
    public static boolean joinBounded(Thread t) {
        try {
            t.join(BOUND_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return !t.isAlive();
    }

    /**
     * Waits until a thread has ended or waits (parked) within the bound.
     *
     * @param t the thread
     */
    public static void awaitIdleOrDead(Thread t) {
        long deadline = System.currentTimeMillis() + BOUND_MS;
        while (t.isAlive() && t.getState() != Thread.State.WAITING
                && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
        }
    }

    /**
     * Names a throwable for a record: its simple class name.
     *
     * @param t the throwable
     * @return the simple class name
     */
    public static String name(Throwable t) {
        return t.getClass().getSimpleName();
    }

    /** A recorded event: the iteration it was posted in, its type, its task id and parameters. */
    public static final class Rec {
        public final int iteration;
        public final JmcRuntimeEvent.Type type;
        public final Long taskId;
        public final Map<String, Object> params;

        Rec(int iteration, JmcRuntimeEvent event) {
            this.iteration = iteration;
            this.type = event.getType();
            this.taskId = event.getTaskId();
            this.params = event.getParams();
        }

        /**
         * Tells whether this event names the task id, as its task or in a parameter.
         *
         * @param id the task id
         * @return {@code true} if the event names it
         */
        public boolean names(Long id) {
            if (id.equals(taskId)) {
                return true;
            }
            if (params != null) {
                for (Object v : params.values()) {
                    if (id.equals(v)) {
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public String toString() {
            return iteration + " " + type + " " + taskId;
        }
    }

    /** Recording strategy with the fixed schedule described above. */
    public static final class RecStrategy extends TrackActiveTasksStrategy {
        /** Set by a test body: pick the main task while it is active. */
        public volatile boolean preferMain;
        /** The iteration in progress. */
        public volatile int iteration = -1;
        /** The generation seen when iteration 0 began. */
        public volatile long generationAtStart = -1L;
        /** The generation seen at every iteration reset, in order. */
        public final List<Long> generationAtReset = Collections.synchronizedList(new ArrayList<>());
        /** The generation seen at the tear-down. */
        public volatile long generationAtTeardown = -1L;
        /** Every event posted, in order. */
        public final List<Rec> events = Collections.synchronizedList(new ArrayList<>());
        /** Called with every event before the strategy handles it, on the posting thread; may be null. */
        public volatile java.util.function.Consumer<JmcRuntimeEvent> onEvent;

        /** A strategy with the default trackers (executors are shut down at every reset). */
        public RecStrategy() {
            super();
        }

        /**
         * A strategy with the given trackers.
         *
         * @param trackers the trackers
         */
        public RecStrategy(List<Tracker> trackers) {
            super(trackers);
        }

        /**
         * A strategy that tracks tasks only: no reset shuts an executor down.
         *
         * @return the strategy
         */
        public static RecStrategy withoutExecutors() {
            return new RecStrategy(List.of(new TrackTasks()));
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            super.initIteration(iteration, report);
            if (iteration == 0) {
                generationAtStart = Generation.current();
            }
            this.iteration = iteration;
            preferMain = false;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            events.add(new Rec(iteration, event));
            java.util.function.Consumer<JmcRuntimeEvent> hook = onEvent;
            if (hook != null) {
                hook.accept(event);
            }
            super.updateEvent(event);
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            Set<Long> active = getActiveTasks();
            if (active.isEmpty()) {
                return null;
            }
            if (preferMain && active.contains(1L)) {
                return SchedulingChoice.task(1L);
            }
            return SchedulingChoice.task(Collections.max(active));
        }

        @Override
        public void resetIteration(int iteration) {
            generationAtReset.add(Generation.current());
            preferMain = false;
            super.resetIteration(iteration);
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            generationAtTeardown = Generation.current();
            super.teardown(report);
        }

        /**
         * Returns the events of an iteration that name a task id.
         *
         * @param iteration the iteration
         * @param id the task id
         * @return the events
         */
        public List<Rec> eventsNaming(int iteration, Long id) {
            List<Rec> out = new ArrayList<>();
            synchronized (events) {
                for (Rec r : events) {
                    if (r.iteration == iteration && r.names(id)) {
                        out.add(r);
                    }
                }
            }
            return out;
        }
    }

    /**
     * Runs one check on a daemon thread and waits for it within a bound.
     *
     * @param iterations the number of iterations
     * @param strategy the strategy
     * @param body the program; it gets the iteration number
     * @return {@code null} if the check passed, the throwable it ended with otherwise, or a {@link
     *     TimeoutException} if it did not end within the bound
     */
    public static Throwable runCheck(int iterations, RecStrategy strategy, IntConsumer body) {
        JmcModelChecker checker;
        try {
            checker = new JmcModelChecker(
                    new JmcCheckerConfiguration.Builder()
                            .numIterations(iterations)
                            .strategyConstructor(c -> strategy)
                            .build());
        } catch (Exception e) {
            return e;
        }
        ExecutorService runner =
                Executors.newSingleThreadExecutor(
                        r -> {
                            Thread t = new Thread(r, "leftover-test-checker");
                            t.setDaemon(true);
                            return t;
                        });
        try {
            Future<?> f =
                    runner.submit(
                            () -> {
                                checker.check(
                                        new JmcFunctionalTestTarget(
                                                "leftover", () -> body.accept(strategy.iteration)));
                                return null;
                            });
            try {
                f.get(6 * BOUND_MS, TimeUnit.MILLISECONDS);
                return null;
            } catch (java.util.concurrent.ExecutionException e) {
                return e.getCause();
            } catch (TimeoutException e) {
                return e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return e;
            }
        } finally {
            runner.shutdown();
        }
    }

    /**
     * Returns the innermost cause of a throwable.
     *
     * @param t the throwable
     * @return its innermost cause, or {@code null} for {@code null}
     */
    public static Throwable root(Throwable t) {
        Throwable c = t;
        while (c != null && c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c;
    }
}
