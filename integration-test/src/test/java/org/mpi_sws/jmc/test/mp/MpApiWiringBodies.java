package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Ping;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Val;

import java.util.List;
import java.util.Optional;

/**
 * The message-passing wiring programs whose assertions accumulate state across iterations, as
 * plain bodies with <b>no</b> JMC annotation, so the JMC engine never discovers them. They are
 * driven by {@link MpApiWiringFixedInstanceTest}, which constructs <em>one</em> receiver and hands
 * it to {@code JmcTestExecutor.execute(method, receiver, config)}: the same object in every
 * iteration. Through the JUnit descriptor every iteration of an instance method gets a fresh test
 * instance, so a counter in an instance field would never exceed 1 and every "seen across
 * iterations" check below would be unreachable; static fields are not an option either, since the
 * runtime may reset static state between iterations.
 *
 * <p>Each body is the program it replaces in {@link MpApiWiringTest}, unchanged except that each
 * cross-iteration recorder consults {@link #suppress}. With {@link #NONE} (the real rows) every
 * outcome is recorded. With an outcome index, that outcome is never recorded (and in the two
 * blocked-main bodies, any value other than {@link #NONE} makes the child skip its count). The
 * harness's negative twins use this to show that each cross-iteration assertion is reachable and
 * fails exactly when its condition is violated.
 *
 * <p>The fields are {@code final}, so the read/write instrumentation skips them (no event, no
 * scheduling point, and no runtime needed when the harness reads them after the run); array
 * element access is never instrumented. A failure in a spawned task cannot fail the run, so
 * spawned processes only record and main asserts after awaiting them.
 */
public class MpApiWiringBodies {

    /** Iterations of each probabilistic body. */
    static final int ITERATIONS = 60;

    /** Iterations of the two blocked-main bodies. */
    static final int BLOCKED_ITERATIONS = 10;

    /** The value of {@link #suppress} under which every outcome is recorded. */
    static final int NONE = -1;

    /** The outcome index this receiver never records, or {@link #NONE}; see the class comment. */
    final int suppress;

    /** One iteration counter per probabilistic body. */
    final int[] runs = new int[5];

    /** Which values {@code recv} returned across the iterations of the {@code recv} body. */
    final boolean[] recvSawValue = new boolean[3];

    /** Whether {@code tryRecv} was seen empty (index 0) and non-empty (index 1). */
    final boolean[] tryRecvSawOutcome = new boolean[2];

    /** Which of the three {@code nondet} options was returned. */
    final boolean[] nondetSawOption = new boolean[3];

    /** Whether the concurrent {@code cd} control pair arrived 3-then-4 (0) or 4-then-3 (1). */
    final boolean[] cdControlSawOrder = new boolean[2];

    /** Whether the {@code asyn} control pair arrived 3-then-4 (0) or 4-then-3 (1). */
    final boolean[] asynControlSawOrder = new boolean[2];

    /** How many times each of the two blocked-main bodies has run. */
    final int[] blockedRuns = new int[2];

    /** How many times each of those bodies' silent child ran to completion. */
    final int[] silentChildRuns = new int[2];

    /**
     * Creates a receiver.
     *
     * @param suppress {@link #NONE} for the real rows, otherwise the outcome never to record
     */
    public MpApiWiringBodies(int suppress) {
        this.suppress = suppress;
    }

    /**
     * The choice of which pending send a receive reads is the strategy's: with two distinct
     * {@code asyn} messages pending (both senders awaited first), both values must be read across
     * the iterations. Every iteration asserts the value is one of the two sent.
     */
    @SuppressWarnings("checkstyle:MethodName")
    public void recv_receivesValueChosenByTheStrategy_notByTheLibrary() {
        runs[0]++;
        final Tid main = MpProcess.self();

        MpProcess.Handle first =
                MpProcess.spawn("s1", () -> Channel.send(CommunicationModel.ASYN, main, new Val(1)));
        MpProcess.Handle second =
                MpProcess.spawn("s2", () -> Channel.send(CommunicationModel.ASYN, main, new Val(2)));
        first.await();
        second.await();

        int v = Channel.recv(CommunicationModel.ASYN, Val.class).v();
        assertTrue(v == 1 || v == 2, "recv returned a value nobody sent: " + v);
        if (v != suppress) {
            recvSawValue[v] = true;
        }

        if (runs[0] == ITERATIONS) {
            assertTrue(recvSawValue[1], "the strategy never chose the send from s1");
            assertTrue(recvSawValue[2], "the strategy never chose the send from s2");
        }
    }

