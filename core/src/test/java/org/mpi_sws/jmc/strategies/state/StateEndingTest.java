package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.MAX_MILLIS;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.STALE;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;

import org.apache.logging.log4j.LogManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Search;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * How an iteration ends. First, a process that fails at its own await request (it closes a cycle of
 * awaits) must not be resumed after its target finishes: the run ends with the cycle error and the
 * scheduler's thread survives. Second, while an iteration is being ended, a task that keeps running
 * without reaching a request (a loop of sends or of spawns) is stopped at its next event, so that an
 * eager-step budget, a cut or an error ends the iteration, the run reports no error of its own, no
 * process thread outlives its iteration, and the next run in the same JVM is unaffected.
 */
class StateEndingTest {

    /** The modes the await-cycle programs are run in. */
    static final List<Options> MODES = StateLifecycleTest.MODES;

    // ------------------------------------------------------------------ a task failing at its await

    /** What the process beside the await cycle is doing when the cycle is closed. */
    enum Beside {
        /** At a receive nothing answers; main awaits it first. */
        BLOCKED,
        /** At a nondeterministic choice that is decided after the cycle's receives. */
        CHOICE,
        /** At an mbox send whose emission is decided after the cycle's receives. */
        DEFERRED
    }

    /**
     * A cycle of {@code n} awaits beside another process. Member {@code i} receives a go signal, passes
     * one to member {@code i + 1}, and awaits it; the last member receives its signal and awaits member
     * 0, which closes the cycle. Main starts everything, sends member 0 its signal, and awaits the
     * process beside, then the members. The process beside and the optional daemon (at a receive) are
     * created after the members, so that their decisions come after the members' in the search's order.
     *
     * @param n the members of the cycle, at least 2
     * @param beside what the process beside does
     * @param closerFirst whether the members are created in reverse order, so that the member closing
     *     the cycle is created before the member it awaits
     * @param daemon whether a daemon at a receive is present
     * @return main's body
     */
    static Runnable cycle(int n, Beside beside, boolean closerFirst, boolean daemon) {
        return () -> {
            MpProcess.Pending[] p = new MpProcess.Pending[n];
            for (int k = 0; k < n; k++) {
                int i = closerFirst ? n - 1 - k : k;
                p[i] = MpProcess.create("m" + i);
            }
            Tid[] t = new Tid[n];
            for (int i = 0; i < n; i++) {
                t[i] = p[i].tid();
            }
            AtomicReferenceArray<MpProcess.Handle> h = new AtomicReferenceArray<>(n);
            MpProcess.Pending px = MpProcess.create("x");
            for (int i = 0; i < n; i++) {
                int me = i;
                h.set(i, p[i].start(() -> {
                    Channel.recv(CommunicationModel.P2P);
                    if (me < n - 1) {
                        Channel.send(CommunicationModel.P2P, t[me + 1], new Msg(me + 1));
                    }
                    h.get((me + 1) % n).await();
                }));
            }
            Tid t0 = t[0];
            MpProcess.Handle hx = px.start(switch (beside) {
                case BLOCKED -> () -> Channel.recv(CommunicationModel.P2P);
                case CHOICE -> () -> Nondet.chooseIndex(2);
                case DEFERRED -> () -> Channel.send(CommunicationModel.MBOX, t0, new Msg(9));
            });
            if (daemon) {
                MpProcess.spawnDaemon(() -> Channel.recv(CommunicationModel.P2P));
            }
            Channel.send(CommunicationModel.P2P, t[0], new Msg(0));
            hx.await();
            for (int i = 0; i < n; i++) {
                h.get(i).await();
            }
        };
    }

