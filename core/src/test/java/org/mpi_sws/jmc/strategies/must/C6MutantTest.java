package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

/** For the mutants of commit 6 that all other tests let pass; the number of the mutant is at each test. */
class C6MutantTest {

    private static RunControl control() {
        return new RunControl(CutoffRun.Options.defaults(), false);
    }

    /** c6-03: an event with the same value is a witness only if it is before the event tested.. */
    @Test
    void witnessIsBeforeTheEvent() throws Exception {
        C6Jvm.expectBoth(C6Cases.all("hidden", List.of("equal-value-one-step-later")));
    }

    /** c6-03: with a later event as a witness the program that fails would be SAFE. */
    @Test
    void laterWitnessWouldHideAFailure() throws Exception {
        C6Jvm.expectBoth(C6Cases.all("hidden", List.of("bad-equal-value-one-step-later")));
    }

    /** c6-03 for a program with O-D (review 4, task 1 (b)): the mutant cuts P and finds no failure up to the budget. */
    @Test
    void laterWitnessWithDeclaredStates() throws Exception {
        C6Jvm.expectBoth(List.of("mutant/later-witness-with-od"));
    }

    /** c6-03 with O-D (review 4, task 1 (a)): O7.3 would call an event with a successor a cutoff; asyn and p2p. */
    @Test
    void eventWithSuccessorIsNoCutoff() throws Exception {
        C6Jvm.expectBoth(C6Cases.single("mutant/cutoff-test-of-an-event-with-successor/"));
    }

    /** c6-29: 4.8 (12). {@code accounting/*} has the same for processes that exist and have ended. */
    @Test
    void cutOfAProcessThatIsNotHeld() {
        RunControl c = control();
        C6Adapter.cut(c, Set.of());
        assertFalse(c.latched());
        C6Adapter.cut(c, Set.of(2L));
        assertTrue(c.latched(), "the name was accepted");
        assertEquals(Verdict.Reason.ENGINE, c.verdict().reason());
        assertEquals(2, c.verdict().process());
    }

    /** c6-45: the first verdict stays, as when the caller of the run latches a limit before the budget is tested. */
    @Test
    void budgetReplacesNoVerdict() {
        RunControl c = control();
        C6Adapter.budgetPassed(c, 2);
        assertTrue(C6Adapter.isBudget(c.verdict()));
        c = control();
        c.refuse("first");
        C6Adapter.budgetPassed(c, 2);
        assertEquals(Verdict.Reason.REFUSED, c.verdict().reason());
    }

    /** c6-46: an engine whose worklist was damaged. Only without the debug checks, which see the damage first. */
    @Test
    void queuedGraphOverTheBudget() throws Exception {
        C6Jvm.expectOff(List.of("mutant/queued-graph-over-the-budget"));
    }

    /** c6-61: a cut iteration is in neither part of the blocked ones, also if nobody is at a receive. */
    @Test
    void cutProcessAtAFailedAssume() throws Exception {
        C6Jvm.expectBoth(C6Cases.all("hidden", List.of("cutoff-then-only-assume")));
    }

    /** c6-66: O6.6 compares messages as the keys do, not by {@code equals} of the program. */
    @Test
    void repeatedEndWithAnArray() throws Exception {
        C6Jvm.expect("mutant/repeated-end-with-an-array");
    }

    /** c6-72: end graphs that were not kept are not shown as none. */
    @Test
    void endGraphsThatAreNotKept() {
        MustStrategy off = (MustStrategy) C6Adapter.engine(control(), C6Oracle.Mode.DECLARED);
        assertThrows(IllegalStateException.class, () -> off.endGraphs(false));
        assertThrows(IllegalStateException.class, () -> off.endGraphs(true));
        assertThrows(IllegalStateException.class, off::cutEndGraphs);
        MustStrategy on = (MustStrategy) C6Adapter.engine(control(), C6Oracle.Mode.DECLARED);
        C6Adapter.keepGraphs(on, true);
        assertEquals(List.of(0, 0, 0), C6Adapter.endGraphs(on));
    }

    /** c6-75: 10.3, commit 6, item 1. The earlier message is not free, but read by a later receive of the process. */
    @Test
    void earlierMessageReadLater() throws Exception {
        C6Jvm.expectBoth(List.of("mutant/earlier-message-read-later"));
    }
}
