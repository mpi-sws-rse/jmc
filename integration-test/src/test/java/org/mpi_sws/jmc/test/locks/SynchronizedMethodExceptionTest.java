package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Exceptions thrown by the body of a {@code synchronized} method. The agent moves the body to an
 * unsynchronized copy and generates a wrapper that acquires the monitor, calls the copy and
 * releases the monitor; if the copy throws, the wrapper stores the exception in a local slot,
 * releases the monitor and rethrows the exception. Every row checks that the caller catches the
 * very object that the body threw, and that a second thread and then the main thread complete a
 * call of another synchronized method of the same kind (instance or static).
 *
 * <p>Two rows reproduce a defect: {@link #instanceNoParametersRandom()} and {@link
 * #instanceNoParametersTrust()}. For an instance method without parameters, a wrapper that takes
 * the number of parameters as the slot of the exception overwrites the receiver (slot 0). The
 * release then looks up the lock of the exception object, finds none and fails with a {@code
 * NullPointerException}: the exception of the program is lost and the monitor stays held.
 *
 * <p>Four rows are guards of exception propagation and argument forwarding; they pass with that
 * defect too: {@link #instanceIntRandom()}, {@link #instanceLongDoubleRandom()}, {@link
 * #staticNoParametersRandom()} and {@link #staticLongRandom()}. What they do not establish:
 *
 * <ul>
 *   <li>That the slot of the exception is disjoint from the slots of the parameters. The body
 *       checks its arguments before the wrapper stores the exception, so an overwritten parameter
 *       goes unnoticed.
 *   <li>For the static rows, mutual exclusion of static synchronized methods. The wrapper of a
 *       static method registers a new lock for the class on every call, so the later entries do
 *       not show that the failing call released its lock; only the equal numbers of acquisitions
 *       and releases show it.
 * </ul>
 *
 * <p>In the instance rows all calls use the lock of one object, and a lock that stays held cannot
 * go unnoticed: a run that does not end is stopped by a time limit, and a run in which main is
 * stopped before its end is seen by comparing the executions started and completed. Under the
 * random strategy the acquisitions and releases are counted too.
 */
@JmcIgnoreInstrumentation
public class SynchronizedMethodExceptionTest {

    /** Iteration budget of each check; the random strategy uses all of it. */
    private static final int ITERATIONS = 20;

    /** Time limit of each check; a check that exceeds it fails. */
    private static final Duration LIMIT = Duration.ofSeconds(120);

    /** The one exception object of all rows, so that identity can be asserted. */
    private static final IllegalStateException THROWN =
            new IllegalStateException("thrown inside the synchronized method");

    /** The object that every failing method of the program throws. */
    static IllegalStateException thrown() {
        return THROWN;
    }

    /** The test program for one method shape; counts the executions started and completed. */
    @JmcIgnoreInstrumentation
    private static final class Scenario {
        /** Calls the synchronized method that throws. */
        private final Consumer<SynchronizedMethodExceptionProgram> failing;
        /** Calls the synchronized method that counts its entries and returns normally. */
        private final BiConsumer<SynchronizedMethodExceptionProgram, int[]> entering;
        /** Executions that began. */
        private int started;
        /** Executions in which main passed all assertions and reached its end. */
        private int completed;

        /**
         * Creates the scenario of one method shape.
         *
         * @param failing calls the synchronized method that throws
         * @param entering calls the synchronized method that increments {@code entries[0]}
         */
        Scenario(
                Consumer<SynchronizedMethodExceptionProgram> failing,
                BiConsumer<SynchronizedMethodExceptionProgram, int[]> entering) {
            this.failing = failing;
            this.entering = entering;
        }

        /** One execution; its assertions fail in the main task, which the checker reports. */
        void run() {
            started++;
            SynchronizedMethodExceptionProgram program = new SynchronizedMethodExceptionProgram();
            Throwable caught = null;
            try {
                failing.accept(program);
            } catch (Throwable e) {
                caught = e;
            }
            assertSame(THROWN, caught, "the caller must catch the exception of the body");
            int[] entries = new int[1];
            program.runInThread(() -> entering.accept(program, entries));
            assertEquals(1, entries[0], "the second thread must enter the monitor");
            entering.accept(program, entries);
            assertEquals(2, entries[0], "the main thread must enter the monitor again");
            completed++;
        }

        /** Runs the checker on this scenario; fails if it does not end within the limit. */
        JmcModelCheckerReport check(JmcCheckerConfiguration config) {
            return assertTimeoutPreemptively(
                    LIMIT,
                    () ->
                            new JmcModelChecker(config)
                                    .check(
                                            new JmcFunctionalTestTarget(
                                                    "synchronized-method-exception", this::run)));
        }
    }

    /**
     * Forwards to a strategy and checks at the end of each iteration that every monitor was
     * released as often as it was acquired. Not instrumented: it runs on the scheduler's side.
     */
    @JmcIgnoreInstrumentation
    private static final class MonitorCounting implements SchedulingStrategy {
        /** The strategy that makes all the choices. */
        private final SchedulingStrategy inner;
        /** Per monitor of the current iteration: acquisitions minus releases. */
        private final Map<Object, Integer> held = new IdentityHashMap<>();
        /** Acquisitions over all iterations. */
        private int acquired;
        /** Releases over all iterations. */
        private int released;
        /** Iterations at whose end some monitor had unequal acquisitions and releases. */
        private int unbalancedIterations;

        /**
         * Wraps a strategy.
         *
         * @param inner the strategy to forward to
         */
        MonitorCounting(SchedulingStrategy inner) {
            this.inner = inner;
        }

        /** Starts the per-monitor counts of the iteration at zero, then forwards. */
        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report)
                throws HaltCheckerException {
            held.clear();
            inner.initIteration(iteration, report);
        }

        /** Counts an acquisition or a release of a monitor, then forwards the event. */
        @Override
        public void updateEvent(JmcRuntimeEvent event)
                throws HaltTaskException, HaltExecutionException {
            if (event.getType() == JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT) {
                Object monitor = event.getParam("instance");
                held.merge(monitor, 1, Integer::sum);
                acquired++;
            } else if (event.getType() == JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT) {
                Object monitor = event.getParam("instance");
                held.merge(monitor, -1, Integer::sum);
                released++;
            }
            inner.updateEvent(event);
        }

        /** Forwards; the choice is the one of the inner strategy. */
        @Override
        public SchedulingChoice<?> nextTask() {
            return inner.nextTask();
        }

        /** Records whether the iteration left a monitor unbalanced, then forwards. */
        @Override
        public boolean runsTasksAfterMain() {
            return inner.runsTasksAfterMain();
        }

        @Override
        public void resetIteration(int iteration) {
            if (held.values().stream().anyMatch(count -> count != 0)) {
                unbalancedIterations++;
            }
            inner.resetIteration(iteration);
        }

        /** Forwards. */
        @Override
        public void teardown(JmcModelCheckerReport report) {
            inner.teardown(report);
        }
    }

    /**
     * Checks one method shape under the random strategy: every execution completes, and each has
     * three acquisitions and three releases, balanced per monitor.
     *
     * @param failing calls the synchronized method that throws
     * @param entering calls the synchronized method that increments {@code entries[0]}
     * @throws JmcCheckerException if the checker fails
     */
    private static void checkRandom(
            Consumer<SynchronizedMethodExceptionProgram> failing,
            BiConsumer<SynchronizedMethodExceptionProgram, int[]> entering)
            throws JmcCheckerException {
        Scenario scenario = new Scenario(failing, entering);
        MonitorCounting[] counting = new MonitorCounting[1];
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(ITERATIONS)
                        .seed(1L)
                        .strategyConstructor(
                                c -> {
                                    try {
                                        counting[0] =
                                                new MonitorCounting(
                                                        SchedulingStrategyFactory
                                                                .createSchedulingStrategy(
                                                                        "random", c));
                                    } catch (Exception e) {
                                        throw new IllegalStateException(e);
                                    }
                                    return counting[0];
                                })
                        .build();
        scenario.check(config);
        assertEquals(ITERATIONS, scenario.started, "executions started");
        assertEquals(ITERATIONS, scenario.completed, "executions in which main reached its end");
        // Each execution enters three times: the failing call, the second thread, main again.
        assertEquals(3 * ITERATIONS, counting[0].acquired, "acquisitions of the monitor");
        assertEquals(3 * ITERATIONS, counting[0].released, "releases of the monitor");
        assertEquals(
                0, counting[0].unbalancedIterations, "iterations that left a monitor unbalanced");
    }

    /** Reproduces the defect: instance method without parameters, random strategy. */
    @Test
    public void instanceNoParametersRandom() throws JmcCheckerException {
        checkRandom(
                SynchronizedMethodExceptionProgram::fail,
                SynchronizedMethodExceptionProgram::enter);
    }

    /** Guard: instance method with an {@code int} (one parameter slot). */
    @Test
    public void instanceIntRandom() throws JmcCheckerException {
        checkRandom(p -> p.failInt(7), SynchronizedMethodExceptionProgram::enter);
    }

    /** Guard: instance method with a {@code long} and a {@code double} (two slots each). */
    @Test
    public void instanceLongDoubleRandom() throws JmcCheckerException {
        checkRandom(
                p -> p.failLongDouble(Long.MAX_VALUE, 0.5),
                SynchronizedMethodExceptionProgram::enter);
    }

    /** Guard: static method without parameters; the release is shown only by the counts. */
    @Test
    public void staticNoParametersRandom() throws JmcCheckerException {
        checkRandom(
                p -> SynchronizedMethodExceptionProgram.failStatic(),
                (p, entries) -> SynchronizedMethodExceptionProgram.enterStatic(entries));
    }

    /** Guard: static method with a {@code long}; the release is shown only by the counts. */
    @Test
    public void staticLongRandom() throws JmcCheckerException {
        checkRandom(
                p -> SynchronizedMethodExceptionProgram.failStaticLong(Long.MAX_VALUE),
                (p, entries) -> SynchronizedMethodExceptionProgram.enterStatic(entries));
    }

    /**
     * Reproduces the defect: instance method without parameters, trust strategy. The monitor is
     * never contended here, so exploration ends before the iteration budget.
     */
    @Test
    public void instanceNoParametersTrust() throws JmcCheckerException {
        Scenario scenario =
                new Scenario(
                        SynchronizedMethodExceptionProgram::fail,
                        SynchronizedMethodExceptionProgram::enter);
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                        .numIterations(ITERATIONS)
                        .seed(1L)
                        .build();
        JmcModelCheckerReport report = scenario.check(config);
        assertTrue(scenario.started > 0, "no execution was started");
        assertTrue(scenario.started < ITERATIONS, "the exploration did not end by itself");
        assertEquals(
                scenario.started, scenario.completed, "executions in which main reached its end");
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }
}
