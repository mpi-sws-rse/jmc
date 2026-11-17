package org.mpi_sws.jmc.strategies.state;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.consistency.MpConsistency;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.mp.state.StateKey;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Launches programs under the explicit-state strategy and under {@code must}, and reads their results. */
final class StateTestSupport {

    private StateTestSupport() {}

    /** Wall-time budget of one exploration, in milliseconds. */
    static final long MAX_MILLIS = 150_000L;

    /**
     * The options of a run: the given granularity and store, graphs on, default depth and step budgets,
     * the wall-time budget above.
     */
    static StateStrategy.Options options(StateStrategy.Granularity g, StateStrategy.Store s) {
        StateStrategy.Options d = StateStrategy.Options.DEFAULT;
        return new StateStrategy.Options(g, s, true, d.maxDepth(), d.maxStates(), d.maxEagerSteps(), MAX_MILLIS);
    }

    /** The outcome of one exploration under the explicit-state strategy. */
    record StateRun(String label, StateStrategy s, Throwable thrown, long millis) {

        Search.Status status() {
            return s.status();
        }

        Set<StateKey> keys() {
            return new HashSet<>(s.search().terminalKeys());
        }

        Set<GraphCanon> complete() {
            return new HashSet<>(s.completeGraphs());
        }

        Set<GraphCanon> blocked() {
            return new HashSet<>(s.blockedGraphs());
        }

        /** Every number the search reports, in one line; equal for two runs of one program and mode. */
        String numbers() {
            Search q = s.search();
            return "status=" + q.status() + " states=" + q.states() + " transitions=" + q.transitions()
                    + " iterations=" + q.iterations() + " cuts=" + q.cuts() + " completeT=" + q.completeTerminals()
                    + " blockedT=" + q.blockedTerminals() + " keys=" + q.terminalKeys().size()
                    + " graphsC=" + s.completeGraphs().size() + " graphsB=" + s.blockedGraphs().size();
        }

        String describe() {
            return label + ": " + numbers() + " ms=" + millis
                    + " thrown=" + (thrown == null ? "none" : thrown.getClass().getSimpleName() + ": "
                    + firstLine(thrown.getMessage()))
                    + " error=" + firstLine(s.errorMessage());
        }
    }

    static String firstLine(String s) {
        if (s == null) {
            return "null";
        }
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    /**
     * Runs {@code body} as a program's main ({@code MpProcess.runMain}) under the explicit-state strategy.
     *
     * @param label printed with the result
     * @param body main's body
     * @param o the options
     * @return the outcome
     */
    static StateRun runState(String label, Runnable body, StateStrategy.Options o) throws Exception {
        return runWith(label, new StateStrategy(o), body, false);
    }

    /**
     * Runs {@code target} as the whole program under the explicit-state strategy, without wrapping it in
     * {@code MpProcess.runMain} (for programs that must not end through main's final request).
     */
    static StateRun runStateRaw(String label, Runnable target, StateStrategy.Options o) throws Exception {
        return runWith(label, new StateStrategy(o), target, true);
    }

    /**
     * Runs a program under the given strategy object (a search or a replay).
     *
     * @param label printed with the result
     * @param s the strategy, used for this run only
     * @param body main's body, or the whole program when {@code raw}
     * @param raw whether {@code body} is the whole program (not wrapped in {@code MpProcess.runMain})
     * @return the outcome
     */
    static StateRun runWith(String label, StateStrategy s, Runnable body, boolean raw) throws Exception {
        String path = Files.createTempDirectory("state-test").toString();
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                .numIterations(0)
                .strategyConstructor(c -> s)
                .reportPath(path)
                .timeout(Duration.ofSeconds(600))
                .build();
        Runnable target = raw ? body : () -> MpProcess.runMain(body);
        Throwable thrown = null;
        long t0 = System.currentTimeMillis();
        try {
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(label, target::run));
        } catch (Throwable t) {
            thrown = t;
        }
        StateRun r = new StateRun(label, s, thrown, System.currentTimeMillis() - t0);
        System.out.println("STATE " + r.describe());
        return r;
    }

