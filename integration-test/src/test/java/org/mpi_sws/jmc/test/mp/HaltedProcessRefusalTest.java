package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

/** A process that an assumption has halted makes a call that JMC does not support: the check does not pass. */
public class HaltedProcessRefusalTest {

    record One() implements MpMessage {}

    /** The send after the call is missing in JMC. */
    private static void haltedProcessCalls(Runnable call) {
        Tid main = MpProcess.self();
        MpProcess.Handle process =
                MpProcess.spawn(
                        "halted",
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                call.run();
                                Channel.send(CommunicationModel.P2P, main, new One());
                            }
                        });
        process.await();
    }

    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-random"})
    void aSemaphore(String strategy) {
        JmcCheckerException e = failure(strategy, () -> new Semaphore(1));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-random"})
    void park(String strategy) {
        JmcCheckerException e = failure(strategy, () -> LockSupport.parkNanos(1));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    /** A daemon that waits for ever: Java never comes to its {@code finally} block, so nothing is refused there. */
    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-random", "mp-state"})
    void aProcessThatWaitsForEverIsNotRefused(String strategy) throws Exception {
        check(
                strategy,
                () ->
                        MpProcess.runMain(
                                () ->
                                        MpProcess.spawnDaemon(
                                                () -> {
                                                    try {
                                                        Channel.recv(CommunicationModel.P2P);
                                                    } finally {
                                                        new Semaphore(1);
                                                    }
                                                })));
    }

    private static JmcCheckerException failure(String strategy, Runnable call) {
        return assertThrows(JmcCheckerException.class, () -> check(strategy, () -> haltedProcessCalls(call)));
    }

    private static void check(String strategy, Runnable program) throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(50)
                                .seed(1L)
                                .reportPath("build/test-results/halted-refusal")
                                .build())
                .check(new JmcFunctionalTestTarget("halted", program::run));
    }
}
