package org.mpi_sws.jmc.mp.cutoff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The lifecycle of a cutoff run (DESIGN-A.md 4.2 and 6; 10.4 R6 to R10). The programs, the expected results and their
 * derivation are in {@link LifecycleCases} and {@link FaultCases}; every case runs in a JVM of its own. The mutants
 * each test kills:
 *
 * <pre>
 * history       a stop thrown into processes; a leftover's failure reported; no drain after the last iteration
 * initialiser   main resumed after init; body chosen before main; second await returns; init's Halt signals passed on
 * drain         one deadline for each thread; SAFE before the final drain
 * time, stalls  a wait of the caller without a deadline
 * once          reuse allowed; flag cleared at the end; refusal without the test of JmcRuntime.strategy()
 * throwing      exhaustion inferred from an empty stack or from a normal end; ok() given for an engine error
 * deliveries    confirm left out, or by equals; commit not consumed; commit of an earlier request accepted
 * late          gate not closed; the state reused after a late callback
 * </pre>
 */
class LifecycleRunTest {

    @Test
    void history_threeCounterexamples() throws Exception {
        LifecycleJvm.expect(LifecycleCases.history());
    }

    @Test
    void initialiser_onlyCreatesAndStarts() throws Exception {
        LifecycleJvm.expect(LifecycleCases.initialiser());
    }

    @Test
    void drain_oneCommonDeadline() throws Exception {
        LifecycleJvm.expect(LifecycleCases.drain());
    }

    @Test
    void drain_staggeredCleanups() throws Exception {
        LifecycleJvm.expect(LifecycleCases.drainStaggered());
    }

    @Test
    void drain_threadOfTheLastStepStays() throws Exception {
        LifecycleJvm.expect(LifecycleCases.drainLastStep());
    }

    @Test
    void time_limitsOfTheIteration() throws Exception {
        LifecycleJvm.expect(LifecycleCases.time());
    }

    @Test
    void once_oneRunInAJvm() throws Exception {
        LifecycleJvm.expect(LifecycleCases.once());
    }

    @Test
    void many_thousandIterations() throws Exception {
        LifecycleJvm.expect(LifecycleCases.many());
    }

    @Test
    void events_noLimitOfTheChecker() throws Exception {
        LifecycleJvm.expect(LifecycleCases.events());
    }

    @Test
    void faults_stallsEndByTheLimitOfTheirPhase() throws Exception {
        LifecycleJvm.expect(FaultCases.stalls());
    }

    @Test
    void faults_stallsBeforeTheFirstIteration() throws Exception {
        LifecycleJvm.expect(FaultCases.setupStalls());
    }

    @Test
    void faults_throwsOfTheEngineAreNeverSafe() throws Exception {
        LifecycleJvm.expect(FaultCases.throwing());
    }

    @Test
    void faults_wrongDeliveries() throws Exception {
        LifecycleJvm.expect(FaultCases.deliveries());
    }

    @Test
    void faults_lateCallback() throws Exception {
        LifecycleJvm.expect(FaultCases.late());
    }

    @Test
    void faults_confirmationIsConsumed() throws Exception {
        LifecycleJvm.expect(FaultCases.consumed());
    }

    @Test
    void faults_certificateIsNeeded() throws Exception {
        LifecycleJvm.expect(FaultCases.certificate());
    }

    @Test
    void guards_thatThrowOrCallJmc() throws Exception {
        LifecycleJvm.expect(FaultCases.guards());
    }

    @Test
    void ending_withAProcessThatNeverRan() throws Exception {
        LifecycleJvm.expect(BoundaryCases.endings());
    }

    @Test
    void exhaustion_doesNotSurviveAnIteration() throws Exception {
        LifecycleJvm.expect(BoundaryCases.exhaustion());
    }

    @Test
    void exhaustion_declaredElsewhereDoesNotCount() throws Exception {
        LifecycleJvm.expect(MainCases.exhaustionElsewhere());
    }

    /** Alone, so that a failure shows the verdict of the forced order and not a time of the free ones. */
    @Test
    void initialiser_interruptedMain_ordered() throws Exception {
        LifecycleJvm.expect(MainCases.interruptedMainOrdered());
    }

    @Test
    void initialiser_interruptedMain_callFails() throws Exception {
        LifecycleJvm.expect(MainCases.interruptedMainFails());
    }

    @Test
    void initialiser_interruptedMain_callReturns() throws Exception {
        LifecycleJvm.expect(MainCases.interruptedMainReturns());
    }

    @Test
    void initialiser_interruptedMain() throws Exception {
        LifecycleJvm.expect(MainCases.interruptedMain());
    }

    @Test
    void initialiser_swallowedFailuresOnMain() throws Exception {
        LifecycleJvm.expect(MainCases.swallowedOnMain());
    }

    @Test
    void initialiser_clean() throws Exception {
        LifecycleJvm.expect(MainCases.cleanMain());
    }

    @Test
    void closure_lateCallbacksAreRefused() throws Exception {
        LifecycleJvm.expect(BoundaryCases.closure());
    }

    @Test
    void once_afterARunThatFailedBeforeTheSetup() throws Exception {
        LifecycleJvm.expect(BoundaryCases.reuse());
    }

    @Test
    void races_withTheTimeLimit() throws Exception {
        LifecycleJvm.expect(BoundaryCases.races());
    }

    /**
     * Limits below one poll. Bound of 4.2 with a phase limit L and a drain limit of 1 ms, from the begin of the stall:
     * L + 50 + 2 x 1 ms (53 ms for L = 1 ms), plus slack for a loaded machine (2 s in each run). Sharper, from the
     * moment at which the stalled thread sees the latch: only the two drain waits are left, 2 ms; with a slack of 43 ms
     * the median of seven runs must be at most 45 ms, which a further full poll of 50 ms exceeds. That moment can be
     * later than the latch, so the second number is a measurement and no proof that every wait has its deadline.
     */
    @Test
    void time_limitsBelowOnePoll() throws Exception {
        for (LifecycleCase c : BoundaryCases.shortLimits()) {
            List<Long> afterLatch = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                LifecycleJvm.Child child = LifecycleJvm.start(List.of(), LifecycleChildMain.class, List.of(c.name),
                        90_000);
                assertEquals(List.of(), LifecycleJvm.compare(c, child), c.name);
                long stall = number(child, "after-stall-");
                long limit = Math.min(c.limits.setup(), c.limits.iteration());
                LifecycleJvm.measured(c.name + "/run-" + (i + 1), Long.toString(stall), limit + 52);
                assertTrue(stall >= 0 && stall <= limit + 52 + 2_000, c.name + ": " + stall + " ms after the stall");
                afterLatch.add(number(child, "after-latch-"));
            }
            Collections.sort(afterLatch);
            System.out.println("LIFECYCLE-BOUND " + c.name + " ms after the latch: " + afterLatch);
            assertTrue(afterLatch.get(0) >= 0, "the latch was seen in each run: " + afterLatch);
            assertTrue(afterLatch.get(3) <= 45, c.name + ": ms after the latch " + afterLatch);
        }
    }

    private static long number(LifecycleJvm.Child child, String prefix) {
        String line = child.results().get(0);
        int at = line.indexOf(prefix);
        assertTrue(at >= 0, "no " + prefix + " in " + line);
        return Long.parseLong(line.substring(at + prefix.length()).split("[,\\t]")[0]);
    }
}
