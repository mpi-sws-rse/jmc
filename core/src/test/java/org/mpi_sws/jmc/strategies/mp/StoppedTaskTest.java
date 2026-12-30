package org.mpi_sws.jmc.strategies.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

/**
 * A process that JMC stops at a receive without an answer, and that goes on all the same: it catches the stop, or its
 * clean-up code fails in the JVM.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class StoppedTaskTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    private static volatile boolean wentOn;

    /** The text of the failure and of its causes; empty if the check has passed. */
    private static String check(String strategy, Runnable program) {
        return check(strategy, 300L, program);
    }

    private static String check(String strategy, long maxEvents, Runnable program) {
        StringBuilder text = new StringBuilder();
        try {
            JmcModelCheckerReport report =
                    new JmcModelChecker(
                                    new JmcCheckerConfiguration.Builder()
                                            .strategyType(strategy)
                                            .numIterations(5)
                                            .seed(1L)
                                            .maxEvents(maxEvents)
                                            .reportPath("build/test-results/stopped-task")
                                            .build())
                            .check(new JmcFunctionalTestTarget("stopped", () -> MpProcess.runMain(program)));
            if (report.getErrorMessage() != null) {
                text.append(report.getErrorMessage());
            }
        } catch (Throwable t) {
            for (Throwable e = t; e != null; e = e.getCause()) {
                text.append(" | ").append(e);
            }
        }
        return text.toString();
    }

    private static void server() {
        while (true) {
            try {
                Channel.recv(P2P);
            } catch (RuntimeException e) {
                // as a server that must not end by the failure of one request
            }
        }
    }

    /** The process never ends, so neither does the execution: the bound of the events ends it, and says so. */
    @Test
    void loopThatCatchesTheStop_mpRandom() {
        loopThatCatchesTheStop("mp-random");
    }

    @Test
    void loopThatCatchesTheStop_mpState() {
        loopThatCatchesTheStop("mp-state");
    }

    private void loopThatCatchesTheStop(String strategy) {
        String text = check(strategy, () -> MpProcess.spawn("server", StoppedTaskTest::server).await());
        assertTrue(text.contains("more than 300 events"), text);
    }

    @Test
    void loopOfADaemonThatCatchesTheStop_mpRandom() {
        loopOfADaemonThatCatchesTheStop("mp-random");
    }

    @Test
    void loopOfADaemonThatCatchesTheStop_mpState() {
        loopOfADaemonThatCatchesTheStop("mp-state");
    }

    private void loopOfADaemonThatCatchesTheStop(String strategy) {
        String text =
                check(
                        strategy,
                        () -> {
                            MpProcess.spawnDaemon(StoppedTaskTest::server);
                            Channel.recv(P2P);
                        });
        assertTrue(text.contains("more than 300 events"), text);
    }

    private static int deeper(int n) {
        return 1 + deeper(n + 1);
    }

    private static void overflowInTheCleanUp() {
        try {
            Channel.recv(P2P);
        } finally {
            deeper(0);
        }
    }

    /** Nobody awaits the process: its error is reported all the same. */
    @Test
    void errorOfTheVirtualMachineInTheCleanUp_mpRandom() {
        errorOfTheVirtualMachineInTheCleanUp("mp-random");
    }

    @Test
    void errorOfTheVirtualMachineInTheCleanUp_mpState() {
        errorOfTheVirtualMachineInTheCleanUp("mp-state");
    }

    private void errorOfTheVirtualMachineInTheCleanUp(String strategy) {
        String text =
                check(
                        strategy,
                        () -> {
                            MpProcess.spawn("p", StoppedTaskTest::overflowInTheCleanUp);
                            Channel.recv(P2P);
                        });
        assertTrue(text.contains("StackOverflowError"), text);
        text =
                check(
                        strategy,
                        () -> {
                            MpProcess.spawnDaemon(StoppedTaskTest::overflowInTheCleanUp);
                            Channel.recv(P2P);
                        });
        assertTrue(text.contains("StackOverflowError"), text);
    }

    /** The awaiter gets the error too. */
    @Test
    void errorOfTheVirtualMachineInAnAwaitedProcess_mpRandom() {
        errorOfTheVirtualMachineInAnAwaitedProcess("mp-random");
    }

    @Test
    void errorOfTheVirtualMachineInAnAwaitedProcess_mpState() {
        errorOfTheVirtualMachineInAnAwaitedProcess("mp-state");
    }

    private void errorOfTheVirtualMachineInAnAwaitedProcess(String strategy) {
        String text = check(strategy, () -> MpProcess.spawn("p", StoppedTaskTest::overflowInTheCleanUp).await());
        assertTrue(text.contains("StackOverflowError"), text);
    }

    /** With one of the bounds, the event that passes it is the start of the prepared process. */
    @Test
    void boundPassedByAStartInTheCleanUp() {
        for (String strategy : new String[] {"mp-random", "mp-state"}) {
            for (long bound = 1; bound <= 20; bound++) {
                String text =
                        check(
                                strategy,
                                bound,
                                () -> {
                                    MpProcess.spawn(
                                            "p",
                                            () -> {
                                                MpProcess.Pending prepared = MpProcess.create("w");
                                                try {
                                                    Channel.recv(P2P);
                                                } finally {
                                                    prepared.start(() -> {});
                                                }
                                            });
                                    Channel.recv(P2P);
                                });
                assertTrue(
                        text.contains("more than " + bound + " events") || text.contains("never started"),
                        strategy + " " + bound + ": " + text);
            }
        }
    }

    /** In the program the process waits for ever, and so does main: nothing after the await runs. */
    @Test
    void awaitOfAProcessThatCatchesTheStop_mpRandom() {
        awaitOfAProcessThatCatchesTheStop("mp-random");
    }

    @Test
    void awaitOfAProcessThatCatchesTheStop_mpState() {
        awaitOfAProcessThatCatchesTheStop("mp-state");
    }

    private void awaitOfAProcessThatCatchesTheStop(String strategy) {
        wentOn = false;
        String text =
                check(
                        strategy,
                        () -> {
                            MpProcess.spawn(
                                            "p",
                                            () -> {
                                                try {
                                                    Channel.recv(P2P);
                                                } catch (RuntimeException e) {
                                                    // goes on
                                                }
                                            })
                                    .await();
                            wentOn = true;
                        });
        assertEquals("", text);
        assertFalse(wentOn, "the code after the await has run");
    }
}
