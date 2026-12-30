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
import org.mpi_sws.jmc.runtime.CheckLimits;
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
 *       iterations, blocked iterations, those with a failed assertion when there are any
 *       ({@code assertion_iterations}), the number of outcomes, the summary lines, the names met, this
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
 * starts {@link #DELAY_MILLIS} late, to order wall-clock events), {@code after-item-0} (the item starts {@link
 * #DELAY_MILLIS} after the result of item 0 was published), {@code after-others} (the item starts when the results of all
 * other items are published; without recursive splitting only), {@code hang} (the item never starts: the
 * worker sleeps until it is killed, so that the run reaches its deadline with the item uncommitted); and
 * {@code fingerprint:-1:-1} (the
 * replay's fingerprint is altered, a startup failure); {@code assertions-policy:-1:-1} (the strategy is built
 * with the other failed-assertion policy, a startup failure). With recursive splitting (depth > 1), {@code <item>} is a
 * dot-joined address ({@code j} at depth 1), and a split result can be published altered: {@code split-r},
 * {@code split-n}, {@code split-node} (its prefix length R, child count N or node fingerprint), {@code snap-text}
 * (its snapshot record's text), {@code split-count} (its outcome file and count one below R); and a child's
 * assignment can be read with its first ancestor's R shifted: {@code chain-r-plus}, {@code chain-r-minus}; and
 * {@code chain-address}, {@code chain-n}, {@code chain-fp} alter its first ancestor's address, N or fingerprint;
 * {@code cache-alter:<address>:-1} holds that re-split level with one entry fewer, its values unchanged,
 * {@code cache-parent:<address>:-1} holds it with another parent fingerprint, and {@code cache-snap:<address>:-1}
 * makes the cache read that level's snapshot record as changed.
 *
 * <p>Level cache (depth &gt; 1): a worker keeps the re-split levels it has checked (rebuilt and matched, or split
 * itself), up to {@code cache} in run.json ({@link #DEFAULT_CACHE} when absent, 0 for none), evicting the least
 * recently used. An assignment starts below the deepest held level whose every level from the top agrees with the
 * assignment's chain, with its expected parent, with its published snapshot record, and with the text recomputed from
 * its held entries; the prefixes above it are not replayed. Held entries are handed out as copies only, so they never
 * change. The size bounds the number of levels held, not their bytes: a level keeps its entries' graphs, guards and
 * what they reference, and levels differ in size. The worker prints how each assignment starts (from the root
 * snapshot, or below a held level, with that level's entry kinds and the child taken), and its cache counts at the
 * end.
 *
 * <p>Online check (full mode only): when {@code run.json} names a specification file, the worker loads it
 * itself, refuses to start (a startup failure) if the file's SHA-256 differs from {@code run.json}'s, and
 * puts each item's {@code online} object ({@link MustStrategy.Online}) in its result.
 *
 * <p>Failed assertions: when {@code run.json} has {@code "assertions_as_err":true}, the worker's strategy stops
 * only the failing process (status {@code err}) and counts the iteration; without it, a failed assertion fails
 * the item as before. The worker refuses to start (a startup failure) when the policy its strategy runs with is
 * not the run's.
 */
public final class SplitWorker implements MustStrategy.SplitControl {

    /** The polling period, in milliseconds. */
    static final long POLL_MILLIS = 200L;

    /** The pause of the {@code delay} and {@code after-item-0} faults, before the item starts, in milliseconds. */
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
    /** τ, from run.json; 0 when absent. */
    private final int tau;
    /** The deepest address D, from run.json; 1 (no re-split) when absent. */
    private final int depth;
    /** The address of the current assignment ({@code [j]} at depth 1); {@code null} for none. */
    private List<Integer> target;
    /** The assignment's ancestor chain, one {@code {address, r, n, fp}} per proper non-empty prefix of the target. */
    private List<JsonObject> chain = List.of();
    /** The current segment replays an ancestor's prefix; its outcomes and graphs are dropped. */
    private boolean rebuilding;
    /** The rule fired at the last boundary; the segmentDone and atResplit that follow belong to that re-split. */
    private boolean splitting;
    /** The finished prefix segment of a re-split, held until {@link #atResplit} checks or publishes it. */
    private MustStrategy.Segment splitSegment;
    /** The SHA-256 of the current segment's transcript, line by line. */
    private java.security.MessageDigest transcript = newDigest();
    /** The fingerprint of the current node's parent (the root fingerprint for a depth-1 item). */
    private String parentFp;
    /** The re-split prefixes whose one child on the way to the target has been handed out. */
    private final Set<List<Integer>> handed = new HashSet<>();

    /** The most levels a worker holds when run.json names no cache size (the launcher's {@code --cache} default). */
    public static final int DEFAULT_CACHE = 512;

    /**
     * A level held across assignments: a re-split's snapshot that passed this JVM's checks, with the values its
     * snapshot record and its children's chain carry.
     *
     * @param r the iterations of its prefix
     * @param n its children
     * @param fp its node fingerprint
     * @param parentFp its parent's fingerprint
     * @param prefixHash the SHA-256 of its prefix transcript
     * @param text its snapshot text
     * @param level its entries
     */
    private record Held(int r, int n, String fp, String parentFp, String prefixHash, String text,
                        MustStrategy.LevelSnapshot level) {}

    /** The most levels held; 0 holds none (every assignment replays its prefixes). */
    private final int cacheSize;
    /** The held levels by dot-joined address, least recently used first; the eldest goes beyond {@link #cacheSize}. */
    private final Map<String, Held> held;
    /** The values of the re-split {@link #atResplit} just checked, until {@link #levelValidated} holds it. */
    private Held checked;
    /** The held level the current assignment starts from, until {@link #cachedStart} hands it to the strategy. */
    private MustStrategy.LevelSnapshot start;
    /** Cache counts for the end-of-run line: hits, levels and prefix iterations not replayed, evictions. */
    private long cacheHits;
    private long levelsSkipped;
    private long iterationsSkipped;
    private long evictions;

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
        this.tau = run.has("tau") ? run.get("tau").getAsInt() : 0;
        this.depth = run.has("depth") ? run.get("depth").getAsInt() : 1;
        this.cacheSize = depth == 1 ? 0 : run.has("cache") ? run.get("cache").getAsInt() : DEFAULT_CACHE;
        this.held = new java.util.LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Held> eldest) {
                if (size() > cacheSize) {
                    evictions++;
                    return true;
                }
                return false;
            }
        };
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
        // Every item segment's transcript is hashed (the fingerprint of a re-split); a rebuild's outcomes
        // are counted by the prefix's committed result, so they are only hashed here.
        transcript.update(((blocked ? "blocked " : "complete ") + digest + "\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (rebuilding) {
            return;
        }
        // An item's: streamed, so the worker holds none of them (an item may run billions of iterations).
        try {
            itemOutcomes.write("{\"blocked\":" + blocked + ",\"digest\":\"" + digest + "\"}\n");
            if (itemDigests != null) {
                itemDigests.add(DigestFiles.record(blocked, digest));
            }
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
        if (run.has("digests") && "disk".equals(run.get("digests").getAsString())) {
            itemDigests = new DigestFiles.Sorter(runDir.resolve("digests-tmp-w" + workerId), "item");
        }
    }

    /** Disk mode: the current item's digests, sorted with bounded memory; {@code null} otherwise. */
    private DigestFiles.Sorter itemDigests;

    @Override
    public boolean atBoundary(MustStrategy.SplitView view) {
        // The root's segment was reported just before this call; rootOutcomes is its transcript.
        String fingerprint = StackFingerprint.of(SplitCoordinator.rootIdentity(SplitCoordinator.fingerprintProgram(
                run.get("program").getAsString(), specHash), tau, depth), splitThreshold(), view, rootOutcomes);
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
        if (splitting) {
            // A re-split's prefix: checked (a rebuild) or published (the target) in atResplit, which needs the view.
            splitSegment = s;
            return;
        }
        if (rebuilding) {
            throw new IllegalStateException("rebuild of " + join(s.address()) + ": the stack ran empty before R "
                    + chain.get(s.address().size() - 1).get("r").getAsInt());
        }
        publish(s, null);
    }

    /**
     * Publishes the current assignment's result: a leaf ({@code split} null) or a split result whose {@code split}
     * object carries {@code r}, {@code n}, {@code node} (the node fingerprint) and {@code parent}. Its outcome file,
     * graph part and result envelope are named by the address ({@code j} at depth 1, the names used without
     * re-splitting). Only when D > 1 does the envelope carry {@code address} and {@code kind}.
     */
    private void publish(MustStrategy.Segment s, JsonObject split) {
        int j = s.index();
        String addr = join(target);
        int attempt = currentAttempt;
        if (injected("fail", addr, attempt)) {
            throw new IllegalStateException("injected semantic failure in item " + j);
        }
        if (injected("oom", addr, attempt)) {
            throw new OutOfMemoryError("injected out of memory in item " + addr);
        }
        if (injected("die-before", addr, attempt)) {
            Runtime.getRuntime().halt(INJECTED_DEATH_STATUS);
        }
        JsonObject env = envelopeBase();
        env.addProperty("item", injected("wrong-item", addr, attempt) ? j + 1 : j);
        env.addProperty("attempt", injected("wrong-attempt", addr, attempt) ? attempt + 1 : attempt);
        if (injected("wrong-worker", addr, attempt)) {
            env.addProperty("worker", workerId + 1);
        }
        if (depth > 1) {
            env.addProperty("address", addr);
            env.addProperty("kind", split == null ? "leaf" : "split");
            if (split != null) {
                env.add("split", split);
            }
        }
        env.addProperty("iterations", s.iterations());
        env.addProperty("blockedIterations", s.blockedIterations());
        if (s.assertionIterations() > 0) {
            // Absent when 0, so that a result without failed assertions is unchanged.
            env.addProperty(SplitCoordinator.ASSERTION_ITERATIONS, s.assertionIterations());
        }
        if (s.collisions() > 0) {
            // Iterations without an outcome; absent when 0, so that a result without atomic operations is unchanged.
            env.addProperty(SplitCoordinator.COLLISIONS, s.collisions());
        }
        // Fault seam (tests): a split result declaring one outcome fewer than its transcript's R.
        boolean shortCount = split != null && injected("split-count", addr, attempt);
        env.addProperty("outcomes_count", itemOutcomeCount - (shortCount ? 1 : 0));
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
        Path result = runDir.resolve("item-" + addr + ".json");
        if (Files.exists(result)) {
            throw new IllegalStateException("item-" + addr + ".json already exists; a result is never overwritten");
        }
        // Before the result: a committed result's outcomes and graphs are always there.
        try {
            itemOutcomes.close();
            itemOutcomes = null;
            Files.move(outcomePart(), runDir.resolve(SplitCoordinator.itemOutcomes(addr, attempt)),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            if (itemDigests != null) {
                // Disk mode: the sorted digests, before the result (the coordinator checks them against the outcomes).
                itemDigests.finish(runDir.resolve(SplitCoordinator.itemDigests(addr, attempt)));
                itemDigests = null;
            }
            if (shortCount) {
                // The seam's file is shortened with its count: one outcome fewer than R, consistently declared.
                Path file = runDir.resolve(SplitCoordinator.itemOutcomes(addr, attempt));
                List<String> lines = Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8);
                Files.write(file, lines.subList(0, Math.max(0, lines.size() - 1)),
                        java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("cannot finish the outcome file of item " + addr, e);
        }
        if (graphs != null) {
            endGraphs(runDir.resolve(SplitCoordinator.itemGraphs(addr, attempt)));
        }
        writeLimits();
        SplitCoordinator.writeAtomically(result, env);
        if (injected("die-after", addr, attempt)) {
            Runtime.getRuntime().halt(INJECTED_DEATH_STATUS);
        }
        currentItem = -1;
        currentAttempt = -1;
        target = null;
    }

    @Override
    public boolean reusesEntries() {
        // A rebuild replays snapshot entries this JVM may already have explored.
        return depth > 1;
    }

    @Override
    public boolean resplit(List<Integer> address, int age, int stackSize) {
        if (target == null) {
            return false;
        }
        boolean rule = address.size() < depth && stackSize >= 2 && (long) age >= (long) tau * stackSize;
        if (address.size() < target.size()) {
            // A rebuild must re-split exactly at the ancestor's R, never before.
            int r = chain.get(address.size() - 1).get("r").getAsInt();
            if (age < r) {
                if (rule) {
                    throw new IllegalStateException("rebuild of " + join(address) + ": the re-split rule fires at "
                            + age + ", before R " + r);
                }
                return false;
            }
            if (age > r || !rule) {
                throw new IllegalStateException("rebuild of " + join(address)
                        + ": the re-split rule does not fire at R " + r);
            }
            splitting = true;
            return true;
        }
        splitting = rule;
        return rule;
    }

    @Override
    public void atResplit(List<Integer> address, MustStrategy.SplitView view) {
        MustStrategy.Segment s = splitSegment;
        splitSegment = null;
        splitting = false;
        String hash = java.util.HexFormat.of().formatHex(transcript.digest());
        transcript = newDigest();
        String addr = join(address);
        String text = StackFingerprint.nodeText(parentFp, addr, s.iterations(), hash, view);
        String fp = TypedGraphEncoding.sha256(text);
        int n = view.stackTopFirst().size();
        if (address.size() < target.size()) {
            // The checks of a rebuilt snapshot: its R (the rule fired there), N and fingerprint against the chain.
            JsonObject l = chain.get(address.size() - 1);
            List<String> problems = new ArrayList<>();
            if (s.iterations() != l.get("r").getAsInt()) {
                problems.add("R " + s.iterations() + " differs from " + l.get("r").getAsInt());
            }
            if (n != l.get("n").getAsInt()) {
                problems.add("N " + n + " differs from " + l.get("n").getAsInt());
            }
            if (!fp.equals(l.get("fp").getAsString())) {
                problems.add("fingerprint " + fp + " differs from " + l.get("fp").getAsString());
            }
            // The rebuilt snapshot's text must equal the text of the published snapshot record.
            Path snapFile = runDir.resolve("snap-" + addr + ".json");
            if (!Files.exists(snapFile)) {
                problems.add("its snapshot record " + snapFile.getFileName() + " is missing");
            } else if (!text.equals(SplitCoordinator.readJson(snapFile).get("text").getAsString())) {
                problems.add("its snapshot text differs from " + snapFile.getFileName());
            }
            if (!problems.isEmpty()) {
                throw new IllegalStateException("rebuild of " + addr + ": " + String.join("; ", problems));
            }
            if (graphs != null) {
                // The rebuild's graphs were the prefix's, committed with its split result.
                endGraphs(null);
            }
            checked = new Held(s.iterations(), n, fp, parentFp, hash, text, null);
            parentFp = fp;
            rebuilding = address.size() + 1 < target.size();
            return;
        }
        // The target itself re-split: its prefix is the split result; its children go back to the coordinator.
        // Fault seams (tests): a split result whose R, N or node fingerprint is altered, or whose snapshot text is.
        int attempt = currentAttempt;
        // Held with the values this JVM computed, never a fault seam's altered ones.
        checked = new Held(s.iterations(), n, fp, parentFp, hash, text, null);
        JsonObject split = new JsonObject();
        split.addProperty("r", s.iterations() + (injected("split-r", addr, attempt) ? 1 : 0));
        split.addProperty("n", n + (injected("split-n", addr, attempt) ? 1 : 0));
        split.addProperty("node", injected("split-node", addr, attempt) ? "0" + fp.substring(1) : fp);
        split.addProperty("parent", parentFp);
        JsonObject snap = new JsonObject();
        snap.addProperty("address", addr);
        snap.addProperty("r", s.iterations());
        snap.addProperty("n", n);
        snap.addProperty("node", fp);
        snap.addProperty("parent", parentFp);
        snap.addProperty("text", injected("snap-text", addr, attempt) ? text + " " : text);
        Path snapFile = runDir.resolve("snap-" + addr + ".json");
        if (!Files.exists(snapFile)) {
            // A retried attempt's snapshot record is the same text, by the determinism of the rule.
            SplitCoordinator.writeAtomically(snapFile, snap);
        }
        publish(s, split);
    }

    @Override
    public OptionalInt nextChild(List<Integer> address) {
        // Only the one child on the way to the target, and only once: the other children are other assignments.
        if (target == null || address.size() >= target.size() || !address.equals(target.subList(0, address.size()))
                || !handed.add(address)) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(target.get(address.size()));
    }

    @Override
    public void levelValidated(MustStrategy.LevelSnapshot level) {
        Held c = checked;
        checked = null;
        if (cacheSize == 0 || c == null) {
            return;
        }
        String addr = join(level.address());
        // Fault seam (tests): the level is held with one entry fewer, its record and values unchanged.
        MustStrategy.LevelSnapshot kept = injected("cache-alter", addr, -1) ? level.withoutTop() : level;
        // Fault seam (tests): the level is held with another parent fingerprint.
        String parent = injected("cache-parent", addr, -1) ? otherFirstDigit(c.parentFp()) : c.parentFp();
        held.put(addr, new Held(c.r(), c.n(), c.fp(), parent, c.prefixHash(), c.text(), kept));
    }

    @Override
    public MustStrategy.LevelSnapshot cachedStart() {
        MustStrategy.LevelSnapshot s = start;
        start = null;
        return s;
    }

    /**
     * The deepest held level the assignment may start from: walking the target's proper prefixes from the top, each
     * must be held and agree with the chain (address, R, N, fingerprint), with its expected parent (the root's
     * fingerprint, then the level above's), with its published snapshot record's text, and with the text recomputed
     * from its held entries. The walk stops at the first prefix that does not; nothing below it is used.
     *
     * @return the number of prefixes the walk accepted, 0 for none
     */
    private int cacheWalk() {
        String expectedParent = run.get("fingerprint").getAsString();
        int accepted = 0;
        for (int i = 1; i < target.size(); i++) {
            String addr = join(target.subList(0, i));
            Held h = held.get(addr);
            JsonObject c = chain.get(i - 1);
            if (h == null || !c.get("address").getAsString().equals(addr) || h.r() != c.get("r").getAsInt()
                    || h.n() != c.get("n").getAsInt() || !h.fp().equals(c.get("fp").getAsString())
                    || !h.parentFp().equals(expectedParent)) {
                break;
            }
            Path snapFile = runDir.resolve("snap-" + addr + ".json");
            // Fault seam (tests): the record read as if it had been edited since the level was held.
            if (!Files.exists(snapFile) || injected("cache-snap", addr, -1)
                    || !h.text().equals(SplitCoordinator.readJson(snapFile).get("text").getAsString())) {
                break;
            }
            String recomputed = StackFingerprint.nodeText(h.parentFp(), addr, h.r(), h.prefixHash(),
                    strategy.viewOf(h.level()));
            if (!recomputed.equals(h.text())) {
                break;
            }
            accepted = i;
            expectedParent = h.fp();
        }
        return accepted;
    }

    /** Test seams: a fingerprint with its first hex digit changed, so that it differs whatever that digit was. */
    private static String otherFirstDigit(String fp) {
        return (fp.charAt(0) == '0' ? "1" : "0") + fp.substring(1);
    }

    /** An address dot-joined ({@code j} at depth 1). */
    static String join(List<Integer> address) {
        StringBuilder b = new StringBuilder();
        for (int x : address) {
            if (b.length() > 0) {
                b.append('.');
            }
            b.append(x);
        }
        return b.toString();
    }

    /** Parses a dot-joined address. */
    static List<Integer> parseAddress(String s) {
        List<Integer> out = new ArrayList<>();
        for (String x : s.split("\\.")) {
            out.add(Integer.parseInt(x));
        }
        return List.copyOf(out);
    }

    private static java.security.MessageDigest newDigest() {
        try {
            return java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
                        String address = a.has("address") ? a.get("address").getAsString()
                                : Integer.toString(a.get("item").getAsInt());
                        if (Files.exists(marker) || Files.exists(runDir.resolve("item-" + address + ".json"))) {
                            continue;
                        }
                        Files.createDirectories(marker.getParent());
                        SplitCoordinator.writeAtomically(marker, a);
                        currentItem = a.get("item").getAsInt();
                        currentAttempt = a.get("attempt").getAsInt();
                        // The target address and its ancestor chain; a depth-1 assignment has neither field.
                        target = parseAddress(address);
                        List<JsonObject> ch = new ArrayList<>();
                        if (a.has("chain")) {
                            a.getAsJsonArray("chain").forEach(x -> ch.add(x.getAsJsonObject()));
                        }
                        // Fault seams (tests): the first ancestor's R as given one too high or one too low, so that
                        // the rebuild's rule fires before it, or not at it.
                        for (String shift : List.of("chain-r-plus", "chain-r-minus")) {
                            if (!ch.isEmpty() && injected(shift, address, a.get("attempt").getAsInt())) {
                                JsonObject l = ch.get(0).deepCopy();
                                l.addProperty("r", l.get("r").getAsInt() + (shift.endsWith("plus") ? 1 : -1));
                                ch.set(0, l);
                            }
                        }
                        // Fault seams (tests): the first ancestor's address, N or fingerprint as given altered.
                        if (!ch.isEmpty()) {
                            int at = a.get("attempt").getAsInt();
                            JsonObject l = ch.get(0).deepCopy();
                            if (injected("chain-address", address, at)) {
                                l.addProperty("address", l.get("address").getAsString() + ".0");
                            }
                            if (injected("chain-n", address, at)) {
                                l.addProperty("n", l.get("n").getAsInt() + 1);
                            }
                            if (injected("chain-fp", address, at)) {
                                l.addProperty("fp", otherFirstDigit(l.get("fp").getAsString()));
                            }
                            ch.set(0, l);
                        }
                        chain = List.copyOf(ch);
                        if (chain.size() != target.size() - 1) {
                            throw new IllegalStateException("assignment " + f + ": chain of " + chain.size()
                                    + " for address " + address);
                        }
                        parentFp = run.get("fingerprint").getAsString();
                        rebuilding = target.size() > 1;
                        handed.clear();
                        start = null;
                        int hit = cacheSize == 0 ? 0 : cacheWalk();
                        if (hit > 0) {
                            // The assignment starts below its deepest accepted held level; the levels above it are
                            // neither replayed nor pushed, so none of their other children is handed out.
                            Held h = held.get(join(target.subList(0, hit)));
                            start = h.level();
                            parentFp = h.fp();
                            rebuilding = hit + 1 < target.size();
                            // The held level's entries (bottom first) and the child taken from it, for tests.
                            System.out.println("worker " + workerId + ": " + address + " starts below held "
                                    + join(target.subList(0, hit)) + " (entries " + h.level().variants() + ", child "
                                    + target.get(hit) + ")");
                            cacheHits++;
                            levelsSkipped += hit;
                            for (int i = 0; i < hit; i++) {
                                iterationsSkipped += chain.get(i).get("r").getAsInt();
                            }
                        }
                        if (hit == 0 && depth > 1) {
                            System.out.println("worker " + workerId + ": " + address
                                    + " starts from the root snapshot");
                        }
                        transcript = newDigest();
                        openOutcomes();
                        boolean afterItem0 = injected("after-item-0", address, currentAttempt);
                        if (afterItem0 || injected("delay", address, currentAttempt)) {
                            try {
                                while (afterItem0 && !Files.exists(runDir.resolve("item-0.json"))) {
                                    Thread.sleep(POLL_MILLIS);
                                }
                                Thread.sleep(DELAY_MILLIS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("worker interrupted in an injected delay", e);
                            }
                        }
                        if (injected("after-others", address, currentAttempt)) {
                            try {
                                while (!othersPublished()) {
                                    Thread.sleep(POLL_MILLIS);
                                }
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("worker interrupted in an injected wait", e);
                            }
                        }
                        if (injected("hang", address, currentAttempt)) {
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
                ? MustStrategy.create(1L, "build/test-results/jmc-report")
                : new MustStrategy(1L, "build/test-results/jmc-report", roles, visibleRoles, payloadRoles);
        boolean assertionsAsErr = worker.run.has("assertions_as_err")
                && worker.run.get("assertions_as_err").getAsBoolean();
        // Fault seam (tests): a strategy built with the other policy.
        strategy.setAssertionsAsErr(worker.injected("assertions-policy", -1, -1) != assertionsAsErr);
        if (strategy.summarisesAssertions() != assertionsAsErr) {
            // The policy the strategy actually runs with must be the run's, before any item runs.
            return startupFailure(runDir, worker, "the strategy " + (assertionsAsErr ? "does not summarise"
                    : "summarises") + " failed assertions, but the run " + (assertionsAsErr ? "does" : "does not"));
        }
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
            // A worker reports a full heap itself, as a failure that can be retried; the checker's own end as
            // incomplete would not reach the result of the split.
            System.setProperty(JmcModelChecker.HEAP_PROPERTY, "0");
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
            outcome = MpOutcome.ofFailure(strategy.failureKind(), MainWatch.seenBy(program), e);
            outOfMemory = outOfMemory(e);
        } catch (RuntimeException | Error e) {
            failure = e.toString();
            thrown = e;
            outcome = MpOutcome.ofFailure(strategy.failureKind(), MainWatch.seenBy(program), e);
            outOfMemory = outOfMemory(e);
        }
        if (worker.depth > 1) {
            System.out.println("worker " + workerId + ": level cache " + worker.cacheSize + ", " + worker.cacheHits
                    + " hits, " + worker.levelsSkipped + " levels and " + worker.iterationsSkipped
                    + " prefix iterations not replayed, " + worker.evictions + " evictions");
        }
        if (failure == null) {
            return 0;
        }
        if (worker.currentItem >= 0) {
            JsonObject fail = worker.envelopeBase();
            fail.addProperty("item", worker.currentItem);
            fail.addProperty("attempt", worker.currentAttempt);
            String failAddr = worker.target == null ? Integer.toString(worker.currentItem) : join(worker.target);
            if (worker.depth > 1) {
                fail.addProperty("address", failAddr);
            }
            if (outOfMemory) {
                // This JVM ran out of memory in the item: the coordinator retries the item once on another one.
                fail.addProperty("retryable", true);
            }
            writeFailMarker(runDir.resolve("fail-" + failAddr + "." + worker.currentAttempt + ".json"),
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

    /**
     * Writes the limits noted in this JVM so far, for the result of the run; called before each result of an item,
     * so that a result that counts has its limits. The file names the JVM, because a
     * restarted worker has the id of the dead one, whose committed results count.
     */
    private void writeLimits() {
        com.google.gson.JsonArray limits = new com.google.gson.JsonArray();
        CheckLimits.noted().forEach(limits::add);
        if (!limits.isEmpty()) {
            JsonObject file = new JsonObject();
            file.add("limits", limits);
            SplitCoordinator.writeAtomically(
                    runDir.resolve(LIMITS + workerId + "-" + ProcessHandle.current().pid() + ".json"), file);
        }
    }

    /** How the names of the files of {@link #writeLimits} begin. */
    private static final String LIMITS = "limits-w";

    /**
     * The limits that the workers of a run have noted.
     *
     * @param runDir the run directory
     * @return each limit once
     * @throws IOException if a file cannot be read
     */
    public static Set<String> limits(Path runDir) throws IOException {
        Set<String> limits = new java.util.TreeSet<>();
        try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(runDir, LIMITS + "*.json")) {
            for (Path file : files) {
                SplitCoordinator.readJson(file).getAsJsonArray("limits").forEach(l -> limits.add(l.getAsString()));
            }
        }
        return limits;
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
        return injected(kind, Integer.toString(item), attempt);
    }

    /** Whether the results of all items but the current one are published. */
    private boolean othersPublished() {
        int n = run.get("n").getAsInt();
        for (int j = 0; j < n; j++) {
            if (j != currentItem && !Files.exists(runDir.resolve("item-" + j + ".json"))) {
                return false;
            }
        }
        return true;
    }

    /** Whether the fault {@code kind:address:attempt} is injected (a dot-joined address; {@code j} at depth 1). */
    private boolean injected(String kind, String address, int attempt) {
        return faults.contains(kind + ":" + address + ":" + attempt);
    }
}
