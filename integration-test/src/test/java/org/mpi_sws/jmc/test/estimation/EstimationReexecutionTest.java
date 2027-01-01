package org.mpi_sws.jmc.test.estimation;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.JmcInvalidStrategyException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.test.estimation.ReexecutionProgram.Run;

/**
 * The re-execution path of the estimation strategies: an estimator that has picked a revisit
 * answers with a block-execution choice, all tasks of the execution are stopped, main last, and the
 * program runs again.
 *
 * <p>The threads are looked at when main leaves the program, before the checker resets the runtime:
 * the reset releases every waiting thread, so later nothing shows a thread that was not stopped.
 *
 * <p>Nothing is required of the number of re-executions that the estimators ask for: it depends on
 * what they draw. That three or more threads are unfinished when the execution is stopped is covered by a
 * seeded random strategy, for which the test asks for the re-executions. Static fields are not
 * covered.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class EstimationReexecutionTest {

    /** The number of trials asked for; a re-execution is not counted as one. */
    private static final int TRIALS = 20;

    /** The time that the threads have to end after main has left the program, in milliseconds. */
    private static final long END_MILLIS = 5000;

    /** Records the re-executions that the strategy asks for. It is not replayable. */
    @JmcIgnoreInstrumentation
    private static final class Recording implements SchedulingStrategy {
        private final SchedulingStrategy delegate;
        private final List<Run> runs;

        /** Whether to stop every other execution as soon as three threads are unfinished. */
        private final boolean stopAtThree;

        private final List<Run> blocked = new ArrayList<>();
        private final List<Integer> unfinished = new ArrayList<>();
        private int askedAtAnEvent;

        /** Re-executions asked for after main has run to its end: these executions are completed. */
        private int askedAtTheEnd;

        private Recording(SchedulingStrategy delegate, List<Run> runs, boolean stopAtThree) {
            this.delegate = delegate;
            this.runs = runs;
            this.stopAtThree = stopAtThree;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report)
                throws HaltCheckerException {
            delegate.initIteration(iteration, report);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event)
                throws HaltTaskException, HaltExecutionException {
            try {
                delegate.updateEvent(event);
            } catch (HaltExecutionException e) {
                askedAtAnEvent += e.isReexecutionNeeded() ? 1 : 0;
                throw e;
            }
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            SchedulingChoice<?> choice =
                    stopAtThree
                                    && runs.size() % 2 == 1
                                    && runs.get(runs.size() - 1).unfinished() >= 3
                            ? SchedulingChoice.blockExecution()
                            : delegate.nextTask();
            if (choice != null && choice.isBlockExecution()) {
                Run run = runs.get(runs.size() - 1);
                if (run.isMainDone() && run.bodiesDone() == ReexecutionProgram.THREADS) {
                    askedAtTheEnd++;
                } else {
                    blocked.add(run);
                    unfinished.add(run.unfinished());
                }
            }
            return choice;
        }

        @Override
        public boolean runsTasksAfterMain() {
            return delegate.runsTasksAfterMain();
        }

        @Override
        public boolean needsAnEventInEachStep() {
            return delegate.needsAnEventInEachStep();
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

    @ParameterizedTest
    @CsvSource({
        "testor, FIFO",
        "testor, LIFO",
        "trust-estimation, FIFO",
        "trust-estimation, LIFO",
        "wg-trust-estimation, FIFO",
        "wg-trust-estimation, LIFO"
    })
    void allThreadsAreStoppedAndTheNextExecutionStartsClean(
            String strategy, TrustStrategy.SchedulingPolicy policy) throws Exception {
        check(strategy, policy, false);
    }

    /** The test stops every other execution as soon as three threads are unfinished. */
    @Test
    void threeUnfinishedThreads() throws Exception {
        Recording r = check("random", TrustStrategy.SchedulingPolicy.FIFO, true);
        // In some random orders three threads are never unfinished at the same time.
        assertTrue(r.blocked.size() >= TRIALS / 2, "executions stopped: " + r.blocked.size());
        assertTrue(r.unfinished.stream().allMatch(n -> n >= 3), "unfinished: " + r.unfinished);
    }

    /** Checks the program under the strategy, and what holds for every re-execution. */
    private static Recording check(
            String strategy, TrustStrategy.SchedulingPolicy policy, boolean stopAtThree)
            throws Exception {
        List<Run> runs = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Recording[] recording = new Recording[1];
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(TRIALS)
                        .seed(1L)
                        .schedulingPolicy(policy)
                        .strategyConstructor(
                                c -> {
                                    try {
                                        recording[0] =
                                                new Recording(
                                                        SchedulingStrategyFactory
                                                                .createSchedulingStrategy(
                                                                        strategy, c),
                                                        runs,
                                                        stopAtThree);
                                        return recording[0];
                                    } catch (JmcInvalidStrategyException e) {
                                        throw new IllegalStateException(e);
                                    }
                                })
                        .build();
        JmcModelCheckerReport report =
                new JmcModelChecker(config)
                        .check(
                                new JmcFunctionalTestTarget(
                                        strategy,
                                        () -> {
                                            Long task = JmcRuntime.currentTask();
                                            if (task == null || task != 1L) {
                                                problems.add("start in task " + task);
                                            }
                                            Run run = new Run();
                                            runs.add(run);
                                            try {
                                                ReexecutionProgram.execute(run);
                                            } finally {
                                                // After a first problem, no more waiting.
                                                int alive =
                                                        problems.isEmpty()
                                                                ? run.aliveAfter(END_MILLIS)
                                                                : 0;
                                                if (alive > 0) {
                                                    problems.add(
                                                            alive
                                                                    + " threads not stopped in"
                                                                    + " execution "
                                                                    + (runs.size() - 1));
                                                }
                                            }
                                        }));
        Recording r = recording[0];
        long withSeveral = r.unfinished.stream().filter(n -> n >= 3).count();
        long completed = runs.stream().filter(Run::isMainDone).count();
        System.out.println(
                "OBSERVED " + strategy + " " + policy + " executions=" + runs.size()
                        + " completed=" + completed + " blocked=" + r.blocked.size()
                        + " askedAtAnEvent=" + r.askedAtAnEvent
                        + " askedAtTheEnd=" + r.askedAtTheEnd
                        + " unfinished3+=" + withSeveral + " problems=" + problems);
        assertAll(
                () -> assertNull(report.getErrorMessage(), "the check must end without an error"),
                () -> assertEquals(List.of(), problems, "threads left, or a wrong first task"),
                () ->
                        assertTrue(
                                r.blocked.stream().noneMatch(Run::isMainDone),
                                "a stopped main must not run to its end"),
                () ->
                        assertTrue(
                                runs.stream()
                                        .filter(Run::isMainDone)
                                        .allMatch(
                                                x ->
                                                        x.bodiesDone()
                                                                == ReexecutionProgram.THREADS),
                                "a completed execution has run every thread"),
                () ->
                        assertEquals(
                                runs.size(),
                                completed + r.blocked.size(),
                                "every execution is either completed or stopped"),
                () ->
                        assertEquals(
                                TRIALS
                                        + r.blocked.size()
                                        + r.askedAtAnEvent
                                        + r.askedAtTheEnd,
                                runs.size(),
                                "a re-execution does not count as an iteration"),
                () ->
                        assertEquals(
                                runs.size(),
                                report.getTotalIterations(),
                                "the report counts every execution"));
        return r;
    }
}
