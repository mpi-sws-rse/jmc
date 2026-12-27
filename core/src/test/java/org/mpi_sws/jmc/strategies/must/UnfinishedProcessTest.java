package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;

import java.time.Duration;
import java.util.List;

/**
 * Main returns while a process can still take steps. The iteration ends with main, so the steps would never be run and
 * a failure among them never reported: the check fails instead.
 */
class UnfinishedProcessTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    private record Msg(int v) implements MpMessage {}

    private static JmcModelCheckerReport check(Runnable program, List<String> roles) throws JmcCheckerException {
        String path = "build/test-results/unfinished-process";
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                .strategyConstructor(c -> roles == null ? new MustStrategy(1L, path)
                        : new MustStrategy(1L, path, roles, roles))
                .numIterations(0).timeout(Duration.ofSeconds(60)).seed(1L).reportPath(path).build())
                .check(new JmcFunctionalTestTarget("unfinished", program::run));
    }

    private static void refused(String processes, Runnable program) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(program, null));
        assertTrue(e.getMessage().contains("main returned while process(es) " + processes + " had not ended"),
                e.getMessage());
    }

    private static void accepted(int blocked, Runnable program) throws JmcCheckerException {
        JmcModelCheckerReport r = check(program, null);
        assertEquals(1, r.getTotalIterations());
        assertEquals(blocked, r.getBlockedIterations());
    }

    private static void boom() {
        throw new AssertionError("boom");
    }

    private static void receive() {
        Channel.recv(P2P);
    }

    /** {@code runMain} with a daemon, so that main raises its final request, and then {@code late}. */
    private static Runnable afterRunMain(Runnable late) {
        return () -> {
            MpProcess.runMain(() -> MpProcess.spawnDaemon(UnfinishedProcessTest::receive));
            late.run();
        };
    }

    @Test
    void processNotAwaited() {
        refused("[m/0]", () -> MpProcess.spawn("p", UnfinishedProcessTest::boom));
        refused("[m/0]", () -> MpProcess.runMain(() -> MpProcess.spawn("p", UnfinishedProcessTest::boom)));
        refused("[m/1]", () -> {
            MpProcess.Handle a = MpProcess.spawn("a", () -> { });
            MpProcess.spawn("p", UnfinishedProcessTest::boom);
            a.await();
        });
    }

    @Test
    void daemonCreatedAfterRunMain() {
        refused("[m/1 (a daemon)]", afterRunMain(() -> MpProcess.spawnDaemon(UnfinishedProcessTest::boom)));
        refused("[m/1 (a daemon)]", afterRunMain(() -> MpProcess.spawnDaemon(() -> MpProcess.assume(false))));
        refused("[m/1 (a daemon)]", afterRunMain(() -> MpProcess.spawnDaemon(UnfinishedProcessTest::receive)));
        refused("[m/1 (a daemon)]", afterRunMain(Mutex::create));
        refused("[m/1/0 (a daemon)]", afterRunMain(() -> MpProcess.spawn("late",
                () -> MpProcess.spawnDaemon(UnfinishedProcessTest::boom)).await()));
        refused("[m/1]", afterRunMain(() -> MpProcess.spawn("late", UnfinishedProcessTest::boom)));
    }

    /** With an export only the summary looked at the processes, and it leaves daemons out. */
    @Test
    void daemonCreatedAfterRunMain_export() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(afterRunMain(
                () -> MpProcess.spawnDaemon(UnfinishedProcessTest::boom)), List.of()));
        assertTrue(e.getMessage().contains("[m/1 (a daemon)] had not ended"), e.getMessage());
    }

    /** Main catches the exception that ends it at a failed assume, and goes on. */
    @Test
    void mainGoesOnAfterItsBlock_export() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(() -> {
            try {
                MpProcess.assume(false);
            } catch (RuntimeException caught) {
                // the program must not do this
            }
            MpProcess.spawn("p", UnfinishedProcessTest::boom);
        }, List.of("p")));
        assertTrue(e.getMessage().contains("[m/0] had not ended"), e.getMessage());
    }

    /** A process that ended before main returned need not be awaited, and one that blocked has no step left. */
    @Test
    void processThatEndedOrBlocked() throws Exception {
        accepted(0, () -> {
            MpProcess.spawn("a", () -> { });
            MpProcess.spawn("b", () -> { }).await(); // a, the lower number, runs first
        });
        accepted(1, () -> MpProcess.runMain(() -> {
            MpProcess.spawnDaemon(() -> { });
            MpProcess.spawn("p", UnfinishedProcessTest::receive);
        }));
    }

    /** A process that was created and never started has no step to take. */
    @Test
    void processNeverStarted() throws Exception {
        accepted(0, () -> new MpThread(UnfinishedProcessTest::boom));
    }

    /** Daemons that have ended or are blocked when main returns, whenever they were created. */
    @Test
    void daemonsCreatedInTime() throws Exception {
        accepted(0, () -> MpProcess.runMain(() -> MpProcess.spawnDaemon(UnfinishedProcessTest::receive)));
        accepted(0, () -> MpProcess.runMain(() -> MpProcess.spawnDaemon(
                () -> MpProcess.spawnDaemon(UnfinishedProcessTest::receive))));
        accepted(0, afterRunMain(() -> MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> { }))));
    }

    @Test
    void failureOfADaemonInTimeIsReported() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check(() -> MpProcess.runMain(() -> MpProcess.spawnDaemon(UnfinishedProcessTest::boom)), null));
        assertTrue(e.getMessage().contains("failed: java.lang.AssertionError: boom"), e.getMessage());
    }
}
