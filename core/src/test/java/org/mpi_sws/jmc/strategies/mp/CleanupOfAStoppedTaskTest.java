package org.mpi_sws.jmc.strategies.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Clean-up code of a task that the strategy stopped, under {@code mp-random}, {@code mp-state} and {@code must}.
 *
 * <p>These strategies stop a task that waits (at a receive nothing answers, at a failed {@code MpProcess.assume}, at
 * the await of such a task) only when no task can run any more. In the program that task waits for ever, and in Java
 * its {@code finally} blocks and handlers never run. They run here only because the task is stopped by an exception
 * so that the iteration can end. What they do is therefore no part of any execution: a call of the message-passing
 * API from them has no effect and stops the task again, the check passes, and the execution counts as blocked or
 * not exactly as it does without the clean-up code. This is loud in neither direction on purpose: a refusal would
 * fail a correct program for code that Java never runs.
 *
 * <p>{@code JmcAssume.assume(false)} stops a process as {@code MpProcess.assume(false)} does. {@code mp-state} does not
 * accept it.
 */
class CleanupOfAStoppedTaskTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final List<String> STRATEGIES = List.of("mp-random", "mp-state", "must");
    private static final List<String> CALLS = List.of("send", "choice", "receive", "try-receive", "spawn");

    /** How often a call made by clean-up code returned to it, in the check under way. */
    private static final int[] RETURNED = new int[1];

    record Msg(int n) implements MpMessage {}

    /** How a check ended: its report, or what it threw. */
    record Outcome(JmcModelCheckerReport report, Throwable thrown) {
        String failure() {
            StringBuilder b = new StringBuilder(report == null || report.getErrorMessage() == null
                    ? "" : report.getErrorMessage());
            for (Throwable t = thrown; t != null; t = t.getCause()) {
                b.append(" | ").append(t);
            }
            return b.toString();
        }
    }

    private static Outcome check(String strategy, Runnable program) {
        RETURNED[0] = 0;
        try {
            return new Outcome(new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy)
                    .numIterations(20).seed(1L).reportPath("build/test-results/cleanup-of-a-stopped-task").build())
                    .check(new JmcFunctionalTestTarget("cleanup", () -> MpProcess.runMain(program))), null);
        } catch (Throwable t) {
            return new Outcome(null, t);
        }
    }

    /** The check passed; every execution was a blocked one, or none; no call of the clean-up code returned. */
    private static void noEffect(String label, Outcome o, boolean blocked) {
        assertNull(o.thrown(), label + ": " + o.failure());
        assertNull(o.report().getErrorMessage(), label);
        assertTrue(o.report().getTotalIterations() > 0, label);
        assertEquals(blocked ? o.report().getTotalIterations() : 0, o.report().getBlockedIterations(),
                label + ": blocked executions of " + o.report().getTotalIterations());
        assertEquals(0, RETURNED[0], label + ": calls of the clean-up code that returned");
    }

    private static void call(String call, Tid to) {
        switch (call) {
            case "send" -> Channel.send(ASYN, to, new Msg(7));
            case "choice" -> Nondet.chooseIndex(2);
            case "receive" -> Channel.recv(P2P);
            case "try-receive" -> Channel.tryRecv(P2P);
            default -> MpProcess.spawn("late", () -> {
                throw new AssertionError("the late process ran");
            });
        }
        RETURNED[0]++;
    }

    /** Waits in the way {@code wait} names; when it is stopped, its {@code finally} block makes the call. */
    private static void stoppedThen(String wait, String call) {
        Tid self = MpProcess.self();
        try {
            if (wait.equals("assume")) {
                MpProcess.assume(false);
            } else if (wait.equals("plain assume")) {
                JmcAssume.assume(false);
            } else {
                Channel.recv(P2P);
            }
        } finally {
            call(call, self);
        }
    }

    /**
     * A process waits at a receive that nothing answers, or at a failed assume, and main waits too: for a message,
     * or for the process. Every execution is blocked, with and without the call in the {@code finally} block.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void callInTheCleanupOfAStoppedProcess_hasNoEffect() {
        for (String strategy : STRATEGIES) {
            for (String wait : List.of("receive", "assume", "plain assume")) {
                if (wait.equals("plain assume") && strategy.equals("mp-state")) {
                    continue;
                }
                for (String call : CALLS) {
                    noEffect(strategy + " " + wait + ", main receives, " + call, check(strategy, () -> {
                        MpProcess.spawn("p", () -> stoppedThen(wait, call));
                        Channel.recv(P2P);
                    }), true);
                    noEffect(strategy + " " + wait + ", main awaits, " + call, check(strategy, () -> {
                        MpProcess.Handle p = MpProcess.spawn("p", () -> stoppedThen(wait, call));
                        p.await();
                    }), true);
                }
            }
        }
    }

    /**
     * A daemon waits at a receive when main returns: the normal end of a daemon, and no blocked execution. In Java a
     * daemon's {@code finally} block does not run when main returns.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void callInTheCleanupOfADaemonAtMainsReturn_hasNoEffect() {
        for (String strategy : STRATEGIES) {
            for (String call : CALLS) {
                noEffect(strategy + " daemon, " + call, check(strategy,
                        () -> MpProcess.spawnDaemon(() -> stoppedThen("receive", call))), false);
            }
        }
    }

    /**
     * Two daemons wait; the one stopped first sends the other the message it waits for, and the other would fail if
     * it got it. Nothing is sent.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void messageOfAStoppedDaemonToAWaitingOne_isNotSent() {
        for (String strategy : STRATEGIES) {
            noEffect(strategy, check(strategy, () -> {
                MpProcess.Handle first = MpProcess.spawnDaemon(() -> {
                    Channel.recv(P2P);
                    throw new AssertionError("the first daemon got a message");
                });
                MpProcess.spawnDaemon(() -> {
                    try {
                        Channel.recv(P2P);
                    } finally {
                        call("send", first.tid());
                    }
                });
            }), false);
        }
    }

    /** Main itself fails an assume and its {@code finally} block sends to a process that polls once. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void callInTheCleanupOfStoppedMain_hasNoEffect() {
        for (String strategy : STRATEGIES) {
            noEffect(strategy, check(strategy, () -> {
                MpProcess.Handle q = MpProcess.spawn("q", () -> Channel.tryRecv(ASYN));
                try {
                    MpProcess.assume(false);
                } finally {
                    call("send", q.tid());
                }
            }), true);
        }
    }

    /**
     * The stopped process swallows the stop and returns, so that main's await of it returns here. In the program
     * that await never returns: what main does after it, a failed assertion, is no failure of the program. The
     * Java code after the await does run, as clean-up code does, so the row does not count how often it was
     * reached.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void awaiterOfAStoppedProcessThatSwallowedTheStop_doesNotGoOn() {
        for (String strategy : STRATEGIES) {
            Outcome o = check(strategy, () -> {
                MpProcess.Handle t = MpProcess.spawn("t", () -> {
                    try {
                        Channel.recv(P2P);
                    } catch (RuntimeException e) {
                        // Swallowed: the body returns normally.
                    }
                });
                t.await();
                RETURNED[0]++;
                throw new AssertionError("main went on after its await of a stopped process");
            });
            System.out.println("CLEAN awaiter " + strategy + ": returned " + RETURNED[0] + " " + o.failure()
                    + (o.report() == null ? "" : " executions=" + o.report().getTotalIterations() + " blocked="
                            + o.report().getBlockedIterations()));
            RETURNED[0] = 0;
            noEffect(strategy, o, true);
        }
    }

    /**
     * Main awaits a process that swallows its stop, while another process still waits at a receive. In the
     * program main never gets past its await, so it is not asked why a process is left when its code ends.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void stoppedMainThatReturns_isNotAskedForItsProcesses() {
        for (String strategy : List.of("mp-random", "must")) {
            Outcome o = check(strategy, () -> {
                MpProcess.spawn("q", () -> Channel.recv(P2P));
                MpProcess.Handle p = MpProcess.spawn("p", () -> {
                    try {
                        Channel.recv(P2P);
                    } catch (RuntimeException e) {
                        // Swallowed: the body returns normally.
                    }
                });
                p.await();
            });
            System.out.println("CLEAN main returns: " + o.failure());
            noEffect(strategy, o, true);
        }
    }

    /**
     * The clean-up code of a stopped process starts a process that was created before the stop. In the program
     * it is never started: its code does not run, what it would send or throw does not count, and the check
     * reports it as it reports any process that was created and never started.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void processStartedByTheCleanupOfAStoppedProcess_doesNotRun() {
        for (String strategy : STRATEGIES) {
            Outcome o = check(strategy, () -> {
                Tid main = MpProcess.self();
                MpProcess.spawn("p", () -> {
                    MpProcess.Pending w = MpProcess.create("w");
                    try {
                        Channel.recv(P2P);
                    } finally {
                        w.start(() -> {
                            RETURNED[0]++;
                            Channel.send(ASYN, main, new Msg(9));
                            throw new AssertionError("the process started by clean-up code ran");
                        });
                    }
                });
                Channel.recv(ASYN);
                throw new AssertionError("main got the message of a process that is never started");
            });
            System.out.println("CLEAN started by clean-up " + strategy + ": returned " + RETURNED[0] + " "
                    + o.failure());
            assertEquals(0, RETURNED[0], strategy + ": the code of the process ran");
            assertTrue(o.failure().contains("never started"), strategy + ": " + o.failure());
            assertTrue(!o.failure().contains("started by clean-up code ran") && !o.failure().contains("main got"),
                    strategy + ": " + o.failure());
        }
    }

    /** The {@code finally} block of the stopped process throws something else: no failure of the program. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void exceptionInTheCleanupOfAStoppedProcess_isNoFailure() {
        for (String strategy : STRATEGIES) {
            Outcome o = check(strategy, () -> {
                MpProcess.spawn("p", () -> {
                    try {
                        Channel.recv(P2P);
                    } finally {
                        throw new IllegalStateException("thrown by the clean-up code");
                    }
                });
                Channel.recv(P2P);
            });
            System.out.println("CLEAN exception " + strategy + ": " + o.failure());
            noEffect(strategy, o, true);
        }
    }

    /**
     * A failed assertion in the clean-up code of a stopped task, thrown directly or by {@code JmcAssert.check}, in a
     * process and in main: no failure of the program.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void assertionInTheCleanupOfAStoppedTask_isNoFailure() {
        for (String strategy : STRATEGIES) {
            for (boolean byCheck : new boolean[] {false, true}) {
                Runnable failing = () -> {
                    try {
                        MpProcess.assume(false);
                    } finally {
                        if (byCheck) {
                            JmcAssert.check(false, "assertion of the clean-up code");
                        }
                        throw new AssertionError("assertion of the clean-up code");
                    }
                };
                String label = strategy + (byCheck ? " JmcAssert.check" : " AssertionError");
                Outcome inProcess = check(strategy, () -> {
                    MpProcess.spawn("p", failing);
                    Channel.recv(P2P);
                });
                System.out.println("CLEAN assertion in a process, " + label + ": " + inProcess.failure());
                noEffect(label + " in a process", inProcess, true);
                Outcome inMain = check(strategy, failing);
                System.out.println("CLEAN assertion in main, " + label + ": " + inMain.failure());
                noEffect(label + " in main", inMain, true);
            }
        }
    }

    /**
     * What a task did before its failed assumption counts: it sends main a message, then fails the assumption, and
     * main fails on the message. The failure is found. Not with {@code JmcAssume} under {@code mp-state}, which does
     * not accept that call.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void sendBeforeTheFailedAssumption_stillCounts() {
        for (String row : List.of("mp-random MpProcess", "mp-state MpProcess", "must MpProcess", "mp-random JmcAssume",
                "must JmcAssume")) {
            boolean plain = row.endsWith("JmcAssume");
            Outcome o = check(row.substring(0, row.indexOf(' ')), () -> {
                Tid main = MpProcess.self();
                MpProcess.spawn("p", () -> {
                    Channel.send(ASYN, main, new Msg(1));
                    if (plain) {
                        JmcAssume.assume(false);
                    } else {
                        MpProcess.assume(false);
                    }
                });
                Channel.recv(ASYN);
                throw new AssertionError("bug that needs the message sent before the assumption");
            });
            System.out.println("CLEAN control " + row + ": " + o.failure());
            assertTrue(o.failure().contains("bug that needs the message sent before the assumption"),
                    row + ": " + o.failure());
        }
    }
}
