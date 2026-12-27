package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;

/**
 * Exits of rewritten {@code synchronized} blocks, nested ones and ones left by an exception: the
 * program sees its exception, and the model releases the monitor exactly once per block. The
 * releases are counted by a strategy that forwards every call to the named strategy and counts,
 * per monitor, the {@link JmcRuntimeEvent.Type#LOCK_RELEASE_EVENT} events it receives in each
 * iteration. Every iteration of these programs runs each block exactly once
 * per task, so the expected count of each monitor is the number of tasks that ran its block;
 * a second release (an exit run again by the block's handler) makes it larger, a missing one
 * smaller. The number of counted iterations is checked as well.
 */
@JmcIgnoreInstrumentation
public class SyncBlockExitTest {

    private static final int ITERATIONS = 20;

    /**
     * Forwards to a strategy and counts the monitor releases of each iteration. Not instrumented:
     * it runs on the scheduler's side.
     */
    @JmcIgnoreInstrumentation
    static final class ReleaseCounting implements SchedulingStrategy {
        private final SchedulingStrategy inner;
        /** Per iteration: the number of releases of each monitor, sorted. */
        final List<List<Integer>> releasesPerIteration = new ArrayList<>();
        private final Map<Object, Integer> releases = new IdentityHashMap<>();

        ReleaseCounting(SchedulingStrategy inner) {
            this.inner = inner;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report)
                throws HaltCheckerException {
            releases.clear();
            inner.initIteration(iteration, report);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event)
                throws HaltTaskException, HaltExecutionException {
            if (event.getType() == JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT) {
                Object monitor = event.getParam("instance");
                releases.merge(monitor, 1, Integer::sum);
            }
            inner.updateEvent(event);
        }

        @Override
        public boolean runsTasksAfterMain() {
            return inner.runsTasksAfterMain();
        }

        @Override
        public boolean needsAnEventInEachStep() {
            return inner.needsAnEventInEachStep();
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            return inner.nextTask();
        }

        @Override
        public void resetIteration(int iteration) {
            List<Integer> counts = new ArrayList<>(releases.values());
            Collections.sort(counts);
            releasesPerIteration.add(counts);
            inner.resetIteration(iteration);
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            inner.teardown(report);
        }
    }

    /** Runs the program under the named strategy with release counting; fails on a hang. */
    private ReleaseCounting run(String strategy, long seed, Consumer<SyncBlockExitProgram> body)
            throws Exception {
        ReleaseCounting[] counting = new ReleaseCounting[1];
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(ITERATIONS)
                        .seed(seed)
                        .strategyConstructor(
                                c -> {
                                    try {
                                        counting[0] =
                                                new ReleaseCounting(
                                                        SchedulingStrategyFactory
                                                                .createSchedulingStrategy(strategy, c));
                                    } catch (Exception e) {
                                        throw new IllegalStateException(e);
                                    }
                                    return counting[0];
                                })
                        .build();
        assertTimeoutPreemptively(
                Duration.ofSeconds(120),
                () ->
                        new JmcModelChecker(config)
                                .check(
                                        new JmcFunctionalTestTarget(
                                                "sync-block-exit",
                                                // created inside the run: its instrumented code needs it
                                                () -> body.accept(new SyncBlockExitProgram()))));
        return counting[0];
    }

    /**
     * Every iteration ran, and in each the monitors were released exactly the given numbers of
     * times (one entry per monitor, sorted).
     */
    private void assertReleases(ReleaseCounting counting, List<Integer> perMonitor, String what) {
        assertEquals(ITERATIONS, counting.releasesPerIteration.size(), what + ": iterations counted");
        for (int i = 0; i < counting.releasesPerIteration.size(); i++) {
            assertEquals(
                    perMonitor,
                    counting.releasesPerIteration.get(i),
                    what + ", iteration " + (i + 1) + ": releases per monitor");
        }
    }

    private void nested(String strategy) throws Exception {
        for (long seed = 1; seed <= 3; seed++) {
            int[] result = new int[1];
            ReleaseCounting c = run(strategy, seed, p -> p.nested(result));
            assertEquals(2, result[0], strategy + " seed " + seed + ": both increments");
            // two monitors, each released once by each of the two tasks
            assertReleases(c, List.of(2, 2), strategy + " seed " + seed);
        }
    }

    @Test
    public void nestedBlocksRandom() throws Exception {
        nested("random");
    }

    @Test
    public void nestedBlocksPct() throws Exception {
        nested("pct");
    }

    private void exceptionInside(String strategy, boolean catchAll) throws Exception {
        for (long seed = 1; seed <= 3; seed++) {
            Object[] seen = new Object[2];
            ReleaseCounting c =
                    run(
                            strategy,
                            seed,
                            p -> {
                                seen[0] = null;
                                seen[1] = null;
                                if (catchAll) {
                                    p.catchAllAroundBlock(seen);
                                } else {
                                    p.exceptionInsideBlock(seen);
                                }
                            });
            String what = strategy + " seed " + seed;
            assertTrue(
                    seen[0] instanceof IllegalStateException
                            && "thrown inside the block".equals(((Throwable) seen[0]).getMessage()),
                    what + ": the program must see its exception, saw " + seen[0]);
            assertEquals("taken", seen[1], what + ": the thread must get the monitor");
            // one monitor: main's block once, the thread's block once
            assertReleases(c, List.of(2), what);
        }
    }

    @Test
    public void exceptionInsideBlockRandom() throws Exception {
        exceptionInside("random", false);
    }

    @Test
    public void exceptionInsideBlockPct() throws Exception {
        exceptionInside("pct", false);
    }

    @Test
    public void catchAllAroundBlockRandom() throws Exception {
        exceptionInside("random", true);
    }

    @Test
    public void catchAllAroundBlockPct() throws Exception {
        exceptionInside("pct", true);
    }
}
