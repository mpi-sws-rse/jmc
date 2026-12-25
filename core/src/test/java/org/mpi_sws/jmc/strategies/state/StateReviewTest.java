package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.MAX_MILLIS;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.STALE;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.errorConsistentAndReplays;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runRandom;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.settledStale;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.staleSince;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.statuses;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Identity;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.RandomRun;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Programs in which code follows an await whose target never finishes, and errors that come up while an
 * iteration is being ended. While an iteration is ended the strategy executes real steps of the program
 * (the processes first, main last), so: no task returns from an await whose target did not finish (code
 * after such an await is never executed); and an error met there is an error of the program, reported
 * with the decisions of the iteration as its path, which replays to it.
 */
class StateReviewTest {

    /** The four modes used by the tests that run a program in every mode. */
    static final List<Options> MODES = List.of(
            options(Granularity.BIG_STEP, Store.OFF),
            options(Granularity.BIG_STEP, Store.VALUE),
            options(Granularity.EVENT, Store.FINE),
            options(Granularity.EVENT, Store.VALUE));

    /** Text of every assertion that must never be executed. */
    static final String UNREACHABLE = "unreachable";

    /** A program: its name, a supplier of fresh copies of main's body. */
    record Prog(String name, Supplier<Runnable> body) {}

    /**
     * Big steps with the given store and budget of eager steps.
     *
     * @param s the store
     * @param budget the greatest number of eager steps
     * @return the options
     */
    static Options eager(Store s, int budget) {
        return new Options(Granularity.BIG_STEP, s, false, 100_000, Long.MAX_VALUE, budget, MAX_MILLIS);
    }

    /**
     * Every step a decision, with the given store and depth budget.
     *
     * @param s the store
     * @param d the greatest number of decisions on a path
     * @return the options
     */
    static Options depth(Store s, int d) {
        return new Options(Granularity.EVENT, s, false, d, Long.MAX_VALUE, 1_000_000, MAX_MILLIS);
    }

    /**
     * Every step a decision, with the given store and state budget.
     *
     * @param s the store
     * @param n the greatest number of states
     * @return the options
     */
    static Options states(Store s, long n) {
        return new Options(Granularity.EVENT, s, false, 100_000, n, 1_000_000, MAX_MILLIS);
    }

