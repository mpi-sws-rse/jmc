package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Ping;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Pong;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Val;

import java.util.Optional;

/**
 * End to end through the {@code @JmcCheck} route: programs written against {@code
 * org.mpi_sws.jmc.api.mp} running under {@code JmcRuntime} and the bytecode agent, answered by
 * {@code "mp-random"} ({@code org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy}). They
 * exercise the message-passing events ({@code MP_SEND_EVENT}, {@code MP_RECV_REQUEST_EVENT}, {@code
 * ND_EVENT}) and the strategy's answers to them.
 *
 * <p><b>Every row here is self-contained within one iteration.</b> The JUnit descriptor gives every
 * iteration of an instance {@code @JmcCheck} method a fresh test instance, so an instance field
 * cannot carry state from one iteration to the next. The programs whose claims need such state —
 * "both outcomes of a strategy choice are observed across iterations", and the blocked-main row
 * that counts its own iterations — live in {@link MpApiWiringBodies} and are driven, on one
 * receiver for the whole run, by {@link MpApiWiringFixedInstanceTest}, which also proves that each
 * of their cross-iteration assertions fires when violated.
 *
 * <p><b>A failure in a spawned task cannot fail the test.</b> {@code JmcThread.run} catches and
 * only logs what a spawned body throws, and an {@code AssertionError} escapes to the
 * uncaught-exception handler instead. So every spawned process here <em>records</em> into an array
 * captured from the enclosing method, and the <em>main</em> task asserts after awaiting it; an
 * assertion failure in main fails the run.
 *
 * <p><b>Execution counts.</b> {@code @JmcExpectExecutions} is checked against {@code total −
 * blocked}, and {@code mp-random} counts an iteration as blocked the first time it blocks a task.
 * So {@code @JmcExpectExecutions(numIterations)} claims "every iteration ran and none was blocked":
 * a run in which a receive found no sender reports fewer executions and fails.
 *
 * <p><b>A blocked main.</b> The last row is the other side: main's blocking receive can never be
 * answered. {@code JmcTestExecutor} invokes the body reflectively and rethrows main's {@code
 * HaltTaskException} unwrapped, so {@code JmcModelChecker.check} ends the iteration and counts it
 * blocked instead of failing the run.
 */
public class MpApiWiringTest {

    /** The iteration budget of the blocked-main row. */
    private static final int BLOCKED_ITERATIONS = 10;

    // ------------------------------------------------------------------ the wiring, end to end

