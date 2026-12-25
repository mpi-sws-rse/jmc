package org.mpi_sws.jmc.test.genmcbench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.JmcInvalidStrategyException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.test.ParametricCounter;
import org.mpi_sws.jmc.test.stress.BlockAtIndexStrategy;
import org.mpi_sws.jmc.test.stress.DecisionRecordingStrategy;

/**
 * Records the scheduler's decision sequence of whole runs, for comparing two builds on the same
 * program, strategy, policy and seed. Each method runs one program under one strategy wrapped in a
 * {@link DecisionRecordingStrategy} and writes the record and a one-line result; it asserts
 * nothing about the program. Run by method name only (the class name does not end in {@code
 * Test}).
 *
 * <p>Parameters (environment variables of the test JVM): {@code JMC_DEC_OUT} the output directory
 * (default {@code build/decision-sequences}), {@code JMC_DEC_TAG} the repetition label (default
 * {@code r1}), {@code JMC_DEC_POLICY} the trust scheduling policy of the trust programs ({@code
 * FIFO} default, {@code RANDOM}, {@code LIFO}), {@code JMC_DEC_SEED} the seed (default 1). Files:
 * {@code <out>/<method>.<policy>-s<seed>.<tag>.dec} (the record) and {@code .result} (outcome,
 * iterations, blocked iterations, error message).
 *
 * <p>Programs: a counter under the random and the PCT strategy, a message-passing program in which
 * the strategy blocks parked tasks (mp-random), one in which it delivers values (mp-random), the
 * counter under a deterministic strategy that requests block-execution at fixed decisions, and a
 * program under the trust estimation strategy,
 * which requests re-executions (block-execution choices). The last two are in {@link
 * DecisionPrograms}, copies of the program bodies of
 * {@code MpBlockingAndGuardTest.twoChildrenParkedWhileMainAwaits_mainBlocksAtTheFirstAwait}
 * and {@code EstimationTacasTest.runBig0TrustEstimation}, with the same budgets and settings.
 *
 * <p>The trust twins (a clean one, a lock one, and one with a known defect that still completes)
 * are in {@code DecisionTwinSequenceChecks}, which exists only where the twin programs do.
 *
 * <p>The class is not instrumented (it writes files after the check, when the runtime is torn
 * down); the programs it runs are in instrumented classes.
 */
@JmcIgnoreInstrumentation
public class DecisionSequenceChecks {

    private static final String REPORT_PATH = "build/test-results/jmc-report";

    /** A counter of three threads under the random strategy, 20 iterations. */
    @Test
    public void counterRandom() {
        run("counterRandom", "random", 20, null, () -> new ParametricCounter(3).run());
    }

    /** A counter of three threads under the PCT strategy, 20 iterations. */
    @Test
    public void counterPct() {
        run("counterPct", "pct", 20, null, () -> new ParametricCounter(3).run());
    }

    /** Two spawned processes parked on a receive while main awaits them (mp-random, 10 iterations). */
    @Test
    public void mpTwoChildrenParked() {
        run("mpTwoChildrenParked", "mp-random", 10, null, DecisionPrograms::mpTwoChildrenParked);
    }

    /** A choice and a message, delivered values (mp-random, 10 iterations). */
    @Test
    public void mpValues() {
        run("mpValues", "mp-random", 10, null, DecisionPrograms::mpValues);
    }

    /**
     * A counter of three threads under the random strategy wrapped in a strategy that returns
     * block-execution at decision 3, 4 or 5 of every second iteration. The budget is 20 counted
     * iterations; the checker does not count the blocked ones and adds one each, so a run has 40
     * iterations, 20 of them ended by block-execution (the iterations 0, 2, …, 38; each has more
     * than five decisions).
     */
    @Test
    public void counterBlockExecution() {
        run("counterBlockExecution", "random", 20, null, () -> new ParametricCounter(3).run(),
                d -> new BlockAtIndexStrategy(d, 3, 3, 2));
    }

    /** The four-thread program {@code big0} under the trust estimation strategy (LIFO, 100). */
    @Test
    public void big0TrustEstimation() {
        run("big0TrustEstimation", "trust-estimation", 100, TrustStrategy.SchedulingPolicy.LIFO,
                DecisionPrograms::big0);
    }

    /**
     * Runs a program under the trust strategy, with the policy of {@code JMC_DEC_POLICY}.
     *
     * @param name the method name, which names the files
     * @param program the program
     */
    static void trust(String name, JmcFunctionalTestTarget.Target program) {
        TrustStrategy.SchedulingPolicy policy =
                TrustStrategy.SchedulingPolicy.valueOf(env("JMC_DEC_POLICY", "FIFO"));
        run(name, "trust", 0, policy, program);
    }

    private static void run(String name, String strategy, int iterations,
            TrustStrategy.SchedulingPolicy policy, JmcFunctionalTestTarget.Target program) {
        run(name, strategy, iterations, policy, program, d -> d);
    }

    private static void run(String name, String strategy, int iterations,
            TrustStrategy.SchedulingPolicy policy, JmcFunctionalTestTarget.Target program,
            UnaryOperator<SchedulingStrategy> inner) {
        long seed = Long.parseLong(env("JMC_DEC_SEED", "1"));
        String tag = env("JMC_DEC_TAG", "r1");
        Path out = Paths.get(env("JMC_DEC_OUT", "build/decision-sequences"));
        String label = policy != null ? policy.name() : "-";
        String base = name + "." + label + "-s" + seed + "." + tag;
        Path decFile = out.resolve(base + ".dec");
        JmcCheckerConfiguration.Builder builder = new JmcCheckerConfiguration.Builder()
                .numIterations(iterations)
                .seed(seed)
                .reportPath(REPORT_PATH)
                .timeout(Duration.ofSeconds(600))
                .strategyConstructor(c -> wrap(strategy, c, decFile, inner));
        if (policy != null) {
            builder.schedulingPolicy(policy);
        }
        String result;
        try {
            JmcModelCheckerReport report =
                    new JmcModelChecker(builder.build()).check(new JmcFunctionalTestTarget(name,
                            program));
            result = "ok iterations=" + report.getTotalIterations() + " blocked="
                    + report.getBlockedIterations() + " error=" + oneLine(report.getErrorMessage());
        } catch (Throwable t) {
            result = "threw " + t.getClass().getName() + ": " + oneLine(t.getMessage());
        }
        write(out.resolve(base + ".result"), result + "\n");
    }

    private static SchedulingStrategy wrap(String strategy, SchedulingStrategyConfiguration c,
            Path file, UnaryOperator<SchedulingStrategy> inner) {
        try {
            return new DecisionRecordingStrategy(
                    inner.apply(SchedulingStrategyFactory.createSchedulingStrategy(strategy, c)),
                    file);
        } catch (JmcInvalidStrategyException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String oneLine(String s) {
        return s == null ? "-" : s.replace('\n', ' ').replace('\t', ' ');
    }

    private static String env(String key, String dflt) {
        String v = System.getenv(key);
        return v == null || v.isEmpty() ? dflt : v;
    }

    private static void write(Path file, String content) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
