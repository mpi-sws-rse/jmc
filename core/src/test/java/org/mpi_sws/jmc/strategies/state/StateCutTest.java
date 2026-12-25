package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.MAX_MILLIS;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.STALE;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;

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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Iterations ended early (at a visited state, at the depth bound, at the state bound): every run ends,
 * reports no error, and no process thread outlives its iteration. The program has, at the time of a
 * cut, an await chain (in both creation orders), a task at a nondeterministic choice, one at a
 * non-blocking receive, one at a deferred mbox send, and a process created and not yet started. A
 * process that loops over sends exceeds the eager-step budget and the run is bounded.
 */
class StateCutTest {

    private static final long LONG = 840;

    /**
     * The cut program. Main creates A and B (A first or second), C, D, E, starts them, makes a choice,
     * then creates and starts F, and awaits B, C, D, E, F. A receives twice under p2p; B awaits A; C
     * chooses one of two and sends 0 to A; D makes a non-blocking mbox receive and sends 0 to A; E sends
     * 1 to D under mbox; F does nothing. Equal values let the value store merge states.
     *
     * @param firstA whether A is created before B
     * @return main's body
     */
    static Runnable cutProgram(boolean firstA) {
        return () -> {
            MpProcess.Pending pa;
            MpProcess.Pending pb;
            if (firstA) {
                pa = MpProcess.create("a");
                pb = MpProcess.create("b");
            } else {
                pb = MpProcess.create("b");
                pa = MpProcess.create("a");
            }
            MpProcess.Pending pc = MpProcess.create("c");
            MpProcess.Pending pd = MpProcess.create("d");
            MpProcess.Pending pe = MpProcess.create("e");
            Tid ta = pa.tid();
            Tid td = pd.tid();
            MpProcess.Handle ha = pa.start(probe(() -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.recv(CommunicationModel.P2P);
            }));
            MpProcess.Handle hb = pb.start(probe(ha::await));
            MpProcess.Handle hc = pc.start(probe(() -> {
                Nondet.chooseIndex(2);
                Channel.send(CommunicationModel.P2P, ta, new Msg(0));
            }));
            MpProcess.Handle hd = pd.start(probe(() -> {
                Channel.tryRecv(CommunicationModel.MBOX);
                Channel.send(CommunicationModel.P2P, ta, new Msg(0));
            }));
            MpProcess.Handle he = pe.start(probe(() -> Channel.send(CommunicationModel.MBOX, td, new Msg(1))));
            MpProcess.Pending pf = MpProcess.create("f");
            Nondet.chooseBoolean();
            MpProcess.Handle hf = pf.start(probe(() -> {}));
            hb.await();
            hc.await();
            hd.await();
            he.await();
            hf.await();
        };
    }

    static Options opts(Store s, int depth, long states) {
        return new Options(Granularity.BIG_STEP, s, false, depth, states, Options.DEFAULT.maxEagerSteps(), MAX_MILLIS);
    }

    /** The failures of one bounded run: it must end without error, and no thread may have outlived its iteration. */
    static List<String> runFailures(String label, StateRun r, int staleBefore) {
        List<String> f = new ArrayList<>();
        if (r.thrown() != null || r.status() == Search.Status.ERROR || r.status() == Search.Status.DRIFT
                || r.status() == Search.Status.RUNNING) {
            f.add(label + ": " + r.describe());
        }
        if (STALE.get() != staleBefore) {
            f.add(label + ": " + (STALE.get() - staleBefore)
                    + " process bodies ended as left over from an earlier execution");
        }
        return f;
    }

    static void sweep(boolean firstA) throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Store s : List.of(Store.VALUE, Store.FINE)) {
                int beforeFull = STALE.get();
                StateRun full = runState("cut full " + s + " firstA=" + firstA, cutProgram(firstA),
                        opts(s, 100_000, Long.MAX_VALUE));
                f.addAll(runFailures("full " + s, full, beforeFull));
                if (full.status() != Search.Status.COMPLETE) {
                    f.add("full " + s + ": expected COMPLETE, " + full.describe());
                }
                long depthMax = full.s().search().states() + 2;
                System.out.println("CUT full " + s + " firstA=" + firstA + " " + full.numbers() + " ms="
                        + full.millis());
                for (int d = 1; d <= Math.min(depthMax, 14); d++) {
                    int before = STALE.get();
                    StateRun r = runState("cut depth " + d + " " + s, cutProgram(firstA), opts(s, d,
                            Long.MAX_VALUE));
                    f.addAll(runFailures("depth " + d + " " + s, r, before));
                    System.out.println("CUT depth " + d + " " + s + " firstA=" + firstA + " " + r.numbers()
                            + " ms=" + r.millis());
                }
                for (long n : List.of(1L, 2L, 3L, 5L, 8L, 13L, 21L, 34L, 55L)) {
                    int before = STALE.get();
                    StateRun r = runState("cut states " + n + " " + s, cutProgram(firstA), opts(s, 100_000, n));
                    f.addAll(runFailures("states " + n + " " + s, r, before));
                    System.out.println("CUT states " + n + " " + s + " firstA=" + firstA + " " + r.numbers()
                            + " ms=" + r.millis());
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        System.out.println("CUT stale total " + STALE.get());
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cut_everyDepth_firstA() throws Exception {
        sweep(true);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cut_everyDepth_secondA() throws Exception {
        sweep(false);
    }

    /** Sends executed by the looping sender, across a run (instrumentation of the test, not program state). */
    static final AtomicLong SENT = new AtomicLong();

    /** S sends {@code n} messages to R under asyn without a decision point; R does nothing. */
    static Runnable sendLoop(int n) {
        return () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tr = pr.tid();
            MpProcess.Handle hr = pr.start(() -> {});
            MpProcess.Handle hs = MpProcess.spawn("s", () -> {
                for (int i = 0; i < n; i++) {
                    SENT.incrementAndGet();
                    Channel.send(CommunicationModel.ASYN, tr, new Msg(i));
                }
            });
            hr.await();
            hs.await();
        };
    }

    /**
     * A sender looping over 20 000 sends with an eager budget of 100 steps: the run is bounded, and the
     * sender is stopped near the budget (an unbounded loop would otherwise never end). With a budget
     * above the loop the run is complete.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void eagerBudget_loopingSender_isBounded() throws Exception {
        List<String> f = new ArrayList<>();
        int n = 20_000;
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            SENT.set(0);
            Options o = new Options(Granularity.BIG_STEP, s, false, 100_000, Long.MAX_VALUE, 100, MAX_MILLIS);
            StateRun r = runState("eager budget 100 " + s, sendLoop(n), o);
            System.out.println("EAGER budget 100 " + s + ": " + r.numbers() + " sent=" + SENT.get() + " ms="
                    + r.millis());
            if (r.status() != Search.Status.BOUNDED || r.thrown() != null) {
                f.add("budget 100 " + s + ": expected BOUNDED; " + r.describe());
            }
            if (SENT.get() > 1_000) {
                f.add("budget 100 " + s + ": the sender ran on after the budget: " + SENT.get() + " sends of " + n);
            }
            SENT.set(0);
            Options big = new Options(Granularity.BIG_STEP, s, false, 100_000, Long.MAX_VALUE, 100_000, MAX_MILLIS);
            StateRun c = runState("eager budget 100000 " + s, sendLoop(n), big);
            System.out.println("EAGER budget 100000 " + s + ": " + c.numbers() + " sent=" + SENT.get() + " ms="
                    + c.millis());
            if (c.status() != Search.Status.COMPLETE || c.thrown() != null) {
                f.add("budget 100000 " + s + ": expected COMPLETE; " + c.describe());
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }
}
