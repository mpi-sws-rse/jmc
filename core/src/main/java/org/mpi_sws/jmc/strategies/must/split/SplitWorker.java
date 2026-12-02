package org.mpi_sws.jmc.strategies.must.split;

import org.mpi_sws.jmc.strategies.mp.MainWatch;
import org.mpi_sws.jmc.strategies.mp.MpOutcome;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.summary.SpecificationFile;
import org.mpi_sws.jmc.mp.summary.Summary;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongFunction;
import java.util.stream.Stream;

/**
 * A worker of a split run: one JVM that replays the root to the split boundary, checks that it
 * reached exactly the coordinator's state ({@code R}, {@code N}, fingerprint, name table), and then
 * explores the items the coordinator assigns it, one at a time, publishing each result as a file.
 *
 * <p>Files in the run directory (all written to a temporary name and renamed):
 *
 * <ul>
 *   <li>read: {@code run.json} (the coordinator's run description), {@code assigned/<j>.<a>.json} (item
 *       {@code j}, attempt {@code a}, naming the worker), {@code STOP};</li>
 *   <li>written: {@code outcomes-<j>.<a>.jsonl} (the item's outcomes in order, one line each, streamed to
 *       {@code outcomes-w<id>.part} while the item runs and renamed when it ends, before the result);
 *       {@code item-<j>.json} (the result envelope: run id, fingerprint, item, attempt, worker,
 *       iterations, blocked iterations, the number of outcomes, the summary lines, the names met, this
 *       JVM's peak RSS and its graph-shape maxima so far, so they survive the worker's death);
 *       {@code fail-<j>.<a>.json} (a semantic failure during item {@code j}, marked {@code retryable} when this
 *       JVM ran out of memory); {@code worker-<id>.fail.json} (a startup failure: the replay did not reach the
 *       coordinator's state).</li>
 * </ul>
 *
 * <p>An assignment is consumed by its (run, item, attempt) triple, so a persisted assignment file never
 * triggers a second execution: before executing it the worker writes {@code consumed/<j>.<a>.json}, and
 * a worker restarted after a death skips every assignment already marked consumed. The worker polls
 * the run directory every 200 ms from inside the strategy's {@code initIteration}, and halts
 * successfully when it finds {@code STOP} with nothing assigned.
 *
 * <p>Fault injection, for tests only: the system property {@code jmc.split.fault}, a comma-separated
 * list of {@code <kind>:<item>:<attempt>}, is read only here and is inert when unset. Kinds: {@code
 * die-before} (the JVM exits before publishing the item's result), {@code die-after} (exits right after
 * the rename), {@code wrong-item}, {@code wrong-attempt}, {@code wrong-worker} (the envelope carries a
 * wrong value), {@code fail} (a semantic failure: the fail marker is written), {@code oom} (an
 * {@link OutOfMemoryError} at the item's end: a retryable fail marker is written), {@code delay} (the item
 * starts {@link #DELAY_MILLIS} late, to order wall-clock events), {@code hang} (the item never starts: the
 * worker sleeps until it is killed, so that the run reaches its deadline with the item uncommitted); and
 * {@code fingerprint:-1:-1} (the
 * replay's fingerprint is altered, a startup failure).
 *
 * <p>Online check (full mode only): when {@code run.json} names a specification file, the worker loads it
 * itself, refuses to start (a startup failure) if the file's SHA-256 differs from {@code run.json}'s, and
 * puts each item's {@code online} object ({@link MustStrategy.Online}) in its result.
 */
public final class SplitWorker implements MustStrategy.SplitControl {

    /** The polling period, in milliseconds. */
    static final long POLL_MILLIS = 200L;

    /** The pause of the {@code delay} fault, before the item starts, in milliseconds. */
    static final long DELAY_MILLIS = 2000L;

    /** The exit status of a worker that died by fault injection. */
    static final int INJECTED_DEATH_STATUS = 3;

