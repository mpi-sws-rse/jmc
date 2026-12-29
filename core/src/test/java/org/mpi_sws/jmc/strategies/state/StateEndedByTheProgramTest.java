package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runStateRaw;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;

/**
 * A program whose main ends the check itself, by a {@link HaltCheckerException} that says "done" or "out of time".
 * No execution follows the one in which main does so, and the search must not say that it visited every state.
 */
class StateEndedByTheProgramTest {

    private static void expectStopped(String label, Runnable program) throws Exception {
        for (Granularity g : Granularity.values()) {
            for (Store s : Store.values()) {
                StateRun x = runStateRaw(label + " " + g + "/" + s, program, options(g, s));
                System.out.println("ENDED " + label + " " + g + "/" + s + ": " + x.status() + " iterations="
                        + x.s().search().iterations() + " thrown=" + x.thrown() + " error=" + x.s().errorMessage());
                assertEquals(Search.Status.BOUNDED, x.status(), label + " " + g + "/" + s);
                assertTrue(x.s().stoppedByTheProgram(), label + " " + g + "/" + s);
                assertEquals(1, x.s().search().iterations(), "iterations of " + label + " " + g + "/" + s);
            }
        }
    }

    /** Main takes the first answer of a choice with two and ends the check: the other answer is never tried. */
    @Test
    void haltInsideMain_leavesTheSearchBounded() throws Exception {
        for (HaltCheckerException halt : new HaltCheckerException[] {HaltCheckerException.ok(),
            HaltCheckerException.timeout()}) {
            expectStopped("inside main", () -> MpProcess.runMain(() -> {
                Nondet.chooseIndex(2);
                throw halt;
            }));
        }
    }

    /** As above, but the program ends the check after main's body has returned. */
    @Test
    void haltAfterMainReturned_leavesTheSearchBounded() throws Exception {
        expectStopped("after main", () -> {
            MpProcess.runMain(() -> Nondet.chooseIndex(2));
            throw HaltCheckerException.ok();
        });
    }

    /**
     * The program has one execution only and ends the check in it. Whether that execution was the last one is
     * not known to a search that was told to stop, so it does not say "complete" here either.
     */
    @Test
    void haltInTheOnlyExecution_isNotCalledComplete() throws Exception {
        expectStopped("only execution", () -> {
            MpProcess.runMain(() -> {});
            throw HaltCheckerException.ok();
        });
    }

    /** Without a halt the same program is explored to the end, and the search says so. */
    @Test
    void noHalt_theSearchIsComplete() throws Exception {
        StateRun x = runStateRaw("no halt", () -> MpProcess.runMain(() -> Nondet.chooseIndex(2)),
                options(Granularity.BIG_STEP, Store.VALUE));
        assertEquals(Search.Status.COMPLETE, x.status());
        assertFalse(x.s().stoppedByTheProgram());
        assertEquals(2, x.s().search().iterations());
    }
}