    /**
     * With a matching send pending, a non-blocking receive may still read {@code ⊥}: both outcomes
     * must occur across the iterations, and a non-empty result must carry the value sent.
     */
    @SuppressWarnings("checkstyle:MethodName")
    public void tryRecv_withMatchingSendPending_bothOutcomesObservedAcrossIterations() {
        runs[1]++;
        final Tid main = MpProcess.self();

        Channel.send(CommunicationModel.ASYN, main, new Val(5));
        Optional<Val> got = Channel.tryRecv(CommunicationModel.ASYN, Val.class);

        int outcome;
        if (got.isPresent()) {
            assertEquals(5, got.get().v(), "a delivered message must be the one that was sent");
            outcome = 1;
        } else {
            outcome = 0;
        }
        if (outcome != suppress) {
            tryRecvSawOutcome[outcome] = true;
        }

        if (runs[1] == ITERATIONS) {
            assertTrue(
                    tryRecvSawOutcome[1],
                    "the strategy never delivered the pending message to a non-blocking receive");
            assertTrue(
                    tryRecvSawOutcome[0],
                    "the strategy never chose ⊥ although a matching message was pending"
                            + " (Must §2.3.2)");
        }
    }

    /**
     * {@code nondet(S)} is answered by the strategy: all three options must be returned across the
     * iterations, and every iteration's answer must be one of the options.
     */
    @SuppressWarnings("checkstyle:MethodName")
    public void nondet_isAnsweredByTheStrategy() {
        runs[2]++;

        List<Integer> options = List.of(10, 20, 30);
        int chosen = Nondet.choose(options);

        assertTrue(options.contains(chosen), "nondet returned a value not in S: " + chosen);
        int index = options.indexOf(chosen);
        if (index != suppress) {
            nondetSawOption[index] = true;
        }

        if (runs[2] == ITERATIONS) {
            assertTrue(nondetSawOption[0], "nondet never returned min(S)");
            assertTrue(nondetSawOption[1], "nondet never returned the second option");
            assertTrue(nondetSawOption[2], "nondet never returned the last option");
        }
    }

    /**
     * Spawn orders a child's {@code cd} send after everything its parent did before the spawn
     * (phase 1, every iteration); two children with no causal path between them must be observed
     * in both orders across the iterations (phase 2, the control).
     */
    @SuppressWarnings("checkstyle:MethodName")
    public void cd_spawnedChildsSendIsOrderedAfterParentsPriorSend() {
        runs[3]++;

        // Phase 1: causally ordered pair.
        final int[] causal = {-1, -1};
        final boolean[] causalDone = {false};
        MpProcess.Handle receiver =
                MpProcess.spawn(
                        "R",
                        () -> {
                            causal[0] = Channel.recv(CommunicationModel.CD, Val.class).v();
                            causal[1] = Channel.recv(CommunicationModel.CD, Val.class).v();
                            causalDone[0] = true;
                        });
        Channel.send(CommunicationModel.CD, receiver.tid(), new Val(1));
        MpProcess.Handle child =
                MpProcess.spawn(
                        "child",
                        () -> Channel.send(CommunicationModel.CD, receiver.tid(), new Val(2)));
        child.await();
        receiver.await();

        assertTrue(causalDone[0], "R must have completed both receives");
        assertEquals(1, causal[0], "the parent's earlier cd send must be delivered first");
        assertEquals(2, causal[1], "the spawned child's cd send must be delivered second");

        // Phase 2: concurrent pair — the control.
        final int[] concurrent = {-1, -1};
        final boolean[] concurrentDone = {false};
        MpProcess.Handle control =
                MpProcess.spawn(
                        "R2",
                        () -> {
                            concurrent[0] = Channel.recv(CommunicationModel.CD, Val.class).v();
                            concurrent[1] = Channel.recv(CommunicationModel.CD, Val.class).v();
                            concurrentDone[0] = true;
                        });
        MpProcess.Handle third =
                MpProcess.spawn(
                        "c1",
                        () -> Channel.send(CommunicationModel.CD, control.tid(), new Val(3)));
        MpProcess.Handle fourth =
                MpProcess.spawn(
                        "c2",
                        () -> Channel.send(CommunicationModel.CD, control.tid(), new Val(4)));
        third.await();
        fourth.await();
        control.await();

        assertTrue(concurrentDone[0], "R2 must have completed both receives");
        assertEquals(7, concurrent[0] + concurrent[1], "R2 must receive exactly 3 and 4");
        int order = concurrent[0] == 3 ? 0 : 1;
        if (order != suppress) {
            cdControlSawOrder[order] = true;
        }

        if (runs[3] == ITERATIONS) {
            assertTrue(
                    cdControlSawOrder[0] && cdControlSawOrder[1],
                    "cd-concurrent sends were never reordered, so phase 1's order proves nothing");
        }
    }