    /**
     * Prints the failures collected and fails the test if there are any.
     *
     * @param f the failures
     */
    static void report(List<String> f) {
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * Runs {@code p} once under {@code o} and checks it: no unreachable assertion (printed with the prefix
     * BLOCKER); the status is one of {@code allowed} ("bounded", "error", "complete:" followed by the
     * terminal classes); an error mentions {@code errorText} and is consistent and replays; no body left
     * over and no scheduler-death line.
     */
    static StateRun check(String label, Prog p, Options o, Set<String> allowed, String errorText, List<String> f)
            throws Exception {
        int stale = STALE.get();
        int dead = WATCH.count();
        StateRun r = runState(label, p.body().get(), o);
        String msg = String.valueOf(r.s().errorMessage()) + " "
                + (r.thrown() == null ? "" : String.valueOf(r.thrown().getMessage()));
        boolean late = r.status() == Search.Status.ERROR && r.s().search().status() != Search.Status.ERROR;
        System.out.println("REVIEW " + label + ": " + r.describe() + (late ? " (met while ending)" : ""));
        if (msg.contains(UNREACHABLE)) {
            System.out.println("BLOCKER " + label + ": an assertion after an await whose target did not finish"
                    + " was executed: " + r.describe());
            f.add("BLOCKER " + label + ": unreachable code executed; " + r.describe());
        }
        String kind = switch (r.status()) {
            case BOUNDED -> "bounded";
            case ERROR -> "error";
            case COMPLETE -> "complete:" + statuses(r);
            default -> r.status().toString();
        };
        if (!allowed.contains(kind)) {
            f.add(label + ": " + kind + ", expected one of " + allowed + "; " + r.describe());
        }
        if (r.status() == Search.Status.ERROR && errorText != null && !msg.contains(errorText)) {
            f.add(label + ": the error does not mention '" + errorText + "'; " + r.describe());
        }
        f.addAll(errorConsistentAndReplays(r, p.body().get(), false, o));
        if (STALE.get() != stale) {
            f.add(label + ": " + (STALE.get() - stale) + " process bodies ended as left over (by name so far: "
                    + StateTestSupport.STALE_BY + ")");
        }
        if (!WATCH.since(dead).isEmpty()) {
            f.add(label + ": the scheduler logged " + WATCH.since(dead));
        }
        return r;
    }

    /** {@code mp-random}'s sampled statuses must be among {@code expected}. */
    static void random(Prog p, Set<String> expected, List<String> f) throws Exception {
        RandomRun rr = runRandom(p.name() + " mp-random", p.body().get(), 200, 11L);
        if (!expected.containsAll(rr.statuses())) {
            f.add(p.name() + ": mp-random found " + rr.statuses() + ", expected within " + expected + "; "
                    + rr.describe());
        }
    }

    /** Allows only a complete search whose terminal states are all blocked. */
    static final Set<String> BLOCKED = Set.of("complete:[blocked]");
    /** Allows what {@link #BLOCKED} allows, and a search ended by a budget. */
    static final Set<String> BLOCKED_OR_BOUNDED = Set.of("complete:[blocked]", "bounded");

    // ------------------------------------------------------------------ programs with code after an await

    /**
     * A receives (nothing answers); B awaits A; main awaits B and then throws. In every execution A
     * blocks, so B and main block: the throw is unreachable. With {@code cd}, a process created first
     * sends itself a cd message, which restarts the search with clocks while the others run.
     */
    static Prog awaitOfAwaiter(boolean assertion, boolean cd) {
        return new Prog("await of an awaiter" + (assertion ? "" : ", runtime exception") + (cd ? ", cd restart" : ""),
                () -> () -> {
                    if (cd) {
                        MpProcess.spawn("c", probe("c", () -> Channel.send(CommunicationModel.CD, MpProcess.self(),
                                new Msg(9))));
                    }
                    MpProcess.Handle a = MpProcess.spawn("a", probe("a", () -> Channel.recv(CommunicationModel.P2P)));
                    MpProcess.Handle b = MpProcess.spawn("b", probe("b", a::await));
                    b.await();
                    if (assertion) {
                        throw new AssertionError(UNREACHABLE + ": main after an await of a process that blocks");
                    }
                    throw new IllegalStateException(UNREACHABLE + ": main after an await of a process that blocks");
                });
    }

    /**
     * Q sends itself a cd message (or does nothing); P awaits Q and receives (nothing answers); main
     * awaits P and throws. P always blocks at its receive, so main blocks: the throw is unreachable.
     */
    static Prog awaitThenReceive(boolean cd) {
        return new Prog("await then receive" + (cd ? ", cd" : ", empty q"), () -> () -> {
            MpProcess.Handle q = MpProcess.spawn("q", probe("q", cd
                    ? () -> Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1))
                    : () -> {}));
            MpProcess.Handle p = MpProcess.spawn("p", probe("p", () -> {
                q.await();
                Channel.recv(CommunicationModel.P2P);
            }));
            p.await();
            throw new AssertionError(UNREACHABLE + ": main after an await of a process that blocks");
        });
    }

    /** Derived for both: no error in any mode, a blocked terminal only; the bounded runs bounded. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitOfBlocked_codeAfterIsUnreachable() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Prog p : List.of(awaitOfAwaiter(true, false), awaitOfAwaiter(false, false), awaitOfAwaiter(true, true),
                    awaitThenReceive(true), awaitThenReceive(false))) {
                for (Options o : MODES) {
                    check(p.name() + " " + o.granularity() + "/" + o.store(), p, o, BLOCKED, null, f);
                }
                for (Store s : List.of(Store.OFF, Store.VALUE)) {
                    for (int e = 1; e <= 12; e++) {
                        check(p.name() + " eager " + e + " " + s, p, eager(s, e), BLOCKED_OR_BOUNDED, null, f);
                    }
                }
                for (int d = 1; d <= 20; d++) {
                    check(p.name() + " EVENT depth " + d, p, depth(Store.FINE, d), BLOCKED_OR_BOUNDED, null, f);
                }
                random(p, Set.of("blocked"), f);
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    /** Q fails after its cd send (the cd restart ends the iteration first); main awaits Q. */
    static Prog failsAfterCdSend() {
        return new Prog("process fails after its cd send", () -> () -> {
            MpProcess.Handle q = MpProcess.spawn("q", probe("q", () -> {
                Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1));
                throw new AssertionError("q fails after its cd send");
            }));
            q.await();
        });
    }

    /** Main sends a cd message (which restarts the search) and then fails. */
    static Prog mainFailsAfterCdSend() {
        return new Prog("main fails after its cd send", () -> () -> {
            MpProcess.Handle r = MpProcess.spawn("r", probe("r", () -> {}));
            Channel.send(CommunicationModel.CD, r.tid(), new Msg(1));
            r.await();
            throw new AssertionError("main fails after its cd send");
        });
    }

    /**
     * Derived: every execution fails, so every mode reports ERROR with the failure's message; the error
     * comes up while the iteration that met the first cd event is being ended; its path replays to it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void errorAfterCdRestart_isReported() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Prog p : List.of(failsAfterCdSend(), mainFailsAfterCdSend())) {
                String text = p == null ? null : p.name().startsWith("main") ? "main fails after its cd send"
                        : "q fails after its cd send";
                for (Options o : MODES) {
                    check(p.name() + " " + o.granularity() + "/" + o.store(), p, o, Set.of("error"), text, f);
                }
                random(p, Set.of("error"), f);
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    /**
     * A process at a receive nothing answers; main chooses and then fails (or returns without awaiting
     * the process: the lifecycle error). Derived: ERROR with main's failure (or "awaited") in every mode.
     * Main itself ends the iteration, so the checker does not ask the scheduler again and the process is
     * ended by the runtime's reset: under big steps its body is at its receive and ends as left over
     * (1 body); under every step a decision main runs first and the process has not entered its body
     * (0 bodies). A following run in the same JVM gives the numbers it gave before.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainFails_processLeftToReset() throws Exception {
        List<String> f = new ArrayList<>();
        Options plain = options(Granularity.BIG_STEP, Store.OFF);
        String reference = runState("S+S+R once, before", StateReplayTest.ssrOnce(), plain).numbers();
        MpThread.setStaleWaitMillis(200);
        try {
            for (boolean assertion : List.of(true, false)) {
                Prog p = new Prog(assertion ? "main fails beside a parked process"
                        : "main returns without awaiting a parked process", () -> () -> {
                            MpProcess.spawn("x", probe("x", () -> Channel.recv(CommunicationModel.P2P)));
                            Nondet.chooseBoolean();
                            if (assertion) {
                                throw new AssertionError("main failure");
                            }
                        });
                for (Options o : MODES) {
                    // An earlier run (a replay, mp-random) may have left a body that is still ending.
                    int stale = settledStale();
                    StateRun r = runState(p.name() + " " + o.granularity() + "/" + o.store(), p.body().get(), o);
                    int derived = o.granularity() == Granularity.BIG_STEP ? 1 : 0;
                    int left = staleSince(stale, derived);
                    String text = assertion ? "main failure" : "awaited";
                    System.out.println("REVIEW " + r.label() + ": " + r.describe() + " leftOver=" + left + " derived="
                            + derived);
                    if (r.status() != Search.Status.ERROR || !String.valueOf(r.s().errorMessage()).contains(text)) {
                        f.add(r.label() + ": expected ERROR with '" + text + "'; " + r.describe());
                    }
                    f.addAll(errorConsistentAndReplays(r, p.body().get(), false, o));
                    if (left != derived) {
                        f.add(r.label() + ": " + left + " bodies left to the reset, derived " + derived);
                    }
                    StateRun after = runState("S+S+R once, after " + r.label(), StateReplayTest.ssrOnce(), plain);
                    if (!after.numbers().equals(reference)) {
                        f.add(r.label() + ": the next run differs: " + after.numbers() + " vs " + reference);
                    }
                }
                random(p, Set.of("error"), f);
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    // ------------------------------------------------------------------ errors met only while ending

    /**
     * Main chooses, spawns F (empty) and W (awaits F, then fails), and receives (nothing answers). Every
     * execution fails in W. With a small eager budget the iteration is ended before W fails, and W's
     * failure comes up while it is ended, unless the bound falls before main has created W (main is then
     * stopped at the creation: BOUNDED). Derived: ERROR with W's message and path {@code [choose(1, 0)]}
     * that replays to it, or BOUNDED for the smallest budgets; for some budgets the error is met while
     * ending.
     */
    static Prog processFailsAfterAwait() {
        return new Prog("process fails after a completed await", () -> () -> {
            Nondet.chooseBoolean();
            MpProcess.Handle hf = MpProcess.spawn("f", probe("f", () -> {}));
            MpProcess.spawn("w", probe("w", () -> {
                hf.await();
                throw new AssertionError("w fails after its await");
            }));
            Channel.recv(CommunicationModel.P2P);
        });
    }

    /** Main chooses, spawns F (empty), awaits it and fails. */
    static Prog mainFailsAfterAwait() {
        return new Prog("main fails after a completed await", () -> () -> {
            Nondet.chooseBoolean();
            MpProcess.Handle hf = MpProcess.spawn("f", probe("f", () -> {}));
            hf.await();
            throw new AssertionError("main fails after its await");
        });
    }

    /**
     * Both programs under eager budgets 1 to 12 and both stores: an error keeps its message and the path
     * {@code [choose(1, 0)]}, which replays to it, also when it comes up while the iteration is being ended;
     * that must happen for some budget.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void errorMetWhileEnding_isReportedAndReplays() throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Prog p : List.of(processFailsAfterAwait(), mainFailsAfterAwait())) {
                String text = p.name().startsWith("main") ? "main fails after its await" : "w fails after its await";
                int late = 0;
                for (Store s : List.of(Store.OFF, Store.VALUE)) {
                    for (int e = 1; e <= 12; e++) {
                        StateRun r = check(p.name() + " eager " + e + " " + s, p, eager(s, e),
                                Set.of("error", "bounded"), text, f);
                        if (r.status() == Search.Status.ERROR && r.s().search().status() == Search.Status.BOUNDED) {
                            late++;
                        }
                        if (r.status() == Search.Status.ERROR
                                && !List.of(Decision.choose(1, 0)).equals(r.s().counterexample())) {
                            f.add(r.label() + ": path " + r.s().counterexample() + ", derived [choose(1, 0)]");
                        }
                    }
                }
                System.out.println("REVIEW " + p.name() + ": " + late + " of 24 runs met the error while ending");
                if (late == 0) {
                    f.add(p.name() + ": no budget ended the iteration before the failure");
                }
                random(p, Set.of("error"), f);
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    // ------------------------------------------------------------------ no return from an unfinished await

    /** What the awaiter W awaits. */
    enum Target {
        /** W itself. */
        SELF,
        /** T, which awaits W after it has received main's signal. */
        CYCLE,
        /** T, at a receive nothing answers. */
        RECEIVER,
        /** T, which main awaits before it sends W the signal to go on. */
        FINISHED
    }

    /**
     * W receives main's signal, sends twice to R (under cd when {@code cd}), awaits its target and then,
     * unless the target is FINISHED, executes an assertion that is unreachable (the target never
     * finishes). P (when {@code byProcess}) awaits W and asserts the same; main awaits P or W and asserts
     * the same, then awaits the rest. For FINISHED, W instead sends R one more message after the await
     * (reachable).
     */
    static Prog awaiter(Target target, boolean byProcess, boolean cd) {
        String name = "awaiter of " + target + (byProcess ? ", awaited by a process" : ", awaited by main")
                + (cd ? ", cd" : "");
        boolean dead = target != Target.FINISHED;
        return new Prog(name, () -> () -> {
            MpProcess.Pending pr = MpProcess.create("r");
            MpProcess.Pending pt = MpProcess.create("t");
            MpProcess.Pending pw = MpProcess.create("w");
            MpProcess.Pending pp = byProcess ? MpProcess.create("p") : null;
            Tid tr = pr.tid();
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
                Channel.send(m, tr, new Msg(1));
                Channel.send(m, tr, new Msg(2));
                (target == Target.SELF ? hw.get() : ht.get()).await();
                if (dead) {
                    throw new AssertionError(UNREACHABLE + ": w returned from an await of " + target);
                }
                Channel.send(CommunicationModel.ASYN, tr, new Msg(3));
            })));
            MpProcess.Handle hp = byProcess ? pp.start(probe("p", () -> {
                hw.get().await();
                if (dead) {
                    throw new AssertionError(UNREACHABLE + ": p returned from an await of w");
                }
            })) : null;
            if (target == Target.FINISHED) {
                ht.get().await();
            }
            if (target == Target.CYCLE) {
                Channel.send(CommunicationModel.P2P, ht.get().tid(), new Msg(0));
            }
            Channel.send(CommunicationModel.P2P, pw.tid(), new Msg(0));
            if (hp != null) {
                hp.await();
            } else {
                hw.get().await();
            }
            if (dead) {
                throw new AssertionError(UNREACHABLE + ": main returned from an await");
            }
            hw.get().await();
            ht.get().await();
            hr.await();
        });
    }

    /** The outcomes allowed for an awaiter program in a run that may be bounded. */
    static Set<String> allowed(Target t, boolean bounded) {
        Set<String> s = new java.util.HashSet<>();
        switch (t) {
            case SELF, CYCLE -> s.add("error");
            case RECEIVER -> s.add("complete:[blocked]");
            default -> s.add("complete:[complete]");
        }
        if (bounded) {
            s.add("bounded");
        }
        return s;
    }

    /**
     * Every awaiter program: each target, awaited by main and by a process.
     *
     * @param cd whether W sends under cd
     * @return the programs
     */
    static List<Prog> awaiters(boolean cd) {
        List<Prog> out = new ArrayList<>();
        for (Target t : Target.values()) {
            for (boolean byProcess : List.of(false, true)) {
                out.add(awaiter(t, byProcess, cd));
            }
        }
        return out;
    }

    /**
     * The target of a program made by {@link #awaiter}, read from its name.
     *
     * @param p the program
     * @return the target
     * @throws IllegalArgumentException if the name is not one that {@link #awaiter} gives
     */
    static Target targetOf(Prog p) {
        for (Target t : Target.values()) {
            if (p.name().startsWith("awaiter of " + t + ",")) {
                return t;
            }
        }
        throw new IllegalArgumentException(p.name());
    }

    /** A check to run on every awaiter program. */
    interface Sweep {
        /**
         * Checks one program.
         *
         * @param p the program
         * @param t its target
         * @param f the list to add failures to
         * @throws Exception if a run cannot be carried out
         */
        void run(Prog p, Target t, List<String> f) throws Exception;
    }

    /**
     * Runs a check on every awaiter program and reports the failures. The wait for left-over process threads
     * is short meanwhile, so that a body that does not end shows up quickly.
     *
     * @param cd whether W sends under cd
     * @param s the check
     * @throws Exception if a run cannot be carried out
     */
    static void sweep(boolean cd, Sweep s) throws Exception {
        List<String> f = new ArrayList<>();
        MpThread.setStaleWaitMillis(200);
        try {
            for (Prog p : awaiters(cd)) {
                s.run(p, targetOf(p), f);
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    /** Every step a decision: depth budgets 1 to 30. */
    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noReturnFromAwait_depthBound() throws Exception {
        sweep(false, (p, t, f) -> {
            for (int d = 1; d <= 30; d++) {
                check(p.name() + " EVENT depth " + d, p, depth(Store.FINE, d), allowed(t, true), "await cycle", f);
            }
        });
    }

    /** Every step a decision: state budgets 1 to 30. */
    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noReturnFromAwait_stateBound() throws Exception {
        sweep(false, (p, t, f) -> {
            for (long n = 1; n <= 30; n++) {
                check(p.name() + " EVENT states " + n, p, states(Store.FINE, n), allowed(t, true), "await cycle", f);
            }
        });
    }

    /** Big steps: eager budgets 1 to 16, both stores. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noReturnFromAwait_eagerBound() throws Exception {
        sweep(false, (p, t, f) -> {
            for (Store s : List.of(Store.OFF, Store.VALUE)) {
                for (int e = 1; e <= 16; e++) {
                    check(p.name() + " eager " + e + " " + s, p, eager(s, e), allowed(t, true), "await cycle", f);
                }
            }
        });
    }

    /** The four modes without a bound (cuts under the stores), and the cd forms. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noReturnFromAwait_cutsAndCdRestart() throws Exception {
        for (boolean cd : List.of(false, true)) {
            sweep(cd, (p, t, f) -> {
                for (Options o : MODES) {
                    check(p.name() + " " + o.granularity() + "/" + o.store(), p, o, allowed(t, false), "await cycle",
                            f);
                }
            });
        }
    }

    /** A process beside the program chooses and fails on its second option: errors end iterations. */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noReturnFromAwait_errorElsewhere() throws Exception {
        sweep(false, (inner, t, f) -> {
            Prog p = new Prog(inner.name() + " with a failing process", () -> {
                Runnable body = inner.body().get();
                return () -> {
                    MpProcess.Handle he = MpProcess.spawn("e", probe("e", () -> {
                        if (Nondet.chooseIndex(2) == 1) {
                            throw new AssertionError("failed elsewhere");
                        }
                    }));
                    body.run();
                    he.await();
                };
            });
            for (Options o : List.of(options(Granularity.BIG_STEP, Store.OFF), options(Granularity.EVENT, Store.FINE),
                    options(Granularity.EVENT, Store.VALUE))) {
                check(p.name() + " " + o.granularity() + "/" + o.store(), p, o, Set.of("error"), null, f);
            }
        });
    }

    /**
     * The end of a replayed path: every proper prefix, the empty one included, of a path of the program (its
     * counterexample, or its first terminal path), under every step a decision. The iteration is ended where
     * the prefix ends.
     */
    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noReturnFromAwait_replayedPathEnds() throws Exception {
        sweep(false, (p, t, f) -> {
            Options o = options(Granularity.EVENT, Store.FINE);
            StateReplayTest.Prog rp = new StateReplayTest.Prog(p.name(), p.body(), false, "");
            StateRun s = runState(p.name() + " search", p.body().get(), o);
            List<Decision> path = s.status() == Search.Status.ERROR ? s.s().counterexample()
                    : StateReplayTest.firstTerminalPath(rp, o, f);
            if (path == null) {
                f.add(p.name() + ": no path");
                return;
            }
            for (int k = 0; k < path.size(); k++) {
                int stale = STALE.get();
                StateRun r = StateReplayTest.replay(p.name() + " prefix " + k, rp, o, path.subList(0, k));
                String m = String.valueOf(r.s().errorMessage());
                System.out.println("REVIEW " + r.label() + " of " + path.size() + ": " + r.status() + " '"
                        + StateTestSupport.firstLine(m) + "'");
                if (m.contains(UNREACHABLE)) {
                    System.out.println("BLOCKER " + r.label() + ": unreachable code executed");
                    f.add("BLOCKER " + r.label() + ": unreachable code executed; " + r.describe());
                }
                boolean ok = r.status() == Search.Status.ERROR && (m.equals(StateReplayTest.endedMessage(k))
                        || (t == Target.SELF || t == Target.CYCLE) && m.contains("await cycle"));
                if (!ok) {
                    f.add(r.label() + ": expected the path-ended error or the cycle error; " + r.describe());
                }
                if (STALE.get() != stale) {
                    f.add(r.label() + ": " + (STALE.get() - stale) + " bodies left over");
                }
            }
        });
    }

    // ------------------------------------------------------------------ options

    /**
     * A store merges states by the identity its keys are built with: a value store with fine keys (or the
     * reverse) is refused; without a store either identity is accepted.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void options_storeAndIdentityAgree() {
        List<String> f = new ArrayList<>();
        for (Object[] c : new Object[][] {{Store.VALUE, Identity.FINE, false}, {Store.FINE, Identity.VALUE, false},
                {Store.VALUE, Identity.VALUE, true}, {Store.FINE, Identity.FINE, true}, {Store.OFF, Identity.FINE,
                        true},
                {Store.OFF, Identity.VALUE, true}}) {
            boolean accepted;
            try {
                new Options(Granularity.BIG_STEP, (Store) c[0], (Identity) c[1], false, 10, 10, 10, 0);
                accepted = true;
            } catch (IllegalArgumentException e) {
                accepted = false;
            }
            System.out.println("OPTIONS store " + c[0] + " identity " + c[1] + ": "
                    + (accepted ? "accepted" : "refused"));
            if (accepted != (Boolean) c[2]) {
                f.add("store " + c[0] + " with " + c[1] + " keys: " + (accepted ? "accepted" : "refused")
                        + ", expected "
                        + ((Boolean) c[2] ? "accepted" : "refused"));
            }
        }
        Options v = options(Granularity.BIG_STEP, Store.VALUE);
        if (v.identity() != Identity.VALUE || v.withoutStore(Identity.VALUE).store() != Store.OFF) {
            f.add("the 7-argument constructor or withoutStore gives " + v + " / " + v.withoutStore(Identity.VALUE));
        }
        report(f);
    }

    // ------------------------------------------------------------------ messages of failures that are not assertions

    /**
     * A throwable other than an assertion, made fresh for each run.
     *
     * @param name its name in the output
     * @param make makes the throwable
     * @param mainMessage the strategy's message when main throws it
     * @param processText its text in the strategy's message when a process throws it
     * @param thrownByMain the type {@code check()} throws when main throws it
     */
    record Failure(String name, Supplier<Throwable> make, String mainMessage, String processText,
            Class<?> thrownByMain) {}

    /**
     * The failures and the messages derived for them from the checker's handling:
     * <ul>
     *   <li>an {@code IllegalStateException} with a message: the checker's outer handler writes
     *       {@code Model checking failed with unexpected exception: <message>} after the iteration's reset,
     *       the strategy reports it without the prefix, and {@code check()} throws a
     *       {@code JmcCheckerException};</li>
     *   <li>the same without a message: {@code unexpected exception: null}, the checker's own text;</li>
     *   <li>an {@code Error} that is not an assertion: the checker rethrows it past its handlers (they take
     *       {@code Exception}), so it writes no text; the message stays {@code the program's main
     *       failed}, and {@code check()} throws the {@code Error} itself.</li>
     * </ul>
     * Thrown by a process that main awaits, every failure is the strategy's own error
     * {@code process 2 failed: <the throwable's toString()>}, handed to main, and {@code check()} throws a
     * {@code JmcCheckerException} with that text.
     */
    static List<Failure> failures() {
        return List.of(
                new Failure("IllegalStateException", () -> new IllegalStateException("main failure"),
                        "unexpected exception: main failure", "java.lang.IllegalStateException: main failure",
                        org.mpi_sws.jmc.checker.exceptions.JmcCheckerException.class),
                new Failure("IllegalStateException without a message", IllegalStateException::new,
                        "unexpected exception: null", "java.lang.IllegalStateException",
                        org.mpi_sws.jmc.checker.exceptions.JmcCheckerException.class),
                new Failure("Error", () -> new Error("main error"), StateTestSupport.PLACEHOLDER,
                        "java.lang.Error: main error", Error.class));
    }

    /**
     * Throws the given throwable as it is, checked or not, from code that declares no exception: wrapping it
     * would change the type and the message under test. It never returns; the return type lets a caller write
     * {@code throw sneaky(t)}, so that the compiler sees the end of the path.
     *
     * @param t the throwable
     * @return nothing
     */
    static RuntimeException sneaky(Throwable t) {
        StateReviewTest.<RuntimeException>throwIt(t);
        return null;
    }

    /**
     * Throws the given throwable under the type the caller names. The cast is unchecked and erased, so it
     * does nothing at run time; it only keeps the compiler from asking for a declaration of the real type.
     *
     * @param t the throwable
     * @param <T> the type to declare
     * @throws T always; in truth {@code t}, whatever its type
     */
    @SuppressWarnings("unchecked")
    static <T extends Throwable> void throwIt(Throwable t) throws T {
        throw (T) t;
    }

    /**
     * Checks what {@code check()} threw.
     *
     * @param label the name of the run
     * @param r the run
     * @param expected the type it must have thrown
     * @param f the list to add a failure to
     */
    static void thrownBy(String label, StateRun r, Class<?> expected, List<String> f) {
        System.out.println("MESSAGE " + label + ": check() threw " + (r.thrown() == null ? "nothing"
                : r.thrown().getClass().getName() + ": " + r.thrown().getMessage()));
        if (r.thrown() == null || !expected.isInstance(r.thrown())) {
            f.add(label + ": check() threw " + r.thrown() + ", expected a " + expected.getSimpleName());
        }
    }

    /**
     * Main throws each failure (the whole body), and a process that main awaits throws it, in every
     * mode: ERROR with the message derived above, the path (main's: none under big steps, its first
     * step under every step a decision), the replay.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void failureMessages_mainAndProcess() throws Exception {
        List<String> f = new ArrayList<>();
        for (Failure x : failures()) {
            Runnable main = () -> {
                throw sneaky(x.make().get());
            };
            Runnable proc = () -> MpProcess.spawn(() -> {
                throw sneaky(x.make().get());
            }).await();
            for (Options o : MODES) {
                String mode = o.granularity() + "/" + o.store();
                StateRun r = runState("main throws " + x.name() + " " + mode, main, o);
                System.out.println("MESSAGE " + r.label() + ": " + r.s().errorMessage());
                // Big steps: no decision before the throw. Every step a decision: main's first step.
                List<Decision> path = o.granularity() == Granularity.BIG_STEP ? List.of() : List.of(Decision.run(1));
                f.addAll(StateTestSupport.expectError(r, main, false, o, x.mainMessage(), path));
                thrownBy(r.label(), r, x.thrownByMain(), f);
                StateRun q = runState("process throws " + x.name() + " " + mode, proc, o);
                System.out.println("MESSAGE " + q.label() + ": " + q.s().errorMessage());
                f.addAll(StateTestSupport.expectError(q, proc, false, o, "process 2 failed: " + x.processText(),
                        null));
                thrownBy(q.label(), q, org.mpi_sws.jmc.checker.exceptions.JmcCheckerException.class, f);
            }
        }
        report(f);
    }

    /**
     * Main fails after an await that completed: main chooses, spawns F (empty), awaits it and throws an
     * {@code IllegalStateException}. Big steps, eager budgets 1 to 12 under both stores. Derived: with
     * budget 2 the bound falls after F has finished and before main has completed its await, so the
     * failure is met while ending; for every budget that reaches the throw: ERROR with
     * {@code unexpected exception: main failure after await}, path {@code [choose(1, 0)]}, the replay.
     * Budgets that end the iteration before main has created F are bounded.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void failureMessage_mainAfterAwait_everyEagerBudget() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable body = () -> {
            Nondet.chooseBoolean();
            MpProcess.Handle h = MpProcess.spawn(() -> {});
            h.await();
            throw new IllegalStateException("main failure after await");
        };
        String message = "unexpected exception: main failure after await";
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            for (int e = 1; e <= 12; e++) {
                Options o = eager(s, e);
                StateRun r = runState("main fails after await eager " + e + " " + s, body, o);
                boolean late = r.status() == Search.Status.ERROR && r.s().search().status() != Search.Status.ERROR;
                System.out.println("MESSAGE " + r.label() + ": " + r.status() + (late ? " (met while ending)" : "")
                        + " '" + r.s().errorMessage() + "' path " + r.s().counterexample());
                if (r.status() == Search.Status.BOUNDED && e != 2) {
                    continue;
                }
                f.addAll(StateTestSupport.expectError(r, body, false, o, message, List.of(Decision.choose(1, 0))));
                if (e == 2 && !late) {
                    f.add(r.label() + ": the failure was not met while ending");
                }
            }
        }
        for (Options o : MODES) {
            StateRun r = runState("main fails after await " + o.granularity() + "/" + o.store(), body, o);
            f.addAll(StateTestSupport.expectError(r, body, false, o, message,
                    o.granularity() == Granularity.BIG_STEP ? List.of(Decision.choose(1, 0)) : null));
        }
        report(f);
    }
}
