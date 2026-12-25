package org.mpi_sws.jmc.strategies.must;

import org.junit.jupiter.api.Test;

/**
 * Guards that read state of their process. A guard is tested again after the receive, at revisits; if the state has
 * changed, either verdict can be wrong: an execution can be lost, and under p2p one can be found that does not exist. The
 * premise is that what a guard reads does not change after its receive was raised.
 *
 * <p>The engine tests every receive's guard again on its own source, also without the debug checks, and gives
 * UNKNOWN(DRIFT) if it now rejects. This finds <em>some</em> violations of the premise, those of {@code changedAnswer*}.
 * It does not find all ({@code changesThatTheTestCannotSee}), and a run without this diagnostic does not show that the
 * guards are pure.
 */
class C5GuardStateTest {

    @Test
    void changedAnswerOnTheOwnSourceIsFound() throws Exception {
        C5Jvm.expect(C5Cases.single("guard/"));
    }

    @Test
    void changedAnswerOnTheOwnSourceIsFoundOff() throws Exception {
        C5Jvm.expectOff(C5Cases.single("guard/"));
    }

    /** The same programs with a guard that reads values which do not change. */
    @Test
    void pureGuard() throws Exception {
        C5Jvm.expect(C5Cases.single("pure/"));
    }

    @Test
    void pureGuardOff() throws Exception {
        C5Jvm.expectOff(C5Cases.single("pure/"));
    }

    /**
     * Violations of the premise that the engine does not promise to find: the answer changes for another message only, or
     * a receive read nothing. Under p2p a rejected earlier message of the same sender is found since commit 6: {@code
     * guard/p2p-order}. No verdict is promised, so any
     * is accepted, and the one found is printed; it is no statement on soundness. Only the end of the run is tested.
     */
    @Test
    void changesThatTheTestCannotSee() throws Exception {
        C5Jvm.expect(C5Cases.single("premise/"));
        C5Jvm.expectOff(C5Cases.single("premise/"));
    }
}
