package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Val;

/**
 * A receive guard that calls JMC and catches what the call throws. A guard has no turn, whenever a
 * strategy evaluates it, so the call has no result; the check must not pass with the value that the guard then returns.
 */
public class MpCallInGuardTest {

    private static void call(String name) {
        switch (name) {
            case "random" -> new JmcRandom().nextInt(2);
            case "lock" -> new ReentrantLock().lock();
            case "nondet" -> Nondet.chooseIndex(2);
            case "self" -> MpProcess.self();
            case "semaphore" -> new Semaphore(1);
            case "none" -> { }
            default -> throw new IllegalArgumentException(name);
        }
    }

    /** Takes every message, whatever the call does. */
    private static Predicate<MpMessage> guard(String name) {
        return m -> {
            try {
                call(name);
            } catch (RuntimeException e) {
                // the guard goes on
            }
            return true;
        };
    }

    private static void ownMessage(String name) {
        MpProcess.spawn(
                        "receiver",
                        () -> {
                            Channel.send(CommunicationModel.ASYN, MpProcess.self(), new Val(1));
                            Channel.recv(CommunicationModel.ASYN, guard(name));
                        })
                .await();
    }

    private static void messageOfAnother(String name) {
        MpProcess.Handle receiver =
                MpProcess.spawn("receiver", () -> Channel.recv(CommunicationModel.ASYN, guard(name)));
        MpProcess.Handle sender =
                MpProcess.spawn(
                        "sender", () -> Channel.send(CommunicationModel.ASYN, receiver.tid(), new Val(1)));
        sender.await();
        receiver.await();
    }

    private static void check(String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(10)
                                .seed(1L)
                                .build());
        assertTimeoutPreemptively(
                Duration.ofSeconds(60),
                () -> checker.check(new JmcFunctionalTestTarget("call-in-guard", program)));
    }

    @ParameterizedTest
    @CsvSource({
        "must, random", "must, lock", "must, nondet", "must, self",
        "mp-random, random", "mp-random, lock", "mp-random, nondet", "mp-random, self",
        "mp-state, random", "mp-state, lock", "mp-state, nondet", "mp-state, self"
    })
    void aCaughtFailureOfTheCallEndsTheCheck(String strategy, String name) {
        JmcCheckerException own = assertThrows(JmcCheckerException.class, () -> check(strategy, () -> ownMessage(name)));
        JmcCheckerException other =
                assertThrows(JmcCheckerException.class, () -> check(strategy, () -> messageOfAnother(name)));
        String text = "A call of JMC where no task runs, such as in the guard of a receive, failed";
        assertTrue(own.getMessage().startsWith(text), own.getMessage());
        assertTrue(other.getMessage().startsWith(text), other.getMessage());
    }

    /** The sender is halted by an assumption; must evaluates the guard on its thread, in the step of its end. */
    private static void messageOfAHaltedProcess(String name) {
        MpProcess.Handle receiver =
                MpProcess.spawn("receiver", () -> Channel.recv(CommunicationModel.ASYN, guard(name)));
        MpProcess.Handle sender =
                MpProcess.spawn(
                        "sender",
                        () -> {
                            Channel.send(CommunicationModel.ASYN, receiver.tid(), new Val(1));
                            JmcAssume.assume(false);
                        });
        receiver.await();
        sender.await();
    }

    @ParameterizedTest
    @CsvSource({
        "must, random, No current task", "must, self, No current task", "must, semaphore, not supported",
        "mp-random, random, No current task", "mp-random, self, No current task",
        "mp-random, semaphore, not supported"
    })
    void theThreadOfAHaltedProcessDoesNotHideIt(String strategy, String name, String text) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class, () -> check(strategy, () -> messageOfAHaltedProcess(name)));
        assertTrue(e.getMessage().contains(text), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-random", "mp-state"})
    void aGuardWithoutACallPasses(String strategy) throws Exception {
        check(strategy, () -> ownMessage("none"));
        check(strategy, () -> messageOfAnother("none"));
        if (!strategy.equals("mp-state")) {
            // mp-state refuses assumptions.
            check(strategy, () -> messageOfAHaltedProcess("none"));
        }
    }
}
