package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.expectError;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runStateRaw;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.sync.AtomicBoolean;
import org.mpi_sws.jmc.api.mp.sync.AtomicInteger;
import org.mpi_sws.jmc.api.mp.sync.AtomicReference;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.api.mp.sync.Notify;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Main uses the message-passing API after {@code MpProcess.runMain} has returned in a program with daemons.
 *
 * <p>Main's final request, raised at the end of {@code runMain}, is answered when no other task can move, and the tasks
 * that still wait are then ended. What main does through the API afterwards would not be followed to its end: main
 * could end before a daemon started there has taken a step, and a failure of that daemon would go unseen. So the first
 * such call is an error, whatever it is; only main's end and a further final request are accepted. A program without
 * daemons has no final request and is not affected.
 *
 * <p>In most programs {@code runMain} spawns a first daemon (task 2) that waits for ever, so that there is a final
 * request. With big steps the tasks run lowest number first until all wait, and the answer to the final request is the
 * only decision. With every step a decision main runs until the first daemon has started and then to its final request,
 * the daemon runs to its receive, and the request is answered. In both cases main goes on after the answer up to its
 * next call without a further decision, so that call is refused on this path.
 */
class StateLateDaemonTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    private static final String BOOM = " failed: java.lang.AssertionError: boom";

    private static void receive() {
        Channel.recv(P2P);
    }

    private static void boom() {
        throw new AssertionError("boom");
    }

    /** {@code runMain} with a daemon (task 2) that waits for ever, and then {@code late} as the rest of main. */
    private static Runnable afterRunMain(Runnable late) {
        return () -> {
            MpProcess.runMain(() -> MpProcess.spawnDaemon(StateLateDaemonTest::receive));
            late.run();
        };
    }

    /** Runs a whole program, prints what the check reported, and looks for error lines of the scheduler. */
    private static StateRun run(String label, Runnable program, Options o, List<String> f) throws Exception {
        int dead = WATCH.count();
        StateRun r = runStateRaw(label + " " + o.granularity() + "/" + o.store(), program, o);
        System.out.println("LATE " + reported(r));
        if (!WATCH.since(dead).isEmpty()) {
            f.add(r.label() + ": the scheduler logged " + WATCH.since(dead));
        }
        return r;
    }

    /** What the check reported, in words. */
    private static String reported(StateRun r) {
        String error = r.s().errorMessage();
        Search q = r.s().search();
        return r.label() + " reports " + r.status() + (error == null ? " without an error" : " with '" + error + "'")
                + (r.thrown() == null ? ", the checker passes" : ", the checker fails") + "; " + q.states()
                + " states, " + q.transitions() + " transitions, " + q.iterations() + " executions, "
                + q.completeTerminals() + " complete and " + q.blockedTerminals() + " blocked terminal states, path "
                + r.s().counterexample();
    }

    /** The refusal of an event of the given type that main raises after the answer to its final request. */
    private static String refusal(JmcRuntimeEvent.Type type) {
        return "main used the message-passing API after its final request was answered (" + type + " after"
                + " MpProcess.runMain returned); that request ends the program's processes, so the whole program must"
                + " run inside runMain";
    }

    /** The decisions with big steps: the answer to the final request only. */
    private static final List<Decision> BIG = List.of(Decision.drain(1));

    /** With every step a decision, the decisions up to the answer if {@code runMain} spawned one daemon that waits. */
    private static final List<Decision> ONE_DAEMON = runs(1, 1, 2);

    /** As {@link #ONE_DAEMON}, if {@code runMain} spawned a daemon and a process and awaited nothing. */
    private static final List<Decision> DAEMON_AND_PROCESS = runs(1, 1, 1, 2, 3);

    /** As {@link #ONE_DAEMON}, if {@code runMain} only created a daemon: creating one is no scheduling point. */
    private static final List<Decision> CREATED_ONLY = runs(1);

    /** The given tasks run, in this order, and then the final request is answered. */
    private static List<Decision> runs(long... tasks) {
        List<Decision> path = new ArrayList<>();
        for (long t : tasks) {
            path.add(Decision.run(t));
        }
        path.add(Decision.drain(1));
        return path;
    }

    /**
     * The program is refused in every mode, in its first execution, on the derived path, which replays to the error.
     * The execution ends between two states, so there are as many states and transitions as decisions.
     */
    private static void refused(String label, Runnable program, JmcRuntimeEvent.Type type, List<Decision> big,
            List<Decision> event, List<String> f) throws Exception {
        String message = refusal(type);
        for (Options o : MODES) {
            List<Decision> path = o.granularity() == Granularity.BIG_STEP ? big : event;
            StateRun r = run(label, program, o, f);
            Search q = r.s().search();
            if (r.thrown() == null || !String.valueOf(r.thrown().getMessage()).contains(message)
                    || q.states() != path.size() || q.transitions() != path.size() || q.iterations() != 1) {
                f.add("derived the refusal of " + type + " in execution 1 after " + path.size() + " states, but "
                        + reported(r));
            }
            f.addAll(expectError(r, program, true, o, message, path));
        }
    }

    /** {@link #refused} for {@code late} after a {@code runMain} with one daemon that waits. */
    private static void refusedLate(String label, JmcRuntimeEvent.Type type, Runnable late, List<String> f)
            throws Exception {
        refused(label, afterRunMain(late), type, BIG, ONE_DAEMON, f);
    }

    /** The numbers of a search. */
    private record Numbers(long states, long transitions, long executions) {}

    /** One daemon that waits, with big steps: the state before the answer and the final one. */
    private static final Numbers PLAIN_BIG = new Numbers(2, 1, 1);

    /**
     * One daemon that waits, with every step a decision: the start; the daemon started; main at its final request or
     * the daemon at its receive (two states); both; the final state. The two orders meet, which cuts one execution.
     */
    private static final Numbers PLAIN_EVENT = new Numbers(6, 6, 2);

    /**
     * The program passes in every mode with one final state, blocked or complete, and with the derived numbers; no
     * numbers are compared where {@code null} is given.
     */
    private static void accepted(String label, Runnable program, boolean blocked, Numbers big, Numbers event,
            List<String> f) throws Exception {
        for (Options o : MODES) {
            StateRun r = run(label, program, o, f);
            Search q = r.s().search();
            if (r.status() != Search.Status.COMPLETE || r.thrown() != null || r.s().errorMessage() != null
                    || q.completeTerminals() != (blocked ? 0 : 1) || q.blockedTerminals() != (blocked ? 1 : 0)) {
                f.add("expected one " + (blocked ? "blocked" : "complete") + " final state and no error, but "
                        + reported(r));
            }
            Numbers want = o.granularity() == Granularity.BIG_STEP ? big : event;
            if (want != null && !want.equals(new Numbers(q.states(), q.transitions(), q.iterations()))) {
                f.add("derived " + want + ", but " + reported(r));
            }
        }
    }

    /** The program fails in every mode with {@code message}, on the derived path. */
    private static void fails(String label, Runnable program, String message, List<Decision> big,
            List<Decision> event, List<String> f) throws Exception {
        for (Options o : MODES) {
            f.addAll(expectError(run(label, program, o, f), program, true, o, message,
                    o.granularity() == Granularity.BIG_STEP ? big : event));
        }
    }

    private static final JmcRuntimeEvent.Type CREATED = JmcRuntimeEvent.Type.TASK_CREATED_EVENT;

    private static final JmcRuntimeEvent.Type STARTED = JmcRuntimeEvent.Type.START_EVENT;

    private static final JmcRuntimeEvent.Type SENT = JmcRuntimeEvent.Type.MP_SEND_EVENT;

    private static final JmcRuntimeEvent.Type RECEIVE = JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT;

    private static final JmcRuntimeEvent.Type AWAIT = JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT;

    private static final JmcRuntimeEvent.Type CHOICE = JmcRuntimeEvent.Type.ND_EVENT;

    /** A daemon that waits is spawned in {@code runMain}, and a process with this body, whose handle is kept. */
    private static Runnable processInside(Runnable body, Consumer<MpProcess.Handle> late) {
        return () -> {
            MpProcess.Handle[] h = new MpProcess.Handle[1];
            MpProcess.runMain(() -> {
                MpProcess.spawnDaemon(StateLateDaemonTest::receive);
                h[0] = MpProcess.spawn("p", body);
            });
            late.accept(h[0]);
        };
    }

    /** {@code runMain} only creates a daemon (task 2); main starts it with this body afterwards. */
    private static Runnable startedLate(Runnable body) {
        return () -> {
            MpProcess.Pending[] p = new MpProcess.Pending[1];
            MpProcess.runMain(() -> p[0] = MpProcess.createDaemon());
            p[0].start(body);
        };
    }

    private static void receiveThenBoom() {
        receive();
        boom();
    }

    // ------------------------------------------------------------------ daemons and processes spawned after runMain

    /** A late daemon that would fail at once. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateDaemonThatWouldFail_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late daemon would fail", CREATED, () -> MpProcess.spawnDaemon(StateLateDaemonTest::boom), f);
        report(f);
    }

    /** A late daemon that would fail after it has received a message that main sends it. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateDaemonThatWouldFailAfterReceive_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late daemon would fail after a receive", CREATED, () -> {
            MpProcess.Handle d = MpProcess.spawnDaemon(StateLateDaemonTest::receiveThenBoom);
            Channel.send(P2P, d.tid(), new Msg(1));
        }, f);
        report(f);
    }

    /** A late daemon that would stop at a failed assume, and so make the execution a blocked one. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateDaemonThatWouldFailAnAssume_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late daemon at a failed assume", CREATED,
                () -> MpProcess.spawnDaemon(() -> MpProcess.assume(false)), f);
        report(f);
    }

    /** A late daemon that would only wait for a message: harmless, and refused all the same. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateDaemonThatWouldWait_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late daemon would wait", CREATED, () -> MpProcess.spawnDaemon(StateLateDaemonTest::receive), f);
        report(f);
    }

    /** A late process that would create a daemon is refused itself, before it can create one. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateDaemonCreatedByProcess_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late daemon created by a process", CREATED, () -> MpProcess.spawn("late",
                () -> MpProcess.spawnDaemon(StateLateDaemonTest::receive)).await(), f);
        report(f);
    }

    /** Each synchronisation object is served by a daemon of its own, so a late one is refused at its creation. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateSyncObject_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late Mutex", CREATED, () -> Mutex.create(), f);
        refusedLate("late Notify", CREATED, () -> Notify.create(), f);
        refusedLate("late AtomicInteger", CREATED, () -> AtomicInteger.create(0), f);
        refusedLate("late AtomicBoolean", CREATED, () -> AtomicBoolean.create(false), f);
        refusedLate("late AtomicReference", CREATED, () -> AtomicReference.create(new Msg(1)), f);
        report(f);
    }

    /** A late process that is not awaited, and one that is only created: refused at the creation. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateProcessNotAwaited_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late process not awaited", CREATED, () -> MpProcess.spawn("late", StateLateDaemonTest::boom), f);
        refusedLate("late process only created", CREATED, () -> MpProcess.create("late"), f);
        refusedLate("late daemon only created", CREATED, () -> MpProcess.createDaemon(), f);
        report(f);
    }

    /** Main catches the refusal and ends normally: the check still reports it. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void caughtRefusal_isReported() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("refusal caught by main", CREATED, () -> {
            try {
                MpProcess.spawnDaemon(StateLateDaemonTest::boom);
            } catch (RuntimeException e) {
                // Main goes on as if nothing had happened.
            }
        }, f);
        report(f);
    }

    // ------------------------------------------------------------------ created inside, started after

    /**
     * A daemon that is created inside {@code runMain} and started after it, and that would fail or stop at a failed
     * assume. The start event is raised by the started task and names main as the starter: it is main's use of the
     * API all the same. With every step a decision main comes to its final request in one step, since a creation is
     * no scheduling point, and nothing else can move.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemonCreatedInsideStartedLate_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refused("daemon started late would fail", startedLate(StateLateDaemonTest::boom), STARTED, BIG,
                CREATED_ONLY, f);
        refused("daemon started late at a failed assume", startedLate(() -> MpProcess.assume(false)), STARTED, BIG,
                CREATED_ONLY, f);
        refused("daemon started late would wait", startedLate(StateLateDaemonTest::receive), STARTED, BIG, CREATED_ONLY,
                f);
        report(f);
    }

    /** The same with a process beside a daemon that waits; main awaits the process after the late start. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void processCreatedInsideStartedLate_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refused("process started late", () -> {
            MpProcess.Pending[] p = new MpProcess.Pending[1];
            MpProcess.runMain(() -> {
                MpProcess.spawnDaemon(StateLateDaemonTest::receive);
                p[0] = MpProcess.create("p");
            });
            p[0].start(StateLateDaemonTest::boom).await();
        }, STARTED, BIG, ONE_DAEMON, f);
        report(f);
    }

    // ------------------------------------------------------------------ sends, awaits, receives, choices

    /**
     * A send to a daemon or a process that the final request ended while it waited: the receiver would fail after the
     * receive, but it takes no further step. Also a {@code cd} send, which is refused before the search could restart
     * with clocks.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateSendToEndedTask_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        for (CommunicationModel m : List.of(P2P, CommunicationModel.CD)) {
            refused("late " + m + " send to an ended daemon", () -> {
                MpProcess.Handle[] d = new MpProcess.Handle[1];
                MpProcess.runMain(() -> d[0] = MpProcess.spawnDaemon(StateLateDaemonTest::receiveThenBoom));
                Channel.send(m, d[0].tid(), new Msg(1));
            }, SENT, BIG, ONE_DAEMON, f);
        }
        refused("late send to an ended process", processInside(StateLateDaemonTest::receiveThenBoom,
                p -> Channel.send(P2P, p.tid(), new Msg(1))), SENT, BIG, DAEMON_AND_PROCESS, f);
        report(f);
    }

    /**
     * A synchronisation object created inside {@code runMain} and used after it: each call starts with a send to the
     * object's daemon, which takes the place of the daemon that waits.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void syncObjectUsedLate_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refused("late lock", () -> {
            Mutex[] m = new Mutex[1];
            MpProcess.runMain(() -> m[0] = Mutex.create());
            m[0].lock();
        }, SENT, BIG, ONE_DAEMON, f);
        refused("late notifyOne", () -> {
            Notify[] n = new Notify[1];
            MpProcess.runMain(() -> n[0] = Notify.create());
            n[0].notifyOne();
        }, SENT, BIG, ONE_DAEMON, f);
        refused("late get", () -> {
            AtomicInteger[] a = new AtomicInteger[1];
            MpProcess.runMain(() -> a[0] = AtomicInteger.create(0));
            a[0].get();
        }, SENT, BIG, ONE_DAEMON, f);
        report(f);
    }

    /**
     * An await after {@code runMain} of a process spawned inside it that has finished, or that
     * waited for ever and so was ended by the final request.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateAwait_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refused("late await of a finished process", processInside(() -> {}, MpProcess.Handle::await), AWAIT, BIG,
                DAEMON_AND_PROCESS, f);
        refused("late await of an ended process", processInside(StateLateDaemonTest::receive, MpProcess.Handle::await),
                AWAIT, BIG, DAEMON_AND_PROCESS, f);
        report(f);
    }

    /** Receives, a failed assume (raised as a receive that nothing answers) and choices of main. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateReceiveAssumeOrChoice_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        refusedLate("late recv", RECEIVE, StateLateDaemonTest::receive, f);
        refusedLate("late tryRecv", RECEIVE, () -> Channel.tryRecv(P2P), f);
        refusedLate("late assume(false)", RECEIVE, () -> MpProcess.assume(false), f);
        refusedLate("late choice", CHOICE, () -> Nondet.chooseBoolean(), f);
        report(f);
    }

    /**
     * Calls that raise no event are accepted: {@code self()}, {@code assume(true)}, a choice of one option, the id of a
     * handle. The numbers are those of the program without them.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateCallsWithoutEvent_areAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        accepted("nothing after runMain", afterRunMain(() -> {}), false, PLAIN_BIG, PLAIN_EVENT, f);
        accepted("late calls without an event", () -> {
            MpProcess.Handle[] d = new MpProcess.Handle[1];
            MpProcess.runMain(() -> d[0] = MpProcess.spawnDaemon(StateLateDaemonTest::receive));
            if (MpProcess.self().raw() != 1 || Nondet.chooseIndex(1) != 0 || d[0].tid().raw() != 2) {
                throw new AssertionError("wrong answer");
            }
            MpProcess.assume(true);
        }, false, PLAIN_BIG, PLAIN_EVENT, f);
        report(f);
    }

    // ------------------------------------------------------------------ runMain more than once

    /**
     * A {@code runMain} around another one, as when a launcher wraps a program that calls it itself. The daemon is
     * counted for both, so main raises the final request twice. The second answer is a decision of its own: one state
     * and one step more than with one {@code runMain}, in every mode.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void nestedRunMain_isAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        accepted("nested runMain", () -> MpProcess.runMain(afterRunMain(() -> {})), false, new Numbers(3, 2, 1),
                new Numbers(7, 7, 2), f);
        report(f);
    }

    /**
     * The second final request hides nothing: a failure of the inner daemon is reported; an inner daemon stopped at a
     * failed assume still makes the execution a blocked one; a call between the two requests is refused after the first
     * answer, and one after both after the second answer.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void nestedRunMain_hidesNothing() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable failing = () -> MpProcess.runMain(() -> MpProcess.runMain(
                () -> MpProcess.spawnDaemon(StateLateDaemonTest::boom)));
        fails("nested, daemon fails", failing, "process 2" + BOOM, List.of(),
                List.of(Decision.run(1), Decision.run(1), Decision.run(2)), f);
        accepted("nested, daemon at a failed assume", () -> MpProcess.runMain(() -> MpProcess.runMain(
                () -> MpProcess.spawnDaemon(() -> MpProcess.assume(false)))), true, new Numbers(3, 2, 1),
                new Numbers(7, 7, 2), f);
        refused("spawn between two final requests", () -> MpProcess.runMain(afterRunMain(
                () -> MpProcess.spawnDaemon(StateLateDaemonTest::boom))), CREATED, BIG, ONE_DAEMON, f);
        refused("send between two final requests", () -> MpProcess.runMain(afterRunMain(
                () -> Channel.send(P2P, MpProcess.self(), new Msg(1)))), SENT, BIG, ONE_DAEMON, f);
        refused("late start between two final requests", () -> MpProcess.runMain(startedLate(
                StateLateDaemonTest::boom)), STARTED, BIG, CREATED_ONLY, f);
        List<Decision> twice = new ArrayList<>(ONE_DAEMON);
        twice.add(Decision.drain(1));
        refused("spawn after two final requests", () -> {
            MpProcess.runMain(afterRunMain(() -> {}));
            MpProcess.spawnDaemon(StateLateDaemonTest::boom);
        }, CREATED, List.of(Decision.drain(1), Decision.drain(1)), twice, f);
        report(f);
    }

    /**
     * Two {@code runMain} in a row, the first with a daemon. The second one counts the daemons anew: with an empty
     * body it raises no event, and any call of its body is refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void secondRunMain_isRefusedAtItsFirstCall() throws Exception {
        List<String> f = new ArrayList<>();
        accepted("second runMain is empty", afterRunMain(() -> MpProcess.runMain(() -> {})), false, PLAIN_BIG,
                PLAIN_EVENT, f);
        refusedLate("second runMain spawns a daemon", CREATED,
                () -> MpProcess.runMain(() -> MpProcess.spawnDaemon(StateLateDaemonTest::boom)), f);
        refusedLate("second runMain spawns and awaits a process", CREATED,
                () -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {}).await()), f);
        report(f);
    }

    /**
     * The nested program and the refused one with the strategy selected by its name, and so with its default options.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void nestedRunMain_byStrategyName() throws Exception {
        List<String> f = new ArrayList<>();
        check("nested by name", () -> MpProcess.runMain(afterRunMain(() -> {})), null, f);
        check("late daemon by name", () -> MpProcess.runMain(afterRunMain(
                () -> MpProcess.spawnDaemon(StateLateDaemonTest::boom))), refusal(CREATED), f);
        report(f);
    }

    /** Checks a program under the strategy named {@code mp-state}: it passes, or fails with {@code message}. */
    private static void check(String label, Runnable program, String message, List<String> f) throws Exception {
        JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-state")
                .numIterations(100).seed(1L)
                .reportPath(Files.createTempDirectory("state-late-daemon").toString()).build());
        Throwable thrown = null;
        try {
            checker.check(new JmcFunctionalTestTarget(label, program::run));
        } catch (Exception e) {
            thrown = e;
        }
        System.out.println("LATE " + label + " reports " + thrown);
        if (message == null ? thrown != null
                : thrown == null || !String.valueOf(thrown.getMessage()).contains(message)) {
            f.add(label + ": expected " + (message == null ? "a pass" : "'" + message + "'") + ", got " + thrown);
        }
    }

    /** A program for the launcher: it calls {@code runMain} itself, with a daemon that waits. */
    public static final class NestedByLauncher implements Runnable {
        /** Used by the launcher. */
        public NestedByLauncher() {}

        @Override
        public void run() {
            afterRunMain(() -> {}).run();
        }
    }

    /** As {@link NestedByLauncher}, and main spawns a failing daemon after its {@code runMain}. */
    public static final class LateDaemonByLauncher implements Runnable {
        /** Used by the launcher. */
        public LateDaemonByLauncher() {}

        @Override
        public void run() {
            afterRunMain(() -> MpProcess.spawnDaemon(StateLateDaemonTest::boom)).run();
        }
    }

    /**
     * The launcher runs every program inside {@code runMain}, in a JVM of its own: a program that calls {@code runMain}
     * itself passes, and one that spawns a daemon after its own {@code runMain} is refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void nestedRunMain_throughTheLauncher() throws Exception {
        List<String> f = new ArrayList<>();
        launch(NestedByLauncher.class, 0, "ran:        1 iterations", f);
        launch(LateDaemonByLauncher.class, 1, refusal(CREATED), f);
        report(f);
    }

    private static void launch(Class<?> program, int exit, String text, List<String> f) throws Exception {
        Path dir = Files.createTempDirectory("state-late-daemon");
        Path out = dir.resolve("out.txt");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), "org.mpi_sws.jmc.mp.cli.MpLauncher", program.getName(),
                "mp-state", "100", "1", dir.resolve("report").toString()).redirectErrorStream(true)
                .redirectOutput(out.toFile()).start();
        boolean ended = p.waitFor(120, TimeUnit.SECONDS);
        if (!ended) {
            p.destroyForcibly().waitFor();
        }
        String printed = Files.readString(out);
        System.out.println("LATE launcher " + program.getSimpleName() + ": ended " + ended + ", exit " + p.exitValue()
                + "\n" + printed);
        if (!ended || p.exitValue() != exit || !printed.contains(text)) {
            f.add(program.getSimpleName() + ": expected exit " + exit + " and '" + text + "', got (ended: " + ended
                    + ") exit " + p.exitValue() + " and " + printed);
        }
    }

    // ------------------------------------------------------------------ controls

    /**
     * A program without daemons goes on after {@code runMain}. With big steps nothing ever waits for a decision, so the
     * final state is the only one. With every step a decision, spawning and awaiting one process takes main and the
     * process through five states after the one it begins in, over six steps, with one meeting; then main ends.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noDaemon_goesOnAfterRunMain() throws Exception {
        List<String> f = new ArrayList<>();
        accepted("no daemon, spawn and await after runMain", () -> {
            MpProcess.runMain(() -> MpProcess.spawn("a", () -> {}).await());
            MpProcess.spawn("b", () -> {}).await();
        }, false, new Numbers(1, 0, 1), new Numbers(12, 13, 3), f);
        accepted("no daemon, created inside and started after", () -> {
            MpProcess.Pending[] p = new MpProcess.Pending[1];
            MpProcess.runMain(() -> p[0] = MpProcess.create("a"));
            p[0].start(() -> {}).await();
        }, false, new Numbers(1, 0, 1), new Numbers(7, 7, 2), f);
        accepted("no daemon in the first runMain, one in the second", () -> {
            MpProcess.runMain(() -> {});
            MpProcess.runMain(() -> MpProcess.spawnDaemon(StateLateDaemonTest::receive));
        }, false, PLAIN_BIG, PLAIN_EVENT, f);
        report(f);
    }

    /**
     * In a program without daemons a process (task 3) that main spawns and awaits after {@code runMain} fails:
     * reported as its failure. With every step a decision main always runs first: to the start and to the await of
     * each process.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noDaemon_lateProcessFails_isReported() throws Exception {
        List<String> f = new ArrayList<>();
        fails("no daemon, late process fails", () -> {
            MpProcess.runMain(() -> MpProcess.spawn("a", () -> {}).await());
            MpProcess.spawn("b", StateLateDaemonTest::boom).await();
        }, "process 3" + BOOM, List.of(), List.of(Decision.run(1), Decision.run(1), Decision.run(2), Decision.run(1),
                Decision.run(1), Decision.run(1), Decision.run(3)), f);
        report(f);
    }

    /**
     * Main only reads and writes memory after {@code runMain}, reported as instrumented code reports it: no event of
     * the API, no scheduling point, the numbers of the program without it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lateMemoryAccess_isAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        accepted("late memory access", afterRunMain(() -> {
            int[] own = new int[1];
            JmcRuntimeUtils.readEventWithoutYield(null, "Main", "constant", "I");
            JmcRuntime.yield();
            own[0]++;
            JmcRuntimeUtils.writeEvent(own[0], "Main", "field", "I", own);
            JmcRuntimeUtils.startStaticInitEventWithoutYield();
            JmcRuntimeUtils.endStaticInitEventWithoutYield();
        }), false, PLAIN_BIG, PLAIN_EVENT, f);
        report(f);
    }

    /**
     * The whole program inside {@code runMain}: a daemon receives the message of a process that main awaits. With big
     * steps there is the state before the delivery, the one before the final request is answered and the final one.
     * If the daemon fails after the receive, that is reported: with every step a decision main runs to its await, the
     * daemon to its receive, the process to its send, and the message is delivered before the daemon runs on.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void wholeProgramInside_isFollowed() throws Exception {
        List<String> f = new ArrayList<>();
        accepted("whole program inside", inside(StateLateDaemonTest::receive), false, new Numbers(3, 2, 1), null, f);
        fails("whole program inside, daemon fails", inside(StateLateDaemonTest::receiveThenBoom), "process 2" + BOOM,
                List.of(Decision.deliver(2, 3, 0)), List.of(Decision.run(1), Decision.run(1), Decision.run(1),
                        Decision.run(2), Decision.run(3), Decision.deliver(2, 3, 0), Decision.run(2)), f);
        report(f);
    }

    /** Main spawns a daemon with this body and a process that sends it a message, and awaits the process. */
    private static Runnable inside(Runnable daemon) {
        return () -> MpProcess.runMain(() -> {
            MpProcess.Handle d = MpProcess.spawnDaemon(daemon);
            MpProcess.spawn("w", () -> Channel.send(P2P, d.tid(), new Msg(1))).await();
        });
    }

    /**
     * A process (task 2) that main spawns and awaits inside {@code runMain} creates a daemon (task 3), which waits for
     * ever. That is before the final request, so it is not refused: complete, without an error. Big steps: the state
     * before the final request is answered and the terminal one.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemonCreatedByProcessInsideRunMain_isAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable program = () -> MpProcess.runMain(() -> MpProcess.spawn("w",
                () -> MpProcess.spawnDaemon(StateLateDaemonTest::receive)).await());
        for (Options o : MODES) {
            StateRun r = run("daemon created by a process inside runMain", program, o, f);
            Search q = r.s().search();
            if (r.status() != Search.Status.COMPLETE || r.thrown() != null || r.s().errorMessage() != null
                    || q.completeTerminals() != 1 || q.blockedTerminals() != 0) {
                f.add("expected one complete terminal state and no error, but " + reported(r));
            }
            if (o.granularity() == Granularity.BIG_STEP && (q.states() != 2 || q.transitions() != 1
                    || q.iterations() != 1)) {
                f.add("derived 2 states, 1 transition, 1 execution, but " + reported(r));
            }
        }
        report(f);
    }

    /**
     * A daemon (task 2) that is spawned inside {@code runMain} and fails: the final request waits for it, so the
     * failure is found before any decision with big steps, and otherwise after main has come to its final request.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemonInsideRunMainFails_isReported() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable program = () -> MpProcess.runMain(() -> MpProcess.spawnDaemon(StateLateDaemonTest::boom));
        for (Options o : MODES) {
            List<Decision> path = o.granularity() == Granularity.BIG_STEP ? List.of()
                    : List.of(Decision.run(1), Decision.run(1), Decision.run(2));
            f.addAll(expectError(run("daemon inside runMain fails", program, o, f), program, true, o,
                    "process 2" + BOOM, path));
        }
        report(f);
    }
}
