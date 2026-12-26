package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.eager;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.MAX_MILLIS;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.expectError;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runWith;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.settledStale;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.staleSince;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Errors and budgets that end an iteration at a moment when main cannot be told at once, or when nothing used to stop
 * the iteration.
 *
 * <ul>
 *   <li>A process fails while main is paused on a request that cannot carry an error as its answer: a choice, or an
 *       {@code mbox} send that is not emitted yet. Main is resumed, with the first index or without the emission, and
 *       gets the error at its next event.
 *   <li>The budget of eager steps runs out while the recorded path is being repeated: the program did not repeat
 *       itself, which is an error.
 *   <li>Main's final request halts the tasks that are left. The operations of a halted task
 *       stop it again, whatever its code does; the tasks that awaited it are released, and these
 *       run under the same budget.
 * </ul>
 *
 * <p>Tasks are numbered by creation: main is 1, the first process created is 2, and so on.
 */
class StateLateErrorTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final CommunicationModel ASYN = CommunicationModel.ASYN;

    private static final String BOOM = "process 2 failed: java.lang.AssertionError: boom";

    private static final String NOT_DETERMINISTIC = "mp-state: the program is not deterministic: a budget stop after ";

    /** Big steps with every store; graphs are recorded. */
    private static final List<Options> BIG = List.of(options(Granularity.BIG_STEP, Store.OFF),
            options(Granularity.BIG_STEP, Store.FINE), options(Granularity.BIG_STEP, Store.VALUE));

    /** Every step a decision, with every store; graphs are recorded. */
    private static final List<Options> EVENT = List.of(options(Granularity.EVENT, Store.OFF),
            options(Granularity.EVENT, Store.FINE), options(Granularity.EVENT, Store.VALUE));

    // ------------------------------------------------------------------ helpers

    private static String mode(Options o) {
        return o.granularity() + "/" + o.store();
    }

    /** A run and the checks common to all: no body left over, no error line of the scheduler. */
    private static StateRun run(String label, StateStrategy s, Runnable body, List<String> f) throws Exception {
        int dead = WATCH.count();
        int stale = settledStale();
        StateRun r = runWith(label, s, body, false);
        int left = staleSince(stale, 0);
        if (left != 0) {
            f.add(label + ": " + left + " bodies left over");
        }
        if (!WATCH.since(dead).isEmpty()) {
            f.add(label + ": the scheduler logged " + WATCH.since(dead));
        }
        return r;
    }

    /** What {@code check()} throws must carry {@code text}. */
    private static void checkerSays(StateRun r, String text, List<String> f) {
        String got = r.thrown() == null ? "nothing" : String.valueOf(r.thrown().getMessage());
        if (!got.contains(text)) {
            f.add(r.label() + ": the checker reports '" + got + "', expected '" + text + "'");
        }
    }

    /**
     * The checks of a run whose only execution, or whose last one, fails with {@link #BOOM} beside a paused main:
     * the message, the path and its replay; the checker's text; no terminal state and no graph, because the failed
     * execution reached no end; and no decision of the path that answers main's request, because main is resumed
     * without one.
     */
    private static void failed(StateRun r, Runnable body, Options o, List<Decision> path, String checkerText,
            List<String> f) throws Exception {
        checkerSays(r, checkerText, f);
        if (!r.complete().isEmpty() || !r.blocked().isEmpty() || !r.keys().isEmpty()) {
            f.add(r.label() + ": terminal states or graphs of a failed execution; " + r.describe());
        }
        List<Decision> got = r.s().counterexample();
        if (got != null && got.stream().anyMatch(d -> d.task() == 1
                && (d.kind() == Decision.Kind.CHOOSE || d.kind() == Decision.Kind.EMIT))) {
            f.add(r.label() + ": the path " + got + " holds the resumption of main as a decision");
        }
        f.addAll(expectError(r, body, false, o, BOOM, path));
    }

    // ------------------------------------------------------------------ main paused where no error can be answered

    /** Where main is paused when the process fails. */
    enum Pause {
        /** At a nondeterministic choice. */
        CHOICE,
        /** At an {@code mbox} send that is not emitted yet. */
        DEFERRED_SEND
    }

    /** What main does after it was resumed. */
    enum Next {
        /** It sends a message and awaits the process. */
        API_EVENT,
        /** It writes a field, as instrumented code reports it, and returns. */
        MEMORY_EVENT,
        /** It returns. */
        RETURN,
        /** It sends a message, catches what that throws, and returns. */
        CATCH_THE_ERROR,
        /** It fails by an assertion of its own, before any event. */
        OWN_FAILURE
    }

    /** The number of times main went on after its pause. */
    private static final AtomicLong RESUMED = new AtomicLong();

    /** The number of executions of a program. */
    private static final AtomicLong ENTERED = new AtomicLong();

    /** The index main's choice returned last; -1 if it made none. */
    private static final AtomicLong CHOSEN = new AtomicLong();

    private static void resetCounters() {
        ENTERED.set(0);
        RESUMED.set(0);
        CHOSEN.set(-1);
    }

    /** Main went on once after its pause, a choice with index 0, in the last of {@code executions} executions. */
    private static void resumedOnce(StateRun r, Pause pause, int executions, List<String> f) {
        long index = pause == Pause.CHOICE ? 0 : -1;
        if (RESUMED.get() != 1 || CHOSEN.get() != index || ENTERED.get() != executions) {
            f.add(r.label() + ": main went on " + RESUMED.get() + " times, with index " + CHOSEN.get() + ", in "
                    + ENTERED.get() + " executions; derived once, with index " + index + ", in " + executions);
        }
    }

    /**
     * Main spawns p (task 2), which fails at once, after a {@code cd} message to itself if {@code cd}, and pauses;
     * then it does {@code next}.
     */
    private static Runnable failsBesidePausedMain(Pause pause, Next next, boolean cd) {
        return () -> {
            ENTERED.incrementAndGet();
            Tid self = MpProcess.self();
            MpProcess.Handle p = MpProcess.spawn("p", probe("p", () -> {
                if (cd) {
                    Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(3));
                }
                throw new AssertionError("boom");
            }));
            if (pause == Pause.CHOICE) {
                CHOSEN.set(Nondet.chooseIndex(3));
            } else {
                Channel.send(CommunicationModel.MBOX, p.tid(), new Msg(1));
            }
            RESUMED.incrementAndGet();
            switch (next) {
                case API_EVENT ->
                {
                    Channel.send(ASYN, self, new Msg(2));
                    p.await();
                }
                case MEMORY_EVENT -> JmcRuntimeUtils.writeEvent(1, "Owner", "field", "I", null);
                case CATCH_THE_ERROR ->
                {
                    try {
                        Channel.send(ASYN, self, new Msg(2));
                    } catch (RuntimeException e) {
                        System.out.println("LATE main caught " + e);
                    }
                }
                case OWN_FAILURE -> throw new AssertionError("main failure");
                default ->
                {
                }
            }
        };
    }

    /**
     * With big steps main runs first, to its pause, and then p, which fails before any decision: the path is empty.
     * Main is resumed once, a choice with index 0. In every case the strategy's message is p's failure and the path
     * replays to it. The checker's text is p's failure as well: thrown at main's next event (its end is one), or
     * raised after the iteration if main catches it. If main fails by itself first, the checker reports main's
     * failure and the strategy keeps the first error.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processFails_whileMainIsPaused() throws Exception {
        List<String> f = new ArrayList<>();
        for (Pause pause : Pause.values()) {
            for (Next next : Next.values()) {
                for (Options o : BIG) {
                    Runnable body = failsBesidePausedMain(pause, next, false);
                    resetCounters();
                    StateRun r = run(pause + ", then " + next + " " + mode(o), new StateStrategy(o), body, f);
                    resumedOnce(r, pause, 1, f);
                    failed(r, body, o, List.of(), next == Next.OWN_FAILURE ? "main failure" : BOOM, f);
                }
            }
        }
        report(f);
    }

    /**
     * With every step a decision, main awaiting p in the end: every execution fails with p's failure. A search runs
     * the task with the lowest id first, so here main has passed its request when p fails; the next method covers a
     * main that is still at it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processFails_everyStepIsDecision() throws Exception {
        List<String> f = new ArrayList<>();
        for (Pause pause : Pause.values()) {
            for (Options o : List.of(MODES.get(2), MODES.get(3))) {
                Runnable body = failsBesidePausedMain(pause, Next.API_EVENT, false);
                StateRun r = run(pause + " " + mode(o), new StateStrategy(o), body, f);
                checkerSays(r, BOOM, f);
                f.addAll(expectError(r, body, false, o, BOOM, null));
            }
        }
        report(f);
    }

    /**
     * The path that leaves main at its choice when p fails, with every step a decision: main runs until p has started,
     * main runs to its choice, p runs its body.
     */
    private static final List<Decision> P_FAILS_WITH_MAIN_AT_CHOICE = List.of(Decision.run(1), Decision.run(1),
            Decision.run(2));

    /**
     * That path, replayed for every continuation of main: main goes on once with index 0, and the outcome is that of
     * the big steps. A deferred send does not exist here: with every step a decision a send is emitted at once.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processFails_everyStepIsDecision_whileMainIsAtItsChoice() throws Exception {
        List<String> f = new ArrayList<>();
        for (Next next : Next.values()) {
            for (Options o : EVENT) {
                Runnable body = failsBesidePausedMain(Pause.CHOICE, next, false);
                resetCounters();
                StateRun r = run("choice, then " + next + " " + mode(o),
                        new StateStrategy(o, P_FAILS_WITH_MAIN_AT_CHOICE), body, f);
                resumedOnce(r, Pause.CHOICE, 1, f);
                failed(r, body, o, P_FAILS_WITH_MAIN_AT_CHOICE, next == Next.OWN_FAILURE ? "main failure" : BOOM, f);
            }
        }
        report(f);
    }

    /**
     * s (task 3) sends q (task 2) a message under {@code m}; q reads it and fails. Main pauses, and later sends to q
     * and awaits both.
     */
    private static Runnable failsAfterDelivery(Pause pause, CommunicationModel m) {
        return () -> {
            ENTERED.incrementAndGet();
            MpProcess.Handle q = MpProcess.spawn("q", probe("q", () -> {
                if (Channel.recv(m).equals(new Msg(2))) {
                    throw new AssertionError("boom");
                }
            }));
            MpProcess.Handle s = MpProcess.spawn("s", probe("s", () -> Channel.send(m, q.tid(), new Msg(2))));
            if (pause == Pause.CHOICE) {
                CHOSEN.set(Nondet.chooseIndex(2));
            } else {
                Channel.send(CommunicationModel.MBOX, q.tid(), new Msg(1));
            }
            RESUMED.incrementAndGet();
            Channel.send(m, q.tid(), new Msg(1));
            q.await();
            s.await();
        };
    }

    /**
     * The failure comes after a decision while main is still paused, at its choice or at its deferred send. A search
     * tries main's decision first, so the path is given: q reads the message of s. Main is then resumed and gets the
     * error at its send. The error keeps the given path, without a decision for main.
     *
     * <p>Under {@code cd}, q's receive (raised before s runs) ends the first execution for the restart with clocks,
     * without an error, and main is blocked at its pause; the second execution, with clocks, takes the path and fails.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processFails_afterDecision_whileMainIsPaused() throws Exception {
        List<String> f = new ArrayList<>();
        List<Decision> path = List.of(Decision.deliver(2, 3, 0));
        for (CommunicationModel m : List.of(P2P, CommunicationModel.CD)) {
            for (Pause pause : Pause.values()) {
                for (Options o : BIG) {
                    Runnable body = failsAfterDelivery(pause, m);
                    resetCounters();
                    StateRun r = run("failure after a delivery, " + m + ", " + pause + " " + mode(o),
                            new StateStrategy(o, path), body, f);
                    resumedOnce(r, pause, m == P2P ? 1 : 2, f);
                    failed(r, body, o, path, BOOM, f);
                }
            }
        }
        report(f);
    }

    /**
     * p sends a {@code cd} message, which ends the execution for the restart with clocks, and fails while it is ended.
     * The error is one with or without clocks, so it is reported and the restart is given up: 1 execution. Big steps:
     * the search itself meets it, with an empty path. Every step a decision: on the path that leaves main at its
     * choice.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processFails_afterItsCdSend_noRestartFollows() throws Exception {
        List<String> f = new ArrayList<>();
        for (Options o : BIG) {
            for (Pause pause : Pause.values()) {
                Runnable body = failsBesidePausedMain(pause, Next.API_EVENT, true);
                resetCounters();
                StateRun r = run("cd, " + pause + " " + mode(o), new StateStrategy(o), body, f);
                resumedOnce(r, pause, 1, f);
                failed(r, body, o, List.of(), BOOM, f);
            }
        }
        for (Options o : EVENT) {
            Runnable body = failsBesidePausedMain(Pause.CHOICE, Next.API_EVENT, true);
            resetCounters();
            StateRun r = run("cd, choice " + mode(o), new StateStrategy(o, P_FAILS_WITH_MAIN_AT_CHOICE), body, f);
            resumedOnce(r, Pause.CHOICE, 1, f);
            failed(r, body, o, P_FAILS_WITH_MAIN_AT_CHOICE, BOOM, f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ the budget runs out on the recorded path

    /** Sends to {@code dst} without end. */
    private static void sendForEver(Tid dst) {
        while (true) {
            Channel.send(ASYN, dst, new Msg(0));
        }
    }

    /**
     * Programs that differ in their second execution, where a task sends without end. The first execution takes index
     * 0 of every choice, and the second one repeats its path up to the last choice.
     * <ul>
     *   <li>Main loops before its only choice: the budget stops it after 0 of 1 recorded steps.
     *   <li>Main loops between two choices: after 1 of 2.
     *   <li>Main is at its only choice and p loops: after 0 of 1. Main is then resumed from its choice and gets the
     *       error at its await.
     * </ul>
     * Derived for all: the status DRIFT, the message with these numbers from the strategy and the checker, no path.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void budgetRunsOut_whileThePathIsRepeated_isError() throws Exception {
        record Drifting(String name, String steps, Runnable body) {}

        List<String> f = new ArrayList<>();
        for (Store store : List.of(Store.OFF, Store.VALUE)) {
            AtomicLong runs = new AtomicLong();
            for (Drifting d : List.of(
                    new Drifting("main loops before its choice", "0 of 1", () -> {
                        if (runs.getAndIncrement() > 0) {
                            sendForEver(MpProcess.self());
                        }
                        Nondet.chooseIndex(2);
                    }),
                    new Drifting("main loops between its choices", "1 of 2", () -> {
                        boolean again = runs.getAndIncrement() > 0;
                        Nondet.chooseIndex(2);
                        if (again) {
                            sendForEver(MpProcess.self());
                        }
                        Nondet.chooseIndex(2);
                    }),
                    new Drifting("a process loops while main is at its choice", "0 of 1", () -> {
                        boolean again = runs.getAndIncrement() > 0;
                        MpProcess.Handle p = MpProcess.spawn("p", probe("p", () -> {
                            if (again) {
                                sendForEver(MpProcess.self());
                            }
                        }));
                        Nondet.chooseIndex(2);
                        p.await();
                    }))) {
                runs.set(0);
                StateRun r = run(d.name() + " " + store, new StateStrategy(eager(store, 100)), d.body(), f);
                String message = NOT_DETERMINISTIC + d.steps()
                        + " recorded steps, where the recorded execution had none";
                if (r.status() != Search.Status.DRIFT || !message.equals(r.s().errorMessage())
                        || r.s().counterexample() != null || runs.get() != 2) {
                    f.add(r.label() + ": derived DRIFT in execution 2 with '" + message + "' and no path; got path "
                            + r.s().counterexample() + ", " + runs.get() + " executions, " + r.describe());
                }
                checkerSays(r, message, f);
            }
        }
        report(f);
    }

    // ------------------------------------------------------------------ tasks released by main's final request

    /** The sends attempted by the tasks below. */
    private static final AtomicLong SENT = new AtomicLong();

    private static Options budget(Granularity g, Store s, int steps) {
        return new Options(g, s, false, 100_000, Long.MAX_VALUE, steps, MAX_MILLIS);
    }

    private static void send(Tid dst, long limit) {
        for (long i = 0; i < limit; i++) {
            SENT.incrementAndGet();
            Channel.send(ASYN, dst, new Msg(0));
        }
    }

    /**
     * A daemon at a receive nothing answers, which sends {@code limit} messages to itself in a {@code finally} block.
     * Main's final request is answered only when no task can run and nothing can be decided, so the tasks left then are
     * paused for good, or await such a task. Each is halted. The operations of a halted task
     * stop it again: the first send of the {@code finally} block is refused, so one send is
     * attempted whatever {@code limit} is, and no message reaches anyone.
     */
    private static Runnable daemonSendsWhenBlocked(long limit) {
        return () -> MpProcess.spawnDaemon(probe("d", () -> {
            Tid self = MpProcess.self();
            try {
                Channel.recv(P2P);
            } finally {
                send(self, limit);
            }
        }));
    }

    /**
     * A daemon at a receive (task 2), p at a receive (task 3) that catches its block and returns, and q (task 4), which
     * awaits p and then sends without end. Main awaits none of them. A process that was halted
     * ended blocked, also if its code caught the halt and returned, so q counts as blocked at its
     * await and no send of q takes effect.
     */
    private static Runnable awaiterSends() {
        return () -> {
            MpProcess.spawnDaemon(probe("d", () -> Channel.recv(P2P)));
            MpProcess.Handle p = MpProcess.spawn("p", probe("p", () -> {
                try {
                    Channel.recv(P2P);
                } catch (HaltTaskException e) {
                    // The body returns normally; the process still counts as ended blocked.
                    return;
                }
                throw new AssertionError("a receive nothing answers returned");
            }));
            MpProcess.spawn("q", probe("q", () -> {
                p.await();
                send(MpProcess.self(), Long.MAX_VALUE);
            }));
        };
    }

    /**
     * The error of a main that returned without having awaited the processes {@code missing},
     * written as a list in brackets.
     */
    private static String notAwaited(String missing) {
        return "main returned without process(es) " + missing + " having been awaited; every"
                + " process that is not a daemon must be awaited, by main or by a process that main"
                + " awaits";
    }

    /**
     * COMPLETE without an error and with one terminal state, a complete one, after {@code sends}
     * attempted sends.
     */
    private static void completeAfterSends(StateRun r, long sends, List<String> f) {
        if (r.status() != Search.Status.COMPLETE || r.thrown() != null
                || r.s().errorMessage() != null || r.keys().size() != 1
                || !StateTestSupport.statuses(r).equals(Set.of("complete"))
                || SENT.get() != sends) {
            f.add(r.label() + ": derived COMPLETE with one complete terminal state after " + sends
                    + " attempted sends; got " + SENT.get() + ", " + r.describe());
        }
    }

    /**
     * Code that would send without end, in a task that was halted or that awaited a halted process,
     * budget 50. No send takes effect, so nothing is left for the budget to stop, in both
     * granularities.
     *
     * <ul>
     *   <li>The daemon: the operations of a halted task stop it again, so its first send ends it
     *       and reaches no one. It ended waiting for a message, which is the normal end of a
     *       daemon: COMPLETE, without an error, after one attempted send in every execution (with
     *       big steps there is one execution).
     *   <li>The awaiter: p was halted, so it ended blocked although its code caught the halt and
     *       returned. In the program the await of a process that ended blocked does not return, so
     *       q counts as blocked in its turn: if its await returns all the same, the first send it
     *       attempts stops it and reaches no one. Main then returns without p and q (tasks 3 and 4)
     *       having been awaited, which is an error.
     * </ul>
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endlessSendsAfterTheFinalRequest_haveNoEffect() throws Exception {
        List<String> f = new ArrayList<>();
        for (Options m : MODES) {
            Options o = budget(m.granularity(), m.store(), 50);
            boolean big = o.granularity() == Granularity.BIG_STEP;
            SENT.set(0);
            StateRun daemon = run("daemon sends for ever " + mode(o), new StateStrategy(o),
                    daemonSendsWhenBlocked(Long.MAX_VALUE), f);
            completeAfterSends(daemon, big ? 1 : daemon.s().search().iterations(), f);

            SENT.set(0);
            StateRun awaiter = run("awaiter sends for ever " + mode(o), new StateStrategy(o),
                    awaiterSends(), f);
            checkerSays(awaiter, notAwaited("[3, 4]"), f);
            f.addAll(expectError(awaiter, awaiterSends(), false, o, notAwaited("[3, 4]"),
                    big ? List.of(Decision.drain(1)) : null));
        }
        report(f);
    }

    /**
     * The budget does stop the tasks that main's final request releases. A daemon (task 2) and p
     * (task 3) are at receives nothing answers, and three daemons (tasks 4 to 6) await p. The final
     * request halts p first, the greatest id among the tasks paused on a request. That releases the
     * three awaiters, and each needs one resumption to find that p ended blocked, and to block in
     * its turn. Every step is a decision, so that only these resumptions count:
     *
     * <ul>
     *   <li>Budget 2: the third resumption exceeds it. BOUNDED, without an error: main does not
     *       return.
     *   <li>Budget 3: all three are resumed and blocked, and main returns. No await of p completed,
     *       and p is no daemon, so this is the error of a process that was not awaited.
     * </ul>
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitersReleasedByTheFinalRequest_runUnderTheBudget() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable body = () -> {
            MpProcess.spawnDaemon(probe("d", () -> Channel.recv(P2P)));
            MpProcess.Handle p = MpProcess.spawn("p", probe("p", () -> Channel.recv(P2P)));
            for (int i = 0; i < 3; i++) {
                MpProcess.spawnDaemon(probe("awaiter", p::await));
            }
        };
        for (Store s : List.of(Store.FINE, Store.VALUE)) {
            StateRun less = run("3 awaiters, budget 2 " + s,
                    new StateStrategy(budget(Granularity.EVENT, s, 2)), body, f);
            if (less.status() != Search.Status.BOUNDED || less.thrown() != null
                    || less.s().errorMessage() != null) {
                f.add(less.label() + ": expected BOUNDED without an error; " + less.describe());
            }
            Options three = budget(Granularity.EVENT, s, 3);
            StateRun enough = run("3 awaiters, budget 3 " + s, new StateStrategy(three), body, f);
            checkerSays(enough, notAwaited("[3]"), f);
            f.addAll(expectError(enough, body, false, three, notAwaited("[3]"), null));
        }
        report(f);
    }

    /**
     * The daemon with 60 sends: with a budget of 60 the run is complete and reports the numbers it
     * reports under the default budget. With 59 it does so too, because the sends need no
     * resumption: the daemon was halted, the operations of a halted task stop it again, and so
     * the first of the 60 sends ends it and reaches no one.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void taskReleasedByTheFinalRequest_belowTheBudget_isNotStopped() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable body = daemonSendsWhenBlocked(60);
        for (Options m : MODES) {
            Granularity g = m.granularity();
            StateRun free = runState("60 sends, default budget " + mode(m), body,
                    budget(g, m.store(), Options.DEFAULT.maxEagerSteps()));
            StateRun enough = run("60 sends, budget 60 " + mode(m), new StateStrategy(budget(g, m.store(), 60)), body,
                    f);
            SENT.set(0);
            StateRun less = run("60 sends, budget 59 " + mode(m), new StateStrategy(budget(g, m.store(), 59)), body, f);
            if (free.status() != Search.Status.COMPLETE || free.keys().size() != 1 || free.thrown() != null) {
                f.add(free.label() + ": derived one terminal state; " + free.describe());
            }
            if (!enough.numbers().equals(free.numbers()) || !enough.keys().equals(free.keys())) {
                f.add(enough.label() + ": differs from the default budget: " + enough.describe() + " vs "
                        + free.describe());
            }
            long executions = g == Granularity.BIG_STEP ? 1 : less.s().search().iterations();
            completeAfterSends(less, executions, f);
            if (!less.numbers().equals(free.numbers()) || !less.keys().equals(free.keys())) {
                f.add(less.label() + ": differs from the default budget: " + less.describe()
                        + " vs " + free.describe());
            }
        }
        report(f);
    }

    /**
     * Two daemons that each send 30 messages when they are blocked. They are halted one after the
     * other, and the operations of a halted task stop it again: each attempts one send per
     * execution, which ends it and reaches no one. No resumption is needed, so a budget of 59
     * completes with one terminal state, as a budget of 60 does.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void tasksHaltedByTheFinalRequest_useNoBudget() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable one = daemonSendsWhenBlocked(30);
        Runnable body = () -> {
            one.run();
            one.run();
        };
        for (Options m : MODES) {
            StateRun enough = run("2 x 30 sends, budget 60 " + mode(m),
                    new StateStrategy(budget(m.granularity(), m.store(), 60)), body, f);
            if (enough.status() != Search.Status.COMPLETE || enough.keys().size() != 1 || enough.thrown() != null) {
                f.add(enough.label() + ": derived COMPLETE with one terminal state; " + enough.describe());
            }
            SENT.set(0);
            StateRun less = run("2 x 30 sends, budget 59 " + mode(m),
                    new StateStrategy(budget(m.granularity(), m.store(), 59)), body, f);
            boolean big = m.granularity() == Granularity.BIG_STEP;
            long executions = big ? 1 : less.s().search().iterations();
            completeAfterSends(less, 2 * executions, f);
        }
        report(f);
    }

    /**
     * A replay whose path ends with the answer to main's final request, for the daemon that then
     * tries to send without end. The operations of a halted task stop it again, so the first
     * send ends the daemon and reaches no one. The path is used up at the end of the execution:
     * COMPLETE, not an error of the path and not a drift. Big steps: the final request is the only
     * decision. Every step a decision: main runs until the daemon has started, main runs to its
     * final request, the daemon runs to its receive.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replayToTheFinalRequest_isComplete() throws Exception {
        List<String> f = new ArrayList<>();
        for (Granularity g : Granularity.values()) {
            List<Decision> path = g == Granularity.BIG_STEP ? List.of(Decision.drain(1))
                    : List.of(Decision.run(1), Decision.run(1), Decision.run(2), Decision.drain(1));
            SENT.set(0);
            StateRun r = run("replay to the final request " + g, new StateStrategy(budget(g, Store.OFF, 50), path),
                    daemonSendsWhenBlocked(Long.MAX_VALUE), f);
            completeAfterSends(r, 1, f);
        }
        report(f);
    }
}
