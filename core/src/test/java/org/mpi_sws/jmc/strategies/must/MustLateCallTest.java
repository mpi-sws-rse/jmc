package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;

import java.time.Duration;
import java.util.function.Consumer;

/**
 * Main uses the message-passing API after its final request, which {@code MpProcess.runMain} raises in a program with
 * daemons and which ends the processes. Such a call is an error, whatever it is.
 */
class MustLateCallTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    private record Msg(int v) implements MpMessage {}

    private static JmcModelCheckerReport check(Runnable program) throws JmcCheckerException {
        String path = "build/test-results/must-late-call";
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                .strategyConstructor(c -> new MustStrategy(1L, path))
                .numIterations(0).timeout(Duration.ofSeconds(60)).seed(1L).reportPath(path).build())
                .check(new JmcFunctionalTestTarget("late", program::run));
    }

    private static void receive() {
        Channel.recv(P2P);
    }

    /** {@code runMain} with a daemon that waits for ever, and then {@code late} with that daemon. */
    private static Runnable afterRunMain(Consumer<MpProcess.Handle> late) {
        return () -> {
            MpProcess.Handle[] daemon = {null};
            MpProcess.runMain(() -> daemon[0] = MpProcess.spawnDaemon(MustLateCallTest::receive));
            late.accept(daemon[0]);
        };
    }

    private static void refused(String event, Consumer<MpProcess.Handle> late) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(afterRunMain(late)));
        assertTrue(e.getMessage().contains("main used the message-passing API after its final request was answered ("
                + event + " after"), e.getMessage());
    }

    private static void accepted(Runnable program) throws JmcCheckerException {
        assertEquals(1, check(program).getTotalIterations());
    }

    @Test
    void aLateProcessIsRefused() {
        refused("TASK_CREATED_EVENT", d -> MpProcess.spawnDaemon(() -> { }));
        refused("TASK_CREATED_EVENT", d -> MpProcess.spawn("p", () -> { }).await());
        refused("TASK_CREATED_EVENT", d -> MpProcess.createDaemon());
        refused("TASK_CREATED_EVENT", d -> Mutex.create());
        refused("TASK_CREATED_EVENT", d -> MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> { })));
    }

    @Test
    void aLateCommunicationIsRefused() {
        refused("MP_SEND_EVENT", d -> Channel.send(P2P, d.tid(), new Msg(1)));
        refused("MP_RECV_REQUEST_EVENT", d -> receive());
        refused("ND_EVENT", d -> Nondet.chooseBoolean());
    }

    /** Started late, but created in time: the start raises its event on the thread of the process. */
    @Test
    void aLateStartIsRefused() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(() -> {
            MpProcess.Pending[] late = {null};
            MpProcess.runMain(() -> late[0] = MpProcess.createDaemon());
            late[0].start(() -> { });
        }));
        assertTrue(e.getMessage().contains("(START_EVENT after"), e.getMessage());
    }

    @Test
    void aLateAwaitIsRefused() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(() -> {
            MpProcess.Handle[] p = {null};
            MpProcess.runMain(() -> {
                MpProcess.spawnDaemon(MustLateCallTest::receive);
                p[0] = MpProcess.spawn("p", () -> { });
            });
            p[0].await();
        }));
        assertTrue(e.getMessage().contains("(JOIN_REQUEST_EVENT after"), e.getMessage());
    }

    /** Main catches the error and ends normally. */
    @Test
    void aCaughtRefusalIsReported() {
        refused("MP_SEND_EVENT", d -> {
            try {
                Channel.send(P2P, d.tid(), new Msg(1));
            } catch (RuntimeException caught) {
                // goes on
            }
        });
    }

    @Test
    void whatRaisesNoEventIsAccepted() throws Exception {
        accepted(afterRunMain(d -> MpProcess.self()));
        accepted(() -> MpProcess.runMain(afterRunMain(d -> { })));
    }

    /** An assumption that holds, and a lock, are no part of the message-passing API. */
    @Test
    void whatIsNoPartOfTheApiIsAccepted() throws Exception {
        accepted(afterRunMain(d -> JmcAssume.assume(true)));
        accepted(() -> {
            JmcReentrantLock lock = new JmcReentrantLock();
            lock.lock();
            MpProcess.runMain(() -> MpProcess.spawnDaemon(MustLateCallTest::receive));
            lock.unlock();
            lock.lock();
            lock.unlock();
        });
    }

    /** Without daemons there is no final request, so nothing is late. */
    @Test
    void aProgramWithoutDaemonsIsNotAffected() throws Exception {
        accepted(() -> {
            MpProcess.runMain(() -> MpProcess.spawn("a", () -> { }).await());
            MpProcess.spawn("b", () -> { }).await();
        });
    }
}
