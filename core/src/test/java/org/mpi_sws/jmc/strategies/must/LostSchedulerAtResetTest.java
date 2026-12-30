package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeConfiguration;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * What the check thread latches if a scheduling step has failed: at the reset, and when main's wait ends. The runtime
 * is real, but nobody polls as {@link CutoffRun} does. The step fails because it resumes main, which does not wait.
 */
@Timeout(60)
class LostSchedulerAtResetTest {

    /** Ends each iteration at once. */
    private static final class Engine implements SchedulingStrategy {
        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {}

        @Override
        public void updateEvent(JmcRuntimeEvent event) {}

        @Override
        public SchedulingChoice<?> nextTask() {
            return SchedulingChoice.blockTask(1L);
        }

        @Override
        public void resetIteration(int iteration) {}

        @Override
        public void teardown(JmcModelCheckerReport report) {}
    }

    /**
     * One iteration, reset by the runtime.
     *
     * @param failedStep whether a step fails in it
     * @param beforeReset what the check thread does before the reset
     */
    private static RunControl iteration(boolean failedStep, Consumer<RunControl> beforeReset)
            throws Exception {
        RunControl control = new RunControl(CutoffRun.Options.defaults(), false);
        control.engine(new Engine());
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(control).schedulerTries(1)
                .schedulerTrySleepTimeNanos(0L).build());
        JmcModelCheckerReport report = new JmcModelCheckerReport("build/test-results/jmc-report");
        Thread other = null;
        try {
            JmcRuntime.initIteration(0, report);
            if (failedStep) {
                Long task = JmcRuntime.addNewTask();
                other = new Thread(() -> JmcRuntime.yield(task));
                other.setDaemon(true);
                other.start();
                while (!JmcRuntime.schedulerFailed()) {
                    Thread.sleep(1);
                }
                assertTrue(control.schedulerLost(), "an iteration is open");
            }
            assertNull(control.verdict(), "nothing is latched before");
            beforeReset.accept(control);
            JmcRuntime.resetIteration(0);
            assertFalse(control.schedulerLost(), "no iteration is open");
        } finally {
            JmcRuntime.tearDown(report);
            if (other != null) {
                other.join(10_000);
                assertFalse(other.isAlive(), "the waiting thread has ended");
            }
        }
        return control;
    }

    /** Main ends without a decision, as it does if a failed step wakes it. */
    @Test
    void failedStep_isTheReason() throws Exception {
        assertEquals(Verdict.Reason.SCHEDULER, iteration(true, c -> { }).verdict().reason());
    }

    /** Main's wait after the initialiser is ended from outside; its end is not the fault of the engine either. */
    @Test
    void failedStep_mainsWaitEnds_isTheReason() throws Exception {
        RunControl control = iteration(true, LostSchedulerAtResetTest::endTheWait);
        assertEquals(Verdict.Reason.SCHEDULER, control.verdict().reason());
    }

    /** The end was decided, but the iteration is not counted: steps were skipped in it. */
    @Test
    void failedStep_beforeADecidedEnd_isNotCounted() throws Exception {
        RunControl control = iteration(true, LostSchedulerAtResetTest::decideTheEnd);
        assertEquals(Verdict.Reason.SCHEDULER, control.verdict().reason());
        assertEquals(0, control.complete());
    }

    @Test
    void failedStep_earlierVerdictStays() throws Exception {
        Verdict first = Verdict.unknown(Verdict.Reason.TOOL, "first");
        assertEquals(first, iteration(true, c -> c.latch(first)).verdict());
    }

    @Test
    void noFailedStep_undecidedEndIsAFaultOfTheEngine() throws Exception {
        assertEquals(Verdict.Reason.ENGINE, iteration(false, c -> { }).verdict().reason());
    }

    @Test
    void noFailedStep_decidedEndIsCounted() throws Exception {
        RunControl control = iteration(false, LostSchedulerAtResetTest::decideTheEnd);
        assertNull(control.verdict());
        assertEquals(1, control.complete());
    }

    /** Runs main with an empty initialiser. After a failed step nobody resumes it, so its wait is interrupted. */
    private static void endTheWait(RunControl control) {
        Thread main = Thread.currentThread();
        AtomicBoolean ended = new AtomicBoolean();
        Thread interrupter = new Thread(() -> {
            while (!ended.get()) {
                if (main.getState() == Thread.State.WAITING) {
                    main.interrupt();
                }
                LockSupport.parkNanos(1_000_000);
            }
        });
        interrupter.setDaemon(true);
        interrupter.start();
        try {
            assertThrows(HaltTaskException.class, () -> new InitMain(() -> { }, control).invoke());
        } finally {
            ended.set(true);
            boolean joined = false;
            while (!joined) {
                try {
                    interrupter.join();
                    joined = true;
                } catch (InterruptedException e) {
                    // a late interrupt of the thread above
                }
            }
            Thread.interrupted();
        }
    }

    private static void decideTheEnd(RunControl control) {
        control.initialised();
        assertEquals(Long.valueOf(1L), control.nextTask().getTaskId());
    }
}
