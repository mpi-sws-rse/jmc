package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.integrations.junit5.engine.JmcTestExecutor;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Fixed-instance harness for the message-passing wiring programs whose assertions accumulate
 * across iterations ({@link MpApiWiringBodies}). The test owns the accumulating object — one
 * {@link MpApiWiringBodies} — and drives the run itself through {@code
 * JmcTestExecutor.execute(method, receiver, config)}, which calls the method on that same receiver
 * in every iteration. It relies neither on the JUnit descriptor reusing a test instance (it creates
 * a fresh one per iteration) nor on static fields.
 *
 * <p>Every real row keeps all of the body's in-iteration assertions and adds, after the run:
 *
 * <ul>
 *   <li>the expected execution count as two separate equalities, {@code total == N} and {@code
 *       blocked == N − E} (the descriptor's {@code @JmcExpectExecutions(E)} checks only {@code
 *       total − blocked == E});
 *   <li>the run-level facts read from the receiver: the body ran {@code N} times on this one
 *       receiver, and every outcome the last iteration checks was recorded.
 * </ul>
 *
 * <p>Every cross-iteration assertion has a <b>negative twin</b> ({@code …_without…}): the same body
 * on a receiver that never records one outcome (or whose child never counts). The twin asserts that
 * the run fails with that assertion's own message, and in the iteration where the assertion sits,
 * which shows the assertion is reachable on this path and fires when its condition is violated.
 *
 * <p>The configuration is the one the JUnit descriptor builds from {@code
 * @JmcCheckConfiguration(strategy = "mp-random", numIterations = N)}: the annotation's defaults,
 * and a fresh {@code System.nanoTime()} seed, as the descriptor substitutes for the default seed
 * {@code 0}. This class is {@code @JmcIgnoreInstrumentation}: its methods run outside any JMC
 * iteration, and an instrumented field read in {@link #config} would be reported to a runtime that
 * does not exist yet ({@code NullPointerException} in {@code JmcRuntimeUtils.readEventWithoutYield}).
 * The bodies stay instrumented.
 */
@JmcIgnoreInstrumentation
public class MpApiWiringFixedInstanceTest {

    /** Iterations of each probabilistic row. */
    private static final int N = MpApiWiringBodies.ITERATIONS;

    /** Iterations of each blocked-main row. */
    private static final int B = MpApiWiringBodies.BLOCKED_ITERATIONS;

    /** The receiver setting under which every outcome is recorded (the real rows). */
    private static final int NONE = MpApiWiringBodies.NONE;

    /** Body of the receive-choice rows: {@link MpApiWiringBodies#recv_receivesValueChosenByTheStrategy_notByTheLibrary()}. */
    private static final String RECV = "recv_receivesValueChosenByTheStrategy_notByTheLibrary";

    /**
     * Body of the non-blocking-receive rows: {@link
     * MpApiWiringBodies#tryRecv_withMatchingSendPending_bothOutcomesObservedAcrossIterations()}.
     */
    private static final String TRY_RECV =
            "tryRecv_withMatchingSendPending_bothOutcomesObservedAcrossIterations";

    /** Body of the {@code nondet} rows: {@link MpApiWiringBodies#nondet_isAnsweredByTheStrategy()}. */
    private static final String NONDET = "nondet_isAnsweredByTheStrategy";

    /**
     * Body of the spawn-order rows: {@link
     * MpApiWiringBodies#cd_spawnedChildsSendIsOrderedAfterParentsPriorSend()}.
     */
    private static final String CD_SPAWN = "cd_spawnedChildsSendIsOrderedAfterParentsPriorSend";

    /** Body of the one-sender-order rows: {@link MpApiWiringBodies#cd_sameSenderTwoSendsArriveInOrder()}. */
    private static final String CD_SAME = "cd_sameSenderTwoSendsArriveInOrder";

    /**
     * Body of the always-blocked rows: {@link
     * MpApiWiringBodies#blockedMain_endsTheIterationAndIsCountedBlocked()}.
     */
    private static final String BLOCKED = "blockedMain_endsTheIterationAndIsCountedBlocked";

    /**
     * Body of the blocked-but-the-last rows: {@link
     * MpApiWiringBodies#blockedMainOnEveryIterationButTheLast_countsTheBlockedOnesAndCompletesTheLast()}.
     */
    private static final String BLOCKED_BUT_LAST =
            "blockedMainOnEveryIterationButTheLast_countsTheBlockedOnesAndCompletesTheLast";

    /**
     * The configuration the descriptor builds for {@code @JmcCheckConfiguration(strategy =
     * "mp-random", numIterations = n)}, with a fresh seed.
     */
    private static JmcCheckerConfiguration config(int numIterations) throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .numIterations(numIterations)
                .debug(false)
                .seed(System.nanoTime())
                .budget(2)
                .timeout(-1L)
                .reportPath("build/test-results/jmc-report")
                .strategyType("mp-random")
                .solver("off")
                .schedulingPolicy(TrustStrategy.SchedulingPolicy.RANDOM)
                .build();
    }

    /** Runs {@code body} for {@code n} iterations, every one on {@code receiver} itself. */
    private static JmcModelCheckerReport run(MpApiWiringBodies receiver, String body, int n)
            throws Exception {
        Method m = MpApiWiringBodies.class.getMethod(body);
        return JmcTestExecutor.execute(m, receiver, config(n));
    }

    /** {@code total == total} and {@code blocked == blocked}, asserted separately. */
    private static void assertCounts(JmcModelCheckerReport r, int total, int blocked) {
        assertEquals(total, (int) r.getTotalIterations(), "total iterations");
        assertEquals(blocked, (int) r.getBlockedIterations(), "blocked iterations");
    }

    /**
     * Runs a body that is expected to fail and returns its failure's cause chain, one {@code
     * toString()} per link.
     */
    private static String failureChain(MpApiWiringBodies receiver, String body, int n) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> run(receiver, body, n),
                        "a receiver that never records an outcome must fail the run");
        List<String> chain = new ArrayList<>();
        for (Throwable t = e; t != null && chain.size() < 20; t = t.getCause()) {
            chain.add(t.toString());
        }
        return String.join(" <- ", chain);
    }

    /** The chain contains an {@code AssertionFailedError} carrying {@code message}. */
    private static void assertFailedWith(String chain, String message) {
        assertTrue(
                chain.contains("AssertionFailedError: " + message),
                "expected the assertion <" + message + "> in: " + chain);
    }

    // ------------------------------------------------------------------ recv: which send

    /**
     * Which of two pending sends a receive reads is the strategy's choice: 60 unblocked iterations on
     * one receiver, and both sends (and nothing else) were read.
     */
    @Test
    public void recvChoiceIsTheStrategys() throws Exception {
        MpApiWiringBodies b = new MpApiWiringBodies(NONE);
        assertCounts(run(b, RECV, N), N, 0);
        assertEquals(N, b.runs[0], "the body ran once per iteration on this one receiver");
        assertFalse(b.recvSawValue[0], "nobody sent 0");
        assertTrue(b.recvSawValue[1], "the send from s1 was read");
        assertTrue(b.recvSawValue[2], "the send from s2 was read");
    }

    /** Twin: the send from s1 is never recorded, so the "s1 never chosen" check fires at iteration 59. */
    @Test
    public void recvChoice_withoutS1() {
        MpApiWiringBodies b = new MpApiWiringBodies(1);
        assertFailedWith(failureChain(b, RECV, N), "the strategy never chose the send from s1");
        assertEquals(N, b.runs[0], "the check fired in the last iteration");
    }

    /** Twin: the send from s2 is never recorded, so the "s2 never chosen" check fires at iteration 59. */
    @Test
    public void recvChoice_withoutS2() {
        MpApiWiringBodies b = new MpApiWiringBodies(2);
        assertFailedWith(failureChain(b, RECV, N), "the strategy never chose the send from s2");
        assertEquals(N, b.runs[0], "the check fired in the last iteration");
    }

    // ------------------------------------------------------- tryRecv may read ⊥ with a match

    /**
     * With a matching send pending, a non-blocking receive reads both {@code ⊥} and the message
     * across 60 unblocked iterations on one receiver.
     */
    @Test
    public void tryRecvBothOutcomes() throws Exception {
        MpApiWiringBodies b = new MpApiWiringBodies(NONE);
        assertCounts(run(b, TRY_RECV, N), N, 0);
        assertEquals(N, b.runs[1], "the body ran once per iteration on this one receiver");
        assertTrue(b.tryRecvSawOutcome[0], "⊥ was read");
        assertTrue(b.tryRecvSawOutcome[1], "the pending message was read");
    }

    /** Twin: {@code ⊥} is never recorded, so the "never chose ⊥" check fires at iteration 59. */
    @Test
    public void tryRecvBothOutcomes_withoutBottom() {
        MpApiWiringBodies b = new MpApiWiringBodies(0);
        assertFailedWith(
                failureChain(b, TRY_RECV, N),
                "the strategy never chose ⊥ although a matching message was pending");
        assertEquals(N, b.runs[1], "the check fired in the last iteration");
    }

    /** Twin: a delivered message is never recorded, so the "never delivered" check fires at 59. */
    @Test
    public void tryRecvBothOutcomes_withoutMessage() {
        MpApiWiringBodies b = new MpApiWiringBodies(1);
        assertFailedWith(
                failureChain(b, TRY_RECV, N),
                "the strategy never delivered the pending message to a non-blocking receive");
        assertEquals(N, b.runs[1], "the check fired in the last iteration");
    }

    // ------------------------------------------------------------------ nondet

    /**
     * {@code nondet} is answered by the strategy: all three options are returned across 60 unblocked
     * iterations on one receiver.
     */
    @Test
    public void nondetAllThreeOptions() throws Exception {
        MpApiWiringBodies b = new MpApiWiringBodies(NONE);
        assertCounts(run(b, NONDET, N), N, 0);
        assertEquals(N, b.runs[2], "the body ran once per iteration on this one receiver");
        assertTrue(b.nondetSawOption[0], "option 10 was returned");
        assertTrue(b.nondetSawOption[1], "option 20 was returned");
        assertTrue(b.nondetSawOption[2], "option 30 was returned");
    }

    /** Twin: option 10 is never recorded, so the "never returned min(S)" check fires at 59. */
    @Test
    public void nondet_withoutFirst() {
        MpApiWiringBodies b = new MpApiWiringBodies(0);
        assertFailedWith(failureChain(b, NONDET, N), "nondet never returned min(S)");
        assertEquals(N, b.runs[2], "the check fired in the last iteration");
    }

    /** Twin: option 20 is never recorded, so the "second option" check fires at 59. */
    @Test
    public void nondet_withoutSecond() {
        MpApiWiringBodies b = new MpApiWiringBodies(1);
        assertFailedWith(failureChain(b, NONDET, N), "nondet never returned the second option");
        assertEquals(N, b.runs[2], "the check fired in the last iteration");
    }

    /** Twin: option 30 is never recorded, so the "last option" check fires at 59. */
    @Test
    public void nondet_withoutThird() {
        MpApiWiringBodies b = new MpApiWiringBodies(2);
        assertFailedWith(failureChain(b, NONDET, N), "nondet never returned the last option");
        assertEquals(N, b.runs[2], "the check fired in the last iteration");
    }

    // ------------------------------------------------------ cd: spawn orders the child's send

    /**
     * A child's {@code cd} send is delivered after its parent's earlier one in every iteration, and
     * the concurrent control pair is seen in both orders across 60 unblocked iterations.
     */
    @Test
    public void cdSpawnOrder() throws Exception {
        MpApiWiringBodies b = new MpApiWiringBodies(NONE);
        assertCounts(run(b, CD_SPAWN, N), N, 0);
        assertEquals(N, b.runs[3], "the body ran once per iteration on this one receiver");
        assertTrue(b.cdControlSawOrder[0], "the control arrived 3-then-4");
        assertTrue(b.cdControlSawOrder[1], "the control arrived 4-then-3");
    }

    /** Twin: the reordered control is never recorded, so the "never reordered" check fires at 59. */
    @Test
    public void cdSpawnOrder_withoutReorder() {
        MpApiWiringBodies b = new MpApiWiringBodies(1);
        assertFailedWith(
                failureChain(b, CD_SPAWN, N), "cd-concurrent sends were never reordered");
        assertEquals(N, b.runs[3], "the check fired in the last iteration");
    }

    // ------------------------------------------------- cd: one sender's sends arrive in order

    /**
     * One sender's two {@code cd} sends arrive in send order in every iteration, and the same pair
     * under {@code asyn} is seen in both orders across 60 unblocked iterations.
     */
    @Test
    public void cdSameSenderOrder() throws Exception {
        MpApiWiringBodies b = new MpApiWiringBodies(NONE);
        assertCounts(run(b, CD_SAME, N), N, 0);
        assertEquals(N, b.runs[4], "the body ran once per iteration on this one receiver");
        assertTrue(b.asynControlSawOrder[0], "the control arrived 3-then-4");
        assertTrue(b.asynControlSawOrder[1], "the control arrived 4-then-3");
    }

    /** Twin: the reordered control is never recorded, so the "never reordered" check fires at 59. */
    @Test
    public void cdSameSenderOrder_withoutReorder() {
        MpApiWiringBodies b = new MpApiWiringBodies(1);
        assertFailedWith(
                failureChain(b, CD_SAME, N), "asyn sends from one sender were never reordered");
        assertEquals(N, b.runs[4], "the check fired in the last iteration");
    }

    // ------------------------------------------------------------------ blocked main

    /** Every iteration blocked: total 10, blocked 10 (descriptor form: executions 0). */
    @Test
    public void blockedMainEveryIteration() throws Exception {
        MpApiWiringBodies b = new MpApiWiringBodies(NONE);
        assertCounts(run(b, BLOCKED, B), B, B);
        assertEquals(B, b.blockedRuns[0], "the body ran once per iteration on this one receiver");
        assertEquals(B, b.silentChildRuns[0], "every iteration's child ran, the last one too");
    }

    /** The child never counts: the top-of-body check fires in the second iteration. */
    @Test
    public void blockedMainEveryIteration_withoutChildCount() {
        MpApiWiringBodies b = new MpApiWiringBodies(0);
        assertFailedWith(
                failureChain(b, BLOCKED, B),
                "every earlier iteration's child must have run to completion");
        assertEquals(2, b.blockedRuns[0], "the check fired in the second iteration");
    }

    /** Blocked on all iterations but the last: total 10, blocked 9 (descriptor: executions 1). */
    @Test
    public void blockedMainButTheLast() throws Exception {
        MpApiWiringBodies b = new MpApiWiringBodies(NONE);
        assertCounts(run(b, BLOCKED_BUT_LAST, B), B, B - 1);
        assertEquals(B, b.blockedRuns[1], "the body ran once per iteration on this one receiver");
        assertEquals(B, b.silentChildRuns[1], "every iteration's child ran to completion");
    }

    /** Twin: the child never counts, so the last iteration's "child ran" check fires at iteration 9. */
    @Test
    public void blockedMainButTheLast_withoutChildCount() {
        MpApiWiringBodies b = new MpApiWiringBodies(0);
        assertFailedWith(
                failureChain(b, BLOCKED_BUT_LAST, B),
                "every iteration's child must have run to completion");
        assertEquals(B, b.blockedRuns[1], "the check fired in the last iteration");
    }
}
