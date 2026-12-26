package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.expectError;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runWith;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.settledStale;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.staleSince;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Programs whose processes are stopped by the strategy, and the checks of their results, for
 * {@link StateHaltedFailureTest}, {@link StateHaltedAwaitTest} and {@link StateHaltedCallsTest}.
 *
 * <p>Each program has a plain form, whose process has no clean-up code, and forms whose clean-up code throws, or
 * catches the stop and returns ({@link Cleanup}). All forms must give the same result.
 *
 * <p>Tasks are numbered by creation: main is 1, the first process created is 2, and so on. With big steps the tasks run
 * lowest number first until all wait. With every step a decision, main alone can run at first (one decision); its
 * first step ends when the first process it creates has started.
 */
final class StateHaltedSupport {

    private StateHaltedSupport() {}

    static final CommunicationModel P2P = CommunicationModel.P2P;

    /** The text of every exception thrown by clean-up code. */
    static final String CLEANUP = "cleanup fails";

    static final String BOOM = " failed: java.lang.AssertionError: boom";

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
    static final AtomicLong EXECUTIONS = new AtomicLong();

    /** The only execution whose clean-up code throws; 0 if it throws in all. */
    static final AtomicLong ONLY = new AtomicLong();

    /** How often clean-up code has thrown, or caught the stop and returned, in the current run. */
    static final AtomicLong THROWN = new AtomicLong();

    /** How often a call that clean-up code made after the stop has returned, since the last reset by a test. */
    static final AtomicLong WENT_ON = new AtomicLong();

    /**
     * Ends the clean-up code as the form {@code c} says: by an exception, or by returning.
     *
     * @return whether the stop is swallowed: {@code false} if this execution is not one whose clean-up code acts
     */
    static boolean cleanUp(Cleanup c) {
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
    static void stopped(Cleanup c, Runnable request) {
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
    static void stoppedThen(Cleanup c, Runnable after) {
        stoppedThen(c, StateHaltedSupport::receive, after);
    }

    /**
     * Does {@code request}, which nothing answers; when it is stopped, it does {@code after} in a handler, in all forms
     * but the plain one. What stops it again there is caught, and then the clean-up code ends as the form says; with
     * {@code HANDLER_EXCEPTION} it is not caught and ends the process.
     */
    static void stoppedThen(Cleanup c, Runnable request, Runnable after) {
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
    static void receive() {
        Channel.recv(P2P);
    }

    /** Sends to the caller itself without end. */
    static void sendForEver() {
        Tid self = MpProcess.self();
        while (true) {
            Channel.send(CommunicationModel.ASYN, self, new Msg(0));
        }
    }

    static MpProcess.Handle spawn(String name, Runnable body) {
        return MpProcess.spawn(name, probe(name, body));
    }

    /** p (task 2) is stopped at {@code request}; main waits for a message that never comes. */
    static Program parked(Runnable request) {
        return c -> () -> {
            spawn("p", () -> stopped(c, request));
            receive();
        };
    }

    /** A daemon (task 2) is stopped at {@code request}; main returns, so its final request ends the daemon. */
    static Program daemon(Runnable request) {
        return c -> () -> MpProcess.spawnDaemon(probe("d", () -> stopped(c, request)));
    }

    // ------------------------------------------------------------------ checks

    static String mode(Options o) {
        return o.granularity() + "/" + o.store();
    }

    /** Runs one form, a search or the replay of {@code path}; no body may be left over, no scheduler error logged. */
    static StateRun run(String label, Program p, Cleanup c, Options o, List<Decision> path, List<String> f)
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
    static boolean alike(StateRun a, StateRun b) {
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
    static StateRun compare(String label, Program p, Options o, List<Decision> path, int only, int throwing,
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
    static void derived(StateRun r, Search.Status status, long states, long transitions, long iterations,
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
    static void fails(String label, Program p, List<Cleanup> forms, Options o, String message,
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

    /** The numbers of {@link #parked} at a receive, derived in {@link StateHaltedFailureTest}. */
    static void derivedParked(StateRun r, Options o, List<String> f) {
        boolean big = o.granularity() == Granularity.BIG_STEP;
        derived(r, Search.Status.COMPLETE, big ? 1 : 5, big ? 0 : 5, big ? 1 : 2, big ? 0 : 1, 0, 1, f);
    }

    static final List<Cleanup> ALL = List.of(Cleanup.values());

    /** The given tasks run, in this order. */
    static List<Decision> runs(long... tasks) {
        List<Decision> path = new ArrayList<>();
        for (long t : tasks) {
            path.add(Decision.run(t));
        }
        return path;
    }

    /** The path to the {@code answers}-th answer to main's final request; {@code event}: the steps before the first. */
    static List<Decision> toAnswer(Options o, List<Decision> event, int answers) {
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
    static void failsOn(String label, Program p, Cleanup c, Options o, String message, List<Decision> path,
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
}
