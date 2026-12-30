package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.ALL;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.BOOM;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.P2P;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.compare;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.daemon;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.derived;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.derivedParked;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.fails;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.failsOn;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.mode;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.parked;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.receive;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.run;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.runs;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.spawn;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.stopped;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.toAnswer;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.depth;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.eager;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.strategies.state.StateHaltedSupport.Cleanup;
import org.mpi_sws.jmc.strategies.state.StateHaltedSupport.Program;
import org.mpi_sws.jmc.strategies.state.StateHaltedSupport.WholeProgram;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Processes that throw because the strategy stopped them.
 *
 * <p>The strategy stops a process by an exception: at a request that is never answered, or at any event while the
 * iteration is being ended. The {@code finally} blocks and handlers of the process then run, and may throw in their
 * turn, as in {@code try { m = recv(); done = true; } finally { check(done); }}. No execution of the program does that:
 * there the process waits for ever, or goes on. So such a process counts as ended blocked, whatever that code does: its
 * exception is no error, its events have no effect, and an await of the process does not return. A process that was not
 * stopped and fails is an error, also while the iteration is being ended.
 *
 * <p>Each program is run in a plain form, whose process has no clean-up code, and in forms whose clean-up code throws,
 * or catches the stop and returns. All forms must give the same result; the numbers of the plain form are derived by
 * hand. {@link StateHaltedAwaitTest} has the programs in which another process awaits the stopped one, and
 * {@link StateHaltedCallsTest} those whose clean-up code uses the message-passing API.
 *
 * <p>Tasks are numbered by creation: main is 1, the first process created is 2, and so on. With big steps the tasks run
 * lowest number first until all wait. With every step a decision, main alone can run at first (one decision); its
 * first step ends when the first process it creates has started.
 */
class StateHaltedFailureTest {

    /** Main itself is stopped at a receive, and its clean-up code throws. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void failureOfStoppedMain_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> stopped(c, StateHaltedSupport::receive);
        for (Options o : MODES) {
            StateRun plain = run("stopped main", p, Cleanup.NONE, o, null, f);
            if (plain.status() != Search.Status.COMPLETE || plain.thrown() != null) {
                f.add(plain.label() + ": expected COMPLETE; " + plain.describe());
            }
            for (Cleanup c : List.of(Cleanup.FINALLY_ERROR, Cleanup.FINALLY_EXCEPTION, Cleanup.HANDLER_EXCEPTION)) {
                StateRun r = run("stopped main", p, c, o, null, f);
                if (StateHaltedSupport.THROWN.get() == 0 || !StateHaltedSupport.alike(plain, r)) {
                    f.add(r.label() + ": differs from the plain form: " + r.describe() + " vs " + plain.describe());
                }
            }
        }
        report(f);
    }

    /** q (task 2) and r (task 3) each read one message of main; p (task 4) and main wait for ever. */
    private static Program diamond() {
        return c -> () -> {
            MpProcess.Handle q = spawn("q", () -> Channel.recv(P2P));
            MpProcess.Handle r = spawn("r", () -> Channel.recv(P2P));
            spawn("p", () -> stopped(c, StateHaltedSupport::receive));
            Channel.send(P2P, q.tid(), new Msg(1));
            Channel.send(P2P, r.tid(), new Msg(2));
            receive();
        };
    }

    /** p (task 2) waits for ever; {@code other} is the body of q (task 3); main waits for ever. */
    private static Program beside(Runnable other) {
        return c -> () -> {
            spawn("p", () -> stopped(c, StateHaltedSupport::receive));
            spawn("q", other);
            receive();
        };
    }

    private static final List<Cleanup> PLAIN = List.of(Cleanup.NONE);

    // ------------------------------------------------------------------ stopped, and nothing else is wrong