    /**
     * Collects the scheduler's error lines that mean its thread died or was asked to resume a task that
     * no longer exists. Attached to the root logger at level ERROR once per JVM.
     */
    static final class SchedulerDeathWatch extends AbstractAppender {
        private final List<String> hits = Collections.synchronizedList(new ArrayList<>());

        private SchedulerDeathWatch() {
            super("state-test-scheduler-watch", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent e) {
            String m = e.getMessage().getFormattedMessage();
            if (m.contains("Scheduler thread threw an exception") || m.contains("Resuming a non existent task")) {
                hits.add(e.getLoggerName() + ": " + m);
            }
        }

        /** The number of lines seen so far. */
        int count() {
            return hits.size();
        }

        /** The lines seen from index {@code from} on. */
        List<String> since(int from) {
            synchronized (hits) {
                return new ArrayList<>(hits.subList(Math.min(from, hits.size()), hits.size()));
            }
        }
    }

    /** The JVM's watch of the scheduler's error lines. */
    static final SchedulerDeathWatch WATCH = installWatch();

    private static SchedulerDeathWatch installWatch() {
        SchedulerDeathWatch w = new SchedulerDeathWatch();
        w.start();
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        ctx.getConfiguration().getRootLogger().addAppender(w, Level.ERROR, null);
        ctx.updateLoggers();
        return w;
    }

    /** The strategy's message for a failure of main whose text the checker never reports. */
    static final String PLACEHOLDER = "the program's main failed";

    /**
     * A run that must end in the error {@code message} (exactly) with the path {@code path} (if not
     * {@code null}), whose path replays with the same options to the same message and path.
     *
     * @return the failures
     */
    static List<String> expectError(StateRun r, Runnable replayBody, boolean raw, StateStrategy.Options o,
            String message, List<org.mpi_sws.jmc.mp.state.Decision> path) throws Exception {
        List<String> f = new ArrayList<>();
        String got = r.s().errorMessage();
        List<org.mpi_sws.jmc.mp.state.Decision> cex = r.s().counterexample();
        if (r.status() != Search.Status.ERROR || !message.equals(got)) {
            f.add(r.label() + ": expected ERROR with '" + message + "', got " + r.status() + " '" + got + "'");
        }
        if (cex == null || (path != null && !path.equals(cex))) {
            f.add(r.label() + ": path " + cex + ", expected " + (path == null ? "a path" : path));
            return f;
        }
        StateRun p = runWith(r.label() + " replay", new StateStrategy(o, cex), replayBody, raw);
        if (p.status() != Search.Status.ERROR || !message.equals(p.s().errorMessage())
                || !cex.equals(p.s().counterexample())) {
            f.add(r.label() + ": the path " + cex + " replays to " + p.status() + " '" + p.s().errorMessage()
                    + "' with path " + p.s().counterexample() + ", expected '" + message + "'");
        }
        return f;
    }

    /**
     * For a run that ended in an error: the status, the message and the path agree, and replaying the
     * path with the same options ends in an error with the same message and the same path.
     *
     * @param r the run
     * @param body a fresh copy of the program (main's body, or the whole program when {@code raw})
     * @param raw whether the body is the whole program
     * @param o the options of the run
     * @return the failures (none if the run did not end in an error)
     */
    static List<String> errorConsistentAndReplays(StateRun r, Runnable body, boolean raw, StateStrategy.Options o)
            throws Exception {
        List<String> f = new ArrayList<>();
        if (r.status() != Search.Status.ERROR) {
            return f;
        }
        String msg = r.s().errorMessage();
        List<org.mpi_sws.jmc.mp.state.Decision> cex = r.s().counterexample();
        if (msg == null || cex == null) {
            f.add(r.label() + ": ERROR without " + (msg == null ? "a message" : "a path") + "; " + r.describe());
            return f;
        }
        if ("null".equals(msg) || PLACEHOLDER.equals(msg)) {
            f.add(r.label() + ": ERROR whose message is '" + msg + "', not the failure's text; " + r.describe());
        }
        StateRun p = runWith(r.label() + " replay", new StateStrategy(o, cex), body, raw);
        if (p.status() != Search.Status.ERROR || !msg.equals(p.s().errorMessage())
                || !cex.equals(p.s().counterexample())) {
            f.add(r.label() + ": the path " + cex + " replays to " + p.status() + " '" + p.s().errorMessage()
                    + "' with path " + p.s().counterexample() + ", expected '" + msg + "'");
        }
        return f;
    }

