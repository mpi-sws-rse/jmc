package org.mpi_sws.jmc.strategies.must.split;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.mpi_sws.jmc.strategies.mp.MainWatch;
import org.mpi_sws.jmc.strategies.mp.MpOutcome;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.summary.SetIndex;
import org.mpi_sws.jmc.mp.summary.SpecificationFile;
import org.mpi_sws.jmc.mp.summary.Summary;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.LongFunction;
import java.util.regex.Pattern;

/**
 * The coordinator of a split run: runs the root to the split boundary in its own JVM, describes the
 * run in {@code run.json}, starts {@code min(W, N)} long-lived worker JVMs ({@link SplitWorker}), hands out
 * the items {@code 0} up to {@code N − 1} one at a time (bottom entry first, the earliest branch: meant to
 * start the larger items early; sizes are not sorted), and merges the results.
 *
 * <p><b>Assignment.</b> Each worker has at most one outstanding assignment, published atomically as
 * {@code assigned/<j>.<a>.json} (item, attempt, worker, run id). A result counts only when {@code
 * item-<j>.json} exists (the worker's rename is the completion marker) and its envelope's run id,
 * fingerprint, item, attempt and worker equal the outstanding assignment's; a mismatching envelope is a
 * semantic failure. Each result is validated (names within the table, digests well-formed) and
 * committed once.
 *
 * <p><b>Failures.</b> A fail marker of any kind ({@code worker-<id>.fail.json}, {@code
 * fail-<j>.<a>.json}) aborts the run, never retried, except an item's retryable marker of attempt 0 (the worker
 * ran out of memory), which is set aside and handled as the process death that follows it. An aborting item
 * marker's reason names the item, attempt and worker and how many items were committed; the results that are
 * published when the marker is seen are committed first. A worker process that
 * exits with an outstanding assignment and neither its result nor a fail marker is a process death: the item is
 * retried exactly once (attempt 1, on a live worker or a restarted one; attempt 0 is first marked consumed, so no worker
 * executes it again); a second death of the same item aborts. A
 * worker that exits after publishing its result is restarted once (a fresh replay of the root); if it
 * exits again the run continues without it, and the result says so. When every item is committed the
 * coordinator writes {@code STOP} and waits for every worker to end; on abort it terminates them.
 *
 * <p><b>Merge.</b> Distinct complete and blocked graphs are the union of the outcome digests of root and
 * items, each item's digests added when it is committed (after its envelope, online object and every outcome
 * of its outcome file ({@link #itemOutcomes}) decoded); the file stays, as the outcomes stayed in the result before.
 * No file of the run is held as one string: results and outcome files are written and read as streams, so an
 * item's size is bounded by the heap, not by the 2^31-1 elements of one Java array; iterations, blocked iterations
 * and iterations with a failed assertion are summed; the summary lines are the root's, then the items' in the
 * order {@code N − 1} … {@code 0}, deduplicated on the line without its multiplicity (the first occurrence kept,
 * multiplicities summed) — the sequential run's export order.
 *
 * <p><b>Failed assertions</b> ({@link Config#assertionsAsErr()}): {@code run.json} carries
 * {@code "assertions_as_err":true}, the root's strategy and every worker's run with that policy (each refuses to
 * start otherwise), and a result counts its iterations with a failed assertion in {@code assertion_iterations}
 * (absent when 0; refused in a run without the policy or above the result's iterations). Only committed segments
 * are summed, so a root replayed in a worker and a failed attempt count nothing.
 *
 * <p><b>Timeout.</b> A run that reaches its deadline aborts, and its result is marked {@link Result#timedOut()}.
 * It carries the merge of the root and of the items committed by then, in the same order and with the same
 * deduplication, uncommitted items skipped: a subset of the complete run's summaries, each multiplicity at most the
 * complete run's. Its graph counts and maxima are not given. Any other abort carries no summaries. Each poll checks
 * the fail markers before the deadline, so a failure published by then aborts as that failure, not as a timeout.
 *
 * <p><b>Online check</b> (full mode; {@link Config#spec()}): {@code run.json} names the specification file
 * and its SHA-256, which also enters the fingerprint; every segment reports its {@code online} object,
 * validated before commit ({@code validateOnline}) and merged in the same order ({@link Online}).
 */
public final class SplitCoordinator {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    /** The root's graph part in the run directory (with a graph store). */
    public static final String ROOT_GRAPHS = "graphs-root.jsonl";

    /**
     * An item's graph part in the run directory: written by the worker before its result, for the attempt that
     * produced it.
     *
     * @param item the item index
     * @param attempt the attempt
     * @return the file name
     */
    public static String itemGraphs(int item, int attempt) {
        return itemGraphs(Integer.toString(item), attempt);
    }

    /**
     * {@link #itemGraphs(int, int)} for an address: dot-joined, {@code j} at depth 1.
     *
     * @param address the address
     * @param attempt the attempt
     * @return the file name
     */
    public static String itemGraphs(String address, int attempt) {
        return "graphs-" + address + "." + attempt + ".jsonl";
    }

    /**
     * An item's outcome file in the run directory: one line per iteration that did not end at a collision, in order, each
     * {@code {"blocked":<b>,"digest":"<hex>"}}; streamed by the worker while the item runs and renamed into place
     * before its result, so that neither side holds an item's outcomes in one piece.
     *
     * @param item the item index
     * @param attempt the attempt
     * @return the file name
     */
    public static String itemOutcomes(int item, int attempt) {
        return itemOutcomes(Integer.toString(item), attempt);
    }

    /**
     * {@link #itemOutcomes(int, int)} for an address: dot-joined, {@code j} at depth 1.
     *
     * @param address the address
     * @param attempt the attempt
     * @return the file name
     */
    public static String itemOutcomes(String address, int attempt) {
        return "outcomes-" + address + "." + attempt + ".jsonl";
    }

    /**
     * An item's sorted digest file in disk mode ({@link DigestFiles}): written by the worker beside the outcome file,
     * before its result.
     *
     * @param address the address
     * @param attempt the attempt
     * @return the file name
     */
    public static String itemDigests(String address, int attempt) {
        return "digests-" + address + "." + attempt + ".bin";
    }

    /**
     * Disk mode ({@code -Djmc.split.digests=disk} on the coordinator's JVM): the distinct graph counts are merged
     * from sorted digest files on disk ({@link DigestFiles}) instead of in-memory digest sets; {@code run.json}
     * then carries {@code "digests":"disk"} (absent otherwise, so that run.json is unchanged).
     */
    static boolean diskMode() {
        return "disk".equals(System.getProperty("jmc.split.digests"));
    }

    /** The prefix a retryable fail marker gets once its item has been requeued. */
    static final String RETRIED = "retried-";

    private SplitCoordinator() {}

