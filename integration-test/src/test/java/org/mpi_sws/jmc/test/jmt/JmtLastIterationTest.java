package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of the strategy {@code jmt} on a failure found in the last iteration the checker
 * performs: the last of the iteration budget, or the one that reaches the timeout. The strategy
 * reports the failure of a run when the next run starts; after the last run it has to report
 * when the checker ends.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtLastIterationTest {

    /** The number of runs of the program in the last check. */
    private int runs;

    /** The last run of the program in the last check that ended with an assertion failure. */
    private int failedRun;

    private JmcModelCheckerReport check(
            JmcCheckerConfiguration.Builder config, Consumer<JmtLastIterationProgram> program)
            throws Exception {
        runs = 0;
        failedRun = 0;
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "last-iteration",
                        () -> {
                            runs++;
                            try {
                                program.accept(new JmtLastIterationProgram());
                            } catch (AssertionError e) {
                                failedRun = runs;
                                throw e;
                            }
                        });
        JmcModelChecker checker = new JmcModelChecker(config.seed(1L).build());
        return assertTimeoutPreemptively(Duration.ofSeconds(60), () -> checker.check(target));
    }

    private static JmcCheckerConfiguration.Builder budget(int iterations) {
        return new JmcCheckerConfiguration.Builder().strategyType("jmt").numIterations(iterations);
    }

    private boolean fails(
            JmcCheckerConfiguration.Builder config, Consumer<JmtLastIterationProgram> program)
            throws Exception {
        try {
            check(config, program);
            return false;
        } catch (JmcCheckerException e) {
            assertTrue(String.valueOf(e.getMessage()).contains("Assertion error"), e.toString());
            return true;
        }
    }

    @Test
    public void failureOfTheOnlyIterationOfTheBudgetIsReported() throws Exception {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(budget(1), JmtLastIterationProgram::fails));
        assertTrue(String.valueOf(thrown.getMessage()).contains("always"), thrown.toString());
    }

    /** The smallest budget with which the check of a program fails; 0 if none up to 20. */
    private int smallestFailingBudget(Consumer<JmtLastIterationProgram> program) throws Exception {
        for (int iterations = 1; iterations <= 20; iterations++) {
            if (fails(budget(iterations), program)) {
                return iterations;
            }
        }
        return 0;
    }

    /**
     * The strategy asks for all runs of a request before it looks at their failures. The check
     * must not end without error because the budget ends before the last run of the request.
     */
    @Test
    public void failureIsReportedIfTheBudgetEndsBeforeTheOtherRuns() throws Exception {
        assertTrue(fails(budget(1), JmtLastIterationProgram::failsAfterRace));
        assertEquals(1, runs);
        // The failure of an earlier run than the last one.
        assertTrue(fails(budget(2), JmtLastIterationProgram::failsAfterRaceOfThree));
        assertEquals(2, runs);
    }

    /**
     * The failure of the first run of a request is kept over a second run that does not fail,
     * when the budget ends before the further runs of the request: the explorer does not have
     * the request then and cannot report the failure itself.
     */
    @Test
    public void failureOfAnEarlierRunIsKeptOverARunThatPasses() throws Exception {
        List<Integer> last = new ArrayList<>();
        check(budget(10000), p -> last.add(p.lastOfThree()));
        // All runs are of one request: the program has no read that is not volatile.
        assertEquals(6, last.size(), "runs: " + last);
        int first = last.get(0);
        assertTrue(first != last.get(1), "the first two runs end alike: " + last);
        Consumer<JmtLastIterationProgram> failsInFirstRun =
                p -> {
                    if (p.lastOfThree() == first) {
                        throw new AssertionError("last write " + first);
                    }
                };
        assertTrue(fails(budget(2), failsInFirstRun));
        assertEquals(2, runs, "runs with the budget 2");
        assertEquals(1, failedRun, "the run that failed");
    }

    /**
     * One of the two orders fails. Whichever run it is, the budget that ends with that run finds
     * the failure; for one of the two programs it is not the first run.
     */
    @Test
    public void failureOfTheLastOfSeveralIterationsIsReported() throws Exception {
        int last = 0;
        for (int failing : new int[] {0, 1}) {
            int first = smallestFailingBudget(p -> p.failsInOneOrder(failing));
            assertTrue(first > 0, "no failure found for " + failing);
            assertEquals(first, runs, "runs of the program with the budget " + first);
            assertEquals(first, failedRun, "the run that failed");
            last = Math.max(last, first);
        }
        assertTrue(last > 1, "the failing run is the first for both programs");
    }

    /**
     * Whether the failing execution is one of the program is decided by further runs. The
     * smallest budget that finds the failure is the number of runs the decision needs: the
     * failure is reported when the checker ends, without another iteration.
     */
    @Test
    public void failureDecidedInTheLastIterationIsReported() throws Exception {
        int first = smallestFailingBudget(JmtLastIterationProgram::failsInSomeExecutions);
        assertTrue(first > 1, "the smallest budget with the failure: " + first);
        assertEquals(first, runs);
    }

    /** An error of the strategy itself in the last iteration, in both modes. */
    @Test
    public void errorOfTheStrategyInTheLastIterationIsReported() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-well-behaved"}) {
            JmcCheckerConfiguration.Builder config =
                    new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(1);
            JmcCheckerException thrown =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> check(config, JmtLastIterationProgram::leavesThread),
                            strategy);
            assertTrue(
                    String.valueOf(thrown.getMessage()).contains("to be joined"),
                    strategy + ": " + thrown);
        }
    }

    @Test
    public void failureOfTheIterationThatReachesTheTimeoutIsReported() throws Exception {
        JmcCheckerConfiguration.Builder config =
                new JmcCheckerConfiguration.Builder().strategyType("jmt").timeout(1L);
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(config, JmtLastIterationProgram::failsLate));
        assertTrue(String.valueOf(thrown.getMessage()).contains("always"), thrown.toString());
    }

    /** The execution of the last iteration is counted, and the check ends without error. */
    @Test
    public void budgetEndsTheCheckingIfTheLastExecutionDoesNotFail() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-well-behaved"}) {
            JmcModelCheckerReport report =
                    check(
                            new JmcCheckerConfiguration.Builder()
                                    .strategyType(strategy)
                                    .numIterations(1),
                            JmtLastIterationProgram::passes);
            assertEquals(1, report.getTotalIterations(), strategy);
            assertEquals(null, report.getErrorMessage(), strategy);
        }
    }
}