    /** The statuses an exploration found: "error", and "complete"/"blocked" for its terminal states. */
    static Set<String> statuses(StateRun r) {
        Set<String> out = new java.util.TreeSet<>();
        if (r.status() == Search.Status.ERROR || r.thrown() != null) {
            out.add("error");
        }
        for (boolean b : r.s().terminalStates().values()) {
            out.add(b ? "blocked" : "complete");
        }
        return out;
    }

    /** The outcome of a sampled run under {@code mp-random}. */
    record RandomRun(String label, int iterations, int blocked, Throwable thrown) {
        Set<String> statuses() {
            Set<String> out = new java.util.TreeSet<>();
            if (thrown != null) {
                out.add("error");
            }
            if (blocked > 0) {
                out.add("blocked");
            }
            if (iterations - blocked > 0) {
                out.add("complete");
            }
            return out;
        }

        String describe() {
            return label + ": iterations=" + iterations + " blocked=" + blocked + " statuses=" + statuses()
                    + " thrown=" + (thrown == null ? "none" : thrown.getClass().getSimpleName() + ": "
                    + firstLine(thrown.getMessage()));
        }
    }

    /**
     * Samples {@code body} (as a program's main) under {@code mp-random} for {@code n} iterations, or until
     * the first error.
     */
    static RandomRun runRandom(String label, Runnable body, int n, long seed) throws Exception {
        String path = Files.createTempDirectory("state-random").toString();
        org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy s =
                new org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy(seed, path);
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                .strategyType("mp-random")
                .strategyConstructor(c -> s)
                .numIterations(n)
                .seed(seed)
                .reportPath(path)
                .timeout(Duration.ofSeconds(300))
                .build();
        Throwable thrown = null;
        org.mpi_sws.jmc.checker.JmcModelCheckerReport rep = null;
        try {
            rep = new JmcModelChecker(config).check(new JmcFunctionalTestTarget(label, () -> MpProcess.runMain(body)));
        } catch (Throwable t) {
            thrown = t;
        }
        int it = rep != null && rep.getTotalIterations() != null ? rep.getTotalIterations() : -1;
        RandomRun r = new RandomRun(label, it, s.blockedIterations(), thrown);
        System.out.println("RANDOM " + r.describe());
        // A failing sample may leave a process to the runtime's reset; it must not be counted in a later run.
        settledStale();
        return r;
    }

