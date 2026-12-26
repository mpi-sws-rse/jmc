package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.depth;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.eager;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.expectError;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runWith;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.settledStale;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.staleSince;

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
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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
 * hand.
 *
 * <p>Tasks are numbered by creation: main is 1, the first process created is 2, and so on. With big steps the tasks run
 * lowest number first until all wait. With every step a decision, main alone can run at first (one decision); its
 * first step ends when the first process it creates has started.
 *
 * <p>Not covered: main itself, stopped at a request, with clean-up code that throws. The checker gets that exception
 * from main directly, and the strategy cannot keep it back.
 */
class StateHaltedFailureTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    /** The text of every exception thrown by clean-up code. */
    private static final String CLEANUP = "cleanup fails";

    private static final String BOOM = " failed: java.lang.AssertionError: boom";

    // ------------------------------------------------------------------ programs

    /** What the clean-up code of the stopped process does. */
    enum Cleanup {
        /** Nothing: the plain form. */
        NONE,
        /** A {@code finally} block throws an {@code AssertionError}. */
        FINALLY_ERROR,
        /** A {@code finally} block throws a {@code RuntimeException}. */
        FINALLY_EXCEPTION,
        /** A handler catches the stop and throws a {@code RuntimeException}. */
        HANDLER_EXCEPTION,
        /** A handler catches the stop, and the process returns. */
        HANDLER_RETURN
    }

    /** A program: main's body for each form. */
    interface Program {
        Runnable body(Cleanup c);

        /** Whether the body is the whole program, which calls {@code MpProcess.runMain} itself. */
        default boolean whole() {
            return false;
        }
    }

    /** A program whose main goes on after {@code MpProcess.runMain} has returned. */
    record WholeProgram(Program program) implements Program {
        @Override
        public Runnable body(Cleanup c) {
            return program.body(c);
        }

        @Override
        public boolean whole() {
            return true;
        }
    }

    /** The executions started in the current run. */
    private static final AtomicLong EXECUTIONS = new AtomicLong();

    /** The only execution whose clean-up code throws; 0 if it throws in all. */
    private static final AtomicLong ONLY = new AtomicLong();

    /** How often clean-up code has thrown, or caught the stop and returned, in the current run. */
    private static final AtomicLong THROWN = new AtomicLong();

    /** How often a call that clean-up code made after the stop has returned, since the last reset by a test. */
    private static final AtomicLong WENT_ON = new AtomicLong();

    /**
     * Ends the clean-up code as the form {@code c} says: by an exception, or by returning.
     *
     * @return whether the stop is swallowed: {@code false} if this execution is not one whose clean-up code acts
     */
    private static boolean cleanUp(Cleanup c) {
        if (ONLY.get() != 0 && ONLY.get() != EXECUTIONS.get()) {
            return false;
        }
        THROWN.incrementAndGet();
        if (c == Cleanup.HANDLER_RETURN) {
            return true;
        }
        if (c == Cleanup.FINALLY_ERROR) {
            throw new AssertionError(CLEANUP);
        }
        throw new IllegalStateException(CLEANUP);
    }

    /** Does {@code request}, which nothing answers, with the clean-up code of the form {@code c}. */
    private static void stopped(Cleanup c, Runnable request) {
        boolean done = false;
        try {
            request.run();
            done = true;
        } catch (HaltTaskException e) {
            if ((c == Cleanup.HANDLER_EXCEPTION || c == Cleanup.HANDLER_RETURN) && cleanUp(c)) {
                return;
            }
            throw e;
        } finally {
            if (!done && (c == Cleanup.FINALLY_ERROR || c == Cleanup.FINALLY_EXCEPTION)) {
                cleanUp(c);
            }
        }
    }

    /** {@link #stoppedThen(Cleanup, Runnable, Runnable)} at a receive that nothing answers. */
    private static void stoppedThen(Cleanup c, Runnable after) {
        stoppedThen(c, StateHaltedFailureTest::receive, after);
    }

    /**
     * Does {@code request}, which nothing answers; when it is stopped, it does {@code after} in a handler, in all forms
     * but the plain one. What stops it again there is caught, and then the clean-up code ends as the form says; with
     * {@code HANDLER_EXCEPTION} it is not caught and ends the process.
     */
    private static void stoppedThen(Cleanup c, Runnable request, Runnable after) {
        try {
            request.run();
        } catch (HaltTaskException e) {
            if (c == Cleanup.NONE) {
                throw e;
            }
            if (c == Cleanup.HANDLER_EXCEPTION) {
                THROWN.incrementAndGet();
                after.run();
                WENT_ON.incrementAndGet();
                throw e;
            }
            try {
                after.run();
                WENT_ON.incrementAndGet();
            } catch (HaltTaskException | HaltExecutionException again) {
                // Stopped once more; the code goes on all the same.
            }
            cleanUp(c);
        }
    }

    /** A receive that nothing answers. */
    private static void receive() {
        Channel.recv(P2P);
    }

    /** Sends to the caller itself without end. */
    private static void sendForEver() {
        Tid self = MpProcess.self();
        while (true) {
            Channel.send(CommunicationModel.ASYN, self, new Msg(0));
        }
    }

    private static MpProcess.Handle spawn(String name, Runnable body) {
        return MpProcess.spawn(name, probe(name, body));
    }

    /** p (task 2) is stopped at {@code request}; main waits for a message that never comes. */
    private static Program parked(Runnable request) {
        return c -> () -> {
            spawn("p", () -> stopped(c, request));
            receive();
        };
    }

    /** A daemon (task 2) is stopped at {@code request}; main returns, so its final request ends the daemon. */
    private static Program daemon(Runnable request) {
        return c -> () -> MpProcess.spawnDaemon(probe("d", () -> stopped(c, request)));
    }

    /** q (task 2) and r (task 3) each read one message of main; p (task 4) and main wait for ever. */
    private static Program diamond() {
        return c -> () -> {
            MpProcess.Handle q = spawn("q", () -> Channel.recv(P2P));
            MpProcess.Handle r = spawn("r", () -> Channel.recv(P2P));
            spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
            Channel.send(P2P, q.tid(), new Msg(1));
            Channel.send(P2P, r.tid(), new Msg(2));
            receive();
        };
    }

    /** p (task 2) waits for ever; {@code other} is the body of q (task 3); main waits for ever. */
    private static Program beside(Runnable other) {
        return c -> () -> {
            spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
            spawn("q", other);
            receive();
        };
    }

    // ------------------------------------------------------------------ checks

    private static String mode(Options o) {
        return o.granularity() + "/" + o.store();
    }

    /** Runs one form, a search or the replay of {@code path}; no body may be left over, no scheduler error logged. */
    private static StateRun run(String label, Program p, Cleanup c, Options o, List<Decision> path, List<String> f)
            throws Exception {
        EXECUTIONS.set(0);
        THROWN.set(0);
        Runnable body = p.body(c);
        int dead = WATCH.count();
        int stale = settledStale();
        StateRun r = runWith(label + " " + c + " " + mode(o), new StateStrategy(o, path), () -> {
            EXECUTIONS.incrementAndGet();
            body.run();
        }, p.whole());
        int left = staleSince(stale, 0);
        if (left != 0) {
            f.add(r.label() + ": " + left + " bodies left over");
        }
        if (!WATCH.since(dead).isEmpty()) {
            f.add(r.label() + ": the scheduler logged " + WATCH.since(dead));
        }
        return r;
    }

    /** Whether both runs ended alike: status, error, every number, the terminal states and their classes. */
    private static boolean alike(StateRun a, StateRun b) {
        return a.status() == b.status() && Objects.equals(a.s().errorMessage(), b.s().errorMessage())
                && (a.thrown() == null) == (b.thrown() == null) && a.numbers().equals(b.numbers())
                && a.keys().equals(b.keys()) && a.s().terminalStates().equals(b.s().terminalStates());
    }

    /**
     * Runs all forms of a program and compares each with the plain one, the recorded graphs included.
     *
     * @param path the path to replay, or {@code null} for a search
     * @param only the only execution whose clean-up code throws, or 0 for all
     * @param throwing how often clean-up code throws in a run, or -1 for at least once
     * @return the run of the plain form
     */
    private static StateRun compare(String label, Program p, Options o, List<Decision> path, int only, int throwing,
            List<String> f) throws Exception {
        ONLY.set(only);
        try {
            StateRun plain = run(label, p, Cleanup.NONE, o, path, f);
            long executions = EXECUTIONS.get();
            for (Cleanup c : Cleanup.values()) {
                if (c == Cleanup.NONE) {
                    continue;
                }
                StateRun r = run(label, p, c, o, path, f);
                if (!alike(plain, r)) {
                    f.add(r.label() + ": differs from the plain form: " + r.describe() + " vs " + plain.describe());
                } else if (!plain.complete().equals(r.complete()) || !plain.blocked().equals(r.blocked())) {
                    f.add(r.label() + ": other graphs than the plain form");
                }
                if (EXECUTIONS.get() != executions) {
                    f.add(r.label() + ": " + EXECUTIONS.get() + " executions, the plain form " + executions);
                }
                if (throwing < 0 ? THROWN.get() == 0 : THROWN.get() != throwing) {
                    f.add(r.label() + ": clean-up code threw " + THROWN.get() + " times, derived "
                            + (throwing < 0 ? "at least once" : throwing));
                }
            }
            return plain;
        } finally {
            ONLY.set(0);
        }
    }

    /** The derived result of a plain form that has no error. */
    private static void derived(StateRun r, Search.Status status, long states, long transitions, long iterations,
            long cuts, long complete, long blocked, List<String> f) {
        Search q = r.s().search();
        if (r.status() != status || r.thrown() != null || r.s().errorMessage() != null || q.states() != states
                || q.transitions() != transitions || q.iterations() != iterations || q.cuts() != cuts
                || q.completeTerminals() != complete || q.blockedTerminals() != blocked) {
            f.add(r.label() + ": derived " + status + " states=" + states + " transitions=" + transitions
                    + " iterations=" + iterations + " cuts=" + cuts + " completeT=" + complete + " blockedT="
                    + blocked + "; got " + r.describe());
        }
    }

    /**
     * Runs the given forms of a program, which must all end in the error {@code message}, from the strategy and from
     * the checker, on a path that replays to it.
     *
     * @param path the derived path, or {@code null} if it is not derived
     */
    private static void fails(String label, Program p, List<Cleanup> forms, Options o, String message,
            List<Decision> path, List<String> f) throws Exception {
        for (Cleanup c : forms) {
            StateRun r = run(label, p, c, o, null, f);
            if (c != Cleanup.NONE && THROWN.get() == 0) {
                f.add(r.label() + ": no clean-up code threw");
            }
            String got = r.thrown() == null ? "nothing" : String.valueOf(r.thrown().getMessage());
            if (!got.contains(message)) {
                f.add(r.label() + ": the checker reports '" + got + "', expected '" + message + "'");
            }
            f.addAll(expectError(r, p.body(c), false, o, message, path));
        }
    }

    /** {@link #derived} for {@link #parked} at a receive: see {@link #stoppedAtBlockedTerminalState_isNoError}. */
    private static void derivedParked(StateRun r, Options o, List<String> f) {
        boolean big = o.granularity() == Granularity.BIG_STEP;
        derived(r, Search.Status.COMPLETE, big ? 1 : 5, big ? 0 : 5, big ? 1 : 2, big ? 0 : 1, 0, 1, f);
    }

    /** {@link #derived} for {@link #daemon} at a receive: see {@link #daemonStoppedByFinalRequest_isNoError}. */
    private static void derivedDaemon(StateRun r, Options o, List<String> f) {
        boolean big = o.granularity() == Granularity.BIG_STEP;
        derived(r, Search.Status.COMPLETE, big ? 2 : 6, big ? 1 : 6, big ? 1 : 2, big ? 0 : 1, 1, 0, f);
    }

    private static final List<Cleanup> PLAIN = List.of(Cleanup.NONE);

    private static final List<Cleanup> ALL = List.of(Cleanup.values());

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
            Program p = parked(assume ? () -> MpProcess.assume(false) : StateHaltedFailureTest::receive);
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
            StateRun r = compare("cut", parked(StateHaltedFailureTest::receive), o, null, 2, 1, f);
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
            StateRun r = compare("depth 2", parked(StateHaltedFailureTest::receive), depth(s, 2), null, 0, 2, f);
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
            StateRun atSend = compare("budget, at a send", parked(StateHaltedFailureTest::sendForEver), eager(s, 20),
                    null, 0, 1, f);
            derived(atSend, Search.Status.BOUNDED, 0, 0, 1, 0, 0, 0, f);
            StateRun atReceive = compare("budget, at a receive", beside(StateHaltedFailureTest::sendForEver),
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
            Program p = daemon(assume ? () -> MpProcess.assume(false) : StateHaltedFailureTest::receive);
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
        Program parked = parked(StateHaltedFailureTest::receive);
        Program daemon = daemon(StateHaltedFailureTest::receive);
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

    // ------------------------------------------------------------------ awaiters of a stopped process

    /**
     * w (task 3) awaits the stopped p, and x (task 4) awaits w. In the plain form both are stopped in their turn. With
     * throwing clean-up code the await hands p's exception to w, and w's to x, so both end by an exception that only
     * the stop of p has caused: no error either. Big steps: one state, blocked. In the graph p, w, x and main each end
     * with a block event in every form.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processesAwaitingStoppedProcess_areNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
            MpProcess.Handle hw = spawn("w", hp::await);
            spawn("x", hw::await);
            receive();
        };
        for (Options o : MODES) {
            StateRun r = compare("awaiting processes", p, o, null, 0, -1, f);
            if (o.granularity() == Granularity.BIG_STEP) {
                derived(r, Search.Status.COMPLETE, 1, 0, 1, 0, 0, 1, f);
            } else if (r.status() != Search.Status.COMPLETE) {
                f.add(r.label() + ": expected COMPLETE; " + r.describe());
            }
        }
        report(f);
    }

    /**
     * Main awaits the stopped p. In the plain form main is stopped in its await, and so it must be in the others: one
     * blocked terminal state, no error, the same executions and the same graph, which ends with main's block. The
     * numbers are those of a main that waits for a message: its await is one step, like a receive.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitingStoppedProcess_isBlocked() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> spawn("p", () -> stopped(c, StateHaltedFailureTest::receive)).await();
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
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
            MpProcess.create("k");
            hp.await();
        };
        Program p = c -> () -> spawn("p", () -> stopped(c, StateHaltedFailureTest::receive)).await();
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
                MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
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
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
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
                            spawn("p", () -> stopped(c, StateHaltedFailureTest::receive)).await();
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

    /** Awaits {@code w} and then fails. */
    private static void awaitAndFail(MpProcess.Handle w) {
        w.await();
        throw new AssertionError("boom");
    }

    /**
     * p (task 2) is stopped. In the first program w (task 3) awaits p, catches whatever ends that await, and returns,
     * and x (task 4) awaits w and fails. In the second one w awaits p and fails. Where the clean-up code lets p
     * return, the await of w returns, too. No await returns in the program, so no failure is reached: no error. Big
     * steps: one state, blocked.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void failureBehindAwaitOfStoppedProcess_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program chain = c -> () -> {
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
            MpProcess.Handle hw = spawn("w", () -> {
                try {
                    hp.await();
                } catch (RuntimeException | AssertionError e) {
                    // w returns, as if the await had.
                }
            });
            spawn("x", () -> awaitAndFail(hw));
            receive();
        };
        Program direct = c -> () -> {
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
            spawn("w", () -> awaitAndFail(hp));
            receive();
        };
        for (Program p : List.of(chain, direct)) {
            for (Options o : MODES) {
                StateRun r = compare(p == chain ? "failure behind two awaits" : "failure behind an await", p, o, null,
                        0, -1, f);
                if (o.granularity() == Granularity.BIG_STEP) {
                    derived(r, Search.Status.COMPLETE, 1, 0, 1, 0, 0, 1, f);
                } else if (r.status() != Search.Status.COMPLETE || r.thrown() != null) {
                    f.add(r.label() + ": expected COMPLETE; " + r.describe());
                }
            }
        }
        report(f);
    }

    /** The awaiters of a stopped process end blocked, so their graphs end with a block event, as in the plain form. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processAwaitingStoppedProcess_hasThePlainGraph() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
            spawn("w", hp::await);
            receive();
        };
        for (Options o : MODES) {
            compare("graph of an awaiter", p, o, null, 0, -1, f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ clean-up code that uses the API

    /** What clean-up code does after the stop. Every call must stop the process again. */
    enum After {
        SEND, CD_SEND, SPAWN, CREATE, SPAWN_DAEMON, CREATE_DAEMON, CHOICE, RECEIVE, NON_BLOCKING_RECEIVE,
        ALL_REPEATEDLY;

        void run() {
            Tid self = MpProcess.self();
            switch (this) {
                case SEND -> Channel.send(CommunicationModel.ASYN, self, new Msg(7));
                case CD_SEND -> Channel.send(CommunicationModel.CD, self, new Msg(7));
                case SPAWN -> spawn("late", () -> {
                    throw new AssertionError("the late process ran");
                });
                case CREATE -> MpProcess.create("late");
                case SPAWN_DAEMON -> MpProcess.spawnDaemon(() -> {
                    throw new AssertionError("the late daemon ran");
                });
                case CREATE_DAEMON -> MpProcess.createDaemon();
                case CHOICE -> Nondet.chooseIndex(2);
                case RECEIVE -> receive();
                case NON_BLOCKING_RECEIVE -> Channel.tryRecv(P2P);
                default -> repeat();
            }
        }

        /** Every other call three times, each of them caught; then a send that is not. */
        private static void repeat() {
            for (int i = 0; i < 3; i++) {
                for (After a : values()) {
                    if (a == ALL_REPEATEDLY) {
                        continue;
                    }
                    try {
                        a.run();
                        WENT_ON.incrementAndGet();
                    } catch (HaltTaskException e) {
                        // The next call is made all the same.
                    }
                }
            }
            SEND.run();
        }
    }

    /**
     * p, stopped at a blocked terminal state and at a cut, makes one of the calls, or many of them. The numbers are
     * those of {@link #stoppedAtBlockedTerminalState_isNoError}. A process that is created all the same would run and
     * fail; a request that is answered or left open would show as another result or as a timeout.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void callsAfterStop_haveNoEffect() throws Exception {
        List<String> f = new ArrayList<>();
        WENT_ON.set(0);
        for (After a : After.values()) {
            Program p = c -> () -> {
                spawn("p", () -> stoppedThen(c, a::run));
                receive();
            };
            for (Options o : MODES) {
                boolean big = o.granularity() == Granularity.BIG_STEP;
                derivedParked(compare("after the stop, " + a, p, o, null, 0, big ? 1 : 2, f), o, f);
            }
        }
        if (WENT_ON.get() != 0) {
            f.add(WENT_ON.get() + " calls made after the stop returned");
        }
        report(f);
    }

    /**
     * The same for a daemon stopped by the answer to main's final request, where the iteration is not being ended yet:
     * a message to itself would be pending in the terminal state, a choice would leave the daemon blocked at something
     * else than a receive. The terminal state must be the plain one, complete.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void callsAfterStopByFinalRequest_haveNoEffect() throws Exception {
        List<String> f = new ArrayList<>();
        WENT_ON.set(0);
        for (After a : After.values()) {
            Program p = c -> () -> MpProcess.spawnDaemon(probe("d", () -> stoppedThen(c, a::run)));
            for (Options o : MODES) {
                boolean big = o.granularity() == Granularity.BIG_STEP;
                derivedDaemon(compare("daemon, after the stop, " + a, p, o, null, 0, big ? 1 : 2, f), o, f);
            }
        }
        if (WENT_ON.get() != 0) {
            f.add(WENT_ON.get() + " calls made after the stop returned");
        }
        report(f);
    }

    /**
     * A daemon whose clean-up code takes a lock, stopped by main's final request. An event outside the message-passing
     * API is refused as an error of the program where the program raises it; this one is raised only because of the
     * stop, so it is none.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void otherEventAfterStopByFinalRequest_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> MpProcess.spawnDaemon(probe("d", () -> stoppedThen(c,
                () -> JmcRuntimeUtils.fairBlockingLockAcquireEvent("Owner", "lock", null, "Ljava/lang/Object;",
                        new Object()))));
        for (Options o : MODES) {
            boolean big = o.granularity() == Granularity.BIG_STEP;
            derivedDaemon(compare("daemon, lock after the stop", p, o, null, 0, big ? 1 : 2, f), o, f);
        }
        report(f);
    }

    /**
     * p (task 2) creates k (task 4) before it waits, and its clean-up code starts k, which fails. The budget of eager
     * steps, spent by q (task 3), ends the execution, so that k is not missed in the plain form. Started only because
     * p was stopped, k runs in no execution of the program: BOUNDED without an error, no state reached.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processStartedAfterStop_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            spawn("p", () -> {
                MpProcess.Pending k = MpProcess.create("k");
                stoppedThen(c, () -> k.start(probe("k", () -> {
                    throw new AssertionError("boom");
                })));
            });
            spawn("q", StateHaltedFailureTest::sendForEver);
            receive();
        };
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            StateRun r = compare("start after the stop", p, eager(s, 20), null, 0, 1, f);
            derived(r, Search.Status.BOUNDED, 0, 0, 1, 0, 0, 0, f);
        }
        report(f);
    }

    /**
     * w (task 3) awaits p (task 2), and the clean-up code of the stopped p awaits w. The two awaits form a cycle only
     * because of the stop: no error, and the execution must end. Big steps: one state, blocked.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitCycleClosedAfterStop_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            AtomicReference<MpProcess.Handle> awaiter = new AtomicReference<>();
            MpProcess.Handle hp = spawn("p", () -> stoppedThen(c, () -> awaiter.get().await()));
            awaiter.set(spawn("w", hp::await));
            receive();
        };
        for (Options o : MODES.subList(0, 2)) {
            StateRun r = compare("await cycle after the stop", p, o, null, 0, 1, f);
            derived(r, Search.Status.COMPLETE, 1, 0, 1, 0, 0, 1, f);
        }
        report(f);
    }

    /**
     * The reverse order. p (task 2) spends the budget of eager steps with its sends while q (task 3) has started and
     * not run. p is stopped at its next send, and its clean-up code awaits q; then q runs its body and awaits p. The
     * await made by p is none of the program, so there is no cycle: BOUNDED without an error, no state reached.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitCycleOpenedAfterStop_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            AtomicReference<MpProcess.Handle> other = new AtomicReference<>();
            MpProcess.Handle hp = spawn("p", () -> stoppedThen(c, StateHaltedFailureTest::sendForEver,
                    () -> other.get().await()));
            other.set(spawn("q", hp::await));
            receive();
        };
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            StateRun r = compare("await cycle, the stopped process first", p, eager(s, 20), null, 0, 1, f);
            derived(r, Search.Status.BOUNDED, 0, 0, 1, 0, 0, 0, f);
        }
        report(f);
    }

    /**
     * Main awaits q (task 2), which returns at once, and then spawns a daemon (task 3); main's final request stops the
     * daemon, whose clean-up code does {@code after} with the handle of q.
     */
    private static Program daemonAfter(Consumer<MpProcess.Handle> after) {
        return c -> () -> {
            MpProcess.Handle hq = spawn("q", () -> {});
            hq.await();
            MpProcess.spawnDaemon(probe("d", () -> stoppedThen(c, () -> after.accept(hq))));
        };
    }

    /**
     * Runs {@link #daemonAfter} in every mode, and with big steps under a budget of 10 eager steps. No await made after
     * the stop may return.
     *
     * <p>Big steps: the state before the final request is answered and the terminal one. The program needs 7 eager
     * steps up to the first of them (5 of main up to its final request, besides one of q and one of the daemon), and
     * none after it. Every step a decision, 11 states: the start; 4 for main's await request and the end of q in either
     * order; the await completed; 4 for main's final request and the daemon's receive in either order; the terminal
     * one. Of the 12 transitions 2 are cut, one at the end of each of the two diamonds. The daemon is stopped in the
     * first execution and at the cut of the second diamond; at the cut of the first one it does not exist yet.
     */
    private static void awaitsAfterStop(String label, Consumer<MpProcess.Handle> after) throws Exception {
        List<String> f = new ArrayList<>();
        WENT_ON.set(0);
        Program p = daemonAfter(after);
        List<Options> modes = new ArrayList<>(MODES);
        modes.add(eager(Store.OFF, 10));
        modes.add(eager(Store.VALUE, 10));
        for (Options o : modes) {
            boolean big = o.granularity() == Granularity.BIG_STEP;
            StateRun r = compare(label + ", budget " + o.maxEagerSteps(), p, o, null, 0, big ? 1 : 2, f);
            derived(r, Search.Status.COMPLETE, big ? 2 : 11, big ? 1 : 12, big ? 1 : 3, big ? 0 : 2, 1, 0, f);
        }
        if (WENT_ON.get() != 0) {
            f.add(WENT_ON.get() + " awaits made after the stop returned");
        }
        report(f);
    }

    /**
     * The clean-up code awaits a finished process, which main has awaited already, 10 times and catches what ends each
     * await, and once more without catching it. An await that was carried out would take steps of the budget, and more
     * than 10 in all.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitsOfFinishedProcessAfterStop_haveNoEffect() throws Exception {
        awaitsAfterStop("awaits after the stop", q -> {
            for (int i = 0; i < 10; i++) {
                try {
                    q.await();
                    WENT_ON.incrementAndGet();
                } catch (HaltExecutionException e) {
                    // The next await is made all the same.
                }
            }
            q.await();
        });
    }

    /** The same without end: the first await ends the loop. If awaits returned, the timeout would end the method. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endlessAwaitsOfFinishedProcessAfterStop_end() throws Exception {
        awaitsAfterStop("endless awaits after the stop", q -> {
            while (true) {
                q.await();
            }
        });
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
            spawn("p", () -> stopped(c, StateHaltedFailureTest::sendForEver));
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
                stopped(c, StateHaltedFailureTest::receive);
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

    /**
     * z (task 2) is stopped, and beside it w (task 4) awaits q (task 3), which is not, and fails: an error. In the
     * second program q first sends a {@code cd} message, so that the await and the failure happen while the
     * iteration is being ended.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void failureBehindAwaitOfFinishedProcess_isReported() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean cd : List.of(false, true)) {
            Program p = c -> () -> {
                spawn("z", () -> stopped(c, StateHaltedFailureTest::receive));
                MpProcess.Handle hq = spawn("q", () -> {
                    if (cd) {
                        Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1));
                    }
                });
                spawn("w", () -> awaitAndFail(hq));
                receive();
            };
            for (Options o : MODES) {
                List<Decision> path = o.granularity() == Granularity.BIG_STEP ? List.of() : null;
                fails(cd ? "failure behind an await, while ending" : "failure behind an await of a finished process",
                        p, ALL, o, "process 4" + BOOM, path, f);
            }
        }
        report(f);
    }

    // ------------------------------------------------------------------ the final request

    /** The given tasks run, in this order. */
    private static List<Decision> runs(long... tasks) {
        List<Decision> path = new ArrayList<>();
        for (long t : tasks) {
            path.add(Decision.run(t));
        }
        return path;
    }

    /** The path to the {@code answers}-th answer to main's final request; {@code event}: the steps before the first. */
    private static List<Decision> toAnswer(Options o, List<Decision> event, int answers) {
        List<Decision> path = new ArrayList<>(o.granularity() == Granularity.BIG_STEP ? List.of() : event);
        for (int i = 0; i < answers; i++) {
            path.add(Decision.drain(1));
        }
        return path;
    }

    /**
     * The form {@code c} must end in the error {@code message}, reported by the checker too, in its first execution and
     * on the path {@code path}, with as many states and transitions as decisions; the path must replay to it.
     */
    private static void failsOn(String label, Program p, Cleanup c, Options o, String message, List<Decision> path,
            List<String> f) throws Exception {
        for (boolean replay : List.of(false, true)) {
            StateRun r = run(label + (replay ? ", replay" : ""), p, c, o, replay ? path : null, f);
            if (c != Cleanup.NONE && THROWN.get() == 0) {
                f.add(r.label() + ": no clean-up code acted");
            }
            Search q = r.s().search();
            String thrown = r.thrown() == null ? "nothing" : String.valueOf(r.thrown().getMessage());
            if (r.status() != Search.Status.ERROR || !message.equals(r.s().errorMessage())
                    || !thrown.contains(message) || !path.equals(r.s().counterexample())
                    || q.states() != path.size() || q.transitions() != path.size() || q.iterations() != 1) {
                f.add(r.label() + ": derived ERROR '" + message + "' on " + path + "; got path "
                        + r.s().counterexample() + ", " + r.describe());
            }
        }
    }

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
                    hp.set(spawn("p", () -> stopped(c, StateHaltedFailureTest::receive)));
                    MpProcess.spawnDaemon(probe("d", StateHaltedFailureTest::receive));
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

    /** Who awaits p, the process that the final request stops. */
    enum Awaiter {
        /** A process (task 4). */
        PROCESS,
        /** A process (task 4) that fails if its await returns. */
        FAILING,
        /** A daemon (task 4) that fails if its await returns. */
        DAEMON,
        /** A process (task 4) that catches what ends its await, and a second one (task 5) that awaits it and fails. */
        CHAIN
    }

    /** Spawns the awaiters of p. */
    private static void spawnAwaiters(Awaiter a, MpProcess.Handle hp) {
        switch (a) {
            case PROCESS -> spawn("w", hp::await);
            case FAILING -> spawn("w", () -> awaitAndFail(hp));
            case DAEMON -> MpProcess.spawnDaemon(probe("w", () -> awaitAndFail(hp)));
            default ->
            {
                MpProcess.Handle hw = spawn("w", () -> {
                    try {
                        hp.await();
                    } catch (RuntimeException | AssertionError e) {
                        // w returns, as if the await had.
                    }
                });
                spawn("x", () -> awaitAndFail(hw));
            }
        }
    }

    /**
     * An awaiter of p is ended by the final request as well, after p: in the clean-up forms its await returns while
     * that request is being answered. What it does then is no failure. The process p cannot have been awaited by main,
     * or main would not have come to its final request, so every form ends in the error that p was not awaited, and
     * with it each awaiter that is no daemon. In a {@code runMain} inside another one the request is raised twice, and
     * the state between the two answers is reached as well.
     *
     * <p>Every step a decision: main runs until each task has started and to its final request; then each of them runs
     * to its receive or to its await; then the answers.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaiterEndedByFinalRequest_hasThePlainResult() throws Exception {
        List<String> f = new ArrayList<>();
        for (Awaiter a : Awaiter.values()) {
            for (boolean nested : List.of(false, true)) {
                Program inner = c -> () -> {
                    MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedFailureTest::receive));
                    MpProcess.spawnDaemon(probe("d", StateHaltedFailureTest::receive));
                    spawnAwaiters(a, hp);
                };
                Program p = nested ? c -> () -> MpProcess.runMain(inner.body(c)) : inner;
                String missing = a == Awaiter.DAEMON ? "[2]" : a == Awaiter.CHAIN ? "[2, 4, 5]" : "[2, 4]";
                String message = "main returned without process(es) " + missing + " having been awaited; every process"
                        + " that is not a daemon must be awaited, by main or by a process that main awaits";
                List<Decision> steps = a == Awaiter.CHAIN ? runs(1, 1, 1, 1, 1, 2, 3, 4, 5)
                        : runs(1, 1, 1, 1, 2, 3, 4);
                for (Options o : MODES) {
                    for (Cleanup c : ALL) {
                        failsOn("awaiter " + a + (nested ? ", nested" : ""), p, c, o, message,
                                toAnswer(o, steps, nested ? 2 : 1), f);
                    }
                }
            }
        }
        report(f);
    }

    /**
     * Two daemons wait for ever, and the second one (task 3), which the final request stops first, then sends the
     * first one (task 2) the message it waits for. The first would fail if it got it. Complete, without an error. Big
     * steps: the state before the answer and the terminal one.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void messageToWaitingDaemonAfterStop_isNotSent() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            MpProcess.Handle first = MpProcess.spawnDaemon(probe("first", () -> {
                receive();
                throw new AssertionError("boom");
            }));
            MpProcess.spawnDaemon(probe("second", () -> stoppedThen(c,
                    () -> Channel.send(P2P, first.tid(), new Msg(1)))));
        };
        for (Options o : MODES) {
            boolean big = o.granularity() == Granularity.BIG_STEP;
            StateRun r = compare("message to a waiting daemon", p, o, null, 0, big ? 1 : -1, f);
            if (big) {
                derived(r, Search.Status.COMPLETE, 2, 1, 1, 0, 1, 0, f);
            } else if (r.status() != Search.Status.COMPLETE || r.thrown() != null
                    || r.s().search().completeTerminals() != 1 || r.s().search().blockedTerminals() != 0) {
                f.add(r.label() + ": expected COMPLETE with one complete terminal state; " + r.describe());
            }
        }
        report(f);
    }

    /**
     * A daemon (task 2) creates k (task 3), a process or a daemon, and waits; stopped by the final request, it starts
     * k, which fails. In the program k never starts, and that is the error, in every form.
     *
     * <p>Every step a decision: main runs until the daemon has started and to its final request, and the daemon to its
     * receive.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processStartedAfterStopByFinalRequest_countsAsNeverStarted() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean daemon : List.of(false, true)) {
            Program p = c -> () -> MpProcess.spawnDaemon(probe("d", () -> {
                MpProcess.Pending k = daemon ? MpProcess.createDaemon() : MpProcess.create("k");
                stoppedThen(c, () -> k.start(probe("k", () -> {
                    throw new AssertionError("boom");
                })));
            }));
            for (Options o : MODES) {
                for (Cleanup c : ALL) {
                    failsOn("start after the final request, daemon " + daemon, p, c, o,
                            "process(es) [3] were created and never started", toAnswer(o, runs(1, 1, 2), 1), f);
                }
            }
        }
        report(f);
    }
}
