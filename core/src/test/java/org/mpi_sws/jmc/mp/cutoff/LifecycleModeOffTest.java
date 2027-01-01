package org.mpi_sws.jmc.mp.cutoff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.fixtures.counts.NNR;
import org.mpi_sws.jmc.mp.fixtures.counts.NSR;
import org.mpi_sws.jmc.mp.fixtures.counts.NondetK;
import org.mpi_sws.jmc.mp.fixtures.counts.SSRBR;
import org.mpi_sws.jmc.mp.fixtures.export.BlockedAlone;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

/**
 * With the mode off, {@code must} behaves as before (DESIGN-A.md, decision 9; 10.4 R12). The expected numbers are those
 * of the existing {@code mp.must.MustCountsTest}: (complete, blocked), iterations = complete + blocked, exhausted.
 *
 * <pre>
 * NSR(3)            (3,0)  c1_nsr3_p2p_3
 * NNR(3)            (1,0)  c1_nnr3_asyn_1
 * SSRBR             (4,0)  c2_ex43_ssrbr_4_optimal
 * NondetK(3, true)  (6,0)  c3_nondet3_withSSR_6
 * BlockedAlone      (0,1)  c2_blockedReceiver_0complete_1blocked
 * </pre>
 *
 * <p>A sample only: the full comparison is the existing suites. These runs give no cutoff verdict, so they run in the
 * test JVM.
 */
class LifecycleModeOffTest {

    private static void count(MpProgram p, int complete, int blocked) throws Exception {
        String path = "build/test-results/cutoff-lifecycle/off-" + p.getClass().getSimpleName();
        MustStrategy s = new MustStrategy(1L, path);
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                .numIterations(10_000).seed(1L).reportPath(path).build())
                .check(new JmcFunctionalTestTarget(p.getClass().getName(), p::run));
        assertEquals(complete, s.distinctCompleteGraphs(), "distinct complete graphs");
        assertEquals(blocked, s.distinctBlockedGraphs(), "distinct blocked graphs");
        assertEquals(complete + blocked, s.iterations(), "iterations");
        assertTrue(s.exhausted(), "exhausted");
    }

    @Test
    void off_nsr3() throws Exception {
        count(new NSR(3), 3, 0);
    }

    @Test
    void off_nnr3() throws Exception {
        count(new NNR(3), 1, 0);
    }

    @Test
    void off_ssrbr() throws Exception {
        count(new SSRBR(), 4, 0);
    }

    @Test
    void off_nondet3() throws Exception {
        count(new NondetK(3, true), 6, 0);
    }

    @Test
    void off_blockedAlone() throws Exception {
        count(new BlockedAlone(), 0, 1);
    }
}
