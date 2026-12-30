package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;

import java.util.ArrayList;
import java.util.List;

/**
 * One strategy object serves one check. Its search is over when the check ends, so a second check with the same
 * object would run no execution and pass, whatever its program: it is refused when it begins.
 */
class StateReusedObjectTest {

    private static JmcModelCheckerReport check(StateStrategy strategy, Runnable program) throws Exception {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-state")
                .strategyConstructor(c -> strategy).numIterations(100).seed(1L)
                .reportPath("build/test-results/state-reused").build())
                .check(new JmcFunctionalTestTarget("reused", program::run));
    }

    /** Four executions, no failure. */
    private static void four() {
        MpProcess.runMain(() -> {
            Nondet.chooseBoolean();
            Nondet.chooseBoolean();
        });
    }

    /** Fails in one of its two executions. */
    private static void fails() {
        MpProcess.runMain(() -> {
            if (Nondet.chooseBoolean()) {
                throw new AssertionError("bug");
            }
        });
    }

    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void secondCheckWithTheSameObject_isRefused() throws Exception {
        StateStrategy strategy = new StateStrategy(Options.DEFAULT);
        assertEquals(4, check(strategy, StateReusedObjectTest::four).getTotalIterations());
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, StateReusedObjectTest::fails));
        assertTrue(String.valueOf(e.getMessage()).contains(StateStrategy.USED_BEFORE), e.getMessage());
    }

    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void secondCheckAfterAFailedOne_isRefused() {
        StateStrategy strategy = new StateStrategy(Options.DEFAULT);
        JmcCheckerException first =
                assertThrows(JmcCheckerException.class, () -> check(strategy, StateReusedObjectTest::fails));
        assertTrue(String.valueOf(first.getMessage()).contains("bug"), first.getMessage());
        JmcCheckerException second =
                assertThrows(JmcCheckerException.class, () -> check(strategy, StateReusedObjectTest::four));
        assertTrue(String.valueOf(second.getMessage()).contains(StateStrategy.USED_BEFORE), second.getMessage());
    }

    /**
     * The first check has one execution, a blocked one. The report of the refused second check does not get that
     * count, and the results of the object still describe the first check.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void refusedCheck_getsNothingOfTheFirstOne() throws Exception {
        List<JmcModelCheckerReport> reports = new ArrayList<>();
        StateStrategy strategy = new StateStrategy(Options.DEFAULT) {
            @Override
            public void teardown(JmcModelCheckerReport report) {
                super.teardown(report);
                reports.add(report);
            }
        };
        assertEquals(1, check(strategy, () -> MpProcess.runMain(() -> MpProcess.assume(false)))
                .getBlockedIterations());
        assertThrows(JmcCheckerException.class, () -> check(strategy, StateReusedObjectTest::four));
        assertEquals(2, reports.size(), "teardowns");
        assertEquals(1, reports.get(0).getBlockedIterations(), "blocked executions of the first check");
        assertEquals(0, reports.get(1).getBlockedIterations(), "blocked executions written to the refused check");
        assertEquals(Search.Status.COMPLETE, strategy.status(), "the status is the first check's");
        assertNull(strategy.errorMessage(), "the error message is the first check's");
    }

    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void newObjectForEachCheck_isAccepted() throws Exception {
        assertEquals(4, check(new StateStrategy(Options.DEFAULT), StateReusedObjectTest::four).getTotalIterations());
        assertEquals(4, check(new StateStrategy(Options.DEFAULT), StateReusedObjectTest::four).getTotalIterations());
    }
}