    /**
     * Every await-cycle program beside {@code beside}: cycles of 2 and 3, both creation orders, with and
     * without a daemon, in every mode. Each run must end with the cycle error and leave no line of a
     * dead scheduler thread in the log.
     */
    static void cycles(Beside beside) throws Exception {
        List<String> f = new ArrayList<>();
        for (int n : List.of(2, 3)) {
            for (boolean closerFirst : List.of(false, true)) {
                for (boolean daemon : List.of(false, true)) {
                    for (Options o : MODES) {
                        String label = "cycle of " + n + " beside " + beside
                                + (closerFirst ? ", closer created first" : "")
                                + (daemon ? ", daemon" : "") + " " + o.granularity() + "/" + o.store();
                        int before = WATCH.count();
                        StateRun r = runState(label, cycle(n, beside, closerFirst, daemon), o);
                        f.addAll(StateLifecycleTest.verdict(label, r, Set.of("error"), "await cycle"));
                        List<String> dead = WATCH.since(before);
                        if (!dead.isEmpty()) {
                            f.add(label + ": the scheduler logged " + dead);
                        }
                        System.out.println("CYCLE-FAILS " + label + ": " + r.describe() + " schedulerLines="
                                + dead.size());
                    }
                }
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cycleFails_besideBlockedAwaited() throws Exception {
        cycles(Beside.BLOCKED);
    }

    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cycleFails_besideChoice() throws Exception {
        cycles(Beside.CHOICE);
    }

    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cycleFails_besideDeferredSend() throws Exception {
        cycles(Beside.DEFERRED);
    }

    /** The watch sees a line of the scheduler's logger: the negative control of the log check. */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void schedulerWatch_seesTheLine() {
        int before = WATCH.count();
        LogManager.getLogger("org.mpi_sws.jmc.runtime.scheduling.Scheduler$SchedulerThread")
                .error("Scheduler thread threw an exception: {}", "a line written by the test");
        if (WATCH.since(before).size() != 1) {
            fail("the watch did not see the scheduler's line: " + WATCH.since(before));
        }
    }

    // ------------------------------------------------------------------ tasks that never reach a request

    /** Sends executed by a looping sender (instrumentation of the test, not program state). */
    static final AtomicLong SENT = new AtomicLong();

    /** Processes spawned by a looping main. */
    static final AtomicLong SPAWNED = new AtomicLong();

    /** Iterations in which a sender completed its loop. */
    static final AtomicLong DONE = new AtomicLong();

    /** The value of {@link #SENT} when a process failed. */
    static final AtomicLong SENT_AT_FAILURE = new AtomicLong();

    /** A loop program: its name, the counter that measures its progress, and main's body. */
    record Loop(String name, AtomicLong counter, Runnable body) {}

    /** Sends to {@code dst} under asyn, {@code limit} times ({@link Long#MAX_VALUE}: without end). */
    static void sendLoop(Tid dst, long limit) {
        for (long i = 0; i < limit; i++) {
            SENT.incrementAndGet();
            Channel.send(CommunicationModel.ASYN, dst, new Msg(0));
        }
    }

    /**
     * The loop programs. Each has a task that, once started, never reaches a request until its loop
     * ends: a sender awaited by main after another process; main itself; a sender awaited by another
     * process; a sender awaited by main first; a sender that alternates a send and an await of a
     * process that has finished; and main spawning processes.
     *
     * @param limit the number of rounds of each send loop ({@link Long#MAX_VALUE}: without end)
     * @param spawns the number of processes the spawning main creates
     * @return the programs
     */
    static List<Loop> loops(long limit, int spawns) {
        List<Loop> out = new ArrayList<>();
        out.add(new Loop("sender, main awaits another first", SENT, () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tr = pr.tid();
            MpProcess.Handle hr = pr.start(probe(() -> {}));
            MpProcess.Handle hs = MpProcess.spawn("s", probe(() -> sendLoop(tr, limit)));
            hr.await();
            hs.await();
        }));
        out.add(new Loop("main sends", SENT, () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tr = pr.tid();
            MpProcess.Handle hr = pr.start(probe(() -> {}));
            sendLoop(tr, limit);
            hr.await();
        }));
        out.add(new Loop("sender awaited by a process", SENT, () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tr = pr.tid();
            MpProcess.Handle hr = pr.start(probe(() -> {}));
            MpProcess.Handle hs = MpProcess.spawn("s", probe(() -> sendLoop(tr, limit)));
            MpProcess.Handle hq = MpProcess.spawn("q", probe(hs::await));
            hq.await();
            hs.await();
            hr.await();
        }));
        out.add(new Loop("sender awaited by main", SENT, () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tr = pr.tid();
            MpProcess.Handle hr = pr.start(probe(() -> {}));
            MpProcess.Handle hs = MpProcess.spawn("s", probe(() -> sendLoop(tr, limit)));
            hs.await();
            hr.await();
        }));
        out.add(new Loop("send and await of a finished process, alternating", SENT, () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tr = pr.tid();
            MpProcess.Handle hr = pr.start(probe(() -> {}));
            AtomicReference<MpProcess.Handle> hf = new AtomicReference<>();
            hf.set(MpProcess.spawn("f", probe(() -> {})));
            MpProcess.Handle hs = MpProcess.spawn("s", probe(() -> {
                hf.get().await();
                for (long i = 0; i < limit; i++) {
                    SENT.incrementAndGet();
                    Channel.send(CommunicationModel.ASYN, tr, new Msg(0));
                    hf.get().await();
                }
            }));
            hf.get().await();
            hr.await();
            hs.await();
        }));
        out.add(new Loop("main spawns", SPAWNED, () -> {
            List<MpProcess.Handle> hs = new ArrayList<>();
            for (int i = 0; i < spawns; i++) {
                SPAWNED.incrementAndGet();
                hs.add(MpProcess.spawn(probe(() -> {})));
            }
            for (MpProcess.Handle h : hs) {
                h.await();
            }
        }));
        return out;
    }

    /** S+S+R with one receive: two senders to R under p2p, R reads once. */
    static Runnable ssrOnce() {
        return StateReplayTest.ssrOnce();
    }

    /**
     * Runs every loop program with an eager-step budget of 50, under the store off and the value store.
     * Each run must be bounded, report no error, stop the looping task near the budget (at most 1 000
     * rounds), and leave no process body to end as left over; after each, a run of S+S+R in the same
     * JVM must give the numbers it gave before the first.
     */
    static void boundedLoops(long limit, int spawns) throws Exception {
        List<String> f = new ArrayList<>();
        Options plain = options(Granularity.BIG_STEP, Store.OFF);
        String reference = runState("S+S+R once, before", ssrOnce(), plain).numbers();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Store s : List.of(Store.OFF, Store.VALUE)) {
                for (Loop l : loops(limit, spawns)) {
                    Options o = new Options(Granularity.BIG_STEP, s, false, 100_000, Long.MAX_VALUE, 50, MAX_MILLIS);
                    String label = l.name() + " " + s;
                    l.counter().set(0);
                    int stale = STALE.get();
                    int dead = WATCH.count();
                    StateRun r = runState(label, l.body(), o);
                    long rounds = l.counter().get();
                    System.out.println("LOOP " + label + ": " + r.describe() + " rounds=" + rounds);
                    if (r.status() != Search.Status.BOUNDED || r.thrown() != null || r.s().errorMessage() != null) {
                        f.add(label + ": expected BOUNDED without error; " + r.describe());
                    }
                    if (rounds > 1_000) {
                        f.add(label + ": the looping task ran on after the budget: " + rounds + " rounds");
                    }
                    StateRun after = runState("S+S+R once, after " + label, ssrOnce(), plain);
                    if (STALE.get() != stale) {
                        f.add(label + ": " + (STALE.get() - stale) + " process bodies ended as left over");
                    }
                    if (!WATCH.since(dead).isEmpty()) {
                        f.add(label + ": the scheduler logged " + WATCH.since(dead));
                    }
                    if (after.status() != Search.Status.COMPLETE || !after.numbers().equals(reference)) {
                        f.add(label + ": the next run differs: " + after.describe() + "; before: " + reference);
                    }
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /** Loops without end: each must be stopped, or the method fails on its timeout instead of wedging. */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void eagerBudget_endlessLoops_areStopped() throws Exception {
        boundedLoops(Long.MAX_VALUE, 2_000);
    }

    /** The same programs with loops of 20 000 rounds (2 000 spawns): they end even without the stop. */
    @Test
    @Timeout(value = 240, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void eagerBudget_finiteLoops_areStopped() throws Exception {
        boundedLoops(20_000, 2_000);
    }

    /**
     * Every step a decision, the value store: Q makes a choice while P makes 6 sends to R. Paths that
     * interleave the two differently meet at visited states, and many cuts happen while P is in the
     * middle of its sends. With the stop, P completes its loop only in iterations that reached its end
     * before they ended; without it, in every iteration.
     */
    @Test
    @Timeout(value = 240, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void eventCut_senderInMidRun_isStopped() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Store s : List.of(Store.VALUE, Store.FINE)) {
                DONE.set(0);
                int stale = STALE.get();
                StateRun r = runState("event cut " + s, () -> {
                    MpProcess.Pending pq = MpProcess.create("q");
                    MpProcess.Pending pp = MpProcess.create("p");
                    MpProcess.Pending pr = MpProcess.create("r");
                    Tid tr = pr.tid();
                    MpProcess.Handle hq = pq.start(probe(() -> Nondet.chooseIndex(2)));
                    MpProcess.Handle hp = pp.start(probe(() -> {
                        sendLoop(tr, 6);
                        DONE.incrementAndGet();
                    }));
                    MpProcess.Handle hr = pr.start(probe(() -> {}));
                    hq.await();
                    hp.await();
                    hr.await();
                }, options(Granularity.EVENT, s));
                Search q = r.s().search();
                System.out.println("EVENT-CUT " + s + ": " + r.describe() + " done=" + DONE.get());
                if (r.status() != Search.Status.COMPLETE || r.thrown() != null) {
                    f.add("event cut " + s + ": expected COMPLETE; " + r.describe());
                }
                if (q.cuts() == 0) {
                    f.add("event cut " + s + ": no cut, the program does not exercise the stop");
                }
                if (DONE.get() >= q.iterations()) {
                    f.add("event cut " + s + ": the sender completed its loop in " + DONE.get() + " of "
                            + q.iterations() + " iterations (" + q.cuts() + " cuts): it was not stopped at a cut");
                }
                if (STALE.get() != stale) {
                    f.add("event cut " + s + ": " + (STALE.get() - stale) + " process bodies ended as left over");
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * Every step a decision: E (task 2) receives P's first message and fails; P (task 3) makes 200 sends.
     * In the search's first path E fails after P's first send; P then makes at most one more step.
     */
    @Test
    @Timeout(value = 240, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void eventError_senderInMidRun_isStopped() throws Exception {
        List<String> f = new ArrayList<>();
        for (Store s : List.of(Store.OFF, Store.FINE)) {
            SENT.set(0);
            SENT_AT_FAILURE.set(-1);
            StateRun r = runState("event error " + s, () -> {
                MpProcess.Pending pe = MpProcess.create("e");
                MpProcess.Pending pp = MpProcess.create("p");
                MpProcess.Pending pr = MpProcess.create("r");
                Tid te = pe.tid();
                Tid tr = pr.tid();
                MpProcess.Handle he = pe.start(() -> {
                    Channel.recv(CommunicationModel.ASYN);
                    SENT_AT_FAILURE.set(SENT.get());
                    throw new AssertionError("failed while the sender runs");
                });
                MpProcess.Handle hp = pp.start(() -> {
                    SENT.incrementAndGet();
                    Channel.send(CommunicationModel.ASYN, te, new Msg(0));
                    sendLoop(tr, 199);
                });
                MpProcess.Handle hr = pr.start(() -> {});
                hp.await();
                he.await();
                hr.await();
            }, options(Granularity.EVENT, s));
            long at = SENT_AT_FAILURE.get();
            long end = SENT.get();
            System.out.println("EVENT-ERROR " + s + ": " + r.describe() + " sentAtFailure=" + at + " sentAtEnd="
                    + end);
            f.addAll(StateLifecycleTest.verdict("event error " + s, r, Set.of("error"),
                    "failed while the sender runs"));
            if (at < 1 || at >= 200) {
                f.add("event error " + s + ": the failure was not in the middle of the sends: " + at);
            }
            if (end - at > 1) {
                f.add("event error " + s + ": the sender ran on after the error: " + at + " sends at the failure, "
                        + end + " at the end");
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ ending before a cycle-closing await

    /** A process that receives a go signal from main and then awaits itself. */
    static Runnable awaitSelf() {
        return () -> {
            AtomicReference<MpProcess.Handle> self = new AtomicReference<>();
            MpProcess.Pending p = MpProcess.create("a");
            MpProcess.Handle h = p.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                self.get().await();
            });
            self.set(h);
            Channel.send(CommunicationModel.P2P, h.tid(), new Msg(0));
            h.await();
        };
    }

    /**
     * A cycle of two in which the closing member takes eager steps before its await: A receives main's
     * signal, signals B, and awaits B; B receives, sends twice to R, and awaits A.
     */
    static Runnable cycleWithSends() {
        return () -> {
            AtomicReference<MpProcess.Handle> ha = new AtomicReference<>();
            AtomicReference<MpProcess.Handle> hb = new AtomicReference<>();
            MpProcess.Pending pa = MpProcess.create("a");
            MpProcess.Pending pb = MpProcess.create("b");
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tb = pb.tid();
            Tid tr = pr.tid();
            ha.set(pa.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.send(CommunicationModel.P2P, tb, new Msg(1));
                hb.get().await();
            }));
            hb.set(pb.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.send(CommunicationModel.ASYN, tr, new Msg(2));
                Channel.send(CommunicationModel.ASYN, tr, new Msg(3));
                ha.get().await();
            }));
            MpProcess.Handle hr = pr.start(() -> {});
            Channel.send(CommunicationModel.P2P, pa.tid(), new Msg(0));
            ha.get().await();
            hb.get().await();
            hr.await();
        };
    }

    /**
     * A run of a cycle program under a budget: it must end, bounded or with the cycle error. The unwinding
     * of a bounded iteration executes real steps, so it can meet the cycle-closing request: that is the
     * program's error, reported with the iteration's decisions as its path, and the path must replay to it.
     */
    static void boundedOrCycle(String label, java.util.function.Supplier<Runnable> body, Options o, List<String> f)
            throws Exception {
        StateRun r = runState(label, body.get(), o);
        boolean late = r.status() == Search.Status.ERROR && r.s().search().status() == Search.Status.BOUNDED;
        System.out.println("BUDGET " + label + ": " + r.describe() + (late ? " (met while ending)" : ""));
        boolean cycle = r.status() == Search.Status.ERROR
                && String.valueOf(r.s().errorMessage()).contains("await cycle");
        if (r.status() != Search.Status.BOUNDED && !cycle) {
            f.add(label + ": expected BOUNDED or the cycle error; " + r.describe());
        }
        f.addAll(StateTestSupport.errorConsistentAndReplays(r, body.get(), false, o));
    }

    /**
     * Every step a decision, await of itself: the depth and state budgets 1 to 8. A budget of 5 ends
     * the first path at the configuration where the process has its message and its next step is the
     * await of itself. Every run must end, bounded or with the cycle error.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endingBeforeAwaitOfItself_everyBudget() throws Exception {
        List<String> f = new ArrayList<>();
        for (int d = 1; d <= 8; d++) {
            boundedOrCycle("await self EVENT depth " + d, StateEndingTest::awaitSelf,
                    new Options(Granularity.EVENT, Store.FINE, false, d, Long.MAX_VALUE, 1_000_000, MAX_MILLIS), f);
        }
        for (long n = 1; n <= 8; n++) {
            boundedOrCycle("await self EVENT states " + n, StateEndingTest::awaitSelf,
                    new Options(Granularity.EVENT, Store.FINE, false, 100_000, n, 1_000_000, MAX_MILLIS), f);
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * Big steps, a cycle of two whose closing member sends twice before its await: the eager budgets 1
     * to 15. Some budget ends the iteration between the closing member's last send and its await. Every
     * run must end, bounded or with the cycle error.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endingBeforeClosingAwait_everyEagerBudget() throws Exception {
        List<String> f = new ArrayList<>();
        for (int e = 1; e <= 15; e++) {
            boundedOrCycle("cycle with sends eager " + e, StateEndingTest::cycleWithSends,
                    new Options(Granularity.BIG_STEP, Store.OFF, false, 100_000, Long.MAX_VALUE, e, MAX_MILLIS), f);
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ main's await request while ending

    /** Main spawns A, which receives once (nothing answers), and awaits A. */
    static Runnable mainAwaitsReceiver() {
        return () -> MpProcess.spawn("a", probe(() -> Channel.recv(CommunicationModel.P2P))).await();
    }

    /**
     * Every step a decision, depth budget {@code d}, on {@link #mainAwaitsReceiver()}. Derived: the first
     * configuration has main before its start of A (one decision, main runs); the second has main before
     * its await request and A before its first step. With budget 1 the first path is bounded there, main
     * runnable. With budget 2 the second path (A runs first, to its receive) is bounded at the third
     * configuration with A parked at its receive and main runnable before its await request. In both,
     * ending resumes main, whose await request must pass: the run is BOUNDED, without error and within
     * the timeout.
     */
    static void mainAwaitAtBound(int d) throws Exception {
        List<String> f = new ArrayList<>();
        int stale = STALE.get();
        int dead = WATCH.count();
        MpThread.setStaleWaitMillis(200);
        try {
            StateRun r = runState("main awaits at bound, depth " + d, mainAwaitsReceiver(),
                    new Options(Granularity.EVENT, Store.FINE, false, d, Long.MAX_VALUE, 1_000_000, MAX_MILLIS));
            System.out.println("MAIN-AWAIT depth " + d + ": " + r.describe());
            if (r.status() != Search.Status.BOUNDED || r.thrown() != null || r.s().errorMessage() != null) {
                f.add("depth " + d + ": expected BOUNDED without error; " + r.describe());
            }
            StateRun full = runState("main awaits, no bound", mainAwaitsReceiver(),
                    options(Granularity.EVENT, Store.FINE));
            System.out.println("MAIN-AWAIT full: " + full.describe());
            if (full.status() != Search.Status.COMPLETE || !StateTestSupport.statuses(full).equals(Set.of("blocked"))) {
                f.add("full: expected COMPLETE with blocked terminals only; " + full.describe());
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        if (STALE.get() != stale) {
            f.add((STALE.get() - stale) + " process bodies ended as left over");
        }
        if (!WATCH.since(dead).isEmpty()) {
            f.add("the scheduler logged " + WATCH.since(dead));
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitAtBound_depth1() throws Exception {
        mainAwaitAtBound(1);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainAwaitAtBound_depth2() throws Exception {
        mainAwaitAtBound(2);
    }

    // ------------------------------------------------------------------ ending just before an await request

    /** What the awaiter W awaits. */
    enum Target {
        /** W itself. */
        SELF,
        /** V, which awaits W (W closes the cycle). */
        CYCLE,
        /** T, at a receive nothing answers (it ends blocked). */
        RECEIVER,
        /** T, which main has awaited before W starts. */
        FINISHED
    }

    /** Sends made by awaiters before their await (instrumentation). */
    static final AtomicLong AWAITER_SENDS = new AtomicLong();

    /**
     * W receives a go signal from main, makes two asyn sends to R (under cd when {@code cd}: the first
     * cd event restarts the search), and awaits its target. When {@code byProcess}, P awaits W and main
     * awaits P first; otherwise main awaits W first. Every body is wrapped in the stale probe. Main then
     * awaits everything else, so that the program obeys the lifecycle rules when it completes.
     */
    static Runnable awaiter(Target target, boolean byProcess, boolean cd) {
        return () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            MpProcess.Pending pt = MpProcess.create("t");
            MpProcess.Pending pw = MpProcess.create("w");
            MpProcess.Pending pp = byProcess ? MpProcess.create("p") : null;
            Tid tr = pr.tid();
            Tid tw = pw.tid();
            AtomicReference<MpProcess.Handle> hw = new AtomicReference<>();
            AtomicReference<MpProcess.Handle> ht = new AtomicReference<>();
            MpProcess.Handle hr = pr.start(probe("r", () -> {}));
            ht.set(pt.start(probe("t", switch (target) {
                case SELF, FINISHED -> () -> {};
                case CYCLE -> () -> {
                    Channel.recv(CommunicationModel.P2P);
                    hw.get().await();
                };
                case RECEIVER -> () -> Channel.recv(CommunicationModel.P2P);
            })));
            hw.set(pw.start(probe("w", () -> {
                Channel.recv(CommunicationModel.P2P);
                CommunicationModel m = cd ? CommunicationModel.CD : CommunicationModel.ASYN;
                AWAITER_SENDS.incrementAndGet();
                Channel.send(m, tr, new Msg(1));
                AWAITER_SENDS.incrementAndGet();
                Channel.send(m, tr, new Msg(2));
                (target == Target.SELF ? hw.get() : ht.get()).await();
            })));
            MpProcess.Handle hp = byProcess ? pp.start(probe("p", () -> hw.get().await())) : null;
            if (target == Target.FINISHED) {
                ht.get().await();
            }
            if (target == Target.CYCLE) {
                Channel.send(CommunicationModel.P2P, ht.get().tid(), new Msg(0));
            }
            Channel.send(CommunicationModel.P2P, tw, new Msg(0));
            if (hp != null) {
                hp.await();
            }
            hw.get().await();
            ht.get().await();
            hr.await();
        };
    }

    /** The outcome of an awaiter program run to its end: the cycle error, or complete or blocked terminals. */
    static String expectedFull(Target t) {
        return switch (t) {
            case SELF, CYCLE -> "error";
            case RECEIVER -> "blocked";
            case FINISHED -> "complete";
        };
    }

    /**
     * Checks one run of an awaiter program: it ended (the method's timeout), its status is BOUNDED or, if
     * {@code full}, the program's own outcome; an error only if it is the program's cycle error or, when
     * {@code elsewhere}, the error of the failing process; no scheduler-death line; no body left over.
     */
    static void checkAwaiterRun(String label, StateRun r, Target t, boolean bounded, boolean elsewhere, int stale,
            int dead, List<String> f) {
        String exp = expectedFull(t);
        String err = String.valueOf(r.s().errorMessage());
        System.out.println("AWAITER " + label + ": " + r.describe());
        if (r.status() == Search.Status.ERROR) {
            boolean ok = (exp.equals("error") && err.contains("await cycle"))
                    || (elsewhere && err.contains("elsewhere"));
            if (!ok) {
                f.add(label + ": an error the program does not have; " + r.describe());
            }
        } else if (r.status() == Search.Status.COMPLETE) {
            if (!StateTestSupport.statuses(r).equals(Set.of(exp)) || elsewhere) {
                f.add(label + ": COMPLETE with " + StateTestSupport.statuses(r) + ", expected " + exp + "; "
                        + r.describe());
            }
        } else if (!(bounded && r.status() == Search.Status.BOUNDED)) {
            f.add(label + ": status " + r.status() + "; " + r.describe());
        }
        if (r.thrown() != null && r.status() != Search.Status.ERROR) {
            f.add(label + ": thrown without an error status: " + r.describe());
        }
        if (STALE.get() != stale) {
            f.add(label + ": " + (STALE.get() - stale) + " process bodies ended as left over (so far by name: "
                    + StateTestSupport.STALE_BY + ")");
        }
        if (!WATCH.since(dead).isEmpty()) {
            f.add(label + ": the scheduler logged " + WATCH.since(dead));
        }
    }

    /** A run in a sweep, given the target, the awaiter's position and whether it is bounded. */
    interface Sweep {
        void run(Target t, boolean byProcess, List<String> f) throws Exception;
    }

    /**
     * Runs {@code sweep} for every target and both awaiter positions, then checks that S+S+R with one
     * receive gives, in the same JVM, the numbers it gave before.
     */
    static void everyAwaiter(Sweep sweep) throws Exception {
        List<String> f = new ArrayList<>();
        Options plain = options(Granularity.BIG_STEP, Store.OFF);
        String reference = runState("S+S+R once, before", ssrOnce(), plain).numbers();
        MpThread.setStaleWaitMillis(200);
        try {
            // The await of itself last: its depth-9 case hangs (see the method below), and a hang ends the
            // whole sweep.
            for (Target t : List.of(Target.CYCLE, Target.RECEIVER, Target.FINISHED, Target.SELF)) {
                for (boolean byProcess : List.of(false, true)) {
                    sweep.run(t, byProcess, f);
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        StateRun after = runState("S+S+R once, after", ssrOnce(), plain);
        if (after.status() != Search.Status.COMPLETE || !after.numbers().equals(reference)) {
            f.add("the next run differs: " + after.describe() + "; before: " + reference);
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    static String name(Target t, boolean byProcess) {
        return "awaiter of " + t + (byProcess ? ", awaited by a process" : ", awaited by main");
    }

    /** Every step a decision: depth budgets 1 to 30 (each bound falls at a different step), then no bound. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitAtEnding_eventDepthBound() throws Exception {
        everyAwaiter((t, byProcess, f) -> {
            for (int d = 1; d <= 31; d++) {
                boolean bounded = d <= 30;
                int stale = STALE.get();
                int dead = WATCH.count();
                Options o = new Options(Granularity.EVENT, Store.FINE, false, bounded ? d : 100_000, Long.MAX_VALUE,
                        1_000_000, MAX_MILLIS);
                String label = name(t, byProcess) + " EVENT depth " + (bounded ? d : "none");
                checkAwaiterRun(label, runState(label, awaiter(t, byProcess, false), o), t, bounded, false, stale,
                        dead, f);
            }
        });
    }

    /** Big steps: eager budgets 1 to 15 (one falls between W's last send and its await), then none. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitAtEnding_eagerBound() throws Exception {
        everyAwaiter((t, byProcess, f) -> {
            for (int e = 1; e <= 16; e++) {
                boolean bounded = e <= 15;
                int stale = STALE.get();
                int dead = WATCH.count();
                Options o = new Options(Granularity.BIG_STEP, Store.OFF, false, 100_000, Long.MAX_VALUE,
                        bounded ? e : 1_000_000, MAX_MILLIS);
                String label = name(t, byProcess) + " eager " + (bounded ? e : "none");
                checkAwaiterRun(label, runState(label, awaiter(t, byProcess, false), o), t, bounded, false, stale,
                        dead, f);
            }
        });
    }

    /** Every step a decision with the value store: paths are cut at visited states, some before W's await. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitAtEnding_valueCut() throws Exception {
        everyAwaiter((t, byProcess, f) -> {
            int stale = STALE.get();
            int dead = WATCH.count();
            String label = name(t, byProcess) + " EVENT/VALUE";
            StateRun r = runState(label, awaiter(t, byProcess, false), options(Granularity.EVENT, Store.VALUE));
            checkAwaiterRun(label, r, t, false, false, stale, dead, f);
            if (r.status() == Search.Status.COMPLETE && r.s().search().cuts() == 0) {
                f.add(label + ": no cut");
            }
        });
    }

    /**
     * Every step a decision, store off: a process E beside W chooses and fails on its second option, so
     * some iteration ends with an error while W can still run before its await. The first error found is
     * E's, or, for the cycle programs, possibly the cycle's.
     */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitAtEnding_errorElsewhere() throws Exception {
        everyAwaiter((t, byProcess, f) -> {
            int stale = STALE.get();
            int dead = WATCH.count();
            String label = name(t, byProcess) + " with a failing process";
            Runnable inner = awaiter(t, byProcess, false);
            StateRun r = runState(label, () -> {
                MpProcess.Handle he = MpProcess.spawn("e", probe("e", () -> {
                    if (Nondet.chooseIndex(2) == 1) {
                        throw new AssertionError("failed elsewhere");
                    }
                }));
                inner.run();
                he.await();
            }, options(Granularity.EVENT, Store.FINE));
            checkAwaiterRun(label, r, t, false, true, stale, dead, f);
            if (r.status() != Search.Status.ERROR) {
                f.add(label + ": expected an error; " + r.describe());
            }
        });
    }

    /** W's sends are under cd: the first one restarts the search with clocks while W still has its await. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitAtEnding_cdRestart() throws Exception {
        everyAwaiter((t, byProcess, f) -> {
            for (Options o : List.of(options(Granularity.BIG_STEP, Store.OFF), options(Granularity.EVENT,
                    Store.FINE))) {
                int stale = STALE.get();
                int dead = WATCH.count();
                String label = name(t, byProcess) + " cd " + o.granularity() + "/" + o.store();
                checkAwaiterRun(label, runState(label, awaiter(t, byProcess, true), o), t, false, false, stale, dead,
                        f);
            }
        });
    }

    /**
     * The smallest hanging case the depth sweep found: W awaits itself, P awaits W, every step a
     * decision, depth budget 9. Expected BOUNDED (the cycle request is not reached within 9 decisions on
     * some paths, and is the cycle error on none of them before the bound), within the timeout.
     */
    @Test
    @Timeout(value = 90, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitAtEnding_selfAwaitedByProcess_depth9() throws Exception {
        List<String> f = new ArrayList<>();
        int stale = STALE.get();
        int dead = WATCH.count();
        String label = name(Target.SELF, true) + " EVENT depth 9";
        Options o = new Options(Granularity.EVENT, Store.FINE, false, 9, Long.MAX_VALUE, 1_000_000, MAX_MILLIS);
        checkAwaiterRun(label, runState(label, awaiter(Target.SELF, true, false), o), Target.SELF, true, false,
                stale, dead, f);
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ main last

    /** What main's receive ended with in the last run of a main-last program (test instrumentation). */
    static final AtomicReference<String> MAIN_SAW = new AtomicReference<>();

    /** Checks a main-last run: the expected status (and error text), no stale body, no scheduler line. */
    static void checkMainLast(String label, StateRun r, Search.Status status, String text, int stale, int dead,
            List<String> f) {
        System.out.println("MAINLAST " + label + ": " + r.describe() + " mainSaw=" + MAIN_SAW.get());
        if (r.status() != status) {
            f.add(label + ": status " + r.status() + ", expected " + status + "; " + r.describe());
        }
        if (text != null && !String.valueOf(r.s().errorMessage()).contains(text)) {
            f.add(label + ": the error does not mention '" + text + "'; " + r.describe());
        }
        if (STALE.get() != stale) {
            f.add(label + ": " + (STALE.get() - stale) + " process bodies ended as left over (so far by name: "
                    + StateTestSupport.STALE_BY + ")");
        }
        if (!WATCH.since(dead).isEmpty()) {
            f.add(label + ": the scheduler logged " + WATCH.since(dead));
        }
    }

    static void report(List<String> f) {
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * Every step a decision. Main creates A (task 2: a receive nothing answers), X (task 3: fails at its
     * first step) and B (task 4: two sends), starts them and awaits X. Derived (the least decision first):
     * main runs until it is inside its await; A runs to its receive and is parked; X fails. X's finish
     * releases main, so the error is latched with main runnable, A parked at its receive and B runnable
     * before its first step. Ending must take B (stopped at its first send) and A (blocked) before main,
     * which then receives the error: ERROR with X's message, no body left over.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainLast_errorWhileMainRunnable() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Store st : List.of(Store.OFF, Store.FINE)) {
                int stale = STALE.get();
                int dead = WATCH.count();
                MAIN_SAW.set("nothing");
                StateRun r = runState("main runnable at the error " + st, () -> {
                    MpProcess.Pending pa = MpProcess.create("a");
                    MpProcess.Pending px = MpProcess.create("x");
                    MpProcess.Pending pb = MpProcess.create("b");
                    Tid ta = pa.tid();
                    MpProcess.Handle ha = pa.start(probe("a", () -> Channel.recv(CommunicationModel.P2P)));
                    MpProcess.Handle hx = px.start(probe("x", () -> {
                        throw new AssertionError("x fails");
                    }));
                    MpProcess.Handle hb = pb.start(probe("b", () -> {
                        Channel.send(CommunicationModel.ASYN, ta, new Msg(1));
                        Channel.send(CommunicationModel.ASYN, ta, new Msg(2));
                    }));
                    try {
                        hx.await();
                    } catch (Throwable t) {
                        MAIN_SAW.set(t.getClass().getSimpleName());
                        throw t;
                    }
                    ha.await();
                    hb.await();
                }, options(Granularity.EVENT, st));
                checkMainLast("main runnable at the error EVENT/" + st, r, Search.Status.ERROR, "x fails", stale, dead,
                        f);
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    /**
     * Big steps. Main creates A (a receive nothing answers), B (a choice) and X (fails), starts them and
     * then receives (nothing answers). Derived: main runs to its receive and is parked; A parks at its
     * receive, B at its choice; X fails. Ending must block B and A before main is handed the error: main's
     * receive ends with the delivered error (HaltExecutionException), no body left over.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainLast_errorWhileMainParked() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Options o : List.of(options(Granularity.BIG_STEP, Store.OFF), options(Granularity.BIG_STEP,
                    Store.VALUE), options(Granularity.EVENT, Store.FINE))) {
                int stale = STALE.get();
                int dead = WATCH.count();
                MAIN_SAW.set("nothing");
                StateRun r = runState("main parked at the error", () -> {
                    MpProcess.Handle ha = MpProcess.spawn("a", probe("a", () -> Channel.recv(CommunicationModel.P2P)));
                    MpProcess.Handle hb = MpProcess.spawn("b", probe("b", () -> Nondet.chooseIndex(2)));
                    MpProcess.Handle hx = MpProcess.spawn("x", probe("x", () -> {
                        throw new AssertionError("x fails");
                    }));
                    try {
                        Channel.recv(CommunicationModel.P2P);
                    } catch (Throwable t) {
                        MAIN_SAW.set(t.getClass().getSimpleName());
                        throw t;
                    }
                    ha.await();
                    hb.await();
                    hx.await();
                }, o);
                String label = "main parked at the error " + o.granularity() + "/" + o.store();
                checkMainLast(label, r, Search.Status.ERROR, "x fails", stale, dead, f);
                if (o.granularity() == Granularity.BIG_STEP && !"HaltExecutionException".equals(MAIN_SAW.get())) {
                    f.add(label + ": main's receive ended with " + MAIN_SAW.get() + ", expected the delivered error");
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    /**
     * Every step a decision, with the value store and with the fine store. Main starts P and Q (two sends
     * each to R, all of value 0), makes a choice, and awaits P, Q and R. Derived: in the paths that run
     * P or Q while main waits at its choice, the interleavings of P's and Q's sends meet at visited
     * configurations, so cuts happen with main parked at its choice and P and Q runnable. Every run:
     * COMPLETE with complete terminals only, cuts, no body left over.
     */
    @Test
    @Timeout(value = 240, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainLast_cutWithMainAtChoice() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Store st : List.of(Store.VALUE, Store.FINE)) {
                int stale = STALE.get();
                int dead = WATCH.count();
                StateRun r = runState("cut, main at a choice " + st, () -> {
                    MpProcess.Pending pr = MpProcess.create("r");
                    Tid tr = pr.tid();
                    MpProcess.Handle hr = pr.start(probe("r", () -> {}));
                    MpProcess.Handle hp = MpProcess.spawn("p", probe("p", () -> sendLoop(tr, 2)));
                    MpProcess.Handle hq = MpProcess.spawn("q", probe("q", () -> sendLoop(tr, 2)));
                    Nondet.chooseIndex(2);
                    hp.await();
                    hq.await();
                    hr.await();
                }, options(Granularity.EVENT, st));
                String label = "cut, main at a choice EVENT/" + st;
                checkMainLast(label, r, Search.Status.COMPLETE, null, stale, dead, f);
                if (!StateTestSupport.statuses(r).equals(Set.of("complete")) || r.s().search().cuts() == 0) {
                    f.add(label + ": expected complete terminals and cuts; " + r.describe());
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    /**
     * Every step a decision, the value store. A daemon D waits at a receive; P sends it one message and
     * then sends twice to R; main makes a choice and awaits P and R. Cuts happen while D is parked at its
     * receive (before P's first send, or after D has read and is at its second receive), main at its
     * choice or inside an await. Every run: COMPLETE (the daemon left at a receive is complete), cuts, no
     * body left over.
     */
    @Test
    @Timeout(value = 240, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainLast_cutWithDaemonAtReceive() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Store st : List.of(Store.VALUE, Store.FINE)) {
                int stale = STALE.get();
                int dead = WATCH.count();
                StateRun r = runState("cut, daemon at a receive " + st, () -> {
                    MpProcess.Pending pd = MpProcess.createDaemon();
                    Tid td = pd.tid();
                    pd.start(probe("d", () -> {
                        Channel.recv(CommunicationModel.P2P);
                        Channel.recv(CommunicationModel.P2P);
                    }));
                    MpProcess.Pending pr = MpProcess.create("r");
                    Tid tr = pr.tid();
                    MpProcess.Handle hr = pr.start(probe("r", () -> {}));
                    MpProcess.Handle hp = MpProcess.spawn("p", probe("p", () -> {
                        Channel.send(CommunicationModel.P2P, td, new Msg(0));
                        sendLoop(tr, 2);
                    }));
                    Nondet.chooseIndex(2);
                    hp.await();
                    hr.await();
                }, options(Granularity.EVENT, st));
                String label = "cut, daemon at a receive EVENT/" + st;
                checkMainLast(label, r, Search.Status.COMPLETE, null, stale, dead, f);
                if (!StateTestSupport.statuses(r).equals(Set.of("complete")) || r.s().search().cuts() == 0) {
                    f.add(label + ": expected complete terminals and cuts; " + r.describe());
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }
}
