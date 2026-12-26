package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Val;

/**
 * A receive guard that makes a call JMC does not model. The strategy evaluates the guard while it
 * handles an event, so the refusal reaches the program as a failure of that event; the check still
 * ends with the refusal. The class is instrumented, because the agent puts the refusal into the
 * guard. No {@code static} field but constants.
 */
public class MpGuardRefusalTest {

    /** The bound on the iterations of a check. */
    private static final int ITERATIONS = 10;

    /** The time limit of a check, in seconds. */
    private static final int LIMIT_SECONDS = 60;

    /** What the check says about the refused call. */
    private static final String REFUSAL =
            "not supported: new java.util.concurrent.Semaphore(int)";

    /** Checks the program with the strategy; returns the message the check fails with. */
    private static String failure(String strategy, JmcFunctionalTestTarget.Target program)
            throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .build());
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(LIMIT_SECONDS),
                                        () ->
                                                checker.check(
                                                        new JmcFunctionalTestTarget(
                                                                "guard-refusal", program))));
        return thrown.getMessage();
    }

    /** A guard that makes the refused call. */
    private static Predicate<MpMessage> refusedGuard() {
        return m -> new Semaphore(1).availablePermits() == 1;
    }

    /** Sends a message to the calling task and receives it with the guard. */
    private static void sendToSelfAndReceive(Predicate<MpMessage> guard) {
        Channel.send(CommunicationModel.ASYN, MpProcess.self(), new Val(1));
        Channel.recv(CommunicationModel.ASYN, guard);
    }

    /** A process receives its own message: the guard is evaluated on its own request. */
    private static void processReceivesItsOwnMessage() {
        MpProcess.spawn("receiver", () -> sendToSelfAndReceive(refusedGuard())).await();
    }

    /** A process receives the message of another: either may cause the guard to be evaluated. */
    private static void processReceivesFromAnother() {
        MpProcess.Handle receiver =
                MpProcess.spawn(
                        "receiver", () -> Channel.recv(CommunicationModel.ASYN, refusedGuard()));
        MpProcess.Handle sender =
                MpProcess.spawn(
                        "sender",
                        () -> Channel.send(CommunicationModel.ASYN, receiver.tid(), new Val(1)));
        sender.await();
        receiver.await();
    }

    /** A thread, not a process, receives its own message with the guard; main joins it. */
    private static void threadReceivesItsOwnMessage(Predicate<MpMessage> guard) {
        Thread worker = new Thread(() -> sendToSelfAndReceive(guard));
        worker.start();
        try {
            worker.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The guard is refused on the request of its process; strategy mp-random. */
    @Test
    public void ownMessageMpRandom() throws Exception {
        assertEquals(
                REFUSAL, failure("mp-random", MpGuardRefusalTest::processReceivesItsOwnMessage));
    }

    /** The guard is refused on the request of its process; strategy must. */
    @Test
    public void ownMessageMust() throws Exception {
        assertEquals(REFUSAL, failure("must", MpGuardRefusalTest::processReceivesItsOwnMessage));
    }

    /** The guard is refused on a message of another process; strategy mp-random. */
    @Test
    public void messageOfAnotherMpRandom() throws Exception {
        assertEquals(
                REFUSAL, failure("mp-random", MpGuardRefusalTest::processReceivesFromAnother));
    }

    /** The guard is refused on a message of another process; strategy must. */
    @Test
    public void messageOfAnotherMust() throws Exception {
        assertEquals(REFUSAL, failure("must", MpGuardRefusalTest::processReceivesFromAnother));
    }

    /**
     * The guard is refused in a thread: the thread ends by the halt that the runtime makes of the
     * refusal, and that halt is recorded as the failure of the thread. The refusal is reported.
     */
    @Test
    public void ownMessageOfThreadMpRandom() throws Exception {
        assertEquals(
                REFUSAL,
                failure("mp-random", () -> threadReceivesItsOwnMessage(refusedGuard())));
    }

    /** An exception of the guard itself, without a refusal, is reported as the thread's failure. */
    @Test
    public void failingGuardOfThreadMpRandom() throws Exception {
        String message =
                failure(
                        "mp-random",
                        () ->
                                threadReceivesItsOwnMessage(
                                        m -> {
                                            throw new IllegalStateException("of the guard");
                                        }));
        assertTrue(
                message.matches("(?s)Task \\d+ failed in iteration \\d+: .*of the guard.*"),
                "message: " + message);
    }
}
