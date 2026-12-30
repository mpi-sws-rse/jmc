package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;
import org.mpi_sws.jmc.test.mp.CheckpointStates;

/**
 * {@code MpProcess.checkpoint} has no effect under {@code jmt}, {@code jmt-well-behaved} and {@code jmt-blocked}, which
 * throw on an event type they do not know (plan/ind/cav/DESIGN-A.md 2.3). Expected with and without calls at every
 * position: no failure, no {@code MP_CHECKPOINT_EVENT}, and these executions:
 *
 * <pre>
 * increments        jmt 2, blocked 2, well-behaved 2   JmtAtomicTest.incrementsAreNotLost; well-behaved by hand
 * publishes         jmt 2, blocked 2, well-behaved 2   JmtAtomicTest.compareAndSetPublishes; well-behaved by hand
 * storeBuffering    well-behaved 1                     JmtWellBehavedTest.storeBufferingPlain
 * oppositeMonitors  blocked 4                          JmtBlockedTest.twoMonitorsInOppositeOrders
 * </pre>
 *
 * By hand: in both executions of the first two programs every read reads a write that happens before it (the atomic
 * operations synchronise, and the plain field is read only after the operation that publishes it was seen), and none
 * has a waiting task. The last two programs tell the variants from {@code jmt}. The strategy is watched because a
 * {@code JmcThread} swallows the exception of an event raised in its body. Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class CheckpointJmtTest {

    /** The jmt strategy, counting the checkpoint events it receives. */
    @JmcIgnoreInstrumentation
    static final class Watched extends JmtStrategy {
        int checkpoints;

        /** The strategy the factory makes for {@code name} (SchedulingStrategyFactory). */
        Watched(String name) {
            super(name.equals("jmt-well-behaved"), !name.equals("jmt-blocked"));
        }

        @Override
        public synchronized void updateEvent(JmcRuntimeEvent event) {
            if (event.getType() == JmcRuntimeEvent.Type.MP_CHECKPOINT_EVENT) {
                checkpoints++;
            }
            super.updateEvent(event);
        }
    }

    /** One of the programs. */
    interface Program {
        void run(CheckpointJmtProgram p, boolean on);
    }

    private static void executions(String strategy, int expected, Program program) throws Exception {
        for (boolean on : new boolean[] {false, true}) {
            CheckpointStates.at(false);
            Watched w = new Watched(strategy);
            JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                    .strategyType(strategy).strategyConstructor(c -> w).numIterations(10_000).seed(1L)
                    .reportPath("build/test-results/checkpoint-jmt").build())
                    .check(new JmcFunctionalTestTarget("checkpoint-jmt",
                            () -> program.run(new CheckpointJmtProgram(), on)));
            assertEquals(0, w.checkpoints, "checkpoint events, calls made: " + on);
            assertEquals(expected, report.getTotalIterations(), "executions, calls made: " + on);
        }
    }

    @Test
    public void jmt_increments_sameExecutions() throws Exception {
        executions("jmt", 2, CheckpointJmtProgram::increments);
    }

    @Test
    public void jmt_publishes_sameExecutions() throws Exception {
        executions("jmt", 2, CheckpointJmtProgram::publishes);
    }

    @Test
    public void jmtWellBehaved_increments_sameExecutions() throws Exception {
        executions("jmt-well-behaved", 2, CheckpointJmtProgram::increments);
    }

    @Test
    public void jmtWellBehaved_publishes_sameExecutions() throws Exception {
        executions("jmt-well-behaved", 2, CheckpointJmtProgram::publishes);
    }

    @Test
    public void jmtWellBehaved_storeBuffering_sameExecutions() throws Exception {
        executions("jmt-well-behaved", 1, CheckpointJmtProgram::storeBuffering);
    }

    @Test
    public void jmtBlocked_increments_sameExecutions() throws Exception {
        executions("jmt-blocked", 2, CheckpointJmtProgram::increments);
    }

    @Test
    public void jmtBlocked_publishes_sameExecutions() throws Exception {
        executions("jmt-blocked", 2, CheckpointJmtProgram::publishes);
    }

    @Test
    public void jmtBlocked_oppositeMonitors_sameExecutions() throws Exception {
        executions("jmt-blocked", 4, CheckpointJmtProgram::oppositeMonitors);
    }
}
