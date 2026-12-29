package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.summary.SetIndex;

/** A strategy object of must is for one check; a second one with it would run on the work and counts of the first. */
class MustObjectOnceTest {

    private static final String REPORT = "build/test-results/must-object-once";

    private static void choices(boolean fails) {
        MpProcess.runMain(
                () -> {
                    Nondet.chooseBoolean();
                    boolean second = Nondet.chooseBoolean();
                    JmcAssert.check(!fails || !second, "a real failure");
                });
    }

    private static JmcModelCheckerReport check(MustStrategy s, int bound, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("must")
                                .strategyConstructor(c -> s)
                                .numIterations(bound)
                                .seed(1L)
                                .reportPath(REPORT)
                                .build())
                .check(new JmcFunctionalTestTarget("once", program::run));
    }

    private static void assertRefused(MustStrategy used) {
        AtomicInteger runs = new AtomicInteger();
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        used,
                                        100,
                                        () -> {
                                            runs.incrementAndGet();
                                            choices(true);
                                        }));
        assertTrue(
                String.valueOf(e.getMessage())
                        .contains(
                                "must: this strategy object was used for a check before; make a new one for each"
                                        + " check"),
                e.getMessage());
        assertEquals(0, runs.get());
        assertFalse(used.exhausted());
    }

    @Test
    void afterACompleteCheck() throws Exception {
        MustStrategy s = new MustStrategy(1L, REPORT);
        assertEquals(4, check(s, 100, () -> choices(false)).getTotalIterations());
        assertTrue(s.exhausted());
        assertRefused(s);
        assertRefused(s);
    }

    @Test
    void afterACheckEndedByTheBound() throws Exception {
        MustStrategy s = new MustStrategy(1L, REPORT);
        assertEquals(2, check(s, 2, () -> choices(false)).getTotalIterations());
        assertRefused(s);
    }

    @Test
    void afterAFailure() {
        MustStrategy s = new MustStrategy(1L, REPORT);
        assertThrows(JmcCheckerException.class, () -> check(s, 100, () -> choices(true)));
        assertRefused(s);
    }

    /** Without the refusal the second check runs nothing and ends without an error. */
    @Test
    void afterAnOnlineCheckThatStopped() throws Exception {
        MustStrategy s = new MustStrategy(1L, REPORT, List.of("p"), List.of("p"));
        s.checkAgainst(new SetIndex(), true);
        check(s, 100, () -> choicesOfAProcess());
        assertRefused(s);
    }

    private static void choicesOfAProcess() {
        MpProcess.runMain(() -> MpProcess.spawn("p", Nondet::chooseBoolean).await());
    }
}
