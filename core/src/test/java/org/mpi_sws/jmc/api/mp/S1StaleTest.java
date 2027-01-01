package org.mpi_sws.jmc.api.mp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

/**
 * A thread of a run that is over evaluates a symbolic condition: it ends through {@link MpThread.Stale}, as in every
 * other operation (see {@link MpStaleLifecycleTest#betweenRuns}).
 */
class S1StaleTest {

    private static final SymBool CONDITION = SymInt.variable("x").lt(1);

    private static void stale(Runnable action) throws Exception {
        String seen = MpStaleLifecycleTest.betweenRuns(action);
        assertTrue(seen.startsWith("Stale: "), seen);
    }

    @Test
    void eval_endsThroughStale() throws Exception {
        stale(() -> Symbolic.eval(CONDITION));
    }

    @Test
    void check_endsThroughStale() throws Exception {
        stale(() -> Symbolic.check(CONDITION));
    }

    @Test
    void assume_endsThroughStale() throws Exception {
        stale(() -> Symbolic.assume(CONDITION));
    }
}