    private final Path runDir;
    private final int workerId;
    private final JsonObject run;
    private final List<String> faults;
    private final Set<String> consumed = new HashSet<>();
    private List<ItemResult.Outcome> outcomes = new ArrayList<>();
    private List<ItemResult.Outcome> rootOutcomes = List.of();
    private int currentItem = -1;
    /** Whether the replay reached the split boundary and matched the coordinator's state. */
    private boolean verified;
    private int currentAttempt = -1;
    private MustStrategy strategy;
    /** The SHA-256 of the specification file this worker loaded, {@code null} without an online check. */
    private String specHash;
    /** With a graph store: the current segment's graph part; {@code null} otherwise. */
    private GraphPart graphs;
    /** While an item runs: its outcomes, streamed to this worker's part file; {@code null} otherwise. */
    private java.io.BufferedWriter itemOutcomes;
    /** The outcomes written to {@link #itemOutcomes} so far. */
    private long itemOutcomeCount;

    /**
     * Opens the run.
     *
     * @param runDir the run directory
     * @param workerId this worker's id
     * @throws IOException if {@code run.json} cannot be read
     */
    public SplitWorker(Path runDir, int workerId) throws IOException {
        this.runDir = Objects.requireNonNull(runDir);
        this.workerId = workerId;
        this.run = SplitCoordinator.readJson(runDir.resolve("run.json"));
        String spec = System.getProperty("jmc.split.fault", "");
        this.faults = spec.isEmpty() ? List.of() : List.of(spec.split(","));
    }

    /** The item being explored, -1 for none. */
    int currentItem() {
        return currentItem;
    }

    /** The attempt of the item being explored, -1 for none. */
    int currentAttempt() {
        return currentAttempt;
    }

    @Override
    public int splitThreshold() {
        return run.get("k").getAsInt();
    }

    @Override
    public void outcome(boolean blocked, GraphCanon canon, LongFunction<String> names) {
        String digest = TypedGraphEncoding.sha256(TypedGraphEncoding.outcome(canon, names));
        if (itemOutcomes == null) {
            // The root's replay: its transcript is needed for the fingerprint, and it is short.
            outcomes.add(new ItemResult.Outcome(blocked, digest));
            return;
        }
        // An item's: streamed, so the worker holds none of them (an item may run billions of iterations).
        try {
            itemOutcomes.write("{\"blocked\":" + blocked + ",\"digest\":\"" + digest + "\"}\n");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("cannot write the outcome part " + outcomePart(), e);
        }
        itemOutcomeCount++;
    }

    /** This worker's outcome part file, renamed to {@link SplitCoordinator#itemOutcomes} when an item ends. */
    private Path outcomePart() {
        return runDir.resolve("outcomes-w" + workerId + ".part");
    }

