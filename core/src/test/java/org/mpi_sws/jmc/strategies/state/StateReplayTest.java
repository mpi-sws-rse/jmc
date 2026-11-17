package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runWith;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.mp.state.StateKey;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replay of a decision path ({@code new StateStrategy(options, path)}). The counterexample of every error
 * program replays, in every mode, to the error with the same message and the same path. A path with its
 * last decision replaced by one that is not enabled, a path cut short by one decision, and the empty path
 * end in a replay error; a path with one decision appended still ends in the program's error (the error
 * comes before the appended decision is needed). A path of a correct program that ends in a terminal
 * configuration replays to {@code COMPLETE} with exactly that terminal state, one of the states the
 * search reports.
 */
class StateReplayTest {

    private static final long LONG = 600;

    /** The modes of the error programs. */
    static final List<Options> MODES = List.of(
            options(Granularity.BIG_STEP, Store.OFF),
            options(Granularity.BIG_STEP, Store.FINE),
            options(Granularity.BIG_STEP, Store.VALUE),
            options(Granularity.EVENT, Store.FINE),
            options(Granularity.EVENT, Store.VALUE));

    /** A decision no configuration enables: no task 99 exists. */
    static final Decision NOT_ENABLED = Decision.choose(99, 0);

    static final String REPLAY = "mp-state replay:";

    /** An error program: its name, main's body (or the whole program when raw), and the error's text. */
    record Prog(String name, Supplier<Runnable> body, boolean raw, String text) {}

    static StateRun replay(String label, Prog p, Options o, List<Decision> path) throws Exception {
        return runWith(label, new StateStrategy(o, path), p.body().get(), p.raw());
    }

    static StateRun search(String label, Prog p, Options o) throws Exception {
        return runWith(label, new StateStrategy(o), p.body().get(), p.raw());
    }

    static String error(StateRun r) {
        return Objects.toString(r.s().errorMessage(), "");
    }

    /**
     * The replay checks of one error program in one mode.
     *
     * @return the failures
     */
    static List<String> checkError(Prog p, Options o) throws Exception {
        List<String> f = new ArrayList<>();
        String mode = p.name() + " " + o.granularity() + "/" + o.store();
        StateRun s = search(mode + " search", p, o);
        List<Decision> cex = s.s().counterexample();
        String msg = error(s);
        System.out.println("REPLAY " + mode + ": search " + s.status() + " path " + (cex == null ? -1 : cex.size())
                + " " + cex + " error " + StateTestSupport.firstLine(msg));
        if (s.status() != Search.Status.ERROR || !msg.contains(p.text()) || cex == null) {
            f.add(mode + ": the search did not find the error; " + s.describe());
            return f;
        }
        StateRun r = replay(mode + " replay", p, o, cex);
        if (r.status() != Search.Status.ERROR || !msg.equals(error(r))) {
            f.add(mode + ": the replay ended " + r.status() + " with '" + error(r) + "', expected '" + msg + "'");
        }
        if (!cex.equals(r.s().counterexample())) {
            f.add(mode + ": the replay's path " + r.s().counterexample() + " differs from " + cex);
        }
        if (r.s().search().iterations() != 1) {
            f.add(mode + ": the replay took " + r.s().search().iterations() + " iterations, expected 1");
        }
        List<Decision> appended = new ArrayList<>(cex);
        appended.add(NOT_ENABLED);
        StateRun a = replay(mode + " appended", p, o, appended);
        if (a.status() != Search.Status.ERROR || !msg.equals(error(a))) {
            f.add(mode + ": with a decision appended: " + a.status() + " '" + error(a) + "', expected '" + msg + "'");
        }
        int n = cex.size();
        if (n == 0) {
            System.out.println("REPLAY " + mode + ": empty path; no changed, shortened or empty variant");
            return f;
        }
        List<Decision> changed = new ArrayList<>(cex);
        changed.set(n - 1, NOT_ENABLED);
        expectReplayError(f, mode + " changed last", replay(mode + " changed", p, o, changed),
                REPLAY + " decision " + (n - 1) + " of the path, " + NOT_ENABLED + ", is not enabled");
        expectEndedOrError(f, mode + " shortened", replay(mode + " shortened", p, o, cex.subList(0, n - 1)),
                n - 1, msg, cex.subList(0, n - 1));
        expectEndedOrError(f, mode + " empty", replay(mode + " empty", p, o, List.of()), 0, msg, List.of());
        return f;
    }