    /** Stale endings counted by the name given to {@link #probe(String, Runnable)}. */
    static final Map<String, java.util.concurrent.atomic.AtomicInteger> STALE_BY =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Counts process bodies that were ended as left over from an earlier execution (the stale-thread path). */
    static final java.util.concurrent.atomic.AtomicInteger STALE = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Wraps a process body so that its ending as a thread left over from an earlier execution is counted
     * in {@link #STALE}; everything is rethrown unchanged. Both exits count: the message-passing harness's
     * own one and the runtime's one for a thread of an earlier iteration (each is a {@code ThreadExit}).
     */
    static Runnable probe(Runnable body) {
        return probe("unnamed", body);
    }

    /** As {@link #probe(Runnable)}, also counting the stale ending under {@code name} in {@link #STALE_BY}. */
    static Runnable probe(String name, Runnable body) {
        return () -> {
            try {
                body.run();
            } catch (Throwable t) {
                if (t instanceof org.mpi_sws.jmc.runtime.ThreadExit) {
                    STALE.incrementAndGet();
                    STALE_BY.computeIfAbsent(name, k -> new java.util.concurrent.atomic.AtomicInteger())
                            .incrementAndGet();
                }
                throw t;
            }
        };
    }

    /** How long {@link #STALE} must stay unchanged to be read as settled, in milliseconds. */
    private static final long STALE_QUIET_MILLIS = 200;

    /** The longest wait for a value of {@link #STALE}, in milliseconds. */
    private static final long STALE_MAX_WAIT_MILLIS = 5_000;

    /**
     * The value of {@link #STALE} once it has not changed for a short while (at most 5 s). A process left to the
     * runtime's reset is only woken there; its body ends, and is counted, some time after the check returned.
     */
    static int settledStale() throws InterruptedException {
        long end = System.currentTimeMillis() + STALE_MAX_WAIT_MILLIS;
        int seen = STALE.get();
        long since = System.currentTimeMillis();
        while (System.currentTimeMillis() < end && System.currentTimeMillis() - since < STALE_QUIET_MILLIS) {
            Thread.sleep(10);
            int now = STALE.get();
            if (now != seen) {
                seen = now;
                since = System.currentTimeMillis();
            }
        }
        return seen;
    }

    /**
     * The number of bodies counted in {@link #STALE} since it was {@code before}, for a run that should leave
     * {@code derived} of them: waits up to 5 s for that many, then until the counter has settled, so that a body
     * too many is counted as well.
     *
     * @param before the counter before the run, read when it had settled
     * @param derived the number the run should leave
     * @return the number it left
     */
    static int staleSince(int before, int derived) throws InterruptedException {
        long end = System.currentTimeMillis() + STALE_MAX_WAIT_MILLIS;
        while (STALE.get() - before < derived && System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        return settledStale() - before;
    }

    /** The outcome of one exploration under {@code must}. */
    record MustRun(String label, MustStrategy s, Throwable thrown, Set<GraphCanon> complete, Set<GraphCanon> blocked) {
        String describe() {
            return label + ": complete=" + complete.size() + " blocked=" + blocked.size() + " iterations="
                    + s.iterations() + " exhausted=" + s.exhausted() + " thrown="
                    + (thrown == null ? "none" : thrown.getClass().getSimpleName() + ": "
                            + firstLine(thrown.getMessage()));
        }
    }

    /**
     * Runs {@code body} as a program's main under {@code must} (the counting constructor) and reads the
     * sets of distinct complete and blocked graphs it keeps (private fields, read by reflection: the
     * strategy exposes only their sizes).
     */
    @SuppressWarnings("unchecked")
    static MustRun runMust(String label, Runnable body) throws Exception {
        String path = Files.createTempDirectory("state-must").toString();
        MustStrategy s = new MustStrategy(1L, path);
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                .strategyType("must")
                .strategyConstructor(c -> s)
                .numIterations(100_000)
                .seed(1L)
                .reportPath(path)
                .timeout(Duration.ofSeconds(300))
                .build();
        Throwable thrown = null;
        try {
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(label, () -> MpProcess.runMain(body)));
        } catch (Throwable t) {
            thrown = t;
        }
        Field c = MustStrategy.class.getDeclaredField("completeGraphs");
        Field b = MustStrategy.class.getDeclaredField("blockedGraphs");
        c.setAccessible(true);
        b.setAccessible(true);
        MustRun r = new MustRun(label, s, thrown, new HashSet<>((Set<GraphCanon>) c.get(s)),
                new HashSet<>((Set<GraphCanon>) b.get(s)));
        System.out.println("MUST " + r.describe());
        return r;
    }

    /** The predicate of the {@code k}-th receive (from 0) of task {@code tid}, for rebuilding a graph. */
    interface Guards {
        Predicate<MpMessage> of(long tid, int k);

        Guards ANY = (tid, k) -> m -> true;
    }

    /**
     * Rebuilds the execution graph of a canonical form. The canonical form drops receive predicates;
     * {@code guards} supplies them. Events are inserted in an order consistent with program order,
     * reads-from and the spawn and join edges.
     */
    static ExecutionGraph rebuild(GraphCanon c, Guards guards) {
        Map<EventKey, List<EventKey>> preds = new HashMap<>();
        c.rf().forEach((r, s) -> preds.computeIfAbsent(r, k -> new ArrayList<>()).add(s));
        c.hb().forEach(e -> preds.computeIfAbsent(e.to(), k -> new ArrayList<>()).add(e.from()));
        ExecutionGraph.Builder b = new ExecutionGraph.Builder();
        Map<Long, Integer> next = new HashMap<>();
        Map<Long, Integer> recvs = new HashMap<>();
        Set<EventKey> done = new HashSet<>();
        int total = c.labels().values().stream().mapToInt(List::size).sum();
        while (done.size() < total) {
            boolean progressed = false;
            for (Map.Entry<Long, List<MpLabel>> e : c.labels().entrySet()) {
                long tid = e.getKey();
                int i = next.getOrDefault(tid, 0);
                if (i >= e.getValue().size()) {
                    continue;
                }
                EventKey key = new EventKey(tid, i);
                if (!done.containsAll(preds.getOrDefault(key, List.of()))) {
                    continue;
                }
                MpLabel l = e.getValue().get(i);
                if (l instanceof MpLabel.Recv rl) {
                    int k = recvs.merge(tid, 1, Integer::sum) - 1;
                    b.add(GraphEvent.receive(key, rl, guards.of(tid, k)));
                } else {
                    b.add(GraphEvent.of(key, l));
                }
                done.add(key);
                next.put(tid, i + 1);
                progressed = true;
            }
            if (!progressed) {
                throw new IllegalStateException("the canonical form has a cycle in po, rf and hb: " + c);
            }
        }
        c.rf().forEach(b::readsFrom);
        c.bottoms().forEach(b::readsBottom);
        c.hb().forEach(e -> b.hb(e.from(), e.to()));
        return b.build();
    }

    /**
     * The violations {@code MpConsistency.check} reports for the graphs the strategy recorded, with the
     * receive guards of the run ({@code terminalGraphs()}), one line each; also a line if no graph was
     * recorded although the run has terminal graphs.
     */
    static List<String> recordedInconsistent(StateRun r) {
        List<String> bad = new ArrayList<>();
        List<ExecutionGraph> gs = r.s().terminalGraphs();
        if (gs.size() != r.s().completeGraphs().size() + r.s().blockedGraphs().size()) {
            bad.add("terminalGraphs() has " + gs.size() + " graphs, the graph sets " + r.s().completeGraphs().size()
                    + "+" + r.s().blockedGraphs().size());
        }
        for (ExecutionGraph g : gs) {
            MpConsistency.check(g).ifPresent(v -> bad.add(v + " for " + g.canon()));
        }
        return bad;
    }

    /** The violations {@code MpConsistency.check} reports for the graphs of a set, one line each. */
    static List<String> inconsistent(Set<GraphCanon> graphs, Guards guards) {
        List<String> bad = new ArrayList<>();
        for (GraphCanon g : graphs) {
            Optional<MpConsistency.Violation> v;
            try {
                v = MpConsistency.check(rebuild(g, guards));
            } catch (RuntimeException e) {
                bad.add("rebuild failed: " + e + " for " + g);
                continue;
            }
            v.ifPresent(x -> bad.add(x + " for " + g));
        }
        return bad;
    }

    /** The elements of {@code a} not in {@code b}, for messages. */
    static <T> Set<T> minus(Set<T> a, Set<T> b) {
        Set<T> d = new LinkedHashSet<>(a);
        d.removeAll(b);
        return d;
    }
}