    /** Starts the outcome part of the item just assigned (a dead worker's leftover with this id is replaced). */
    private void openOutcomes() throws IOException {
        Files.deleteIfExists(outcomePart());
        itemOutcomes = Files.newBufferedWriter(outcomePart(), java.nio.charset.StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
        itemOutcomeCount = 0;
    }

    @Override
    public boolean atBoundary(MustStrategy.SplitView view) {
        // The root's segment was reported just before this call; rootOutcomes is its transcript.
        String fingerprint = StackFingerprint.of(SplitCoordinator.fingerprintProgram(
                run.get("program").getAsString(), specHash), splitThreshold(), view, rootOutcomes);
        // The replayed root transcript has served its one purpose; neither it nor run.json's copy is kept for the
        // worker's lifetime (the file keeps it).
        rootOutcomes = List.of();
        run.remove("transcript");
        if (injected("fingerprint", -1, -1)) {
            fingerprint = "0" + fingerprint.substring(1);
        }
        Map<String, Long> names = new TreeMap<>();
        for (Map.Entry<String, com.google.gson.JsonElement> e : run.getAsJsonObject("names").entrySet()) {
            names.put(e.getKey(), e.getValue().getAsLong());
        }
        List<String> problems = new ArrayList<>();
        if (view.finishedIterations() != run.get("r").getAsInt()) {
            problems.add("R " + view.finishedIterations() + " differs from " + run.get("r").getAsInt());
        }
        if (view.stackTopFirst().size() != run.get("n").getAsInt()) {
            problems.add("N " + view.stackTopFirst().size() + " differs from " + run.get("n").getAsInt());
        }
        if (!fingerprint.equals(run.get("fingerprint").getAsString())) {
            problems.add("fingerprint " + fingerprint + " differs from " + run.get("fingerprint").getAsString());
        }
        if (!names.equals(view.names()) || view.nextId() != run.get("nextId").getAsLong()) {
            problems.add("name table " + view.names() + " (next " + view.nextId() + ") differs from " + names);
        }
        if (!problems.isEmpty()) {
            writeFailMarker(runDir.resolve("worker-" + workerId + ".fail.json"), envelopeBase(),
                    "replay did not reach the coordinator's state: " + String.join("; ", problems),
                    MpOutcome.INCOMPLETE);
            throw new IllegalStateException("worker " + workerId + ": " + String.join("; ", problems));
        }
        verified = true;
        return true;
    }

    /** Ends the current segment's graph part: moved to {@code target}, or dropped when it is null. */
    private void endGraphs(Path target) {
        try {
            graphs.endSegment(target);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("cannot finish the graph part for " + target, e);
        }
    }

    @Override
    public void segmentDone(MustStrategy.Segment s) {
        List<ItemResult.Outcome> done = outcomes;
        outcomes = new ArrayList<>();
        if (s.index() < 0) {
            rootOutcomes = done;
            if (graphs != null) {
                // The root's graphs are the coordinator's; the replay's are dropped.
                endGraphs(null);
            }
            return;
        }
        int j = s.index();
        int attempt = currentAttempt;
        if (injected("fail", j, attempt)) {
            throw new IllegalStateException("injected semantic failure in item " + j);
        }
        if (injected("oom", j, attempt)) {
            throw new OutOfMemoryError("injected out of memory in item " + j);
        }
        if (injected("die-before", j, attempt)) {
            Runtime.getRuntime().halt(INJECTED_DEATH_STATUS);
        }
        JsonObject env = envelopeBase();
        env.addProperty("item", injected("wrong-item", j, attempt) ? j + 1 : j);
        env.addProperty("attempt", injected("wrong-attempt", j, attempt) ? attempt + 1 : attempt);
        if (injected("wrong-worker", j, attempt)) {
            env.addProperty("worker", workerId + 1);
        }
        env.addProperty("iterations", s.iterations());
        env.addProperty("blockedIterations", s.blockedIterations());
        env.addProperty("outcomes_count", itemOutcomeCount);
        if (s.summaries() != null) {
            JsonArray lines = new JsonArray();
            for (Map.Entry<Summary, Integer> e : s.summaries().entrySet()) {
                lines.add(e.getKey().toJson(e.getValue()));
            }
            env.add("summaries", lines);
        }
        JsonArray names = new JsonArray();
        s.names().forEach(names::add);
        env.add("names", names);
        if (s.online() != null) {
            env.add("online", onlineJson(s.online()));
        }
        env.addProperty("peak_rss_kb", peakRssKb());
        JsonObject mx = new JsonObject();
        maxima(strategy).forEach(mx::addProperty);
        env.add("maxima", mx);
        Path target = runDir.resolve("item-" + j + ".json");
        if (Files.exists(target)) {
            throw new IllegalStateException("item-" + j + ".json already exists; a result is never overwritten");
        }
        // Before the result: a committed result's outcomes and graphs are always there.
        try {
            itemOutcomes.close();
            itemOutcomes = null;
            Files.move(outcomePart(), runDir.resolve(SplitCoordinator.itemOutcomes(j, attempt)),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("cannot finish the outcome file of item " + j, e);
        }
        if (graphs != null) {
            endGraphs(runDir.resolve(SplitCoordinator.itemGraphs(j, attempt)));
        }
        SplitCoordinator.writeAtomically(target, env);
        if (injected("die-after", j, attempt)) {
            Runtime.getRuntime().halt(INJECTED_DEATH_STATUS);
        }
        currentItem = -1;
        currentAttempt = -1;
    }

    @Override
    public OptionalInt nextItem() {
        while (true) {
            Path assigned = runDir.resolve("assigned");
            if (Files.isDirectory(assigned)) {
                try (Stream<Path> files = Files.list(assigned)) {
                    for (Path p : (Iterable<Path>) files.sorted()::iterator) {
                        String f = p.getFileName().toString();
                        if (!f.endsWith(".json") || consumed.contains(f)) {
                            continue;
                        }
                        JsonObject a = SplitCoordinator.readJson(p);
                        if (a.get("worker").getAsInt() != workerId
                                || !a.get("run").getAsString().equals(run.get("run").getAsString())) {
                            continue;
                        }
                        consumed.add(f);
                        // Consumption is durable: a restarted worker (same id, fresh memory) must not
                        // execute this (run, item, attempt) again.
                        Path marker = runDir.resolve("consumed").resolve(f);
                        if (Files.exists(marker)
                                || Files.exists(runDir.resolve("item-" + a.get("item").getAsInt() + ".json"))) {
                            continue;
                        }
                        Files.createDirectories(marker.getParent());
                        SplitCoordinator.writeAtomically(marker, a);
                        currentItem = a.get("item").getAsInt();
                        currentAttempt = a.get("attempt").getAsInt();
                        openOutcomes();
                        if (injected("delay", currentItem, currentAttempt)) {
                            try {
                                Thread.sleep(DELAY_MILLIS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("worker interrupted in an injected delay", e);
                            }
                        }
                        if (injected("hang", currentItem, currentAttempt)) {
                            try {
                                Thread.sleep(Long.MAX_VALUE);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("worker interrupted in an injected hang", e);
                            }
                        }
                        return OptionalInt.of(currentItem);
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("cannot read the assignments: " + e, e);
                }
            }
            if (Files.exists(runDir.resolve("STOP"))) {
                return OptionalInt.empty();
            }
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("worker interrupted while waiting for an assignment", e);
            }
        }
    }

    /**
     * Runs a worker to the end.
     *
     * @param runDir the run directory
     * @param workerId this worker's id
     * @param program main's body
     * @param roles the declared roles for export, or {@code null} to count only
     * @param visibleRoles the visible roles, or {@code null}
     * @param payloadRoles the invisible roles a visible payload may name, or {@code null} with
     *     {@code roles}
     * @param model the program's communication model as a header writes it, or {@code null} with {@code roles}
     * @return {@code 0} when the coordinator stopped it after its assignments, {@code 1} on a failure
     *     (a fail marker has been written)
     */
    public static int run(Path runDir, int workerId, Runnable program, List<String> roles, List<String> visibleRoles,
                          List<String> payloadRoles, String model) {
        SplitWorker worker;
        try {
            worker = new SplitWorker(runDir, workerId);
        } catch (IOException e) {
            System.err.println("worker " + workerId + ": cannot open " + runDir + ": " + e);
            return 1;
        }
        boolean summarise = worker.run.get("summarise").getAsBoolean();
        if (summarise && roles == null) {
            return startupFailure(runDir, worker, "the run summarises, but the program declares no roles");
        }
        MustStrategy strategy = !summarise
                ? new MustStrategy(1L, "build/test-results/jmc-report")
                : new MustStrategy(1L, "build/test-results/jmc-report", roles, visibleRoles, payloadRoles);
        if (worker.run.has("spec")) {
            JsonObject spec = worker.run.getAsJsonObject("spec");
            Path file = Path.of(spec.get("path").getAsString());
            try {
                SplitCoordinator.SpecSnapshot snap =
                        SplitCoordinator.snapshotSpec(file, runDir, "worker-" + workerId,
                                new SpecificationFile.Expected(visibleRoles, model,
                                        MustStrategy.headerRoles(visibleRoles, payloadRoles)));
                worker.specHash = snap.sha256();
                if (!worker.specHash.equals(spec.get("sha256").getAsString())) {
                    return startupFailure(runDir, worker, "specification " + file + " has SHA-256 " + worker.specHash
                            + ", the run's is " + spec.get("sha256").getAsString());
                }
                strategy.checkAgainst(snap.loaded().index(), false);
            } catch (IOException | RuntimeException e) {
                return startupFailure(runDir, worker, "specification " + file + " refused: " + e);
            }
        }
        if (worker.run.has("graphs")) {
            // The worker's own part file (a restarted worker with this id replaces a dead one's leftover).
            Path part = runDir.resolve("graphs-w" + workerId + ".part");
            try {
                Files.deleteIfExists(part);
                worker.graphs = new GraphPart(part, worker.run.get("graphs").getAsLong());
            } catch (IOException e) {
                return startupFailure(runDir, worker, "cannot create the graph part " + part + ": " + e);
            }
            strategy.writeGraphs(worker.graphs);
        }
        strategy.setSplitControl(worker);
        worker.strategy = strategy;
        String failure = null;
        Throwable thrown = null;
        MpOutcome outcome = MpOutcome.INCOMPLETE;
        boolean outOfMemory = false;
        MpThread.setStaleWaitMillis(ItemDriver.SPLIT_STALE_WAIT_MILLIS);
        try {
            JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                    .strategyType("must")
                    .numIterations(0)
                    .seed(1L)
                    .reportPath("build/test-results/jmc-report")
                    // JMC's own fixed scratch directory: cleaned as before, and marked.
                    .wipeReportPath(true)
                    .strategyConstructor(c -> strategy)
                    .timeout(Duration.ofSeconds(worker.run.get("timeoutSeconds").getAsLong()))
                    .build();
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(worker.run.get("program").getAsString(),
                    () -> MpProcess.runMain(program)));
            if (!worker.verified) {
                // The replay ran out of work (or ended) before the coordinator's boundary: it diverged.
                failure = "the replay ended before reaching the split boundary (R "
                        + worker.run.get("r").getAsInt() + ", N " + worker.run.get("n").getAsInt() + ")";
            } else if (!strategy.exhausted()) {
                failure = "the worker's run ended before it was stopped";
            }
        } catch (JmcCheckerException e) {
            failure = e.getMessage() != null ? e.getMessage() : e.toString();
            thrown = e;
            outcome = MpOutcome.ofFailure(strategy.failureKind(), MainWatch.seenBy(program));
            outOfMemory = outOfMemory(e);
        } catch (RuntimeException | Error e) {
            failure = e.toString();
            thrown = e;
            outcome = MpOutcome.ofFailure(strategy.failureKind(), MainWatch.seenBy(program));
            outOfMemory = outOfMemory(e);
        }
        if (failure == null) {
            return 0;
        }
        if (worker.currentItem >= 0) {
            JsonObject fail = worker.envelopeBase();
            fail.addProperty("item", worker.currentItem);
            fail.addProperty("attempt", worker.currentAttempt);
            if (outOfMemory) {
                // This JVM ran out of memory in the item: the coordinator retries the item once on another one.
                fail.addProperty("retryable", true);
            }
            writeFailMarker(runDir.resolve("fail-" + worker.currentItem + "." + worker.currentAttempt + ".json"),
                    fail, failure, outcome);
        } else if (!Files.exists(runDir.resolve("worker-" + workerId + ".fail.json"))) {
            writeFailMarker(runDir.resolve("worker-" + workerId + ".fail.json"), worker.envelopeBase(), failure,
                    outcome);
        }
        System.err.println("worker " + workerId + ": " + failure);
        if (thrown != null) {
            // The whole trace, causes included, so that the failing frame is known (an out-of-memory error
            // names no allocation otherwise); the fail marker keeps only the reason.
            thrown.printStackTrace(System.err);
        }
        return 1;
    }

    /** Whether a failure is, or was caused by, an {@link OutOfMemoryError}. */
    static boolean outOfMemory(Throwable e) {
        Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Throwable c = e; c != null && seen.add(c); c = c.getCause()) {
            if (c instanceof OutOfMemoryError) {
                return true;
            }
        }
        return false;
    }

    /**
     * Writes a fail marker: {@code base} with the failure's {@code reason} and {@code outcome}, which the
     * coordinator reports.
     *
     * @param file the marker
     * @param base the envelope (and item and attempt, for an item's failure)
     * @param reason the failure
     * @param outcome how it ended the run
     */
    static void writeFailMarker(Path file, JsonObject base, String reason, MpOutcome outcome) {
        base.addProperty("reason", reason);
        base.addProperty("outcome", outcome.name());
        SplitCoordinator.writeAtomically(file, base);
    }

    /**
     * Writes a startup failure ({@code worker-<id>.fail.json}) and returns the failure status. Every startup
     * failure is a refusal: roles missing, a specification refused or changed, a graph part that cannot be created.
     */
    private static int startupFailure(Path runDir, SplitWorker worker, String reason) {
        writeFailMarker(runDir.resolve("worker-" + worker.workerId + ".fail.json"), worker.envelopeBase(), reason,
                MpOutcome.REFUSED);
        System.err.println("worker " + worker.workerId + ": " + reason);
        return 1;
    }

    /** A segment's online check as the {@code online} object of a result. */
    static JsonObject onlineJson(MustStrategy.Online o) {
        JsonObject x = new JsonObject();
        x.addProperty("uncovered", o.uncovered());
        JsonArray lines = new JsonArray();
        o.lines().forEach(lines::add);
        x.add("lines", lines);
        x.addProperty("first_local", o.firstLocal());
        x.addProperty("witness", o.witness());
        x.addProperty("answer", o.answer());
        x.addProperty("first_at_ms", o.firstAtMs());
        x.addProperty("lookups", o.lookups());
        x.addProperty("found", o.found());
        x.addProperty("not_found", o.notFound());
        x.addProperty("no_sig", o.noSig());
        return x;
    }

    /** The keys of the graph-shape maxima that combine exactly across JVMs (as the maximum). */
    static final List<String> MAXIMA = List.of("max_message_events", "max_porf_pairs", "max_graph_events",
            "max_visible_events", "max_summary_bytes", "max_porf_count");

    /**
     * The graph-shape maxima of a strategy's run, keyed as {@link #MAXIMA}.
     *
     * @param m the strategy
     * @return the maxima
     */
    static Map<String, Long> maxima(MustStrategy m) {
        MustStrategy.Measurements x = m.measurements();
        Map<String, Long> out = new TreeMap<>();
        out.put("max_message_events", (long) x.maxMessageEvents());
        out.put("max_porf_pairs", (long) x.maxPorfPairs());
        out.put("max_graph_events", (long) x.maxGraphEvents());
        out.put("max_visible_events", (long) x.maxVisibleEvents());
        out.put("max_summary_bytes", (long) x.maxSummaryBytes());
        out.put("max_porf_count", (long) x.maxPorfCount());
        return out;
    }

    /**
     * This JVM's peak resident set in kB ({@code VmHWM} of {@code /proc/self/status}).
     *
     * @return the peak, or -1 if it cannot be read
     */
    static long peakRssKb() {
        try {
            for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
                if (line.startsWith("VmHWM:")) {
                    return Long.parseLong(line.replaceAll("[^0-9]", ""));
                }
            }
        } catch (IOException | RuntimeException e) {
            // Not Linux, or not readable: unavailable.
        }
        return -1;
    }

    /** The fields every file this worker writes carries. */
    private JsonObject envelopeBase() {
        JsonObject o = new JsonObject();
        o.addProperty("run", run.get("run").getAsString());
        o.addProperty("fingerprint", run.get("fingerprint").getAsString());
        o.addProperty("worker", workerId);
        return o;
    }

    /** Whether the fault {@code kind:item:attempt} is injected. */
    private boolean injected(String kind, int item, int attempt) {
        return faults.contains(kind + ":" + item + ":" + attempt);
    }
}
