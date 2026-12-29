package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;

/**
 * The report of mp-state says if the bound on iterations has ended the check with decisions left to take, and if a
 * limit of the strategy itself has ended the search.
 */
class StateBoundEndsTheCheckTest {

    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void boundTooSmall_isReported() throws Exception {
        check(1, 1, "the bound of 1 iteration ended the exploration");
        check(3, 3, "the bound of 3 iterations ended the exploration");
    }

    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void boundLargeEnough_isNotReported() throws Exception {
        check(4, 4, null);
        check(9, 4, null);
    }

    /** A limit of the strategy itself, here one decision on a path, ends the search: the report says so. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void limitOfTheStrategy_isReported() throws Exception {
        for (Granularity granularity : Granularity.values()) {
            Options one = new Options(granularity, Store.VALUE, false, 1, Long.MAX_VALUE,
                    Options.DEFAULT.maxEagerSteps(), Options.DEFAULT.maxMillis());
            StateStrategy[] made = new StateStrategy[1];
            JmcModelCheckerReport report = run(100, c -> made[0] = new StateStrategy(one));
            assertEquals(Search.Status.BOUNDED, made[0].status(), granularity.name());
            assertEquals(StateStrategy.ENDED_BY_A_LIMIT, report.getIncomplete(), granularity.name());
        }
    }

    /**
     * The bound on iterations is exactly the number of iterations that the limited search takes: the check ends
     * without another iteration, and the report still names the limit, and not the bound.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void limitOfTheStrategyAtTheExactBound_isReported() throws Exception {
        for (Granularity granularity : Granularity.values()) {
            Options one = new Options(granularity, Store.VALUE, false, 1, Long.MAX_VALUE,
                    Options.DEFAULT.maxEagerSteps(), Options.DEFAULT.maxMillis());
            int needed = run(100, c -> new StateStrategy(one)).getTotalIterations();
            JmcModelCheckerReport report = run(needed, c -> new StateStrategy(one));
            assertEquals(needed, report.getTotalIterations(), granularity.name());
            assertEquals(StateStrategy.ENDED_BY_A_LIMIT, report.getIncomplete(), granularity.name());
        }
    }

    /** The heap is nearly full when the second iteration would begin: the report names the heap, not the limits. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void fullHeap_isReportedAsTheHeap() throws Exception {
        for (Granularity granularity : Granularity.values()) {
            StateStrategy filled = new StateStrategy(Options.DEFAULT.with(granularity, Store.VALUE));
            filled.watchHeap(new HeapWatch(() -> 1000, 1000, () -> { }, 90));
            JmcModelCheckerReport report = run(100, c -> filled);
            assertEquals(Search.Status.BOUNDED, filled.status(), granularity.name());
            assertTrue(filled.stoppedByHeap(), granularity.name());
            assertEquals(StateStrategy.ENDED_BY_THE_HEAP, report.getIncomplete(), granularity.name());
            assertEquals(1, report.getTotalIterations(), granularity.name());
        }
    }

    /** The same search without the limit is complete, and the report names no reason. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void noLimitReached_isNotReported() throws Exception {
        for (Granularity granularity : Granularity.values()) {
            Options all = Options.DEFAULT.with(granularity, Store.VALUE);
            StateStrategy[] made = new StateStrategy[1];
            JmcModelCheckerReport report = run(100, c -> made[0] = new StateStrategy(all));
            assertEquals(Search.Status.COMPLETE, made[0].status(), granularity.name());
            assertNull(report.getIncomplete(), granularity.name());
        }
    }

    /** The program has four executions: main takes two choices of two values each. */
    private static void check(int bound, int iterations, String incomplete) throws Exception {
        JmcModelCheckerReport report = run(bound, null);
        assertEquals(incomplete, report.getIncomplete());
        assertEquals(iterations, report.getTotalIterations());
    }

    private static JmcModelCheckerReport run(int bound,
            SchedulingStrategyConfiguration.SchedulingStrategyConstructor strategy) throws Exception {
        JmcCheckerConfiguration.Builder builder = new JmcCheckerConfiguration.Builder().strategyType("mp-state")
                .numIterations(bound).seed(1L).reportPath("build/test-results/state-bound");
        if (strategy != null) {
            builder.strategyConstructor(strategy);
        }
        return new JmcModelChecker(builder.build())
                .check(new JmcFunctionalTestTarget("bound", () -> MpProcess.runMain(() -> {
                    Nondet.chooseBoolean();
                    Nondet.chooseBoolean();
                })));
    }
}
