package org.mpi_sws.jmc.strategies.must.split;

import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.summary.Summary;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.LongFunction;

/**
 * Runs a split run of the Must strategy inside one JVM: the root up to the split boundary, then
 * the items, one after another, each in a fresh exploration stack. It validates the decomposition
 * without any process: the root's outcomes followed by the items' (in the order {@code N − 1} down
 * to {@code 0}) must be the sequential run's outcomes, and the merged counts and summaries must
 * equal the sequential ones.
 *
 * <p>One {@link JmcModelChecker#check} runs the whole split run; every transition happens inside
 * the strategy's {@code initIteration} ({@link MustStrategy.SplitControl}. The stale-thread wait of
 * {@link MpThread} is raised to 300 s for the run and restored afterwards.
 */
public final class ItemDriver {

    /** The stale-thread wait used in split mode. */
    public static final long SPLIT_STALE_WAIT_MILLIS = 300_000L;

    /** The order in which items are explored. */
    public enum Order {
        /** {@code N − 1} down to {@code 0}: the order the sequential run pops them. */
        SEQUENTIAL,
        /** {@code 0} up to {@code N − 1}. */
        REVERSED
    }

    /**
     * What to run.
     *
     * @param programIdentity the program and configuration identity for the fingerprint (class,
     *     arguments, model)
     * @param program main's body, run with {@link MpProcess#runMain}
     * @param roles the declared roles for export, or {@code null} to count only
     * @param visibleRoles the visible roles for export, or {@code null} to count only
     * @param k the split threshold, at least 1
     * @param order the item order
     * @param onlyItem if present, only this item is explored (isolated-item mode)
     * @param timeoutSeconds the checker's timeout
     * @param tau recursive splitting: an item p splits at its first iteration boundary with
     *     {@code age(p) >= tau * s}, {@code s >= 2} and {@code |p| < depth} ({@code s} the stack size)
     * @param depth the deepest address D (1: no re-split)
     */
    public record Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                         int k, Order order, OptionalInt onlyItem, long timeoutSeconds, int tau, int depth) {

        /**
         * A run without recursive splitting (depth 1).
         *
         * @param programIdentity the program and configuration identity for the fingerprint
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles for export, or {@code null} to count only
         * @param k the split threshold, at least 1
         * @param order the item order
         * @param onlyItem if present, only this item is explored
         * @param timeoutSeconds the checker's timeout
         */
        public Config(String programIdentity, Runnable program, List<String> roles, List<String> visibleRoles,
                      int k, Order order, OptionalInt onlyItem, long timeoutSeconds) {
            this(programIdentity, program, roles, visibleRoles, k, order, onlyItem, timeoutSeconds, 0, 1);
        }

        /**
         * Checks the arguments.
         *
         * @param programIdentity the program and configuration identity for the fingerprint
         * @param program main's body
         * @param roles the declared roles for export, or {@code null} to count only
         * @param visibleRoles the visible roles for export, or {@code null} to count only
         * @param k the split threshold, at least 1
         * @param order the item order
         * @param onlyItem if present, only this item is explored
         * @param timeoutSeconds the checker's timeout
         */
        public Config {
            Objects.requireNonNull(programIdentity);
            Objects.requireNonNull(program);
            Objects.requireNonNull(order);
            Objects.requireNonNull(onlyItem);
            if (k < 1) {
                throw new IllegalArgumentException("K must be at least 1, was " + k);
            }
            if ((roles == null) != (visibleRoles == null)) {
                throw new IllegalArgumentException("roles and visible roles are given together or not at all");
            }
            if (tau < 0 || depth < 1) {
                throw new IllegalArgumentException("tau must be at least 0 and depth at least 1");
            }
            if (depth > 1 && onlyItem.isPresent()) {
                throw new IllegalArgumentException("isolated-item mode runs at depth 1 only");
            }
        }
    }

    /**
     * The result of a split run.
     *
     * @param split whether the root reached the boundary (otherwise the run is the sequential run)
     * @param r the iterations the root finished ({@code R})
     * @param n the stack entries at the boundary ({@code N}); 0 without a split
     * @param fingerprint the replay-state fingerprint; {@code null} without a split
     * @param root the root's segment
     * @param items the items' segments, in the order they were explored
     * @param distinctComplete distinct complete graphs over root and items (union of digests)
     * @param distinctBlocked distinct blocked graphs, likewise
     * @param ran iterations over root and items
     * @param blockedIterations blocked iterations over root and items
     * @param summaries merged summaries (root, then items {@code N − 1} … {@code 0}, first occurrence
     *     kept, multiplicities summed); {@code null} without export
     * @param failure the run's failure message, or {@code null} if it completed
     */
    public record Result(boolean split, int r, int n, String fingerprint, ItemResult root, List<ItemResult> items,
                         int distinctComplete, int distinctBlocked, int ran, int blockedIterations,
                         Map<Summary, Integer> summaries, String failure) {}

    /** Test seam: report the first outcome after the boundary twice (the negative control of the comparison). */
    static volatile boolean injectDuplicate;

    private ItemDriver() {}

    /**
     * The sequential run's order of two segments: compared index by index, higher first; a prefix (a re-split
     * item's own segment) before every segment below it.
     */
    static int sequentialOrder(ItemResult a, ItemResult b) {
        List<Integer> x = a.address();
        List<Integer> y = b.address();
        for (int i = 0; i < Math.min(x.size(), y.size()); i++) {
            int c = Integer.compare(y.get(i), x.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(x.size(), y.size());
    }

    /**
     * Runs the split run.
     *
     * @param config what to run
     * @return the result; a failed run has {@link Result#failure()} set and the segments finished so far
     */
    public static Result run(Config config) {
        Control control = new Control(config);
        MustStrategy strategy = config.roles() == null
                ? MustStrategy.create(1L, "build/test-results/jmc-report")
                : new MustStrategy(1L, "build/test-results/jmc-report", config.roles(), config.visibleRoles());
        strategy.setSplitControl(control);
        String failure = null;
        MpThread.setStaleWaitMillis(SPLIT_STALE_WAIT_MILLIS);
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
            if (!strategy.exhausted()) {
                failure = "the run ended before the exploration was complete";
            }
        } catch (JmcCheckerException e) {
            failure = e.getMessage();
        } catch (RuntimeException | Error e) {
            failure = e.toString();
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        return control.result(failure);
    }

    /** The control of an in-JVM split run: collects outcomes and segments, hands out items. */
    private static final class Control implements MustStrategy.SplitControl {
        private final Config config;
        private List<ItemResult.Outcome> outcomes = new ArrayList<>();
        private ItemResult root;
        private final List<ItemResult> items = new ArrayList<>();
        private final Deque<Integer> queue = new ArrayDeque<>();
        /** Recursive splitting: the children still to explore, per re-split item's address. */
        private final Map<List<Integer>, Deque<Integer>> children = new HashMap<>();
        private boolean split;
        private int rootIterations;
        private int entries;
        private String fingerprint;

        Control(Config config) {
            this.config = config;
        }

        @Override
        public int splitThreshold() {
            return config.k();
        }

        @Override
        public void outcome(boolean blocked, GraphCanon canon, LongFunction<String> names) {
            String digest = TypedGraphEncoding.sha256(TypedGraphEncoding.outcome(canon, names));
            outcomes.add(new ItemResult.Outcome(blocked, digest));
            if (injectDuplicate && split && !duplicated) {
                // Test seam: the first item outcome is reported twice (a non-optimal search's repeat).
                outcomes.add(new ItemResult.Outcome(blocked, digest));
                duplicated = true;
            }
        }

        private boolean duplicated;

        @Override
        public boolean atBoundary(MustStrategy.SplitView view) {
            split = true;
            rootIterations = view.finishedIterations();
            entries = view.stackTopFirst().size();
            fingerprint = StackFingerprint.of(config.programIdentity(), config.k(), view, root.outcomes());
            if (config.onlyItem().isPresent()) {
                int j = config.onlyItem().getAsInt();
                if (j < 0 || j >= entries) {
                    throw new IllegalArgumentException("item " + j + " is outside 0.." + (entries - 1));
                }
                queue.add(j);
            } else if (config.order() == Order.SEQUENTIAL) {
                for (int j = entries - 1; j >= 0; j--) {
                    queue.add(j);
                }
            } else {
                for (int j = 0; j < entries; j++) {
                    queue.add(j);
                }
            }
            return true;
        }

        @Override
        public void segmentDone(MustStrategy.Segment s) {
            ItemResult result = new ItemResult(s.index(), s.iterations(), s.blockedIterations(),
                    Collections.unmodifiableList(outcomes),
                    s.summaries() == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(s.summaries())),
                    s.names(), s.address());
            outcomes = new ArrayList<>();
            if (s.address().isEmpty()) {
                root = result;
            } else {
                items.add(result);
            }
        }

        @Override
        public OptionalInt nextItem() {
            Integer j = queue.poll();
            return j == null ? OptionalInt.empty() : OptionalInt.of(j);
        }

        @Override
        public boolean resplit(List<Integer> address, int age, int stackSize) {
            // (a) age >= tau * s, (b) s >= 2, (c) |p| < D.
            return address.size() < config.depth() && stackSize >= 2 && (long) age >= (long) config.tau() * stackSize;
        }

        @Override
        public void atResplit(List<Integer> address, MustStrategy.SplitView view) {
            int n = view.stackTopFirst().size();
            Deque<Integer> q = new ArrayDeque<>();
            if (config.order() == Order.SEQUENTIAL) {
                for (int i = n - 1; i >= 0; i--) {
                    q.add(i);
                }
            } else {
                for (int i = 0; i < n; i++) {
                    q.add(i);
                }
            }
            children.put(address, q);
        }

        @Override
        public OptionalInt nextChild(List<Integer> address) {
            Deque<Integer> q = children.get(address);
            Integer i = q == null ? null : q.poll();
            return i == null ? OptionalInt.empty() : OptionalInt.of(i);
        }

        Result result(String failure) {
            List<ItemResult> segments = new ArrayList<>();
            if (root != null) {
                segments.add(root);
            }
            // The sequential run's order: items N−1 … 0, each a re-split item's prefix before its children, the
            // children likewise (pre-order, higher index first). At depth 1 this is the index order N−1 … 0.
            List<ItemResult> preOrder = new ArrayList<>(items);
            preOrder.sort(ItemDriver::sequentialOrder);
            segments.addAll(preOrder);
            Set<String> complete = new HashSet<>();
            Set<String> blocked = new HashSet<>();
            int ran = 0;
            int blockedIterations = 0;
            Map<String, Summary> firstByLine = new LinkedHashMap<>();
            Map<String, Integer> countByLine = new LinkedHashMap<>();
            boolean export = config.roles() != null;
            for (ItemResult s : segments) {
                for (ItemResult.Outcome o : s.outcomes()) {
                    (o.blocked() ? blocked : complete).add(o.digest());
                }
                ran += s.iterations();
                blockedIterations += s.blockedIterations();
                if (export && s.summaries() != null) {
                    for (Map.Entry<Summary, Integer> e : s.summaries().entrySet()) {
                        String line = e.getKey().toJson(0);
                        firstByLine.putIfAbsent(line, e.getKey());
                        countByLine.merge(line, e.getValue(), Integer::sum);
                    }
                }
            }
            Map<Summary, Integer> merged = null;
            if (export) {
                merged = new LinkedHashMap<>();
                for (Map.Entry<String, Summary> e : firstByLine.entrySet()) {
                    merged.put(e.getValue(), countByLine.get(e.getKey()));
                }
                merged = Collections.unmodifiableMap(merged);
            }
            List<ItemResult> explored = Collections.unmodifiableList(new ArrayList<>(items));
            return new Result(split, rootIterations, entries, fingerprint, root, explored, complete.size(),
                    blocked.size(), ran, blockedIterations, merged, failure);
        }
    }
}