    /**
     * What to run.
     *
     * @param programIdentity the program and configuration identity (class, arguments, model)
     * @param program main's body
     * @param roles the declared roles for export, or {@code null} to count only
     * @param visibleRoles the visible roles, or {@code null}
     * @param k the split threshold, at least 1
     * @param workers {@code W}, at least 1; {@code min(W, N)} worker JVMs start at once (one without an item
     *     would only replay the root and warm up), the other slots only to replace lost workers
     * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
     * @param runDir the run directory (created; must not hold a previous run)
     * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
     * @param reversedAssignment test seam: hand items out {@code N − 1 … 0} (an earlier assignment order) instead
     *     of the default {@code 0 … N − 1} (the merge order is the same either way)
     * @param liveness test seam: the probe that decides whether a worker process is still alive when its
     *     death is classified (default {@link Process#isAlive}); a test can delay or force the answer to
     *     reproduce an interleaving
     * @param spec the loaded specification for the online check (full mode), or {@code null}; needs
     *     {@code roles}
     * @param payloadRoles the invisible roles a visible payload may name; {@code null} exactly when
     *     {@code roles} is
     * @param graphsLimit with a graph store: the most graphs kept per segment (the root writes
     *     {@code graphs-root.jsonl} in the run directory, each item {@code graphs-<j>.<attempt>.jsonl}, see
     *     {@link GraphPart}); {@code null} for none; needs {@code roles}
     * @param assertionsAsErr whether a failed assertion in a process other than main stops that process only
     *     (status {@code err}) instead of failing the run; the root's strategy and every worker's run with it
     */
    public record Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                         int k, int workers, long timeoutSeconds, Path runDir,
                         BiFunction<Path, Integer, List<String>> workerCommand, boolean reversedAssignment,
                         java.util.function.Predicate<Process> liveness, SpecificationFile.Loaded spec,
                         List<String> payloadRoles, Long graphsLimit, boolean assertionsAsErr) {

        /**
         * A configuration in which a failed assertion fails the run.
         *
         * @param programIdentity the program and configuration identity (class, arguments, model)
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles, or {@code null}
         * @param k the split threshold, at least 1
         * @param workers {@code W}, the number of worker slots, at least 1
         * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
         * @param runDir the run directory
         * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
         * @param reversedAssignment test seam: hand items out {@code N − 1 … 0} instead of {@code 0 … N − 1}
         * @param liveness test seam: the probe that decides whether a worker process is still alive
         * @param spec the loaded specification for the online check, or {@code null}; needs {@code roles}
         * @param payloadRoles the invisible roles a visible payload may name; {@code null} exactly when
         *     {@code roles} is
         * @param graphsLimit the most graphs kept per segment with a graph store, or {@code null} for none
         */
        public Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                      int k, int workers, long timeoutSeconds, Path runDir,
                      BiFunction<Path, Integer, List<String>> workerCommand, boolean reversedAssignment,
                      java.util.function.Predicate<Process> liveness, SpecificationFile.Loaded spec,
                      List<String> payloadRoles, Long graphsLimit) {
            this(programIdentity, program, roles, visibleRoles, k, workers, timeoutSeconds, runDir, workerCommand,
                    reversedAssignment, liveness, spec, payloadRoles, graphsLimit, false);
        }

        /**
         * A configuration without a graph store.
         *
         * @param programIdentity the program and configuration identity (class, arguments, model)
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles, or {@code null}
         * @param k the split threshold, at least 1
         * @param workers {@code W}, the number of worker slots, at least 1
         * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
         * @param runDir the run directory
         * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
         * @param reversedAssignment test seam: hand items out {@code N − 1 … 0} instead of {@code 0 … N − 1}
         * @param liveness test seam: the probe that decides whether a worker process is still alive
         * @param spec the loaded specification for the online check, or {@code null}; needs {@code roles}
         * @param payloadRoles the invisible roles a visible payload may name; {@code null} exactly when
         *     {@code roles} is
         */
        public Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                      int k, int workers, long timeoutSeconds, Path runDir,
                      BiFunction<Path, Integer, List<String>> workerCommand, boolean reversedAssignment,
                      java.util.function.Predicate<Process> liveness, SpecificationFile.Loaded spec,
                      List<String> payloadRoles) {
            this(programIdentity, program, roles, visibleRoles, k, workers, timeoutSeconds, runDir, workerCommand,
                    reversedAssignment, liveness, spec, payloadRoles, null);
        }

        /**
         * A configuration whose visible payloads name no invisible role (no payload-nameable roles).
         *
         * @param programIdentity the program and configuration identity (class, arguments, model)
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles, or {@code null}
         * @param k the split threshold, at least 1
         * @param workers {@code W}, the number of worker slots, at least 1
         * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
         * @param runDir the run directory
         * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
         * @param reversedAssignment test seam: hand items out {@code N − 1 … 0} instead of {@code 0 … N − 1}
         * @param liveness test seam: the probe that decides whether a worker process is still alive
         * @param spec the loaded specification for the online check, or {@code null}; needs {@code roles}
         */
        public Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                      int k, int workers, long timeoutSeconds, Path runDir,
                      BiFunction<Path, Integer, List<String>> workerCommand, boolean reversedAssignment,
                      java.util.function.Predicate<Process> liveness, SpecificationFile.Loaded spec) {
            this(programIdentity, program, roles, visibleRoles, k, workers, timeoutSeconds, runDir, workerCommand,
                    reversedAssignment, liveness, spec, roles == null ? null : List.of());
        }

        /**
         * A configuration without an online check.
         *
         * @param programIdentity the program and configuration identity (class, arguments, model)
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles, or {@code null}
         * @param k the split threshold, at least 1
         * @param workers {@code W}, the number of worker slots, at least 1
         * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
         * @param runDir the run directory
         * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
         * @param reversedAssignment test seam: hand items out {@code N − 1 … 0} instead of {@code 0 … N − 1}
         * @param liveness test seam: the probe that decides whether a worker process is still alive
         */
        public Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                      int k, int workers, long timeoutSeconds, Path runDir,
                      BiFunction<Path, Integer, List<String>> workerCommand, boolean reversedAssignment,
                      java.util.function.Predicate<Process> liveness) {
            this(programIdentity, program, roles, visibleRoles, k, workers, timeoutSeconds, runDir, workerCommand,
                    reversedAssignment, liveness, null);
        }

        /**
         * A configuration with the given assignment order and the default liveness probe.
         *
         * @param programIdentity the program and configuration identity (class, arguments, model)
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles, or {@code null}
         * @param k the split threshold, at least 1
         * @param workers {@code W}, the number of worker slots, at least 1
         * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
         * @param runDir the run directory
         * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
         * @param reversedAssignment test seam: hand items out {@code N − 1 … 0} instead of {@code 0 … N − 1}
         */
        public Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                      int k, int workers, long timeoutSeconds, Path runDir,
                      BiFunction<Path, Integer, List<String>> workerCommand, boolean reversedAssignment) {
            this(programIdentity, program, roles, visibleRoles, k, workers, timeoutSeconds, runDir, workerCommand,
                    reversedAssignment, Process::isAlive);
        }

        /**
         * A configuration with the default assignment order {@code 0 … N − 1}.
         *
         * @param programIdentity the program and configuration identity (class, arguments, model)
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles, or {@code null}
         * @param k the split threshold, at least 1
         * @param workers {@code W}, the number of worker slots, at least 1
         * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
         * @param runDir the run directory
         * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
         */
        public Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                      int k, int workers, long timeoutSeconds, Path runDir,
                      BiFunction<Path, Integer, List<String>> workerCommand) {
            this(programIdentity, program, roles, visibleRoles, k, workers, timeoutSeconds, runDir, workerCommand,
                    false);
        }

        /**
         * Checks the arguments.
         *
         * @param programIdentity the program and configuration identity (class, arguments, model)
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles, or {@code null}
         * @param k the split threshold, at least 1
         * @param workers {@code W}, the number of worker slots, at least 1
         * @param timeoutSeconds the bound for the root's run, for each worker's run, and for the whole run
         * @param runDir the run directory
         * @param workerCommand the command line that starts worker {@code id} on {@code runDir}
         * @param reversedAssignment test seam: hand items out {@code N − 1 … 0} instead of {@code 0 … N − 1}
         * @param liveness test seam: the probe that decides whether a worker process is still alive
         * @param spec the loaded specification for the online check, or {@code null}; needs {@code roles}
         * @param payloadRoles the invisible roles a visible payload may name; {@code null} exactly when
         *     {@code roles} is
         * @param graphsLimit the most graphs kept per segment with a graph store, or {@code null} for none
         * @param assertionsAsErr whether a failed assertion in a process other than main stops that process only
         */
        public Config {
            Objects.requireNonNull(programIdentity);
            Objects.requireNonNull(program);
            Objects.requireNonNull(runDir);
            Objects.requireNonNull(workerCommand);
            Objects.requireNonNull(liveness);
            if (k < 1 || workers < 1) {
                throw new IllegalArgumentException("K and W must be at least 1, were " + k + " and " + workers);
            }
            if (spec != null && roles == null) {
                throw new IllegalArgumentException("the online check needs the roles");
            }
            if ((roles == null) != (payloadRoles == null)) {
                throw new IllegalArgumentException("roles and payload-nameable roles are given together or not at all");
            }
            if (graphsLimit != null && (roles == null || graphsLimit < 0)) {
                throw new IllegalArgumentException("a graph store needs the roles and a limit of at least 0");
            }
        }
    }

    /**
     * The merged result.
     *
     * @param split whether the root reached the boundary (otherwise the run is the sequential run)
     * @param r the root's finished iterations
     * @param n the items
     * @param distinctComplete distinct complete graphs
     * @param distinctBlocked distinct blocked graphs
     * @param ran iterations over root and items
     * @param blockedIterations blocked iterations over root and items
     * @param summaryLines the merged summary lines (no header); {@code null} without export, and for an aborted
     *     run that did not time out; for a timed-out run, the merge over the root and the committed items
     * @param itemIterations per item index, its iterations (the item-size distribution); for a timed-out run,
     *     the committed items only
     * @param workersLost workers that died twice and were not replaced
     * @param failure the abort reason, or {@code null} if the run completed
     * @param exploreNanos wall time from the root's start to the last committed result (to the root's end
     *     without a split; to the abort for an aborted run)
     * @param workerPeakRssKb the largest worker peak RSS carried by a committed result (the worker JVM's
     *     peak when it published it), -1 for none
     * @param maxima the graph-shape maxima over the root and every committed result, each carrying its
     *     worker JVM's maxima at publication (keys of {@code SplitWorker.MAXIMA}); empty for an aborted
     *     run
     * @param online the merged online check, {@code null} without one
     * @param outcome how an aborted run ended (a program failure, a refusal, or incomplete); {@code null} if
     *     the run completed
     * @param timedOut whether the run aborted because it reached its deadline; then {@code ran},
     *     {@code blockedIterations}, {@code summaryLines} and {@code itemIterations} cover the root and the
     *     committed items, and the distinct graph counts are those of the same segments
     * @param addresses the committed addresses (dot-joined) in the sequential pre-order, the root excluded; at
     *     depth 1 the committed items {@code N − 1} … {@code 0}; empty for a run that did not reach the merge
     * @param uncommitted for a timed-out run, the created addresses not committed, in the sequential pre-order;
     *     empty otherwise
     * @param assertionIterations iterations over root and items in which a failed assertion stopped a process
     *     (with {@link Config#assertionsAsErr()}); for a timed-out run, over the root and the committed items; 0 for
     *     any other aborted run
     */
    public record Result(boolean split, int r, int n, int distinctComplete, int distinctBlocked, int ran,
                         int blockedIterations, List<String> summaryLines, Map<Integer, Integer> itemIterations,
                         int workersLost, String failure, long exploreNanos, long workerPeakRssKb,
                         Map<String, Long> maxima, Online online, MpOutcome outcome, boolean timedOut,
                         List<String> addresses, List<String> uncommitted, int assertionIterations) {

        /**
         * A result without failed assertions.
         *
         * @param split whether the root reached the boundary
         * @param r the root's finished iterations
         * @param n the items
         * @param distinctComplete distinct complete graphs
         * @param distinctBlocked distinct blocked graphs
         * @param ran iterations over root and items
         * @param blockedIterations blocked iterations over root and items
         * @param summaryLines the merged summary lines, or {@code null}
         * @param itemIterations per item index, its iterations
         * @param workersLost workers that died twice and were not replaced
         * @param failure the abort reason, or {@code null}
         * @param exploreNanos wall time to the last committed result
         * @param workerPeakRssKb the largest worker peak RSS, -1 for none
         * @param maxima the graph-shape maxima
         * @param online the merged online check, or {@code null}
         * @param outcome how an aborted run ended, or {@code null}
         * @param timedOut whether the run reached its deadline
         * @param addresses the committed addresses in the sequential pre-order
         * @param uncommitted for a timed-out run, the created addresses not committed
         */
        public Result(boolean split, int r, int n, int distinctComplete, int distinctBlocked, int ran,
                      int blockedIterations, List<String> summaryLines, Map<Integer, Integer> itemIterations,
                      int workersLost, String failure, long exploreNanos, long workerPeakRssKb,
                      Map<String, Long> maxima, Online online, MpOutcome outcome, boolean timedOut,
                      List<String> addresses, List<String> uncommitted) {
            this(split, r, n, distinctComplete, distinctBlocked, ran, blockedIterations, summaryLines, itemIterations,
                    workersLost, failure, exploreNanos, workerPeakRssKb, maxima, online, outcome, timedOut, addresses,
                    uncommitted, 0);
        }

        /**
         * A result without addresses (a run that did not reach the merge).
         *
         * @param split whether the root reached the boundary
         * @param r the root's finished iterations
         * @param n the items
         * @param distinctComplete distinct complete graphs
         * @param distinctBlocked distinct blocked graphs
         * @param ran iterations over root and items
         * @param blockedIterations blocked iterations over root and items
         * @param summaryLines the merged summary lines, or {@code null}
         * @param itemIterations per item index, its iterations
         * @param workersLost workers that died twice and were not replaced
         * @param failure the abort reason, or {@code null}
         * @param exploreNanos wall time to the last committed result
         * @param workerPeakRssKb the largest worker peak RSS, -1 for none
         * @param maxima the graph-shape maxima
         * @param online the merged online check, or {@code null}
         * @param outcome how an aborted run ended, or {@code null}
         * @param timedOut whether the run reached its deadline
         */
        public Result(boolean split, int r, int n, int distinctComplete, int distinctBlocked, int ran,
                      int blockedIterations, List<String> summaryLines, Map<Integer, Integer> itemIterations,
                      int workersLost, String failure, long exploreNanos, long workerPeakRssKb,
                      Map<String, Long> maxima, Online online, MpOutcome outcome, boolean timedOut) {
            this(split, r, n, distinctComplete, distinctBlocked, ran, blockedIterations, summaryLines, itemIterations,
                    workersLost, failure, exploreNanos, workerPeakRssKb, maxima, online, outcome, timedOut, List.of(),
                    List.of());
        }
    }

    /**
     * The merged online check of a split run: exact against the sequential run except
     * {@code firstMissWallMs}.
     *
     * @param miss whether a committed segment (or the root) has an uncovered graph
     * @param uncoveredTotal Σ of the segments' uncovered graphs; {@code null} for an aborted run
     * @param uncoveredDistinct the size of the union of their uncovered lines; {@code null} for an aborted run
     * @param firstMissIteration the first miss's position in the sequential order (the root, then items
     *     {@code N − 1} … {@code 0}): its segment's offset plus its local position; 0 for none; -1 when an
     *     aborted run left a segment before it uncommitted
     * @param witness the first miss's line ({@code toJson(1)}), {@code null} for none
     * @param answer its answer, {@code NoSig} or {@code NotFound}, {@code null} for none
     * @param firstMissWallMs the earliest miss in wall time, from the coordinator's exploration start; -1 for none
     * @param lookups queries over the committed segments
     * @param found of those, covered
     * @param notFound of those, signature held but not covered
     * @param noSig of those, no summary with the signature
     */
    public record Online(boolean miss, Long uncoveredTotal, Integer uncoveredDistinct, int firstMissIteration,
                         String witness, String answer, long firstMissWallMs, long lookups, long found,
                         long notFound, long noSig) {}

    /** One worker slot. */
    private static final class Slot {
        final int id;
        Process process;
        int restarts;
        boolean lost;
        int item = -1;
        int attempt = -1;
        /** The outstanding assignment's address ({@code [item]} at depth 1); {@code null} for none. */
        List<Integer> address;

        Slot(int id) {
            this.id = id;
        }
    }

    /**
     * Runs the split run.
     *
     * @param config what to run
     * @return the merged result; an aborted run has {@link Result#failure()} set
     * @throws IOException if the run directory cannot be prepared
     */
    public static Result run(Config config) throws IOException {
        return run(config, 0, 1);
    }

    /**
     * Runs the split run with recursive splitting: an item p splits again at its first item-local iteration
     * boundary with age(p) ≥ τ·s, s ≥ 2 and |p| &lt; D; depth 1 is {@link #run(Config)}.
     *
     * @param config what to run
     * @param tau τ, at least 0
     * @param depth D, at least 1
     * @return the merged result; an aborted run has {@link Result#failure()} set
     * @throws IOException if the run directory cannot be prepared
     */
    public static Result run(Config config, int tau, int depth) throws IOException {
        return run(config, tau, depth, SplitWorker.DEFAULT_CACHE);
    }

    /**
     * As {@link #run(Config, int, int)}, with the size of each worker's level cache: a worker keeps up to that many
     * re-split snapshots it has checked (least recently used evicted first) and starts a later assignment below the
     * deepest one that still agrees with the assignment's chain and its records, instead of replaying the prefixes
     * above it. The cache changes no result, only the work a worker repeats; 0 turns it off. The size bounds the
     * number of levels held, not their bytes (a level keeps its entries' graphs and what they reference).
     *
     * @param config what to run
     * @param tau τ, at least 0
     * @param depth D, at least 1
     * @param cache the most levels a worker holds, at least 0 (inert at depth 1)
     * @return the merged result; an aborted run has {@link Result#failure()} set
     * @throws IOException if the run directory cannot be prepared
     */
    public static Result run(Config config, int tau, int depth, int cache) throws IOException {
        if (tau < 0 || depth < 1 || cache < 0) {
            throw new IllegalArgumentException("tau and cache must be at least 0 and depth at least 1, were " + tau
                    + ", " + cache + " and " + depth);
        }
        Path dir = config.runDir();
        Files.createDirectories(dir.resolve("assigned"));
        if (Files.exists(dir.resolve("run.json"))) {
            throw new IOException(dir + " already holds a run");
        }
        long startNanos = System.nanoTime();
        long startMillis = System.currentTimeMillis();
        String specHash = null;
        if (config.spec() != null) {
            SpecificationFile.Loaded given = config.spec();
            // The snapshot is checked against what the loaded file was accepted with: its visible roles, model
            // and (minor 1) roles; a minor-0 file has no roles to compare.
            SpecSnapshot snap = snapshotSpec(given.path(), dir, "coordinator", new SpecificationFile.Expected(
                    given.visible(), given.model(), given.roles() == null ? List.of() : given.roles()));
            if (!snap.loaded().visible().equals(given.visible())
                    || !java.util.Objects.equals(snap.loaded().roles(), given.roles())
                    || snap.loaded().lines() != given.lines() || snap.loaded().duplicates() != given.duplicates()) {
                throw new IOException("specification " + given.path() + " changed since it was loaded");
            }
            specHash = snap.sha256();
            config = new Config(config.programIdentity(), config.program(), config.roles(), config.visibleRoles(),
                    config.k(), config.workers(), config.timeoutSeconds(), config.runDir(), config.workerCommand(),
                    config.reversedAssignment(), config.liveness(), snap.loaded(), config.payloadRoles(),
                    config.graphsLimit(), config.assertionsAsErr());
        }
        Root root = runRoot(config, rootIdentity(fingerprintProgram(config.programIdentity(), specHash), tau, depth));
        if (root.failure != null) {
            return new Result(root.split, root.rootIterations, root.entries, 0, 0, 0, 0, null, Map.of(), 0,
                    root.failure, System.nanoTime() - startNanos, -1, Map.of(),
                    mergeOnline(config, root, Map.of(), Set.of(), false, startMillis), root.outcome, false);
        }
        Set<String> complete = new HashSet<>();
        Set<String> blocked = new HashSet<>();
        DigestStore store = root.split && diskMode() ? new DigestStore(dir) : null;
        if (store != null) {
            store.addRoot(root.outcomes);
        } else {
            for (ItemResult.Outcome o : root.outcomes) {
                (o.blocked() ? blocked : complete).add(o.digest());
            }
        }
        if (!root.split) {
            return new Result(false, root.rootIterations, 0, complete.size(), blocked.size(), root.iterations,
                    root.blocked, root.summaryLines, Map.of(), 0, null, System.nanoTime() - startNanos, -1,
                    root.maxima, mergeOnline(config, root, Map.of(), Set.of(), true, startMillis), null, false,
                    List.of(), List.of(), root.assertions);
        }
        String runId = UUID.randomUUID().toString();
        JsonObject runJson = new JsonObject();
        runJson.addProperty("run", runId);
        runJson.addProperty("program", config.programIdentity());
        runJson.addProperty("k", config.k());
        if (depth > 1) {
            // τ and D beside K; absent at depth 1, so that a depth-1 run.json is unchanged.
            runJson.addProperty("tau", tau);
            runJson.addProperty("depth", depth);
            if (cache != SplitWorker.DEFAULT_CACHE) {
                // Absent at the default, so that such a run.json is unchanged.
                runJson.addProperty("cache", cache);
            }
        }
        runJson.addProperty("r", root.rootIterations);
        runJson.addProperty("n", root.entries);
        runJson.addProperty("fingerprint", root.fingerprint);
        JsonObject names = new JsonObject();
        root.view.names().forEach(names::addProperty);
        runJson.add("names", names);
        runJson.addProperty("nextId", root.view.nextId());
        // Built in a helper, with no local here, so that nothing in this frame keeps it once run.json is written.
        runJson.add("transcript", transcriptJson(root.outcomes));
        if (root.summaryLines != null) {
            JsonArray lines = new JsonArray();
            root.summaryLines.forEach(lines::add);
            runJson.add("summaries", lines);
        }
        runJson.addProperty("timeoutSeconds", config.timeoutSeconds());
        runJson.addProperty("summarise", config.roles() != null);
        if (config.assertionsAsErr()) {
            // Absent when off, so that run.json is unchanged without the option.
            runJson.addProperty("assertions_as_err", true);
        }
        if (store != null) {
            // Absent when off, so that run.json is unchanged without disk mode.
            runJson.addProperty("digests", "disk");
        }
        if (config.graphsLimit() != null) {
            runJson.addProperty("graphs", config.graphsLimit());
        }
        if (config.spec() != null) {
            JsonObject spec = new JsonObject();
            spec.addProperty("path", config.spec().path().toAbsolutePath().toString());
            spec.addProperty("sha256", specHash);
            runJson.add("spec", spec);
        }
        writeAtomically(dir.resolve("run.json"), runJson);
        // The root's transcript is in the unions and in run.json; neither in-memory copy is kept any longer.
        List<WeakReference<Object>> released =
                List.of(new WeakReference<>(runJson.remove("transcript")), new WeakReference<>(root.outcomes));
        root.outcomes = List.of();
        java.util.function.Consumer<List<WeakReference<Object>>> probe = transcriptReleaseProbe;
        if (probe != null) {
            probe.accept(released);
        }

        Map<List<Integer>, Committed> committed = new java.util.HashMap<>();
        // The distinct summary lines, merged at each commit (the root's first); null when the run does not export.
        SummaryMerge summaries = null;
        if (root.summaryLines != null) {
            summaries = new SummaryMerge();
            String bad = summaries.add(null, root.summaryLines);
            if (bad != null) {
                throw new IllegalStateException(bad);
            }
        }
        int[] lostOut = new int[1];
        long[] lastCommitOut = {System.nanoTime()};
        Checks checks = new Checks(config.spec(), startMillis, config.assertionsAsErr());
        Unions unions = new Unions(complete, blocked, store);
        MpOutcome[] outcome = {MpOutcome.INCOMPLETE};
        boolean[] timedOut = {false};
        String failure = dispatch(config, dir, runId, root, committed, summaries, lostOut, lastCommitOut, checks,
                unions, outcome, timedOut, tau, depth);
        sweepSpecSnapshots(dir);
        sweepWorkerDigestScratch(dir);
        int lost = lostOut[0];
        if (failure != null) {
            Online online = mergeOnline(config, root, committed, unions.uncovered(), false, startMillis);
            if (!timedOut[0]) {
                return new Result(true, root.rootIterations, root.entries, 0, 0, 0, 0, null, Map.of(), lost,
                        failure, System.nanoTime() - startNanos, -1, Map.of(), online, outcome[0], false);
            }
            Merged m = mergeCommitted(root, committed, summaries);
            return new Result(true, root.rootIterations, root.entries, (int) unions.distinctComplete(),
                    (int) unions.distinctBlocked(), m.ran(),
                    m.blocked(), m.lines(), m.sizes(), lost, failure, System.nanoTime() - startNanos,
                    workerPeakRss(committed), Map.of(), online, outcome[0], true, committedOrder(root, committed),
                    uncommittedOrder(root, committed), m.assertions());
        }
        Merged m = mergeCommitted(root, committed, summaries);
        int ran = m.ran();
        int blockedIterations = m.blocked();
        Map<Integer, Integer> sizes = m.sizes();
        List<String> lines = m.lines();
        long workerRss = -1;
        Map<String, Long> maxima = new TreeMap<>(root.maxima);
        for (Committed c : committed.values()) {
            workerRss = Math.max(workerRss, c.peakRssKb());
            for (int i = 0; i < SplitWorker.MAXIMA.size(); i++) {
                maxima.merge(SplitWorker.MAXIMA.get(i), c.maxima()[i], Math::max);
            }
        }
        return new Result(true, root.rootIterations, root.entries, (int) unions.distinctComplete(),
                (int) unions.distinctBlocked(), ran,
                blockedIterations, lines,
                sizes, lost, null, lastCommitOut[0] - startNanos, workerRss, maxima,
                mergeOnline(config, root, committed, unions.uncovered(), true, startMillis), null, false,
                committedOrder(root, committed), List.of(), m.assertions());
    }

    /**
     * Every address created so far in the sequential pre-order, the root excluded: items N − 1 … 0, each
     * followed (when committed as a split result) by its children, highest index first, recursively. An uncommitted
     * address is included (a gap); its children, unknown, are not. At depth 1: {@code [N − 1]} … {@code [0]}.
     */
    static List<List<Integer>> preOrder(int entries, Map<List<Integer>, Committed> committed) {
        List<List<Integer>> out = new ArrayList<>();
        for (int j = entries - 1; j >= 0; j--) {
            visit(List.of(j), committed, out);
        }
        return out;
    }

    private static void visit(List<Integer> p, Map<List<Integer>, Committed> committed, List<List<Integer>> out) {
        out.add(p);
        Committed env = committed.get(p);
        if (env == null || env.splitN() < 0) {
            return;
        }
        int n = env.splitN();
        for (int i = n - 1; i >= 0; i--) {
            List<Integer> c = new ArrayList<>(p);
            c.add(i);
            visit(List.copyOf(c), committed, out);
        }
    }

    /** The created but uncommitted addresses, dot-joined, in the sequential pre-order (a timed-out run's gaps). */
    private static List<String> uncommittedOrder(Root root, Map<List<Integer>, Committed> committed) {
        List<String> out = new ArrayList<>();
        for (List<Integer> p : preOrder(root.entries, committed)) {
            if (!committed.containsKey(p)) {
                out.add(SplitWorker.join(p));
            }
        }
        return List.copyOf(out);
    }

    /** The committed addresses, dot-joined, in the sequential pre-order. */
    private static List<String> committedOrder(Root root, Map<List<Integer>, Committed> committed) {
        List<String> out = new ArrayList<>();
        for (List<Integer> p : preOrder(root.entries, committed)) {
            if (committed.containsKey(p)) {
                out.add(SplitWorker.join(p));
            }
        }
        return List.copyOf(out);
    }

    /**
     * The merge of the root and the committed items.
     *
     * @param ran iterations over the root and the committed items
     * @param blocked blocked iterations over the same
     * @param sizes per committed item, its iterations
     * @param lines the merged summary lines, {@code null} without export
     * @param assertions iterations with a failed assertion over the same
     */
    private record Merged(int ran, int blocked, Map<Integer, Integer> sizes, List<String> lines, int assertions) {}

    /**
     * Merges the root and the committed items in the sequential order (the root, then items {@code N − 1} …
     * {@code 0}), skipping an item that is not committed. The summary lines were merged at each commit
     * ({@link SummaryMerge}: deduplicated on the line without its multiplicity, listed in the order of first
     * occurrence in this sequential order, the multiplicities summed).
     */
    private static Merged mergeCommitted(Root root, Map<List<Integer>, Committed> committed,
                                         SummaryMerge summaries) {
        int ran = root.iterations;
        int blockedIterations = root.blocked;
        int assertions = root.assertions;
        Map<Integer, Integer> sizes = new TreeMap<>();
        // The sequential pre-order; a re-split item's own segment is its prefix.
        for (List<Integer> p : preOrder(root.entries, committed)) {
            Committed env = committed.get(p);
            if (env == null) {
                continue;
            }
            ran += env.iterations();
            blockedIterations += env.blockedIterations();
            assertions += env.assertions();
            if (p.size() == 1) {
                // The item-size distribution: a depth-1 item's own segment (its prefix, if it split again).
                sizes.put(p.get(0), env.iterations());
            }
        }
        List<String> lines = summaries == null ? null : summaries.lines();
        return new Merged(ran, blockedIterations, sizes, lines, assertions);
    }

    /** The largest worker peak RSS carried by a committed result, -1 for none. */
    private static long workerPeakRss(Map<List<Integer>, Committed> committed) {
        long rss = -1;
        for (Committed c : committed.values()) {
            rss = Math.max(rss, c.peakRssKb());
        }
        return rss;
    }

    /**
     * The fingerprint's program identity: the program's, plus the specification's SHA-256 when the run
     * checks online, so a worker that loaded another file cannot match.
     *
     * @param program the program and configuration identity
     * @param specHash the specification file's SHA-256, or {@code null}
     * @return the identity the fingerprint covers
     */
    /**
     * The root fingerprint's program identity: under recursive splitting it also binds τ and D (and names the
     * node fingerprint layout {@link StackFingerprint#NODE_VERSION}); at depth 1 it is the identity unchanged, so the
     * root fingerprint is the same as without recursive splitting.
     *
     * @param identity the program identity ({@link #fingerprintProgram})
     * @param tau τ
     * @param depth D
     * @return the identity the root fingerprint hashes
     */
    static String rootIdentity(String identity, int tau, int depth) {
        return depth > 1 ? identity + "|" + StackFingerprint.NODE_VERSION + " tau " + tau + " D " + depth : identity;
    }

    static String fingerprintProgram(String program, String specHash) {
        return specHash == null ? program : program + "|spec:" + specHash;
    }

    /** The hex SHA-256 of some bytes. */
    private static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * A specification loaded from one read of its bytes, with those bytes' SHA-256.
     *
     * @param sha256 the digest of the bytes the index was built from
     * @param loaded the specification, its path the original file
     */
    record SpecSnapshot(String sha256, SpecificationFile.Loaded loaded) {}

    /**
     * Reads a specification's bytes once, hashes them, and loads that same snapshot (through a private copy
     * in the run directory, deleted afterwards), so that the digest and the index cannot come from different
     * file contents.
     *
     * @param file the specification
     * @param runDir the run directory, for the private copy
     * @param owner a name for the copy ({@code coordinator} or {@code worker-<id>})
     * @param expected what the program declares (or what the file was first accepted with)
     * @return the snapshot
     * @throws IOException if the file cannot be read
     * @throws IllegalArgumentException if the file is refused
     */
    static SpecSnapshot snapshotSpec(Path file, Path runDir, String owner, SpecificationFile.Expected expected)
            throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        Path copy = runDir.resolve("spec-" + owner + "-" + UUID.randomUUID() + ".snapshot");
        Files.write(copy, bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
        try {
            SpecificationFile.Loaded l = SpecificationFile.load(copy, expected);
            return new SpecSnapshot(sha256(bytes), new SpecificationFile.Loaded(file, l.program(), l.size(),
                    l.tool(), l.model(), l.visible(), l.roles(), l.lines(), l.duplicates(), l.index()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(String.valueOf(e.getMessage()).replace(copy.toString(),
                    file.toString()), e);
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    /**
     * Deletes the private specification copies left in the run directory by workers that were killed
     * between writing and deleting them; called once every worker has ended.
     */
    private static void sweepSpecSnapshots(Path runDir) throws IOException {
        try (java.util.stream.Stream<Path> files = Files.list(runDir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String name = f.getFileName().toString();
                if (name.startsWith("spec-") && name.endsWith(".snapshot")) {
                    Files.deleteIfExists(f);
                }
            }
        }
    }

    /**
     * Disk mode: deletes the workers' scratch directories ({@code digests-tmp-w<id>}) and unfinished digest files
     * ({@code digests-*.bin.tmp}), which a worker killed mid-item (timeout, abort, lost worker) leaves behind.
     * Called after dispatch, when no worker is alive; a committed item's digest file is neither.
     */
    private static void sweepWorkerDigestScratch(Path runDir) throws IOException {
        List<Path> dirs = new ArrayList<>();
        try (java.util.stream.Stream<Path> files = Files.list(runDir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String name = f.getFileName().toString();
                if (name.startsWith("digests-tmp-w") && Files.isDirectory(f)) {
                    dirs.add(f);
                } else if (name.startsWith("digests-") && name.endsWith(".bin.tmp") && Files.isRegularFile(f)) {
                    Files.deleteIfExists(f);
                }
            }
        }
        for (Path d : dirs) {
            try (java.util.stream.Stream<Path> files = Files.list(d)) {
                for (Path f : (Iterable<Path>) files::iterator) {
                    Files.deleteIfExists(f);
                }
            }
            Files.deleteIfExists(d);
        }
    }

    /**
     * Merges the online check over the root and the committed results, in the sequential order (the
     * root, then items {@code N − 1} … {@code 0}).
     *
     * @param complete whether every item was committed (otherwise the totals are not given)
     * @return the merge, {@code null} without an online check
     */
    private static Online mergeOnline(Config config, Root root, Map<List<Integer>, Committed> committed,
                                      Set<String> itemLines, boolean complete,
                                      long startMillis) {
        if (config.spec() == null) {
            return null;
        }
        List<MustStrategy.Online> segments = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        if (root.online != null) {
            segments.add(root.online);
            sizes.add(root.iterations);
        }
        // A gap (a missing root segment or an uncommitted item) ends the prefix whose positions are exact.
        int gapAt = root.online != null ? -1 : 0;
        for (List<Integer> p : preOrder(root.entries, committed)) {
            Committed env = committed.get(p);
            if (env == null) {
                if (gapAt < 0) {
                    gapAt = segments.size();
                }
                continue;
            }
            segments.add(env.online());
            sizes.add(env.iterations());
        }
        long total = 0;
        Set<String> lines = new HashSet<>();
        long lookups = 0;
        long found = 0;
        long notFound = 0;
        long noSig = 0;
        long earliest = Long.MAX_VALUE;
        int firstIteration = 0;
        String witness = null;
        String answer = null;
        long offset = 0;
        for (int i = 0; i < segments.size(); i++) {
            MustStrategy.Online o = segments.get(i);
            total += o.uncovered();
            lines.addAll(o.lines());
            lookups += o.lookups();
            found += o.found();
            notFound += o.notFound();
            noSig += o.noSig();
            if (o.firstLocal() > 0) {
                earliest = Math.min(earliest, o.firstAtMs());
                if (witness == null) {
                    witness = o.witness();
                    answer = o.answer();
                    firstIteration = gapAt >= 0 && i >= gapAt ? -1 : (int) (offset + o.firstLocal());
                }
            }
            offset += sizes.get(i);
        }
        lines.addAll(itemLines);
        boolean miss = witness != null;
        return new Online(miss, complete ? total : null, complete ? lines.size() : null, firstIteration, witness,
                answer, miss ? Math.max(0, earliest - startMillis) : -1, lookups, found, notFound, noSig);
    }

    /**
     * A result's {@code online} object, already validated, without its uncovered lines: those go to the run's
     * {@link Unions#uncovered} at commit, so the kept object does not grow with the result.
     */
    private static MustStrategy.Online onlineOf(JsonObject x) {
        return new MustStrategy.Online(x.get("uncovered").getAsLong(), List.of(), x.get("first_local").getAsInt(),
                x.get("witness").isJsonNull() ? null : x.get("witness").getAsString(),
                x.get("answer").isJsonNull() ? null : x.get("answer").getAsString(),
                x.get("first_at_ms").getAsLong(), x.get("lookups").getAsLong(), x.get("found").getAsLong(),
                x.get("not_found").getAsLong(), x.get("no_sig").getAsLong());
    }

    /**
     * What the validation of a result needs beyond its assignment.
     *
     * @param spec the specification, {@code null} without an online check
     * @param startMillis the run's start (for the online timestamp check)
     * @param assertionsAsErr whether the run summarises failed assertions (a result may then count them)
     */
    private record Checks(SpecificationFile.Loaded spec, long startMillis, boolean assertionsAsErr) {

        /** Checks for a run in which a failed assertion fails the run. */
        Checks(SpecificationFile.Loaded spec, long startMillis) {
            this(spec, startMillis, false);
        }
    }

    /** A result's distinct uncovered lines, from its validated {@code online} object. */
    private static List<String> onlineLines(JsonObject x) {
        List<String> lines = new ArrayList<>();
        for (JsonElement e : x.getAsJsonArray("lines")) {
            lines.add(e.getAsString());
        }
        return lines;
    }

    /** A result's count of iterations with a failed assertion; absent when 0. */
    static final String ASSERTION_ITERATIONS = "assertion_iterations";

    /**
     * Checks a result's count of iterations with a failed assertion: absent (0), or an integer from 0 to the
     * result's iterations, and only in a run that summarises failed assertions.
     *
     * @return {@code null} if valid, else the reason
     */
    private static String validateAssertions(JsonObject env, boolean assertionsAsErr) {
        if (!env.has(ASSERTION_ITERATIONS)) {
            return null;
        }
        if (!assertionsAsErr) {
            return "the result counts failed assertions, but the run fails at the first one";
        }
        if (!integral(env.get(ASSERTION_ITERATIONS), 0) || !integral(env.get("iterations"), 0)
                || env.get(ASSERTION_ITERATIONS).getAsLong() > env.get("iterations").getAsLong()) {
            return "the result's assertion count is not an integer from 0 to its iterations";
        }
        return null;
    }

    /** A result's count of iterations that ended at a collision and so have no outcome; absent when 0. */
    static final String COLLISIONS = "collisions";

    /**
     * Checks a result's count of collisions: absent (0), or an integer from 0 to the result's blocked iterations.
     *
     * @return {@code null} if valid, else the reason
     */
    private static String validateCollisions(JsonObject env) {
        if (env.has(COLLISIONS) && (!integral(env.get(COLLISIONS), 0) || !integral(env.get("blockedIterations"), 0)
                || env.get(COLLISIONS).getAsLong() > env.get("blockedIterations").getAsLong())) {
            return "the result's collision count is not an integer from 0 to its blocked iterations";
        }
        return null;
    }

    /**
     * Validates a result's {@code online} object: sentinels without a miss; the ranges,
     * the witness, the timestamp and the counters with one; every line re-queried against this JVM's copy
     * of the index. These are consistency checks; the true position of the first miss is not provable here.
     *
     * @return {@code null} if valid, else the reason
     */
    private static String validateOnline(JsonElement el, int iterations, Checks c) {
        if (el == null || !el.isJsonObject()) {
            return "the result carries no online object, but the run checks online";
        }
        JsonObject x = el.getAsJsonObject();
        for (String key : List.of("uncovered", "first_local", "lookups", "found", "not_found", "no_sig")) {
            if (!integral(x.get(key), 0)) {
                return "the online field " + key + " is missing, not an integer, or negative";
            }
        }
        if (!integral(x.get("first_at_ms"), -1)) {
            return "the online field first_at_ms is missing, not an integer, or below -1";
        }
        JsonElement linesEl = x.get("lines");
        if (linesEl == null || !linesEl.isJsonArray()) {
            return "the online field lines is missing or not an array";
        }
        List<String> lines = new ArrayList<>();
        for (JsonElement e : linesEl.getAsJsonArray()) {
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
                return "an online line is not a string";
            }
            lines.add(e.getAsString());
        }
        JsonElement w = x.get("witness");
        JsonElement a = x.get("answer");
        if (w == null || a == null || !(w.isJsonNull() || w.isJsonPrimitive() && w.getAsJsonPrimitive().isString())
                || !(a.isJsonNull() || a.isJsonPrimitive() && a.getAsJsonPrimitive().isString())) {
            return "the online fields witness and answer must be present, as strings or null";
        }
        long uncovered = x.get("uncovered").getAsLong();
        long firstLocal = x.get("first_local").getAsLong();
        long firstAt = x.get("first_at_ms").getAsLong();
        long lookups = x.get("lookups").getAsLong();
        long found = x.get("found").getAsLong();
        long notFound = x.get("not_found").getAsLong();
        long noSig = x.get("no_sig").getAsLong();
        if (found + notFound + noSig != lookups || notFound + noSig != uncovered) {
            return "the online counters do not add up (lookups " + lookups + ", found " + found + ", not found "
                    + notFound + ", no signature " + noSig + ", uncovered " + uncovered + ")";
        }
        if (uncovered == 0) {
            if (firstLocal != 0 || !lines.isEmpty() || !w.isJsonNull() || !a.isJsonNull() || firstAt != -1) {
                return "the online object has no uncovered graph but a first miss, a line, a witness, an answer"
                        + " or a timestamp";
            }
            return null;
        }
        if (firstLocal < 1 || firstLocal > iterations) {
            return "the online first_local " + firstLocal + " is outside 1.." + iterations;
        }
        if (lines.isEmpty() || lines.size() > uncovered || uncovered > iterations - firstLocal + 1) {
            return "the online counts are impossible: " + lines.size() + " lines, " + uncovered
                    + " uncovered, first miss " + firstLocal + " of " + iterations + " iterations";
        }
        if (new HashSet<>(lines).size() != lines.size()) {
            return "the online lines repeat a summary";
        }
        if (w.isJsonNull() || !w.getAsString().equals(lines.get(0))) {
            return "the online witness is not the first uncovered line";
        }
        if (a.isJsonNull() || !(a.getAsString().equals("NoSig") || a.getAsString().equals("NotFound"))) {
            return "the online answer is not NoSig or NotFound";
        }
        if (firstAt < c.startMillis() || firstAt > System.currentTimeMillis()) {
            return "the online first_at_ms " + firstAt + " is outside the run (" + c.startMillis() + " to now)";
        }
        for (String line : lines) {
            Summary sum;
            try {
                sum = SpecificationFile.parseLine(line, c.spec().visible());
            } catch (RuntimeException e) {
                return "the online line " + line + " is malformed: " + e.getMessage();
            }
            if (!sum.toJson(1).equals(line)) {
                return "the online line " + line + " is not in canonical form";
            }
            SetIndex.Covers covers = c.spec().index().covers(sum);
            if (covers instanceof SetIndex.Covers.Found) {
                return "the online line " + line + " is covered by the specification";
            }
            if (line.equals(lines.get(0))
                    && !a.getAsString().equals(covers instanceof SetIndex.Covers.NoSig ? "NoSig" : "NotFound")) {
                return "the online answer " + a.getAsString() + " differs from the index's for the witness";
            }
        }
        return null;
    }

    /** The root's run and its state at the boundary. */
    private static final class Root implements MustStrategy.SplitControl {
        final Config config;
        List<ItemResult.Outcome> outcomes = new ArrayList<>();
        boolean split;
        /** How the root's run ended when {@code failure} is set. */
        MpOutcome outcome = MpOutcome.INCOMPLETE;
        int rootIterations;
        int entries;
        int iterations;
        int blocked;
        /** The root segment's iterations with a failed assertion. */
        int assertions;
        String fingerprint;
        MustStrategy.SplitView view;
        List<String> summaryLines;
        Map<String, Long> maxima = Map.of();
        MustStrategy.Online online;
        String failure;
        final String fingerprintProgram;

        Root(Config config, String fingerprintProgram) {
            this.config = config;
            this.fingerprintProgram = fingerprintProgram;
        }

        @Override
        public int splitThreshold() {
            return config.k();
        }

        @Override
        public void outcome(boolean b, GraphCanon canon, LongFunction<String> names) {
            String digest = TypedGraphEncoding.sha256(TypedGraphEncoding.outcome(canon, names));
            outcomes.add(new ItemResult.Outcome(b, digest));
        }

        @Override
        public boolean atBoundary(MustStrategy.SplitView v) {
            split = true;
            view = v;
            rootIterations = v.finishedIterations();
            entries = v.stackTopFirst().size();
            fingerprint = StackFingerprint.of(fingerprintProgram, config.k(), v, outcomes);
            return false;
        }

        @Override
        public void segmentDone(MustStrategy.Segment s) {
            iterations = s.iterations();
            blocked = s.blockedIterations();
            assertions = s.assertionIterations();
            online = s.online();
            if (s.summaries() != null) {
                summaryLines = new ArrayList<>();
                for (Map.Entry<Summary, Integer> e : s.summaries().entrySet()) {
                    summaryLines.add(e.getKey().toJson(e.getValue()));
                }
            }
        }

        @Override
        public OptionalInt nextItem() {
            return OptionalInt.empty();
        }
    }

    /** Runs the root in this JVM. */
    private static Root runRoot(Config config, String fingerprintProgram) {
        Root root = new Root(config, fingerprintProgram);
        MustStrategy strategy = config.roles() == null
                ? MustStrategy.create(1L, "build/test-results/jmc-report")
                : new MustStrategy(1L, "build/test-results/jmc-report", config.roles(), config.visibleRoles(),
                        config.payloadRoles());
        if (config.spec() != null) {
            strategy.checkAgainst(config.spec().index(), false);
        }
        strategy.setAssertionsAsErr(config.assertionsAsErr());
        if (strategy.summarisesAssertions() != config.assertionsAsErr()) {
            // The policy the root's strategy actually runs with must be the run's.
            root.failure = "the root's strategy " + (config.assertionsAsErr() ? "does not summarise" : "summarises")
                    + " failed assertions, but the run " + (config.assertionsAsErr() ? "does" : "does not");
            root.outcome = MpOutcome.REFUSED;
            return root;
        }
        strategy.setSplitControl(root);
        GraphPart graphs = null;
        if (config.graphsLimit() != null) {
            try {
                graphs = new GraphPart(config.runDir().resolve(ROOT_GRAPHS), config.graphsLimit());
            } catch (IOException e) {
                root.failure = "cannot create the root's graph part: " + e;
                root.outcome = MpOutcome.REFUSED;
                return root;
            }
            strategy.writeGraphs(graphs);
        }
        MpThread.setStaleWaitMillis(ItemDriver.SPLIT_STALE_WAIT_MILLIS);
        try {
            JmcCheckerConfiguration checkerConfig = new JmcCheckerConfiguration.Builder()
                    .strategyType("must")
                    .numIterations(0)
                    .seed(1L)
                    .reportPath("build/test-results/jmc-report")
                    // JMC's own fixed scratch directory: cleaned as before, and marked.
                    .wipeReportPath(true)
                    .strategyConstructor(c -> strategy)
                    .timeout(Duration.ofSeconds(config.timeoutSeconds()))
                    .build();
            new JmcModelChecker(checkerConfig).check(new JmcFunctionalTestTarget(config.programIdentity(),
                    () -> MpProcess.runMain(config.program())));
            root.maxima = SplitWorker.maxima(strategy);
            if (!root.split && !strategy.exhausted()) {
                root.failure = "the root's run ended before the exploration was complete";
            }
        } catch (JmcCheckerException e) {
            root.failure = e.getMessage() != null ? e.getMessage() : e.toString();
            root.outcome = MpOutcome.ofFailure(strategy.failureKind(), MainWatch.seenBy(config.program()), e);
        } catch (RuntimeException | Error e) {
            root.failure = e.toString();
            root.outcome = MpOutcome.ofFailure(strategy.failureKind(), MainWatch.seenBy(config.program()), e);
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
            if (graphs != null) {
                try {
                    graphs.close();
                } catch (IOException e) {
                    if (root.failure == null) {
                        root.failure = "cannot write the root's graph part: " + e;
                        root.outcome = MpOutcome.REFUSED;
                    }
                }
            }
        }
        return root;
    }

    /**
     * Starts {@code min(W, N)} of the {@code W} worker slots, assigns every item, collects and validates the
     * results. A dormant slot (no process yet) is started when losses leave fewer live workers than
     * {@code min(W, items not yet committed)}; it then has the same restart allowance as any slot.
     *
     * <p>Compared with starting all {@code W} at once:
     * <ul>
     *   <li>If no worker process exits before {@code STOP} and none publishes a fail marker, exactly
     *       {@code min(W, N)} worker JVMs start, and a run that finishes before its deadline commits the
     *       same items with the same merged counts, summaries, exports, online lines and fingerprint.</li>
     *   <li>With worker crashes, each item is still retried at most once and each slot restarted at most
     *       once, and a run that completes has the same results; but which crash sequences abort, with which
     *       reason and how many workers lost, may differ (a crash that hit an idle worker before can now hit
     *       an item's retry). A slot that is never started cannot fail on startup, publish a fail marker,
     *       hang at {@code STOP} or count as lost.</li>
     *   <li>The run's deadline starts once the {@code min(W, N)} worker starts have returned, not all
     *       {@code W}; no bound on a worker's start time is assumed, so near the deadline one run can time
     *       out where the other finishes. A retry on a dormant slot also waits for its activation (end of a
     *       collection pass, after any synchronous restarts) and for its start and root replay.</li>
     *   <li>The specification file must not change during a run: a slot started late reads it then (the
     *       worker restart already assumes this).</li>
     * </ul>
     * Unchanged: a worker that exits after publishing the last result is still restarted before {@code STOP}.
     *
     * @param timedOut set to {@code true} when the run aborts because it reached its deadline
     * @return {@code null} when every item is committed and every worker has ended, else the abort reason
     */
    private static String dispatch(Config config, Path dir, String runId, Root root,
                                   Map<List<Integer>, Committed> committed, SummaryMerge summaries,
                                   int[] lostOut, long[] lastCommitOut, Checks checks, Unions unions,
                                   MpOutcome[] outcome, boolean[] timedOut, int tau, int depth) {
        List<Slot> slots = new ArrayList<>();
        try {
            // W slots, of which min(W, N) start now; the others stay dormant (no process) and start only
            // when losses leave fewer live workers than items to finish.
            int started = Math.min(config.workers(), root.entries);
            for (int i = 0; i < config.workers(); i++) {
                Slot s = new Slot(i);
                slots.add(s);
                if (i < started) {
                    s.process = start(config, dir, i);
                }
            }
            java.util.ArrayDeque<Task> queue = new java.util.ArrayDeque<>();
            for (int i = 0; i < root.entries; i++) {
                int j = config.reversedAssignment() ? root.entries - 1 - i : i;
                queue.add(new Task(List.of(j), 0));
            }
            // The addresses created so far (the items, then each committed split's children).
            int[] created = {root.entries};
            long deadline = System.currentTimeMillis() + config.timeoutSeconds() * 1000L;
            // Items whose attempt 0 published a retryable fail marker, with its reason.
            Map<String, String> retried = new TreeMap<>();
            Set<String> tableNames = root.view.names().keySet();
            boolean export = root.summaryLines != null;
            // When a fail marker is seen, the results that are published by then are committed first: whether the
            // marker or a result is looked at first must not decide what the aborted run reports. A result that a
            // worker publishes during this pass may be committed too.
            java.util.function.Supplier<String> commitBeforeAbort = () -> {
                StringBuilder refused = new StringBuilder();
                for (Slot s : slots) {
                    if (s.lost || s.process == null) {
                        continue;
                    }
                    String bad;
                    try {
                        bad = commitIfPublished(dir, runId, root.fingerprint, s, tableNames, export, committed,
                                summaries, lastCommitOut, checks, unions, tau, depth, queue, created,
                                config.reversedAssignment());
                    } catch (RuntimeException e) {
                        bad = "item " + SplitWorker.join(s.address) + ": " + e;
                    }
                    if (bad != null) {
                        refused.append("; not committed: ").append(bad);
                    }
                }
                return refused.toString();
            };
            while (committed.size() < created[0]) {
                // A fail marker first: a failure published before the deadline was seen is reported as that
                // failure (no export), not as a timeout (a partial export).
                String marker = abortingFailMarker(dir, slots, retried);
                if (marker != null) {
                    String refused = commitBeforeAbort.get();
                    outcome[0] = failMarkerOutcome(dir, marker);
                    return abort(slots, failMarkerReason(dir, marker, retried, committed.size(), created[0])
                            + refused);
                }
                if (System.currentTimeMillis() > deadline) {
                    timedOut[0] = true;
                    return abort(slots, "timed out with " + committed.size() + " of " + created[0]
                            + " items committed");
                }
                for (Slot s : slots) {
                    if (s.lost || s.process == null) {
                        continue;
                    }
                    String bad = commitIfPublished(dir, runId, root.fingerprint, s, tableNames, export, committed,
                            summaries, lastCommitOut, checks, unions, tau, depth, queue, created,
                            config.reversedAssignment());
                    if (bad != null) {
                        return abort(slots, bad);
                    }
                    if (!config.liveness().test(s.process)) {
                        marker = abortingFailMarker(dir, slots, retried);
                        if (marker != null) {
                            String refused = commitBeforeAbort.get();
                            outcome[0] = failMarkerOutcome(dir, marker);
                            return abort(slots, failMarkerReason(dir, marker, retried, committed.size(),
                                    created[0]) + refused);
                        }
                        // The result may have been renamed into place between the check above and the exit:
                        // look again now that the process is known to be dead.
                        bad = commitIfPublished(dir, runId, root.fingerprint, s, tableNames, export, committed,
                                summaries, lastCommitOut, checks, unions, tau, depth, queue, created,
                                config.reversedAssignment());
                        if (bad != null) {
                            return abort(slots, bad);
                        }
                        if (s.item >= 0) {
                            // A process death with the item outstanding and no result (or a retryable fail
                            // marker, set aside above): retried once.
                            if (s.attempt >= 1) {
                                return abort(slots, "item " + SplitWorker.join(s.address) + " lost its worker twice");
                            }
                            // Void the dead attempt before anything else can see it: a restarted worker
                            // with the same id would otherwise find and execute the stale assignment.
                            String dead = SplitWorker.join(s.address) + "." + s.attempt + ".json";
                            Files.createDirectories(dir.resolve("consumed"));
                            writeAtomically(dir.resolve("consumed").resolve(dead),
                                    readJson(dir.resolve("assigned").resolve(dead)));
                            queue.addFirst(new Task(s.address, s.attempt + 1));
                            s.item = -1;
                            s.attempt = -1;
                            s.address = null;
                        }
                        if (s.restarts == 0) {
                            s.restarts++;
                            s.process = start(config, dir, s.id);
                        } else {
                            s.lost = true;
                            lostOut[0]++;
                        }
                    }
                }
                long live = slots.stream().filter(s -> !s.lost && s.process != null).count();
                int needed = Math.min(config.workers(), created[0] - committed.size());
                for (Slot s : slots) {
                    if (live >= needed) {
                        break;
                    }
                    if (!s.lost && s.process == null) {
                        s.process = start(config, dir, s.id);
                        live++;
                    }
                }
                if (slots.stream().allMatch(s -> s.lost)) {
                    return abort(slots, "every worker was lost");
                }
                for (Slot s : slots) {
                    if (!s.lost && s.process != null && s.item < 0 && s.process.isAlive() && !queue.isEmpty()) {
                        Task next = queue.poll();
                        s.item = next.address().get(0);
                        s.attempt = next.attempt();
                        s.address = next.address();
                        JsonObject a = new JsonObject();
                        a.addProperty("run", runId);
                        a.addProperty("item", s.item);
                        a.addProperty("attempt", s.attempt);
                        a.addProperty("worker", s.id);
                        if (depth > 1) {
                            // The address and its ancestors' R, N and fingerprint, from their committed split results.
                            a.addProperty("address", SplitWorker.join(s.address));
                            JsonArray chain = new JsonArray();
                            for (int d = 1; d < s.address.size(); d++) {
                                List<Integer> l = s.address.subList(0, d);
                                Committed sp = committed.get(l);
                                JsonObject c = new JsonObject();
                                c.addProperty("address", SplitWorker.join(l));
                                c.addProperty("r", sp.splitR());
                                c.addProperty("n", sp.splitN());
                                c.addProperty("fp", sp.splitNode());
                                chain.add(c);
                            }
                            a.add("chain", chain);
                        }
                        writeAtomically(dir.resolve("assigned").resolve(SplitWorker.join(s.address) + "."
                                + s.attempt + ".json"), a);
                    }
                }
                sleep();
            }
            writeAtomically(dir.resolve("STOP"), new JsonObject());
            for (Slot s : slots) {
                if (!s.lost && s.process != null && !s.process.waitFor(Math.max(1, deadline - System.currentTimeMillis()),
                        java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    return abort(slots, "worker " + s.id + " did not stop");
                }
            }
            // Final sweep, once no worker can write any more: the published results are exactly the committed ones,
            // each byte for byte as it was when committed (the graph merge rereads them).
            String sweep = sweep(dir, committed);
            if (sweep != null) {
                return abort(slots, sweep);
            }
            String marker = firstFailMarker(dir);
            if (marker != null) {
                outcome[0] = failMarkerOutcome(dir, marker);
                return abort(slots, failMarkerReason(dir, marker, retried, committed.size(), created[0]));
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return abort(slots, "coordinator interrupted");
        } catch (IOException | RuntimeException e) {
            // Any operational failure (a worker that cannot be started, a file that cannot be written or
            // parsed) ends the run, after every started worker has been stopped and joined: a file that cannot
            // be read or written refuses it, anything else leaves it incomplete.
            outcome[0] = abortOutcome(e);
            return abort(slots, "coordinator failure: " + e);
        } catch (Error e) {
            // Not recovered from, but no started worker may outlive the coordinator: stop and join them,
            // then let the error propagate.
            abort(slots, "coordinator error: " + e);
            throw e;
        }
    }

    /**
     * Validates and commits the slot's outstanding result if its file exists.
     *
     * @return {@code null} if nothing was outstanding, nothing was published yet, or the result was committed;
     *     otherwise the reason the result is refused
     */
    private static String commitIfPublished(Path dir, String runId, String fingerprint, Slot s, Set<String> names,
                                            boolean export, Map<List<Integer>, Committed> committed,
                                            SummaryMerge summaries,
                                            long[] lastCommitOut, Checks checks, Unions unions, int tau, int depth,
                                            java.util.Deque<Task> queue, int[] created, boolean reversed) {
        if (s.item < 0) {
            return null;
        }
        String addr = SplitWorker.join(s.address);
        Path result = dir.resolve("item-" + addr + ".json");
        if (!Files.exists(result)) {
            return null;
        }
        // Read once, streamed: the envelope is parsed while its bytes are digested for the final sweep (a result may
        // be larger than any array).
        JsonObject env;
        byte[] rawDigest;
        java.security.MessageDigest md = newSha256();
        try (java.security.DigestInputStream in = new java.security.DigestInputStream(Files.newInputStream(result), md);
             java.io.Reader reader = new java.io.InputStreamReader(in, StandardCharsets.UTF_8)) {
            env = JsonParser.parseReader(reader).getAsJsonObject();
            in.transferTo(java.io.OutputStream.nullOutputStream());
            rawDigest = md.digest();
        } catch (IOException | RuntimeException e) {
            // As readJson: a malformed or unreadable result names its file.
            throw new IllegalStateException("cannot read " + result + ": " + e, e);
        }
        String bad = validate(env, runId, fingerprint, s, names, export);
        if (bad == null) {
            bad = validateAssertions(env, checks.assertionsAsErr());
        }
        if (bad == null) {
            bad = validateCollisions(env);
        }
        if (bad == null && depth > 1) {
            bad = validateRecursive(env, dir, s, tau, depth);
        }
        if (bad == null && checks.spec() != null) {
            bad = validateOnline(env.get("online"), env.get("iterations").getAsInt(), checks);
        } else if (bad == null && env.has("online")) {
            bad = "the result carries an online object, but the run does not check online";
        }
        if (bad != null) {
            return "item " + addr + ": " + bad;
        }
        // Every outcome is decoded before the unions change: a malformed one refuses the whole result, which then
        // contributes nothing. The outcome file is read twice, streamed (checked, then added), never held whole.
        Path outcomes = dir.resolve(itemOutcomes(addr, s.attempt));
        long count = env.get("outcomes_count").getAsLong();
        bad = foldOutcomes(outcomes, count, null);
        if (bad != null) {
            return "item " + addr + ": " + bad;
        }
        if (env.has("split")) {
            // The published transcript must be the one the node fingerprint binds: the snapshot text begins with the
            // node fields up to the transcript's hash.
            JsonObject sp = env.getAsJsonObject("split");
            String head = StackFingerprint.nodeTextHead(str(sp, "parent"), addr, sp.get("r").getAsInt(),
                    sp.get("n").getAsInt(), transcriptSha256(outcomes));
            String text = str(readJson(dir.resolve("snap-" + addr + ".json")), "text");
            if (text == null || !text.startsWith(head)) {
                return "item " + addr + ": its outcome file is not the transcript its snapshot record binds";
            }
        }
        // The compact record, the parsed summary lines and the online lines, all before the unions change, so a
        // refused result contributes nothing. The envelope itself is dropped after this commit.
        Committed record = Committed.of(env, rawDigest, checks.spec() != null);
        SummaryMerge.Parsed parsed = null;
        if (summaries != null) {
            List<String> lines = new ArrayList<>();
            for (JsonElement e : env.getAsJsonArray("summaries")) {
                lines.add(e.getAsString());
            }
            try {
                parsed = SummaryMerge.parse(lines);
            } catch (IllegalArgumentException e) {
                return "item " + addr + ": " + e.getMessage();
            }
        }
        List<String> uncovered = checks.spec() != null ? onlineLines(env.getAsJsonObject("online")) : List.of();
        if (unions.store() != null) {
            unions.store().addItem(outcomes, dir.resolve(itemDigests(addr, s.attempt)), addr + "." + s.attempt);
        } else {
            foldOutcomes(outcomes, count, unions);
        }
        // Nothing below can refuse the result: its lines enter the merges exactly when it is committed.
        if (parsed != null) {
            summaries.add(s.address, parsed);
        }
        unions.uncovered().addAll(uncovered);
        committed.put(s.address, record);
        if (record.splitN() >= 0) {
            // Committing a split result creates its children, all pending, in one step.
            int n = record.splitN();
            for (int i = 0; i < n; i++) {
                List<Integer> c = new ArrayList<>(s.address);
                c.add(reversed ? n - 1 - i : i);
                queue.add(new Task(List.copyOf(c), 0));
            }
            created[0] = Math.addExact(created[0], n);
        }
        lastCommitOut[0] = System.nanoTime();
        s.item = -1;
        s.attempt = -1;
        s.address = null;
        return null;
    }

    /** The final sweep: {@code null} if the result files are exactly the committed results, unchanged. */
    private static String sweep(Path dir, Map<List<Integer>, Committed> committed) throws IOException {
        Set<String> published = new java.util.TreeSet<>();
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                String f = p.getFileName().toString();
                if (f.startsWith("item-") && f.endsWith(".json")) {
                    published.add(f.substring(5, f.length() - 5));
                }
            }
        }
        Set<String> expected = new java.util.TreeSet<>();
        for (List<Integer> a : committed.keySet()) {
            expected.add(SplitWorker.join(a));
        }
        if (!published.equals(expected)) {
            return "final sweep: the published results " + published + " are not the committed ones " + expected;
        }
        // Each file still has the digest it had when it was committed. Its summary lines were merged at commit time;
        // a changed file refuses the run here, so nothing merged from it reaches a completed run's export. A timed-out
        // run returns before this sweep, and its partial export is not checked against the files.
        for (Map.Entry<List<Integer>, Committed> e : committed.entrySet()) {
            String a = SplitWorker.join(e.getKey());
            if (!fileSha256(dir.resolve("item-" + a + ".json"))
                    .equals(java.util.HexFormat.of().formatHex(e.getValue().fileDigest()))) {
                return "final sweep: item-" + a + ".json changed after it was committed";
            }
        }
        return null;
    }

    /** A SHA-256 digest. */
    private static java.security.MessageDigest newSha256() {
        try {
            return java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The hex SHA-256 of a file's bytes, streamed. */
    private static String fileSha256(Path file) throws IOException {
        java.security.MessageDigest md = newSha256();
        try (java.security.DigestInputStream in = new java.security.DigestInputStream(Files.newInputStream(file), md)) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    /**
     * What the run keeps of a committed result after its commit: the counts, the peak RSS, the graph-shape maxima
     * (in {@link SplitWorker#MAXIMA} order), a split result's R, N and node fingerprint ({@code splitN} -1 for a
     * result that did not split), the SHA-256 of its file for the final sweep, and its online segment without its
     * uncovered lines when the run checks online ({@code null} otherwise). Its summary lines go to the
     * {@link SummaryMerge} and its uncovered lines to {@link Unions#uncovered} at commit.
     */
    record Committed(int iterations, int blockedIterations, int assertions, long peakRssKb, long[] maxima,
                     int splitR, int splitN, String splitNode, byte[] fileDigest, MustStrategy.Online online) {

        /** The record of a validated envelope. */
        static Committed of(JsonObject env, byte[] fileDigest, boolean online) {
            JsonObject mx = env.getAsJsonObject("maxima");
            long[] maxima = new long[SplitWorker.MAXIMA.size()];
            for (int i = 0; i < maxima.length; i++) {
                maxima[i] = mx.get(SplitWorker.MAXIMA.get(i)).getAsLong();
            }
            JsonObject sp = env.has("split") ? env.getAsJsonObject("split") : null;
            return new Committed(env.get("iterations").getAsInt(), env.get("blockedIterations").getAsInt(),
                    env.has(ASSERTION_ITERATIONS) ? env.get(ASSERTION_ITERATIONS).getAsInt() : 0,
                    env.get("peak_rss_kb").getAsLong(), maxima,
                    sp == null ? -1 : sp.get("r").getAsInt(), sp == null ? -1 : sp.get("n").getAsInt(),
                    sp == null ? null : sp.get("node").getAsString(), fileDigest,
                    online ? onlineOf(env.getAsJsonObject("online")) : null);
        }
    }

    /**
     * The SHA-256 of an outcome file in the transcript form a worker hashes for a node fingerprint: one line
     * {@code complete <digest>} or {@code blocked <digest>} per outcome, in order.
     */
    private static String transcriptSha256(Path file) {
        java.security.MessageDigest md;
        try {
            md = java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (java.io.BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (String line = r.readLine(); line != null; line = r.readLine()) {
                JsonObject o = JsonParser.parseString(line).getAsJsonObject();
                md.update(((o.get("blocked").getAsBoolean() ? "blocked " : "complete ") + o.get("digest").getAsString()
                        + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + file + ": " + e, e);
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    /** An assignment, its address and attempt. */
    private record Task(List<Integer> address, int attempt) {}

    /**
     * The checks of a result at depth > 1: its address and kind; for a split result with prefix length R and N
     * children, the re-split rule's conditions at R (R ≥ τ·N, N ≥ 2, |p| &lt; D), R equal to its iterations, a
     * fingerprint, and its snapshot record.
     */
    private static String validateRecursive(JsonObject env, Path dir, Slot s, int tau, int depth) {
        String addr = SplitWorker.join(s.address);
        if (!addr.equals(str(env, "address"))) {
            return "address " + env.get("address") + " does not match the assignment " + addr;
        }
        String kind = str(env, "kind");
        if ("leaf".equals(kind)) {
            return env.has("split") ? "a leaf result carries a split object" : null;
        }
        if (!"split".equals(kind) || !env.has("split") || !env.get("split").isJsonObject()) {
            return "kind " + env.get("kind") + " is neither leaf nor a split with its split object";
        }
        JsonObject sp = env.getAsJsonObject("split");
        if (!integral(sp.get("r"), 0) || !integral(sp.get("n"), 2)) {
            return "the split's R or N is missing, not an integer, or N is below 2";
        }
        long r = sp.get("r").getAsLong();
        long n = sp.get("n").getAsLong();
        if (r > Integer.MAX_VALUE || n > Integer.MAX_VALUE) {
            return "the split's R " + r + " or N " + n + " is beyond the supported range";
        }
        if (s.address.size() >= depth || r < (long) tau * n || r != env.get("iterations").getAsLong()) {
            return "the split at R " + r + ", N " + n + ", depth " + s.address.size() + " breaks the rule (tau "
                    + tau + ", D " + depth + ") or differs from the iterations " + env.get("iterations");
        }
        long collisions = env.has(COLLISIONS) ? env.get(COLLISIONS).getAsLong() : 0;
        if (env.get("outcomes_count").getAsLong() + collisions != r) {
            // The prefix's transcript has one entry per iteration of the prefix that did not end at a collision.
            return "the split's transcript has " + env.get("outcomes_count") + " outcomes, not R " + r
                    + (collisions == 0 ? "" : " less " + collisions + " collisions");
        }
        if (str(sp, "node") == null || !DIGEST.matcher(str(sp, "node")).matches()) {
            return "the split's fingerprint is missing or malformed";
        }
        Path snap = dir.resolve("snap-" + addr + ".json");
        if (!Files.exists(snap)) {
            return "the snapshot record snap-" + addr + ".json is missing";
        }
        // The published record must be the one the split result names: its text hashes to the node
        // fingerprint, and its address, R, N and parent are the result's (a rebuild is checked against this text).
        JsonObject rec = readJson(snap);
        String text = str(rec, "text");
        if (text == null || !str(sp, "node").equals(TypedGraphEncoding.sha256(text))
                || !str(sp, "node").equals(str(rec, "node")) || !addr.equals(str(rec, "address"))
                || !integral(rec.get("r"), 0) || rec.get("r").getAsLong() != r
                || !integral(rec.get("n"), 0) || rec.get("n").getAsLong() != n
                || str(sp, "parent") == null || !str(sp, "parent").equals(str(rec, "parent"))) {
            return "the snapshot record snap-" + addr + ".json does not match the split result";
        }
        return null;
    }

    /**
     * Test seam: if set, called once just before dispatch with weak references to the root transcript's two
     * in-memory forms (the JSON array written to {@code run.json} and the root's outcome list), neither of which
     * is strongly reachable from the coordinator any longer.
     */
    static volatile java.util.function.Consumer<List<WeakReference<Object>>> transcriptReleaseProbe;

    /** The root's outcomes as {@code run.json}'s transcript array. */
    private static JsonArray transcriptJson(List<ItemResult.Outcome> outcomes) {
        JsonArray transcript = new JsonArray();
        for (ItemResult.Outcome o : outcomes) {
            JsonObject x = new JsonObject();
            x.addProperty("blocked", o.blocked());
            x.addProperty("digest", o.digest());
            transcript.add(x);
        }
        return transcript;
    }

    /**
     * The run's digest unions, filled from the root before dispatch and from each item at its commit.
     *
     * @param complete digests of the distinct complete graphs
     * @param blocked digests of the distinct blocked graphs
     * @param store disk mode's digest files, {@code null} in memory mode
     * @param uncovered the committed items' distinct uncovered lines of the online check (the root's stay in its
     *     segment)
     */
    record Unions(Set<String> complete, Set<String> blocked, DigestStore store, Set<String> uncovered) {
        Unions(Set<String> complete, Set<String> blocked) {
            this(complete, blocked, null);
        }

        Unions(Set<String> complete, Set<String> blocked, DigestStore store) {
            this(complete, blocked, store, new HashSet<>());
        }

        /** The distinct complete graphs. */
        long distinctComplete() {
            return store == null ? complete.size() : store.counts()[0];
        }

        /** The distinct blocked graphs. */
        long distinctBlocked() {
            return store == null ? blocked.size() : store.counts()[1];
        }
    }

    /**
     * Disk mode's union: the sorted digest files of the root and of every committed item, merged once when the
     * counts are first asked for.
     */
    static final class DigestStore {
        private final Path dir;
        private final List<Path> files = new ArrayList<>();
        private int built;
        private long[] counts;

        DigestStore(Path dir) {
            this.dir = dir;
        }

        /** Sorts the root's outcomes into a file of the store. */
        void addRoot(List<ItemResult.Outcome> outcomes) {
            DigestFiles.Sorter sorter = new DigestFiles.Sorter(dir.resolve("digests-tmp"), "root");
            for (ItemResult.Outcome o : outcomes) {
                sorter.add(DigestFiles.record(o.blocked(), o.digest()));
            }
            Path f = dir.resolve("digests-tmp").resolve("root.bin");
            sorter.finish(f);
            files.add(f);
        }

        /**
         * Adds a committed item: the worker's digest file when it is well-formed and holds exactly the outcome
         * file's records (equal tallies, {@link DigestFiles#TALLY}), else a file sorted here from the outcome file.
         * Called after the outcome file passed {@link #foldOutcomes}.
         *
         * @param outcomes the item's outcome file
         * @param workerFile the worker's digest file (may be missing)
         * @param name a name unique to this commit, for a file sorted here
         */
        void addItem(Path outcomes, Path workerFile, String name) {
            long[] scanned = DigestFiles.scan(workerFile);
            long[] tally = new long[DigestFiles.TALLY];
            DigestFiles.Sorter sorter = null;
            try (java.io.BufferedReader r = Files.newBufferedReader(outcomes, StandardCharsets.UTF_8)) {
                for (String line = r.readLine(); line != null; line = r.readLine()) {
                    JsonObject o = JsonParser.parseString(line).getAsJsonObject();
                    byte[] rec = DigestFiles.record(o.get("blocked").getAsBoolean(), o.get("digest").getAsString());
                    DigestFiles.tally(rec, tally);
                    if (scanned == null) {
                        if (sorter == null) {
                            sorter = new DigestFiles.Sorter(dir.resolve("digests-tmp"), name);
                        }
                        sorter.add(rec);
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("cannot read " + outcomes + ": " + e, e);
            }
            if (scanned != null && java.util.Arrays.equals(scanned, tally)) {
                files.add(workerFile);
                return;
            }
            if (sorter == null) {
                // The worker's file did not match (a repeat inside the item, or a damaged file): sort here.
                sorter = new DigestFiles.Sorter(dir.resolve("digests-tmp"), name);
                try (java.io.BufferedReader r = Files.newBufferedReader(outcomes, StandardCharsets.UTF_8)) {
                    for (String line = r.readLine(); line != null; line = r.readLine()) {
                        JsonObject o = JsonParser.parseString(line).getAsJsonObject();
                        sorter.add(DigestFiles.record(o.get("blocked").getAsBoolean(),
                                o.get("digest").getAsString()));
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("cannot read " + outcomes + ": " + e, e);
                }
            }
            Path f = dir.resolve("digests-tmp").resolve(name + ".bin");
            sorter.finish(f);
            files.add(f);
            built++;
        }

        /** {@code [complete, blocked]} over every file added, merged on first use. */
        long[] counts() {
            if (counts == null) {
                counts = DigestFiles.countDistinct(files, dir.resolve("digests-tmp"));
            }
            return counts;
        }

        /** Items whose digest file was sorted by the coordinator. */
        int built() {
            return built;
        }
    }

    /**
     * The outcome of an operational failure of the coordinator: {@link MpOutcome#REFUSED} when a file could not
     * be read or written (an {@link IOException}, also wrapped, as {@link #writeAtomically} and {@link #readJson}
     * wrap it), {@link MpOutcome#INCOMPLETE} otherwise, a malformed file included.
     *
     * @param e the failure
     * @return its outcome
     */
    static MpOutcome abortOutcome(Throwable e) {
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Throwable c = e; c != null && seen.add(c); c = c.getCause()) {
            if (c instanceof com.google.gson.JsonParseException) {
                // A malformed or truncated file (Gson reports truncation as an EOFException beneath).
                return MpOutcome.INCOMPLETE;
            }
            if (c instanceof IOException && !(c instanceof com.google.gson.stream.MalformedJsonException)) {
                // Gson reports malformed JSON as an IOException too; that is a bad file, not one unreadable.
                return MpOutcome.REFUSED;
            }
        }
        return MpOutcome.INCOMPLETE;
    }

    /** The outcome a fail marker records; {@link MpOutcome#INCOMPLETE} if it records none. */
    static MpOutcome failMarkerOutcome(Path dir, String marker) {
        JsonElement o = readJson(dir.resolve(marker)).get("outcome");
        try {
            return o == null || !o.isJsonPrimitive() ? MpOutcome.INCOMPLETE : MpOutcome.valueOf(o.getAsString());
        } catch (IllegalArgumentException e) {
            return MpOutcome.INCOMPLETE;
        }
    }

    /** An item's fail marker name: {@code fail-<item>.<attempt>.json}. */
    private static final Pattern ITEM_MARKER = Pattern.compile("fail-(\\d+(?:\\.\\d+)*)\\.(\\d+)\\.json");

    /**
     * The first fail marker that ends the run. A retryable item marker (a worker out of memory) of attempt 0 whose
     * assignment is outstanding does not: it is renamed {@link #RETRIED}{@code <name>}, its reason kept in
     * {@code retried}, and the worker's exit is then handled as a process death, which retries the item once, on the
     * restarted worker or another live one (not the JVM that ran out of memory).
     */
    private static String abortingFailMarker(Path dir, List<Slot> slots, Map<String, String> retried)
            throws IOException {
        while (true) {
            String marker = firstFailMarker(dir);
            if (marker == null) {
                return null;
            }
            java.util.regex.Matcher m = ITEM_MARKER.matcher(marker);
            if (!m.matches()) {
                return marker;
            }
            String item = m.group(1);
            int attempt = Integer.parseInt(m.group(2));
            JsonObject f = readJson(dir.resolve(marker));
            boolean retryable = f.has("retryable") && f.get("retryable").isJsonPrimitive()
                    && f.get("retryable").getAsJsonPrimitive().isBoolean() && f.get("retryable").getAsBoolean();
            boolean outstanding = slots.stream().anyMatch(s -> s.address != null
                    && SplitWorker.join(s.address).equals(item) && s.attempt == attempt);
            if (!retryable || attempt != 0 || !outstanding) {
                return marker;
            }
            retried.put(item, f.get("reason").toString());
            Files.move(dir.resolve(marker), dir.resolve(RETRIED + marker), StandardCopyOption.ATOMIC_MOVE);
        }
    }

    /**
     * The abort reason for a fail marker: the marker and its reason; for an item's marker also the item, attempt and
     * worker, the reason of a retried attempt 0, and how many items were committed, so that a rerun knows which
     * item to give more room.
     */
    private static String failMarkerReason(Path dir, String marker, Map<String, String> retried, int committed,
                                           int entries) {
        JsonObject f = readJson(dir.resolve(marker));
        StringBuilder b = new StringBuilder("fail marker " + marker + ": " + f.get("reason"));
        java.util.regex.Matcher m = ITEM_MARKER.matcher(marker);
        if (m.matches()) {
            String item = m.group(1);
            b.append("; item ").append(item).append(" (attempt ").append(m.group(2)).append(", worker ")
                    .append(f.get("worker")).append(") failed");
            if (retried.containsKey(item)) {
                b.append(", after attempt 0 failed with ").append(retried.get(item));
            }
            b.append("; ").append(committed).append(" of ").append(entries).append(" items committed");
        }
        return b.toString();
    }

    /** Checks a result envelope against the outstanding assignment. */
    private static String validate(JsonObject env, String runId, String fingerprint, Slot s, Set<String> names,
                                   boolean export) {
        if (!runId.equals(str(env, "run")) || !fingerprint.equals(str(env, "fingerprint"))
                || !env.has("item") || env.get("item").getAsInt() != s.item
                || !env.has("attempt") || env.get("attempt").getAsInt() != s.attempt
                || !env.has("worker") || env.get("worker").getAsInt() != s.id) {
            return "envelope " + env.get("run") + "/" + env.get("item") + "/" + env.get("attempt") + "/"
                    + env.get("worker") + " does not match the assignment " + s.item + "/" + s.attempt + "/" + s.id;
        }
        if (export != env.has("summaries")) {
            // An exporting run needs every item's summaries; a counting run has none.
            return export ? "the result carries no summaries, but the run exports"
                    : "the result carries summaries, but the run only counts";
        }
        for (JsonElement e : env.getAsJsonArray("names")) {
            if (!names.contains(e.getAsString())) {
                return "process name " + e.getAsString() + " is not in the frozen table";
            }
        }
        if (!env.has("maxima") || !env.get("maxima").isJsonObject()) {
            return "the result carries no graph-shape maxima";
        }
        // -1 is the worker's "unavailable" value for the peak RSS.
        if (!integral(env.get("peak_rss_kb"), -1)) {
            return "the result's peak RSS is missing, not an integer, or below -1";
        }
        for (String key : SplitWorker.MAXIMA) {
            if (!integral(env.getAsJsonObject("maxima").get(key), 0)) {
                return "the result's maximum " + key + " is missing, not an integer, or negative";
            }
        }
        if (!integral(env.get("outcomes_count"), 0)) {
            return "the result's outcome count is missing, not an integer, or negative";
        }
        return null;
    }

    /**
     * Reads an item's outcome file ({@link #itemOutcomes}) line by line: checks each line and, with {@code unions},
     * adds its digest to them.
     *
     * @param file the outcome file
     * @param count the number of outcomes the result declares
     * @param unions where the digests go, or {@code null} to check only
     * @return {@code null} if the file holds exactly {@code count} well-formed outcomes, else what is wrong
     */
    static String foldOutcomes(Path file, long count, Unions unions) {
        if (!Files.exists(file)) {
            return "the outcome file " + file.getFileName() + " is missing";
        }
        long seen = 0;
        try (java.io.BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (String line = r.readLine(); line != null; line = r.readLine()) {
                seen++;
                boolean blocked;
                String digest;
                try {
                    JsonObject o = JsonParser.parseString(line).getAsJsonObject();
                    blocked = o.get("blocked").getAsBoolean();
                    digest = o.get("digest").getAsString();
                } catch (RuntimeException x) {
                    // The line is the outcome's JSON, as the envelope's array element used to be.
                    return "malformed outcome " + line;
                }
                if (!DIGEST.matcher(digest).matches()) {
                    return "malformed digest " + line;
                }
                if (unions != null) {
                    (blocked ? unions.blocked() : unions.complete()).add(digest);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + file + ": " + e, e);
        }
        if (seen != count) {
            return "the outcome file " + file.getFileName() + " holds " + seen + " outcomes, the result declares "
                    + count;
        }
        return null;
    }

    /** Whether v is a JSON number that is an exact long of at least min (no fraction, no overflow). */
    private static boolean integral(JsonElement v, long min) {
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) {
            return false;
        }
        try {
            return v.getAsBigDecimal().longValueExact() >= min;
        } catch (ArithmeticException | NumberFormatException e) {
            return false;
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    /** Terminates every live worker, waits for them, and returns the reason. */
    private static String abort(List<Slot> slots, String reason) {
        for (Slot s : slots) {
            if (s.process != null && s.process.isAlive()) {
                s.process.destroyForcibly();
            }
        }
        boolean interrupted = false;
        for (Slot s : slots) {
            while (s.process != null) {
                try {
                    s.process.waitFor();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return reason;
    }

    /** The name of the first fail marker in the run directory, or {@code null}. */
    private static String firstFailMarker(Path dir) throws IOException {
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString())
                    .filter(f -> f.endsWith(".fail.json") || (f.startsWith("fail-") && f.endsWith(".json")))
                    .sorted().findFirst().orElse(null);
        }
    }

    private static Process start(Config config, Path dir, int id) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(config.workerCommand().apply(dir, id));
        pb.redirectErrorStream(true);
        // Appended, so that a restarted slot keeps the log (and a failure's stack trace) of the JVM before it.
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(dir.resolve("worker-" + id + ".log").toFile()));
        return pb.start();
    }

    private static void sleep() throws InterruptedException {
        Thread.sleep(SplitWorker.POLL_MILLIS);
    }

    /**
     * Writes a JSON value to a temporary file in the same directory and renames it into place.
     *
     * @param target the file
     * @param value the value
     */
    static void writeAtomically(Path target, JsonElement value) {
        try {
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp-" + UUID.randomUUID());
            // Streamed: the value is never one String (a result of more than 2^31-1 characters is legitimate).
            try (java.io.Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(value, w);
            } catch (com.google.gson.JsonIOException e) {
                if (e.getCause() instanceof IOException io) {
                    throw io;
                }
                throw e;
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + target + ": " + e, e);
        }
    }

    /**
     * Reads a JSON object.
     *
     * @param file the file
     * @return its object
     * @throws IllegalStateException if it cannot be read or is not an object
     */
    public static JsonObject readJson(Path file) {
        try {
            // Streamed, as written: the file is never one String.
            try (java.io.Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(r).getAsJsonObject();
            } catch (com.google.gson.JsonIOException e) {
                // A read failure, not a malformed file: reported as the IOException it wraps.
                if (e.getCause() instanceof IOException io) {
                    throw io;
                }
                throw e;
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("cannot read " + file + ": " + e, e);
        }
    }
}