    /**
     * A process stopped at a blocked terminal state, at a receive and at a failed assume. Big steps: the only state is
     * terminal. Every step a decision: the start, p started, then main and p come to their requests in either order: 5
     * states, 5 transitions; the second order is cut at the last state, where p is stopped as well.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stoppedAtBlockedTerminalState_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean assume : List.of(false, true)) {
            Program p = parked(assume ? () -> MpProcess.assume(false) : StateHaltedSupport::receive);
            for (Options o : MODES) {
                boolean big = o.granularity() == Granularity.BIG_STEP;
                StateRun r = compare(assume ? "assume" : "receive", p, o, null, 0, big ? 1 : 2, f);
                if (big) {
                    derived(r, Search.Status.COMPLETE, 1, 0, 1, 0, 0, 1, f);
                } else {
                    derived(r, Search.Status.COMPLETE, 5, 5, 2, 1, 0, 1, f);
                }
            }
        }
        report(f);
    }

    /**
     * Stopped at a cut; the clean-up code throws in the second execution only, which is the one that is cut. Big
     * steps: two independent deliveries, 4 states and 4 transitions. Every step a decision: the program above.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stoppedAtCut_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        StateRun big = compare("cut", diamond(), MODES.get(1), null, 2, 1, f);
        derived(big, Search.Status.COMPLETE, 4, 4, 2, 1, 0, 1, f);
        for (Options o : List.of(MODES.get(2), MODES.get(3))) {
            StateRun r = compare("cut", parked(StateHaltedSupport::receive), o, null, 2, 1, f);
            derived(r, Search.Status.COMPLETE, 5, 5, 2, 1, 0, 1, f);
        }
        report(f);
    }

    /**
     * Stopped at the depth bound 2. The start and the state with p started are expanded; the two states after them,
     * where main or p has come to its receive, are bounded: 4 states, 3 transitions, 2 iterations. In the first, p can
     * still run: it goes on to its receive and is stopped there. In the second it is stopped where it waits.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stoppedAtDepthBound_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        for (Store s : Store.values()) {
            StateRun r = compare("depth 2", parked(StateHaltedSupport::receive), depth(s, 2), null, 0, 2, f);
            derived(r, Search.Status.BOUNDED, 4, 3, 2, 0, 0, 0, f);
        }
        report(f);
    }

    /**
     * Stopped when the budget of eager steps runs out, before any state is reached: a process that sends without end
     * is stopped at a send; a process at its receive is stopped because another one sends without end.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stoppedByEagerBudget_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            StateRun atSend = compare("budget, at a send", parked(StateHaltedSupport::sendForEver), eager(s, 20),
                    null, 0, 1, f);
            derived(atSend, Search.Status.BOUNDED, 0, 0, 1, 0, 0, 0, f);
            StateRun atReceive = compare("budget, at a receive", beside(StateHaltedSupport::sendForEver),
                    eager(s, 20), null, 0, 1, f);
            derived(atReceive, Search.Status.BOUNDED, 0, 0, 1, 0, 0, 0, f);
        }
        report(f);
    }

    /**
     * Stopped because another process sends a {@code cd} message, which ends the first execution for the restart with
     * clocks; the clean-up code throws in that execution only. The restart must follow. Big steps: the new search has
     * one state, a blocked terminal one.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stoppedForRestartWithClocks_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = beside(() -> Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1)));
        for (Options o : MODES) {
            StateRun r = compare("restart", p, o, null, 1, 1, f);
            if (o.granularity() == Granularity.BIG_STEP) {
                derived(r, Search.Status.COMPLETE, 1, 0, 1, 0, 0, 1, f);
            } else if (r.status() != Search.Status.COMPLETE) {
                f.add(r.label() + ": expected COMPLETE; " + r.describe());
            }
        }
        report(f);
    }

    /**
     * A daemon stopped by the answer to main's final request. At a receive the execution is complete, at a failed
     * assume it is blocked. Big steps: the state before the answer and the terminal one. Every step a decision: the
     * 5 states of the process above and the terminal one, 6 transitions, one cut (where the daemon is stopped, too).
     * The terminal state must be the plain form's: that the daemon's thread ended by an exception is no part of it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemonStoppedByFinalRequest_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean assume : List.of(false, true)) {
            Program p = daemon(assume ? () -> MpProcess.assume(false) : StateHaltedSupport::receive);
            int complete = assume ? 0 : 1;
            for (Options o : MODES) {
                boolean big = o.granularity() == Granularity.BIG_STEP;
                StateRun r = compare(assume ? "daemon, assume" : "daemon, receive", p, o, null, 0, big ? 1 : 2,
                        f);
                if (big) {
                    derived(r, Search.Status.COMPLETE, 2, 1, 1, 0, complete, 1 - complete, f);
                } else {
                    derived(r, Search.Status.COMPLETE, 6, 6, 2, 1, complete, 1 - complete, f);
                }
            }
        }
        report(f);
    }

    /**
     * Replays through a stop give the plain form's result: at a terminal state, in main's final request, and where the
     * path is used up too early, which must be reported as such.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replayThroughStop_givesThePlainResult() throws Exception {
        List<String> f = new ArrayList<>();
        Program parked = parked(StateHaltedSupport::receive);
        Program daemon = daemon(StateHaltedSupport::receive);
        List<Decision> steps = List.of(Decision.run(1), Decision.run(1), Decision.run(2));
        for (Options o : MODES) {
            boolean big = o.granularity() == Granularity.BIG_STEP;
            List<Decision> toEnd = big ? List.of() : steps;
            StateRun r = compare("replay", parked, o, toEnd, 0, 1, f);
            derived(r, Search.Status.COMPLETE, big ? 1 : 4, big ? 0 : 3, 1, 0, 0, 1, f);
            List<Decision> toDrain = new ArrayList<>(toEnd);
            toDrain.add(Decision.drain(1));
            StateRun d = compare("replay of the final request", daemon, o, toDrain, 0, 1, f);
            derived(d, Search.Status.COMPLETE, big ? 2 : 5, big ? 1 : 4, 1, 0, 1, 0, f);
            // The path stops before the last decision: a delivery, or the step that takes p to its receive.
            List<Decision> tooShort = big ? List.of(Decision.deliver(2, 1, 0)) : steps.subList(0, 2);
            StateRun s = compare("replay of a short path", big ? diamond() : parked, o, tooShort, 0, 1, f);
            String message = "mp-state replay: the path ended after " + tooShort.size()
                    + " decisions with decisions still enabled and no error";
            if (s.status() != Search.Status.ERROR || !message.equals(s.s().errorMessage())) {
                f.add(s.label() + ": expected '" + message + "'; " + s.describe());
            }
        }
        report(f);
    }

    // ------------------------------------------------------------------ main awaits a stopped process

    /**
     * Main awaits the stopped p. In the plain form main is stopped in its await, and so it must be in the others: one
     * blocked terminal state, no error, the same executions and the same graph, which ends with main's block. The
     * numbers are those of a main that waits for a message: its await is one step, like a receive.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitingStoppedProcess_isBlocked() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> spawn("p", () -> stopped(c, StateHaltedSupport::receive)).await();
        for (Options o : MODES) {
            boolean big = o.granularity() == Granularity.BIG_STEP;
            derivedParked(compare("main awaits", p, o, null, 0, big ? 1 : 2, f), o, f);
        }
        report(f);
    }

    /**
     * The end of a main that awaits the stopped p is still the end of an execution with rules of its own. Main also
     * creates k (task 3), which it never starts: an error of the state in which main waits for ever. And a path to
     * replay with one decision more than that state is deep is an error of the path.
     *
     * <p>Big steps: no decision. Every step a decision: main runs until p has started and to its await, and p to its
     * receive; the state after them is not counted in the first program, which fails there.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitingStoppedProcess_endIsChecked() throws Exception {
        List<String> f = new ArrayList<>();
        Program unstarted = c -> () -> {
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
            MpProcess.create("k");
            hp.await();
        };
        Program p = c -> () -> spawn("p", () -> stopped(c, StateHaltedSupport::receive)).await();
        for (Options o : MODES) {
            List<Decision> path = o.granularity() == Granularity.BIG_STEP ? List.of() : runs(1, 1, 2);
            for (Cleanup c : ALL) {
                failsOn("never started", unstarted, c, o, "process(es) [3] were created and never started", path, f);
            }
            List<Decision> tooLong = new ArrayList<>(path);
            tooLong.add(Decision.run(1));
            StateRun r = compare("replay, one decision too many", p, o, tooLong, 0, 1, f);
            String message = "mp-state replay: the execution ended after " + path.size() + " of the path's "
                    + tooLong.size() + " decisions";
            if (r.status() != Search.Status.ERROR || !message.equals(r.s().errorMessage())) {
                f.add(r.label() + ": derived ERROR '" + message + "'; " + r.describe());
            }
        }
        report(f);
    }

    /**
     * Main's await of the stopped p returns after q (task 3) has failed: the error is q's failure, in every form. In
     * the second program main waits at a receive, catches the error it gets there, and only then awaits p: the error
     * is still reported.
     *
     * <p>Big steps: no decision. Every step a decision: main runs until p and until q has started and to its request,
     * p runs to its receive, and q fails.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitingStoppedProcess_keepsAnEarlierError() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean caught : List.of(false, true)) {
            Program p = c -> () -> {
                MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
                spawn("q", () -> {
                    throw new AssertionError("boom");
                });
                if (caught) {
                    try {
                        receive();
                    } catch (HaltExecutionException e) {
                        // Main goes on as if nothing had happened.
                    }
                }
                hp.await();
            };
            for (Options o : MODES) {
                List<Decision> path = o.granularity() == Granularity.BIG_STEP ? List.of() : runs(1, 1, 1, 2, 3);
                for (Cleanup c : ALL) {
                    failsOn(caught ? "main catches the error, then awaits" : "main awaits, q fails", p, c, o,
                            "process 3" + BOOM, path, f);
                }
            }
        }
        report(f);
    }

    /**
     * Main's await of the stopped p returns while the execution is ended for the restart with clocks, which a {@code
     * cd} message of q (task 3) causes. The restart must follow, and main is blocked in the new search. Big steps: one
     * state, a blocked terminal one; p is stopped before the restart and after it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitingStoppedProcess_restartFollows() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
            spawn("q", () -> Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1)));
            hp.await();
        };
        for (Options o : MODES) {
            boolean big = o.granularity() == Granularity.BIG_STEP;
            StateRun r = compare("main awaits, restart", p, o, null, 0, big ? 2 : -1, f);
            if (big) {
                derived(r, Search.Status.COMPLETE, 1, 0, 1, 0, 0, 1, f);
            } else if (r.status() != Search.Status.COMPLETE || r.thrown() != null
                    || r.s().search().blockedTerminals() != 1 || r.s().search().completeTerminals() != 0) {
                f.add(r.label() + ": expected COMPLETE with one blocked terminal state; " + r.describe());
            }
        }
        report(f);
    }

    /**
     * Main chooses one of 3 and then awaits the stopped p, with a limit of 2 iterations and big steps. The plain form
     * stops at the limit: 2 executions, both blocked, and the search is not finished. In the other forms the checker
     * does not count an execution that ends in main's await, so the limit has no effect: all 3 executions, and the
     * search is complete. This pins a known limitation; the search still ends, because its states are finite.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitingStoppedProcess_isNotCountedByTheIterationLimit() throws Exception {
        List<String> f = new ArrayList<>();
        for (Options o : MODES.subList(0, 2)) {
            for (Cleanup c : Cleanup.values()) {
                String label = "limit of 2 iterations " + c + " " + mode(o);
                StateStrategy s = new StateStrategy(o);
                JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                        .numIterations(2)
                        .strategyConstructor(x -> s)
                        .reportPath(Files.createTempDirectory("state-test").toString())
                        .timeout(Duration.ofSeconds(250))
                        .build();
                JmcModelCheckerReport r = new JmcModelChecker(config).check(new JmcFunctionalTestTarget(label,
                        () -> MpProcess.runMain(() -> {
                            Nondet.chooseIndex(3);
                            spawn("p", () -> stopped(c, StateHaltedSupport::receive)).await();
                        })));
                int executions = c == Cleanup.NONE ? 2 : 3;
                Search.Status status = c == Cleanup.NONE ? Search.Status.RUNNING : Search.Status.COMPLETE;
                String got = s.status() + ", " + r.getTotalIterations() + " executions, " + r.getBlockedIterations()
                        + " blocked, error " + s.errorMessage();
                String expected = status + ", " + executions + " executions, " + executions + " blocked, error null";
                if (!got.equals(expected)) {
                    f.add(label + ": " + got + "; derived " + expected);
                }
            }
        }
        report(f);
    }

    // ------------------------------------------------------------------ real failures stay errors

    /**
     * q fails while p waits; p is stopped after that, and its clean-up code throws. The first error stays, whether q
     * fails in the execution itself or while it is being ended (after its {@code cd} send).
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void realFailureBeforeStop_isKept() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean cd : List.of(false, true)) {
            Program p = beside(() -> {
                if (cd) {
                    Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1));
                }
                throw new AssertionError("boom");
            });
            for (Options o : MODES) {
                List<Decision> path = o.granularity() == Granularity.BIG_STEP ? List.of() : null;
                fails(cd ? "failure while ending, then stop" : "failure, then stop", p, ALL, o, "process 3" + BOOM,
                        path, f);
            }
        }
        report(f);
    }

    /** p (task 2) sends without end, so q (task 3) has started but not run when the budget of eager steps ends. */
    private static Program failsAfterStop() {
        return c -> () -> {
            spawn("p", () -> stopped(c, StateHaltedSupport::sendForEver));
            spawn("q", () -> {
                throw new AssertionError("boom");
            });
            receive();
        };
    }

