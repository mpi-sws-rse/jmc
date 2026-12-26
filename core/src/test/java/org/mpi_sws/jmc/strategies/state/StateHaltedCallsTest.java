package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.ALL;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.P2P;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.WENT_ON;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.compare;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.derived;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.derivedParked;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.failsOn;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.receive;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.run;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.runs;
import static org.mpi_sws.jmc.strategies.state.StateHaltedSupport.spawn;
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
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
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

/**
 * Clean-up code of a stopped process that uses the message-passing API.
 *
 * <p>The strategy stops a process by an exception: at a request that is never answered, or at any event while the
 * iteration is being ended. The {@code finally} blocks and handlers of the process then run, and may send, receive,
 * choose, create or start a process. No execution of the program does that: there the process waits for ever, or goes
 * on. So such a call has no effect on the execution, and it stops the process again.
 *
 * <p>Each program is run in a plain form, whose process has no clean-up code, and in forms whose clean-up code makes
 * the calls and then throws, or returns. All forms must give the same result; the numbers of the plain form are derived
 * by hand. Awaits made by clean-up code are in {@link StateHaltedAwaitTest}.
 *
 * <p>Tasks are numbered by creation: main is 1, the first process created is 2, and so on. With big steps the tasks run
 * lowest number first until all wait. With every step a decision, main alone can run at first (one decision); its
 * first step ends when the first process it creates has started.
 */
class StateHaltedCallsTest {

    /** The numbers of a daemon stopped at a receive, derived in {@link StateHaltedFailureTest}. */
    private static void derivedDaemon(StateRun r, Options o, List<String> f) {
        boolean big = o.granularity() == Granularity.BIG_STEP;
        derived(r, Search.Status.COMPLETE, big ? 2 : 6, big ? 1 : 6, big ? 1 : 2, big ? 0 : 1, 1, 0, f);
    }

    // ------------------------------------------------------------------ stopped at any point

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
     * those of {@link StateHaltedSupport#derivedParked}. A process that is created all the same would run and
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
            spawn("q", StateHaltedSupport::sendForEver);
            receive();
        };
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            StateRun r = compare("start after the stop", p, eager(s, 20), null, 0, 1, f);
            derived(r, Search.Status.BOUNDED, 0, 0, 1, 0, 0, 0, f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ the final request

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
