package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.ALL;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.BOOM;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.WENT_ON;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.compare;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.derived;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.fails;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.failsOn;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.receive;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.runs;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.spawn;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.stopped;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.stoppedThen;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.toAnswer;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.eager;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.strategies.state.StateHaltedSupport.Cleanup;
import org.mpi_sws.jmc.strategies.state.StateHaltedSupport.Program;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Processes that await a process that the strategy stopped, and awaits made by the clean-up code of such a process.
 *
 * <p>The strategy stops a process by an exception: at a request that is never answered, or at any event while the
 * iteration is being ended. The {@code finally} blocks and handlers of the process then run; they may throw another
 * exception, or catch the stop and let the process return. An await of the process then returns in the test. In the
 * program the process waits for ever, or goes on, so its awaiter must count as blocked: what the await throws, and what
 * the awaiter does after it, is no error. An await that the clean-up code itself makes is none of the program. The
 * await of a process that was not stopped is not affected.
 *
 * <p>Each program is run in a plain form, whose process has no clean-up code, and in forms whose clean-up code throws,
 * or catches the stop and returns. All forms must give the same result; the numbers of the plain form are derived by
 * hand. {@link StateHaltedFailureTest} has the programs in which main awaits the stopped process.
 *
 * <p>Tasks are numbered by creation: main is 1, the first process created is 2, and so on. With big steps the tasks run
 * lowest number first until all wait. With every step a decision, main alone can run at first (one decision); its
 * first step ends when the first process it creates has started.
 */
class StateHaltedAwaitTest {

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
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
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
     * p (task 3) is stopped, and q (task 4) awaits it and then r (task 2), which has ended. Where the clean-up code lets
     * p return, the first await returns to q, which learns only at the second one that it is stopped, too: no error.
     * Big steps: one state, blocked.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void secondAwaitAfterStoppedProcess_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        Program p = c -> () -> {
            MpProcess.Handle hr = spawn("r", () -> { });
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
            spawn("q", () -> {
                hp.await();
                hr.await();
            });
            receive();
        };
        for (Options o : MODES) {
            StateRun r = compare("two awaits", p, o, null, 0, -1, f);
            if (o.granularity() == Granularity.BIG_STEP) {
                derived(r, Search.Status.COMPLETE, 1, 0, 1, 0, 0, 1, f);
            } else if (r.status() != Search.Status.COMPLETE) {
                f.add(r.label() + ": expected COMPLETE; " + r.describe());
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
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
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
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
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
            MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
            spawn("w", hp::await);
            receive();
        };
        for (Options o : MODES) {
            compare("graph of an awaiter", p, o, null, 0, -1, f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ awaits made by clean-up code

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
            MpProcess.Handle hp = spawn("p", () -> stoppedThen(c, StateHaltedSupport::sendForEver,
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

    // ------------------------------------------------------------------ a real failure stays an error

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
                spawn("z", () -> stopped(c, StateHaltedSupport::receive));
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
                    MpProcess.Handle hp = spawn("p", () -> stopped(c, StateHaltedSupport::receive));
                    MpProcess.spawnDaemon(probe("d", StateHaltedSupport::receive));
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
}