    /**
     * The smallest complete round trip: main spawns a ponger, sends it a {@code Ping} carrying its
     * own {@link MpProcess#self()}, the ponger receives and replies, main receives the reply.
     * Exercises {@code MP_SEND_EVENT}, {@code MP_RECV_REQUEST_EVENT}, the strategy's park/retry path
     * (whichever of the two receives runs first has nothing to read and must be parked, not spun
     * on), and the delivery of the answer through {@code SchedulingChoice}'s value.
     *
     * <p>Non-vacuous in three ways: the echoed value is asserted to be {@code 41 + 1}, so a {@code
     * recv} that returned the request instead of the reply, or a stale message, fails; {@code
     * @JmcExpectExecutions} pins that every iteration completed unblocked; and the ponger's receipt
     * is recorded and asserted, so a ponger whose body never ran fails rather than passing quietly.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-random", numIterations = 10)
    @JmcExpectExecutions(10)
    // Checkstyle's MethodName suppression is an XPath filter keyed on a method annotation whose
    // IDENT contains "Test"; @JmcCheck does not, so a @JmcCheck test needs the suppression a
    // @Test one does not.
    @SuppressWarnings("checkstyle:MethodName")
    public void pingPong_underMpRandom_completesAllIterations() {
        final Tid main = MpProcess.self();
        final int[] pongerSaw = {-1};

        MpProcess.Handle ponger =
                MpProcess.spawn(
                        "ponger",
                        () -> {
                            Ping p = Channel.recv(CommunicationModel.ASYN, Ping.class);
                            pongerSaw[0] = p.v();
                            Channel.send(CommunicationModel.ASYN, p.from(), new Pong(p.v() + 1));
                        });

        Channel.send(CommunicationModel.ASYN, ponger.tid(), new Ping(main, 41));
        Pong reply = Channel.recv(CommunicationModel.ASYN, Pong.class);
        ponger.await();

        assertEquals(41, pongerSaw[0], "the ponger must have received the ping");
        assertEquals(42, reply.v(), "main must read the reply, not the request");
    }

    /**
     * Two sends from one sender on one {@code p2p} channel are received in send order.
     *
     * <p>Under {@code p2p} this is a tautology — only the earliest matching pending message per
     * sender is deliverable, so the strategy has no second option. It is a smoke test of the
     * wiring: it fails if send indices are not assigned in program order, if a sender's pending
     * queue is not returned in emission order, or if the second receive's answer goes to the wrong
     * task. The receiver is also asserted to have run to completion, so a silently killed receiver
     * cannot leave {@code {1, 2}} behind.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-random", numIterations = 10)
    @JmcExpectExecutions(10)
    @SuppressWarnings("checkstyle:MethodName")
    public void p2p_twoSendsFromOneSender_arriveInOrder() {
        final int[] got = {-1, -1};
        final boolean[] finished = {false};

        MpProcess.Handle receiver =
                MpProcess.spawn(
                        "receiver",
                        () -> {
                            got[0] = Channel.recv(CommunicationModel.P2P, Val.class).v();
                            got[1] = Channel.recv(CommunicationModel.P2P, Val.class).v();
                            finished[0] = true;
                        });

        Channel.send(CommunicationModel.P2P, receiver.tid(), new Val(1));
        Channel.send(CommunicationModel.P2P, receiver.tid(), new Val(2));
        receiver.await();

        assertTrue(finished[0], "the receiver must have completed both receives");
        assertEquals(1, got[0], "p2p delivers a sender's first send first");
        assertEquals(2, got[1], "p2p delivers a sender's second send second");
    }

    /**
     * A non-blocking receive with nothing it can read returns {@code ⊥} — {@link Optional#empty()}.
     *
     * <p>Deterministic: with no candidate the strategy's only option is {@code ⊥}. The second
     * {@code tryRecv} runs <em>after</em> a message has been made pending but carries a guard that
     * excludes it, so "empty" means "nothing this receive may read", not "the buffers are empty".
     * The closing blocking {@code recv} then reads that same message, proving it really was pending
     * throughout.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-random", numIterations = 10)
    @JmcExpectExecutions(10)
    @SuppressWarnings("checkstyle:MethodName")
    public void tryRecv_withNothingPending_returnsEmpty() {
        final Tid main = MpProcess.self();

        assertTrue(
                Channel.tryRecv(CommunicationModel.ASYN).isEmpty(),
                "a non-blocking receive with an empty buffer must read ⊥");

        Channel.send(CommunicationModel.ASYN, main, new Val(7));

        assertTrue(
                Channel.tryRecv(CommunicationModel.ASYN, Val.class, m -> m.v() == 8).isEmpty(),
                "a guard that matches nothing pending must read ⊥");
        assertEquals(
                7,
                Channel.recv(CommunicationModel.ASYN, Val.class).v(),
                "the message excluded by the guard must still be pending");
    }

    // ------------------------------------------------------- a blocked main on the @JmcCheck path

    /**
     * A <b>blocked main</b> ends its iteration and the iteration is counted blocked, on the {@code
     * @JmcCheck} route, the only route on which {@code @JmcExpectExecutions} exists.
     *
     * <p>Main spawns a child that never sends, then does a blocking {@code recv} on an empty buffer;
     * every iteration ends with main blocked. {@code @JmcExpectExecutions(0)} is the claim: the run
     * does not fail and every iteration was counted blocked. Had main's {@code HaltTaskException}
     * been wrapped, the run would fail with an {@code InvocationTargetException} instead.
     *
     * <p>The run-level facts this row cannot see from inside one iteration — the body ran ten times
     * (ruling out {@code total = 0}, which also satisfies {@code @JmcExpectExecutions(0)}) and every
     * iteration's child ran to completion — are asserted by {@link
     * MpApiWiringFixedInstanceTest#blockedMainEveryIteration} and {@link
     * MpApiWiringFixedInstanceTest#blockedMainButTheLast} on the same executor path.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-random", numIterations = BLOCKED_ITERATIONS)
    @JmcExpectExecutions(0)
    @SuppressWarnings("checkstyle:MethodName")
    public void blockedMain_endsTheIterationAndIsCountedBlocked() {
        MpProcess.Handle child = MpProcess.spawn("silent", () -> Nondet.chooseBoolean());

        // Nobody ever sends to main: the strategy blocks this receive in every iteration.
        Channel.recv(CommunicationModel.ASYN);

        child.await(); // unreachable: the receive above never returns
    }
}
