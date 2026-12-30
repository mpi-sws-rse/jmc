package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.Set;
import java.util.TreeSet;

/**
 * {@code MpProcess.checkpoint} has no effect on a shared-memory program under {@code trust} (plan/ind/cav/DESIGN-A.md
 * 2.3). Expected, for the programs of {@code features/TrustInitialValueReadTest} with and without calls at every
 * position: one location, 2 executions, values {0, 1} (lines 65-66 there); two locations, 3 executions, pairs
 * 0,0 0,1 1,1 (lines 117-118 there); and no {@code MP_CHECKPOINT_EVENT}. {@code trust} drops an event type it does not
 * know without an error, so the counts alone would not show a raised event: the strategy is watched.
 */
public class CheckpointTrustTest {

    /** Shared memory. */
    static final class Cell {
        int x;
        int y;
    }

    /** The trust strategy, counting the checkpoint events it receives. */
    @JmcIgnoreInstrumentation
    static final class Watched extends TrustStrategy {
        private int checkpoints;

        Watched(SchedulingStrategyConfiguration c) {
            super(c.getSeed(), c.getTrustSchedulingPolicy(), false, "build/test-results/checkpoint-trust",
                    c.getSolver());
        }

        @Override
        public synchronized void updateEvent(JmcRuntimeEvent event) {
            if (event.getType() == JmcRuntimeEvent.Type.MP_CHECKPOINT_EVENT) {
                checkpoints++;
            }
            super.updateEvent(event);
        }

        /** Runs the program under a watched strategy. Here, not in the test class: that one is instrumented. */
        static void check(int executions, JmcFunctionalTestTarget.Target program) throws Exception {
            CheckpointStates.at(false);
            Watched[] w = new Watched[1];
            JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                    .strategyType("trust").strategyConstructor(c -> w[0] = new Watched(c)).numIterations(100_000)
                    .seed(1L).reportPath("build/test-results/checkpoint-trust").build())
                    .check(new JmcFunctionalTestTarget("checkpoint-trust", program));
            assertEquals(executions, report.getTotalIterations(), "executions");
            assertEquals(0, w[0].checkpoints, "checkpoint events");
        }
    }

    private static void joinAll(Thread... threads) {
        try {
            for (Thread t : threads) {
                t.join();
            }
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    private static Set<Integer> oneLocation(boolean on) throws Exception {
        Set<Integer> seen = new TreeSet<>();
        Watched.check(2, () -> {
            CheckpointStates.at(on);
            Cell c = new Cell();
            int[] r = {-1};
            Thread writer = new Thread(() -> {
                CheckpointStates.at(on);
                c.x = 1;
                CheckpointStates.at(on);
            });
            Thread reader = new Thread(() -> {
                CheckpointStates.at(on);
                r[0] = c.x;
                CheckpointStates.at(on);
            });
            CheckpointStates.at(on);
            writer.start();
            CheckpointStates.at(on);
            reader.start();
            CheckpointStates.at(on);
            joinAll(writer, reader);
            CheckpointStates.at(on);
            seen.add(r[0]);
        });
        return seen;
    }

    private static Set<String> twoLocations(boolean on) throws Exception {
        Set<String> seen = new TreeSet<>();
        Watched.check(3, () -> {
            CheckpointStates.at(on);
            Cell c = new Cell();
            int[] r = {-1, -1};
            Thread writer = new Thread(() -> {
                CheckpointStates.at(on);
                c.x = 1;
                CheckpointStates.at(on);
                c.y = 1;
                CheckpointStates.at(on);
            });
            Thread reader = new Thread(() -> {
                CheckpointStates.at(on);
                r[0] = c.y;
                CheckpointStates.at(on);
                r[1] = c.x;
                CheckpointStates.at(on);
            });
            writer.start();
            CheckpointStates.at(on);
            reader.start();
            joinAll(writer, reader);
            CheckpointStates.at(on);
            seen.add(r[0] + "," + r[1]);
        });
        return seen;
    }

    @Test
    void trust_oneLocation_sameExecutions() throws Exception {
        assertEquals(Set.of(0, 1), oneLocation(false), "without checkpoints");
        assertEquals(Set.of(0, 1), oneLocation(true), "with checkpoints");
    }

    @Test
    void trust_twoLocations_sameExecutions() throws Exception {
        assertEquals(Set.of("0,0", "0,1", "1,1"), twoLocations(false), "without checkpoints");
        assertEquals(Set.of("0,0", "0,1", "1,1"), twoLocations(true), "with checkpoints");
    }
}
