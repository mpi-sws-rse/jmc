package org.mpi_sws.jmc.mp.cutoff;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.Mode;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Debug;

/**
 * Verdicts of the failure protocol (DESIGN-A.md 4.5; 10.4 R2 to R6). The programs, the expected results and their
 * derivation are in {@link VerdictCases}; every case runs in a JVM of its own. The mutants each test kills:
 *
 * <pre>
 * insideBracket, shapes   mark cleared in a finally; mark set after the first statement; callFailed not sticky; tool
 *                         failure tested only for thrown ends
 * traces                  provenance read from the stack trace
 * hostile*                latch after formatting; a virtual method of the throwable called
 * outsideBracket          bracket too wide; every failure called UNKNOWN
 * brokenWait*             confirm left out; caller check removed
 * refused*, direct, callers  a refusal that only throws; claim left out; event parameter trusted
 * control                 leftover accepted without evidence; engine signals taken as normal ends
 * </pre>
 */
class LifecycleVerdictTest {

    @Test
    void normalCalls_safe() throws Exception {
        LifecycleJvm.expect(VerdictCases.normal());
    }

    @Test
    void genuineFailures_unsafe() throws Exception {
        LifecycleJvm.expect(VerdictCases.genuine());
    }

    @Test
    void declaredAndOtherKinds() throws Exception {
        LifecycleJvm.expect(VerdictCases.kinds());
    }

    @Test
    void outsideBracket_unsafe() throws Exception {
        LifecycleJvm.expect(VerdictCases.outside());
    }

    @Test
    void insideBracket_unknown() throws Exception {
        LifecycleJvm.expect(VerdictCases.inside());
    }

    @Test
    void shapesOfSwallowedFailures_unknown() throws Exception {
        LifecycleJvm.expect(VerdictCases.shapes());
    }

    @Test
    void traces_neverMatter() throws Exception {
        LifecycleJvm.expect(VerdictCases.traces());
    }

    @Test
    void hostileThrows() throws Exception {
        LifecycleJvm.expect(VerdictCases.hostile(Mode.THROWS, Debug.OFF));
    }

    @Test
    void hostileLoops() throws Exception {
        LifecycleJvm.expect(VerdictCases.hostile(Mode.LOOPS, Debug.OFF));
    }

    @Test
    void hostileSends() throws Exception {
        LifecycleJvm.expect(VerdictCases.hostile(Mode.SENDS, Debug.OFF));
    }

    @Test
    void hostileNull() throws Exception {
        LifecycleJvm.expect(VerdictCases.hostile(Mode.NULL, Debug.OFF));
    }

    /** With the debug log on, which formats every event. */
    @Test
    void hostileThrows_debugLog() throws Exception {
        LifecycleJvm.expect(VerdictCases.hostile(Mode.THROWS, Debug.BEFORE));
        LifecycleJvm.expect(VerdictCases.hostile(Mode.THROWS, Debug.DURING));
        LifecycleJvm.expect(VerdictCases.hostile(Mode.LOOPS, Debug.DURING));
    }

    @Test
    void controlSignalsOfTheProgram_unknown() throws Exception {
        LifecycleJvm.expect(VerdictCases.control());
    }

    @Test
    void brokenWait_receiveInterrupted() throws Exception {
        LifecycleJvm.expect(VerdictCases.broken(false, true));
    }

    @Test
    void brokenWait_sendInterrupted() throws Exception {
        LifecycleJvm.expect(VerdictCases.broken(true, true));
    }

    @Test
    void brokenWait_receiveCompletedFromOutside() throws Exception {
        LifecycleJvm.expect(VerdictCases.broken(false, false));
    }

    @Test
    void brokenWait_sendCompletedFromOutside() throws Exception {
        LifecycleJvm.expect(VerdictCases.broken(true, false));
    }

    @Test
    void refusedInProcess_unknown() throws Exception {
        LifecycleJvm.expect(VerdictCases.refusedInProcess());
    }

    @Test
    void startByProcess_unknown() throws Exception {
        LifecycleJvm.expect(VerdictCases.startedByProcess());
    }

    @Test
    void directEntry_unknown() throws Exception {
        LifecycleJvm.expect(VerdictCases.direct());
    }

    @Test
    void wrongCallers_unknown() throws Exception {
        LifecycleJvm.expect(VerdictCases.caller());
    }

    @Test
    void formatting_noProgramObjectIsTouched() throws Exception {
        LifecycleJvm.expect(BoundaryCases.formatting(Debug.OFF));
    }

    @Test
    void formatting_noProgramObjectIsTouched_debugLog() throws Exception {
        LifecycleJvm.expect(BoundaryCases.formatting(Debug.DURING));
    }

    @Test
    void formatting_debugLogBeforeTheRun() throws Exception {
        LifecycleJvm.expect(BoundaryCases.formatting(Debug.BEFORE));
    }

    @Test
    void linkageErrorAtTheFirstUse_neverWrong() throws Exception {
        LifecycleJvm.expect(BoundaryCases.linkage());
    }

    @Test
    void linkageErrors_neverAFailureOfTheProgram() throws Exception {
        LifecycleJvm.expect(MainCases.linkageErrors());
    }

    @Test
    void linkageOfSyncClasses_neverUnsafe() throws Exception {
        LifecycleJvm.expect(MainCases.syncLinkage());
    }

    @Test
    void interruptFlagAtTheEnd_noEffect() throws Exception {
        LifecycleJvm.expect(MainCases.interruptFlag());
    }

    @Test
    void marks_inARun() throws Exception {
        LifecycleJvm.expect(MainCases.marks());
    }

    @Test
    void self_neverAnotherProcess() throws Exception {
        LifecycleJvm.expect(BoundaryCases.self());
    }

    @Test
    void wrongDeliveriesToAChoice() throws Exception {
        LifecycleJvm.expect(BoundaryCases.choiceDeliveries());
    }

    @Test
    void committedAnswersOfTheWrongKind() throws Exception {
        LifecycleJvm.expect(BoundaryCases.wrongKinds());
    }

    @Test
    void brokenWait_choice() throws Exception {
        LifecycleJvm.expect(BoundaryCases.brokenChoice());
    }

    @Test
    void brokenWait_firstYield() throws Exception {
        LifecycleJvm.expect(BoundaryCases.brokenFirstYield());
    }

    @Test
    void directEntry_inTheInitialiser() throws Exception {
        LifecycleJvm.expect(BoundaryCases.directInInit());
    }
}