    /** The message of a replay whose path ended with decisions enabled and no error came up. */
    static String endedMessage(int n) {
        return REPLAY + " the path ended after " + n + " decisions with decisions still enabled and no error";
    }

    /**
     * A path that ends with decisions enabled: the iteration is ended there as at a bound. If that ending
     * runs into the program's error, the replay ends with it (and its path is the decisions taken);
     * otherwise with the replay error of a path that ended early.
     */
    static void expectEndedOrError(List<String> f, String label, StateRun r, int n, String programError,
            List<Decision> taken) {
        String m = error(r);
        boolean ended = m.equals(endedMessage(n));
        boolean program = m.equals(programError);
        System.out.println("REPLAY " + label + ": " + r.status() + " " + (ended ? "path-ended" : program
                ? "program-error" : "OTHER") + " '" + StateTestSupport.firstLine(m) + "'");
        if (r.status() != Search.Status.ERROR || !(ended || program)) {
            f.add(label + ": expected '" + endedMessage(n) + "' or the program's error; " + r.describe());
        }
        if (program && !taken.equals(r.s().counterexample())) {
            f.add(label + ": the error met while ending has the path " + r.s().counterexample() + ", expected "
                    + taken);
        }
    }

    static void expectReplayError(List<String> f, String label, StateRun r, String prefix) {
        String m = error(r);
        System.out.println("REPLAY " + label + ": " + r.status() + " '" + StateTestSupport.firstLine(m) + "'");
        if (r.status() != Search.Status.ERROR || !m.startsWith(prefix)) {
            f.add(label + ": expected ERROR starting '" + prefix + "'; " + r.describe());
        }
    }