    private static void realFailureAfterStop(List<Cleanup> forms) throws Exception {
        List<String> f = new ArrayList<>();
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            fails("stop, then failure", failsAfterStop(), forms, eager(s, 20), "process 3" + BOOM, List.of(), f);
        }
        report(f);
    }

    /**
     * While the iteration is being ended, p is stopped at its next send, and then q, which is not stopped, runs and
     * fails before its first event: an error, with an empty path. Here p has no clean-up code.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void realFailureWhileEnding_isReported() throws Exception {
        realFailureAfterStop(PLAIN);
    }

    /** The same with throwing clean-up code: the error is q's failure, not the exception p threw before it. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void realFailureAfterThrowingCleanup_isReported() throws Exception {
        realFailureAfterStop(ALL.subList(1, ALL.size()));
    }

    /** p (task 2) chooses: with 0 it waits for ever, with 1 it fails. */
    private static Program stoppedOrFails() {
        return c -> () -> {
            spawn("p", () -> {
                if (Nondet.chooseIndex(2) == 1) {
                    throw new AssertionError("boom");
                }
                stopped(c, StateHaltedSupport::receive);
            });
            receive();
        };
    }

    private static void failureInLaterExecution(List<Cleanup> forms) throws Exception {
        List<String> f = new ArrayList<>();
        for (Options o : MODES) {
            List<Decision> path = o.granularity() == Granularity.BIG_STEP ? List.of(Decision.choose(2, 1)) : null;
            fails("stopped, later fails", stoppedOrFails(), forms, o, "process 2" + BOOM, path, f);
        }
        report(f);
    }

    /**
     * The same process is stopped in the first execution and fails by itself in a later one: an error. That a process
     * was stopped counts for its own execution only.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processStoppedInEarlierExecution_failsLater() throws Exception {
        failureInLaterExecution(PLAIN);
    }

    /** The same with throwing clean-up code: the search passes the first execution and finds the failure. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processWithThrowingCleanupInEarlierExecution_failsLater() throws Exception {
        failureInLaterExecution(ALL.subList(1, ALL.size()));
    }

    // ------------------------------------------------------------------ after runMain

    /**
     * p (task 2) and a daemon (task 3) wait for ever and are stopped by the final request. What main does with p
     * after {@code runMain} is refused at its first call, in every form: an await of p, and the spawn of a process
     * that awaits p. So no await of p can return there.
     *
     * <p>Every step a decision: main runs until p and until the daemon has started and to its final request, and the
     * two run to their receives.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void useOfStoppedProcessAfterRunMain_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean spawns : List.of(false, true)) {
            Program p = new WholeProgram(c -> () -> {
                AtomicReference<MpProcess.Handle> hp = new AtomicReference<>();
                MpProcess.runMain(() -> {
                    hp.set(spawn("p", () -> stopped(c, StateHaltedSupport::receive)));
                    MpProcess.spawnDaemon(probe("d", StateHaltedSupport::receive));
                });
                if (spawns) {
                    spawn("q", hp.get()::await).await();
                } else {
                    hp.get().await();
                }
            });
            String message = "main used the message-passing API after its final request was answered ("
                    + (spawns ? "TASK_CREATED_EVENT" : "JOIN_REQUEST_EVENT") + " after MpProcess.runMain returned);"
                    + " that request ends the program's processes, so the whole program must run inside runMain";
            for (Options o : MODES) {
                for (Cleanup c : ALL) {
                    failsOn(spawns ? "spawn after runMain" : "await after runMain", p, c, o, message,
                            toAnswer(o, runs(1, 1, 1, 2, 3), 1), f);
                }
            }
        }
        report(f);
    }
}