    /**
     * One sender's two {@code cd} sends to one destination arrive in send order (phase 1, every
     * iteration); the same two sends under {@code asyn} must be observed in both orders across the
     * iterations (phase 2, the control). The receiver of phase 2 first waits for a third message, sent
     * after the two; without it main has often sent only one when the receiver draws, and the reversed
     * order is rare.
     */
    @SuppressWarnings("checkstyle:MethodName")
    public void cd_sameSenderTwoSendsArriveInOrder() {
        runs[4]++;

        // Phase 1: two cd sends from one sender.
        final int[] causal = {-1, -1};
        final boolean[] causalDone = {false};
        MpProcess.Handle receiver =
                MpProcess.spawn(
                        "R",
                        () -> {
                            causal[0] = Channel.recv(CommunicationModel.CD, Val.class).v();
                            causal[1] = Channel.recv(CommunicationModel.CD, Val.class).v();
                            causalDone[0] = true;
                        });
        Channel.send(CommunicationModel.CD, receiver.tid(), new Val(1));
        Channel.send(CommunicationModel.CD, receiver.tid(), new Val(2));
        receiver.await();

        assertTrue(causalDone[0], "R must have completed both receives");
        assertEquals(1, causal[0], "a sender's first cd send must be delivered first");
        assertEquals(2, causal[1], "a sender's second cd send must be delivered second");

        // Phase 2: the same shape under asyn — the control.
        final int[] free = {-1, -1};
        final boolean[] freeDone = {false};
        MpProcess.Handle control =
                MpProcess.spawn(
                        "R2",
                        () -> {
                            Channel.recv(CommunicationModel.ASYN, Ping.class);
                            free[0] = Channel.recv(CommunicationModel.ASYN, Val.class).v();
                            free[1] = Channel.recv(CommunicationModel.ASYN, Val.class).v();
                            freeDone[0] = true;
                        });
        Channel.send(CommunicationModel.ASYN, control.tid(), new Val(3));
        Channel.send(CommunicationModel.ASYN, control.tid(), new Val(4));
        // R2 takes its first value only after this message, so both values are pending by then.
        Channel.send(CommunicationModel.ASYN, control.tid(), new Ping(MpProcess.self(), 0));
        control.await();

        assertTrue(freeDone[0], "R2 must have completed both receives");
        assertEquals(7, free[0] + free[1], "R2 must receive exactly 3 and 4");
        int order = free[0] == 3 ? 0 : 1;
        if (order != suppress) {
            asynControlSawOrder[order] = true;
        }

        if (runs[4] == ITERATIONS) {
            assertTrue(
                    asynControlSawOrder[0] && asynControlSawOrder[1],
                    "asyn sends from one sender were never reordered, so phase 1 proves nothing");
        }
    }

    /**
     * A blocked main ends its iteration: main spawns a child that never sends and then receives on
     * an empty buffer, so every iteration is blocked. Nothing after the receive is reachable, so
     * the cross-iteration check sits at the top: every earlier iteration's child ran to completion.
     */
    @SuppressWarnings("checkstyle:MethodName")
    public void blockedMain_endsTheIterationAndIsCountedBlocked() {
        blockedRuns[0]++;
        assertEquals(
                blockedRuns[0] - 1,
                silentChildRuns[0],
                "every earlier iteration's child must have run to completion before its iteration"
                        + " ended");

        MpProcess.Handle child =
                MpProcess.spawn(
                        "silent",
                        () -> {
                            Nondet.chooseBoolean();
                            if (suppress == NONE) {
                                silentChildRuns[0]++;
                            }
                        });

        // Nobody ever sends to main: the strategy blocks this receive in every iteration.
        Channel.recv(CommunicationModel.ASYN);

        child.await(); // unreachable: the receive above never returns
    }

    /**
     * The same program blocked on every iteration but the last, which sends to itself first and so
     * completes; its closing assertions report what the whole run did.
     */
    @SuppressWarnings("checkstyle:MethodName")
    public void blockedMainOnEveryIterationButTheLast_countsTheBlockedOnesAndCompletesTheLast() {
        blockedRuns[1]++;
        final boolean last = blockedRuns[1] == BLOCKED_ITERATIONS;

        MpProcess.Handle child =
                MpProcess.spawn(
                        "silent",
                        () -> {
                            Nondet.chooseBoolean();
                            if (suppress == NONE) {
                                silentChildRuns[1]++;
                            }
                        });

        if (last) {
            Channel.send(CommunicationModel.ASYN, MpProcess.self(), new Val(9));
        }
        Val got = Channel.recv(CommunicationModel.ASYN, Val.class);
        child.await();

        assertEquals(9, got.v(), "the last iteration's receive must read main's own send");
        assertEquals(
                BLOCKED_ITERATIONS, blockedRuns[1], "the body must have run once per iteration");
        assertEquals(
                BLOCKED_ITERATIONS,
                silentChildRuns[1],
                "every iteration's child must have run to completion");
    }
}