    static void runAll(List<Prog> progs) throws Exception {
        List<String> f = new ArrayList<>();
        for (Prog p : progs) {
            for (Options o : MODES) {
                f.addAll(checkError(p, o));
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ the error programs

    /** S+S+R under cd where R asserts that it first reads 1. */
    static Runnable cdAssertFirst() {
        return () -> StateLitmus.threads(new String[] {"r", "s1", "s2"}, (i, t) -> i == 0
                ? () -> {
                    Msg m = (Msg) Channel.recv(CommunicationModel.CD);
                    Channel.recv(CommunicationModel.CD);
                    if (m.v() != 1) {
                        throw new AssertionError("cd: read " + m.v() + " first");
                    }
                }
                : () -> Channel.send(CommunicationModel.CD, t[0], new Msg(i)));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_valueErrors() throws Exception {
        runAll(List.of(
                new Prog("chain asyn", () -> ChainReplicationTest.chain(CommunicationModel.ASYN), false,
                        "chain: read 1"),
                new Prog("S+S+R assert first", StateStoreTest::ssrAssertFirst, false, "read 2 first"),
                new Prog("two tid after choice", () -> StateStoreTest.twoTidAfterChoice(false), false, "role lost"),
                new Prog("two tid in set after choice", () -> StateStoreTest.twoTidAfterChoice(true), false,
                        "role lost"),
                new Prog("two tid mbox order", () -> StateStoreTest.twoTidMboxOrder(false), false, "role lost"),
                new Prog("two tid in set mbox order", () -> StateStoreTest.twoTidMboxOrder(true), false,
                        "role lost"),
                new Prog("set order variant 1", () -> StateStoreTest.setOrder(1), false, "first element 2"),
                new Prog("set order variant 2", () -> StateStoreTest.setOrder(2), false, "first element 1"),
                new Prog("cd assert first", StateReplayTest::cdAssertFirst, false, "cd: read 2 first")));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_lifecycleErrors() throws Exception {
        runAll(List.of(
                new Prog("spawn, no await", () -> () -> MpProcess.spawn(() -> {}), false, "awaited"),
                new Prog("spawn, choice, no await", () -> () -> {
                    MpProcess.spawn(() -> {});
                    Nondet.chooseBoolean();
                }, false, "awaited"),
                new Prog("created never started", () -> () -> {
                    MpProcess.create("x");
                    MpProcess.Handle h = MpProcess.spawn(() -> Channel.recv(CommunicationModel.P2P));
                    h.await();
                }, false, "never started"),
                new Prog("daemon without runMain", () -> () -> MpProcess.spawnDaemon(
                        () -> Channel.recv(CommunicationModel.P2P)), true, "runMain"),
                new Prog("throwing guard", () -> () -> {
                    MpProcess.Handle r = MpProcess.spawn("r", () -> Channel.recv(CommunicationModel.P2P, m -> {
                        throw new IllegalStateException("guard-boom");
                    }));
                    MpProcess.Handle s = MpProcess.spawn("s",
                            () -> Channel.send(CommunicationModel.P2P, r.tid(), new Msg(1)));
                    r.await();
                    s.await();
                }, false, "guard"),
                new Prog("send to made-up tid", () -> () -> {
                    MpProcess.Handle h = MpProcess.spawn(
                            () -> Channel.send(CommunicationModel.P2P, Tid.of(99), new Msg(1)));
                    h.await();
                }, false, "99")));
    }

    /**
     * The await-cycle programs. Replaying the path with its last decision replaced stops the iteration
     * while the task that closes the cycle can still run (under every step a decision); see the
     * class {@code StateEndingTest} for the ending of an iteration before a cycle-closing await.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_awaitCycleErrors() throws Exception {
        runAll(List.of(
                new Prog("await self", () -> () -> {
                    AtomicReference<MpProcess.Handle> self = new AtomicReference<>();
                    MpProcess.Pending p = MpProcess.create("a");
                    MpProcess.Handle h = p.start(() -> {
                        Channel.recv(CommunicationModel.P2P);
                        self.get().await();
                    });
                    self.set(h);
                    Channel.send(CommunicationModel.P2P, h.tid(), new Msg(0));
                    h.await();
                }, false, "await cycle"),
                new Prog("cycle of 2 beside blocked", () -> StateEndingTest.cycle(2, StateEndingTest.Beside.BLOCKED,
                        false, false), false, "await cycle"),
                new Prog("cycle of 3 beside choice", () -> StateEndingTest.cycle(3, StateEndingTest.Beside.CHOICE,
                        true, true), false, "await cycle")));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_failures() throws Exception {
        runAll(List.of(
                new Prog("failing process, awaited", () -> () -> {
                    MpProcess.Handle h = MpProcess.spawn(() -> {
                        throw new AssertionError("boom-awaited");
                    });
                    h.await();
                }, false, "boom-awaited"),
                new Prog("failing process, not awaited", () -> () -> {
                    MpProcess.spawn(() -> {
                        throw new AssertionError("boom-free");
                    });
                    Channel.recv(CommunicationModel.P2P);
                }, false, "boom-free"),
                new Prog("failing process after a choice", () -> () -> {
                    MpProcess.Handle h = MpProcess.spawn(() -> {
                        if (Nondet.chooseIndex(3) == 2) {
                            throw new AssertionError("boom-chosen");
                        }
                    });
                    h.await();
                }, false, "boom-chosen")));
    }

    /**
     * An assertion in main, reached on main's second choice. The error message is the checker's for a
     * failure of main; the replay must give the same message.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_assertionInMain() throws Exception {
        runAll(List.of(new Prog("assertion in main", () -> () -> {
            if (Nondet.chooseIndex(2) == 1) {
                throw new AssertionError("main-boom");
            }
        }, false, "main-boom")));
    }

    // ------------------------------------------------------------------ paths to terminal states

    /** S+S+R with one receive: S1 and S2 send their index to R under p2p; R reads once. */
    static Runnable ssrOnce() {
        return () -> StateLitmus.threads(new String[] {"r", "s1", "s2"}, (i, t) -> i == 0
                ? () -> Channel.recv(CommunicationModel.P2P)
                : () -> Channel.send(CommunicationModel.P2P, t[0], new Msg(i)));
    }

    /** The same under cd, R reading twice (the run restarts with clocks at the first cd event). */
    static Runnable ssrCd() {
        return () -> StateLitmus.threads(new String[] {"r", "s1", "s2"}, (i, t) -> i == 0
                ? () -> {
                    Channel.recv(CommunicationModel.CD);
                    Channel.recv(CommunicationModel.CD);
                }
                : () -> Channel.send(CommunicationModel.CD, t[0], new Msg(i)));
    }

    private static final Pattern DECISION =
            Pattern.compile("Decision\\[task=(\\d+), kind=([A-Z]+), a=(-?\\d+), b=(-?\\d+)\\]");

    /**
     * The search's first path to a terminal configuration, built one decision at a time: the path so far
     * with a decision that is not enabled appended is replayed, and the replay error lists the enabled
     * decisions; the least is taken (the search takes the least first). At a terminal configuration the
     * list is empty or the replay completes.
     *
     * @return the path, or {@code null} after recording a failure
     */
    static List<Decision> firstTerminalPath(Prog p, Options o, List<String> f) throws Exception {
        List<Decision> path = new ArrayList<>();
        for (int step = 0; step < 1_000; step++) {
            List<Decision> probe = new ArrayList<>(path);
            probe.add(NOT_ENABLED);
            StateRun r = replay(p.name() + " probe " + step, p, o, probe);
            String m = error(r);
            if (r.status() == Search.Status.COMPLETE
                    || m.startsWith(REPLAY + " the execution ended after " + path.size() + " of the path's")) {
                return path;
            }
            String head = REPLAY + " decision " + path.size() + " of the path";
            int at = m.lastIndexOf("enabled: ");
            if (r.status() != Search.Status.ERROR || !m.startsWith(head) || at < 0) {
                f.add(p.name() + ": probing at " + path.size() + " ended " + r.describe());
                return null;
            }
            List<Decision> enabled = new ArrayList<>();
            Matcher x = DECISION.matcher(m.substring(at));
            while (x.find()) {
                enabled.add(new Decision(Long.parseLong(x.group(1)), Decision.Kind.valueOf(x.group(2)),
                        Long.parseLong(x.group(3)), Long.parseLong(x.group(4))));
            }
            if (enabled.isEmpty()) {
                return path;
            }
            Collections.sort(enabled);
            path.add(enabled.get(0));
        }
        f.add(p.name() + ": no terminal within 1000 decisions");
        return null;
    }

    /**
     * Replays {@code path} of a correct program: {@code COMPLETE} in one iteration with exactly one
     * terminal state, which is among the search's.
     *
     * @return the terminal state's key, or {@code null}
     */
    static StateKey replayTerminal(Prog p, Options o, List<Decision> path, Set<StateKey> searchKeys, List<String> f)
            throws Exception {
        String label = p.name() + " " + o.granularity() + "/" + o.store() + " path " + path;
        StateRun r = replay(label, p, o, path);
        Set<StateKey> keys = r.s().terminalStates().keySet();
        System.out.println("TERMINAL " + label + ": " + r.describe() + " keys=" + keys.size()
                + " inSearch=" + searchKeys.containsAll(keys));
        if (r.status() != Search.Status.COMPLETE || r.thrown() != null) {
            f.add(label + ": expected COMPLETE; " + r.describe());
        }
        if (r.s().search().iterations() != 1) {
            f.add(label + ": " + r.s().search().iterations() + " iterations, expected 1");
        }
        if (keys.size() != 1) {
            f.add(label + ": " + keys.size() + " terminal states, expected 1");
            return null;
        }
        StateKey k = keys.iterator().next();
        if (!searchKeys.contains(k)) {
            f.add(label + ": the terminal state is not one the search reported");
        }
        return k;
    }

    /**
     * S+S+R with one receive, under big steps: the two one-decision paths replay to the two terminal
     * states of the search, one each. The empty path ends with two decisions enabled. Under every step
     * a decision, and for the cd program, the search's first terminal path replays to one of the
     * search's terminal states.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_terminalPaths() throws Exception {
        List<String> f = new ArrayList<>();
        Prog once = new Prog("S+S+R once", StateReplayTest::ssrOnce, false, "");
        for (Store st : List.of(Store.OFF, Store.FINE, Store.VALUE)) {
            Options o = options(Granularity.BIG_STEP, st);
            StateRun s = search("S+S+R once search " + st, once, o);
            Set<StateKey> searchKeys = new HashSet<>(s.s().terminalStates().keySet());
            if (searchKeys.size() != 2) {
                f.add("S+S+R once " + st + ": the search has " + searchKeys.size() + " terminal states, expected 2");
            }
            StateKey k1 = replayTerminal(once, o, List.of(Decision.deliver(2, 3, 0)), searchKeys, f);
            StateKey k2 = replayTerminal(once, o, List.of(Decision.deliver(2, 4, 0)), searchKeys, f);
            if (k1 != null && k2 != null && !Set.of(k1, k2).equals(searchKeys)) {
                f.add("S+S+R once " + st + ": the two replays' terminal states are not the search's two");
            }
            expectReplayError(f, "S+S+R once " + st + " empty", replay("empty", once, o, List.of()),
                    endedMessage(0));
            expectReplayError(f, "S+S+R once " + st + " wrong", replay("wrong", once, o, List.of(Decision.deliver(2,
                    3, 1))),
                    REPLAY + " decision 0 of the path, " + Decision.deliver(2, 3, 1) + ", is not enabled");
        }
        for (Prog p : List.of(once, new Prog("S+S+R cd", StateReplayTest::ssrCd, false, ""))) {
            for (Options o : List.of(options(Granularity.BIG_STEP, Store.OFF), options(Granularity.BIG_STEP,
                    Store.VALUE),
                    options(Granularity.EVENT, Store.FINE), options(Granularity.EVENT, Store.VALUE))) {
                StateRun s = search(p.name() + " search " + o.granularity() + "/" + o.store(), p, o);
                List<Decision> path = firstTerminalPath(p, o, f);
                System.out.println("TERMINAL " + p.name() + " " + o.granularity() + "/" + o.store() + " first path "
                        + (path == null ? "none" : path.size() + " " + path));
                if (path != null) {
                    replayTerminal(p, o, path, new HashSet<>(s.s().terminalStates().keySet()), f);
                }
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * A path that reaches a terminal configuration with decisions left over: a replay error naming how
     * many of the path's decisions were taken. Once where the terminal configuration is main's finish
     * (S+S+R with one receive), once at a blocked terminal configuration (a process at a receive nothing
     * answers, awaited by main), whose empty path replays to {@code COMPLETE} with one blocked terminal.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_terminalPathWithDecisionLeftOver_isReplayError() throws Exception {
        List<String> f = new ArrayList<>();
        Prog once = new Prog("S+S+R once", StateReplayTest::ssrOnce, false, "");
        for (Options o : List.of(options(Granularity.BIG_STEP, Store.OFF), options(Granularity.BIG_STEP,
                Store.VALUE))) {
            StateRun r = replay("S+S+R once left over " + o.store(), once, o,
                    List.of(Decision.deliver(2, 3, 0), NOT_ENABLED));
            expectReplayError(f, "S+S+R once left over " + o.store(), r,
                    REPLAY + " the execution ended after 1 of the path's 2 decisions");
            // A blocked terminal: A waits at a receive nothing answers, main awaits A; no decision.
            Prog blocked = new Prog("blocked", () -> () -> MpProcess.spawn(
                    () -> Channel.recv(CommunicationModel.P2P)).await(), false, "");
            StateRun b = replay("blocked left over " + o.store(), blocked, o, List.of(NOT_ENABLED));
            expectReplayError(f, "blocked left over " + o.store(), b,
                    REPLAY + " the execution ended after 0 of the path's 1 decisions");
            StateRun e = replay("blocked empty path " + o.store(), blocked, o, List.of());
            System.out.println("REPLAY blocked empty path " + o.store() + ": " + e.describe()
                    + " terminals=" + e.s().terminalStates());
            if (e.status() != Search.Status.COMPLETE || !e.s().terminalStates().containsValue(true)
                    || e.s().terminalStates().size() != 1) {
                f.add("blocked empty path " + o.store() + ": expected COMPLETE with one blocked terminal; "
                        + e.describe());
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * The example of the development page: S+S+R with one receive under p2p, big steps. Derived: the
     * first stable configuration has R's request with two deliverable messages; each delivery leads to
     * a terminal configuration (R finishes, main's awaits return, main finishes). 3 states, 2
     * transitions, 2 iterations, 2 complete graphs, no blocked graph, no cut, 2 terminal states; with
     * every store. A wrong expectation (4 states) is checked to fail.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void devPageExample_ssrOnce() throws Exception {
        List<String> f = new ArrayList<>();
        Prog once = new Prog("S+S+R once", StateReplayTest::ssrOnce, false, "");
        String expected = "status=COMPLETE states=3 transitions=2 iterations=2 cuts=0 completeT=2 blockedT=0 keys=2"
                + " graphsC=2 graphsB=0";
        String wrong = expected.replace("states=3", "states=4");
        for (Store st : List.of(Store.OFF, Store.FINE, Store.VALUE)) {
            StateRun r = search("dev page example " + st, once, options(Granularity.BIG_STEP, st));
            System.out.println("DEVPAGE BIG_STEP/" + st + ": " + r.numbers());
            if (!r.numbers().equals(expected)) {
                f.add("BIG_STEP/" + st + ": " + r.numbers() + ", expected " + expected);
            }
            if (r.numbers().equals(wrong)) {
                f.add("BIG_STEP/" + st + ": the wrong expectation matched");
            }
        }
        for (Store st : List.of(Store.FINE, Store.VALUE)) {
            StateRun r = search("dev page example EVENT " + st, once, options(Granularity.EVENT, st));
            System.out.println("DEVPAGE EVENT/" + st + " (not claimed by the page): " + r.numbers());
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ the precedence of a replay's outcomes

    static final Prog SSR_ONCE = new Prog("S+S+R once", StateReplayTest::ssrOnce, false, "");

    /** A process that receives one message from main, then awaits itself. */
    static final Prog AWAIT_SELF = new Prog("await self", StateEndingTest::awaitSelf, false, "await cycle");

    /** A process that fails at once; main awaits it. */
    static final Prog FAILING = new Prog("failing process", () -> () -> {
        MpProcess.Handle h = MpProcess.spawn(() -> {
            throw new AssertionError("boom-precedence");
        });
        h.await();
    }, false, "boom-precedence");

    static void precedence(String label, StateRun r, Search.Status status, String text, List<String> f) {
        String m = error(r);
        System.out.println("PRECEDENCE " + label + ": " + r.status() + " '" + StateTestSupport.firstLine(m) + "'");
        if (r.status() != status || (text != null && !m.startsWith(text) && !m.contains(text))) {
            f.add(label + ": expected " + status + (text == null ? "" : " with '" + text + "'") + "; " + r.describe());
        }
    }

    /**
     * Case 1: an error of the program ends the replay; the decisions after it are not examined. The
     * path of the failing process (EVENT/FINE) with two decisions that are not enabled appended: the
     * failure's message.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_precedence1_errorFirst() throws Exception {
        List<String> f = new ArrayList<>();
        for (Options o : List.of(options(Granularity.BIG_STEP, Store.OFF), options(Granularity.EVENT, Store.FINE))) {
            StateRun s = search("failing search " + o.granularity(), FAILING, o);
            List<Decision> path = new ArrayList<>(s.s().counterexample());
            path.add(NOT_ENABLED);
            path.add(Decision.choose(98, 1));
            precedence("case 1 " + o.granularity(), replay("case 1", FAILING, o, path), Search.Status.ERROR,
                    "boom-precedence", f);
        }
        report(f);
    }

    /** Case 2: a decision that is not enabled. S+S+R once, {@code [deliver(2, 3, 1)]}. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_precedence2_notEnabled() throws Exception {
        List<String> f = new ArrayList<>();
        Options o = options(Granularity.BIG_STEP, Store.OFF);
        precedence("case 2", replay("case 2", SSR_ONCE, o, List.of(Decision.deliver(2, 3, 1))), Search.Status.ERROR,
                REPLAY + " decision 0 of the path, " + Decision.deliver(2, 3, 1) + ", is not enabled", f);
        report(f);
    }

    /** Case 3: the execution ends with decisions of the path left over. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_precedence3_leftOver() throws Exception {
        List<String> f = new ArrayList<>();
        Options o = options(Granularity.BIG_STEP, Store.OFF);
        precedence("case 3", replay("case 3", SSR_ONCE, o, List.of(Decision.deliver(2, 3, 0), NOT_ENABLED)),
                Search.Status.ERROR, REPLAY + " the execution ended after 1 of the path's 2 decisions", f);
        report(f);
    }

    /** Case 4: the path ends in a terminal configuration. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_precedence4_terminal() throws Exception {
        List<String> f = new ArrayList<>();
        Options o = options(Granularity.BIG_STEP, Store.OFF);
        StateRun r = replay("case 4", SSR_ONCE, o, List.of(Decision.deliver(2, 4, 0)));
        precedence("case 4", r, Search.Status.COMPLETE, null, f);
        if (r.s().terminalStates().size() != 1) {
            f.add("case 4: " + r.s().terminalStates().size() + " terminal states, expected 1");
        }
        report(f);
    }

    /**
     * Case 5: the path ends with decisions enabled; the iteration is ended there as at a bound.
     * (a) Await of itself under EVENT/FINE, its path without the last decision: the process has its
     * message and its next step is the await of itself, so ending the iteration meets the cycle: the
     * cycle error, with the shortened path. (b) The failing process under EVENT/FINE without its last
     * decision (the process runnable): ending runs it, it fails: its error. (c) S+S+R once, the empty
     * path: ending blocks R, no error: the replay error of a path that ended early.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replay_precedence5_pathEndsEarly() throws Exception {
        List<String> f = new ArrayList<>();
        Options o = options(Granularity.EVENT, Store.FINE);
        for (Prog p : List.of(AWAIT_SELF, FAILING)) {
            StateRun s = search(p.name() + " search", p, o);
            List<Decision> cex = s.s().counterexample();
            List<Decision> shortened = cex.subList(0, cex.size() - 1);
            StateRun r = replay("case 5 " + p.name(), p, o, shortened);
            precedence("case 5 " + p.name(), r, Search.Status.ERROR, p.text(), f);
            if (!shortened.equals(r.s().counterexample())) {
                f.add("case 5 " + p.name() + ": path " + r.s().counterexample() + ", expected " + shortened);
            }
        }
        precedence("case 5 S+S+R once", replay("case 5 ssr", SSR_ONCE, options(Granularity.BIG_STEP, Store.OFF),
                List.of()), Search.Status.ERROR, endedMessage(0), f);
        report(f);
    }

    static void report(List<String> f) {
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }
}
