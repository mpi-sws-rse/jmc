package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Threads that are the first to use a class with a static initialiser, or a value that is computed
 * once and kept in static fields. Each program exists with and without a violation:
 *
 * <ul>
 *   <li>the violation is found, and is the one of the program;
 *   <li>a program without one passes;
 *   <li>under trust, a class with an initialiser is refused if two threads use it and neither main
 *       nor a single thread has done so before.
 * </ul>
 *
 * <p>A check that hangs cannot be ended, and JMC runs one check at a time. So each test needs a JVM
 * of its own, and there is one method for each program and strategy.
 *
 * <p>The tests are skipped if the agent of the JVM does not manage static initialisation, unless
 * the system property {@code jmc.test.measureStatics} is {@code true}. They then show what the
 * programs give without it: some fail, depending on the seed.
 *
 * <p>The system property {@code jmc.test.workerSeed} sets the seed; it is 1 by default. The
 * property {@code jmc.test.workerPolicy} sets the scheduling policy of trust: {@code FIFO}, {@code
 * LIFO} or {@code RANDOM}, the default. Trust uses the seed under {@code RANDOM} only. Static
 * state may survive a check, so another seed or policy also needs another JVM.
 */
@JmcIgnoreInstrumentation
public class WorkerInitialisedClassTest {

    /** The iterations under random and pct, in which the threads run in both orders. */
    private static final int ITERATIONS = 200;

    /** More iterations than a program here has executions under trust, which ends by itself. */
    private static final int TRUST_BOUND = 10_000;

    /** The time after which a check is given up, in milliseconds. */
    private static final long LIMIT = 60_000;

    /** The violation of the programs that have one: both threads see the initial value. */
    private static final String VIOLATION = "expected 1 and 1, found 0 and 0";

    /** A program that can be interrupted. */
    private interface Program {
        void run() throws InterruptedException;
    }

    @BeforeEach
    void onlyWithManagedStaticsOrAsMeasurement() {
        assumeTrue(
                "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY))
                        || Boolean.getBoolean("jmc.test.measureStatics"),
                "the agent does not manage static initialisation in this JVM");
    }

    /** Returns the seed. A property that is not a number fails the test. */
    private static long seed() {
        return Long.parseLong(System.getProperty("jmc.test.workerSeed", "1"));
    }

    /** Returns the scheduling policy of trust. A property that names none fails the test. */
    private static TrustStrategy.SchedulingPolicy policy() {
        return TrustStrategy.SchedulingPolicy.valueOf(
                System.getProperty("jmc.test.workerPolicy", "RANDOM"));
    }

    /** Runs the check and says how it ends. */
    private static String check(
            String strategy,
            long seed,
            TrustStrategy.SchedulingPolicy policy,
            Program program) {
        boolean trust = strategy.equals("trust");
        int bound = trust ? TRUST_BOUND : ITERATIONS;
        try {
            JmcCheckerConfiguration config =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType(strategy)
                            .seed(seed)
                            .schedulingPolicy(policy)
                            .numIterations(bound)
                            .reportPath("build/test-results/statics")
                            .build();
            JmcModelCheckerReport report =
                    new JmcModelChecker(config)
                            .check(
                                    new JmcFunctionalTestTarget(
                                            "statics", () -> runUnchecked(program)));
            long iterations = report.getTotalIterations();
            return trust && iterations >= bound
                    ? "incomplete after " + iterations + " iterations"
                    : "pass after " + iterations + " iterations";
        } catch (JmcCheckerException e) {
            String message = String.valueOf(e.getMessage());
            return message.startsWith("not supported: ")
                    ? "refused: " + message
                    : "failure: " + message;
        } catch (Throwable e) {
            return "other failure: " + e;
        }
    }

    private static void runUnchecked(Program program) {
        try {
            program.run();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the check in a thread of its own, and gives it up at the time limit. */
    private static String outcome(String strategy, Program program) throws InterruptedException {
        long seed = seed();
        TrustStrategy.SchedulingPolicy policy = policy();
        AtomicReference<String> outcome = new AtomicReference<>();
        Thread checker =
                new Thread(
                        () -> outcome.set(check(strategy, seed, policy, program)), "checker");
        checker.setDaemon(true);
        checker.start();
        checker.join(LIMIT);
        String end = outcome.get();
        return end != null ? end : "timed out after " + LIMIT + " ms";
    }

    private static void assertOutcome(
            boolean asExpected, String name, String strategy, String expected, String outcome) {
        String run =
                name
                        + " under "
                        + strategy
                        + " with seed "
                        + seed()
                        + (strategy.equals("trust") ? " and policy " + policy() : "");
        assertTrue(asExpected, run + ": expected " + expected + ", but " + outcome);
    }

    /** Asserts that the check finds the violation of the program, and no other. */
    private static void assertViolation(String name, String strategy, Program program)
            throws InterruptedException {
        String outcome = outcome(strategy, program);
        assertOutcome(
                outcome.startsWith("failure: ") && outcome.contains(VIOLATION),
                name,
                strategy,
                "failure: " + VIOLATION,
                outcome.startsWith("pass ")
                        ? outcome.replaceFirst("pass", "pass (violation missed)")
                        : outcome);
    }

    /** Asserts that the check runs to its end without a failure. */
    private static void assertPasses(String name, String strategy, Program program)
            throws InterruptedException {
        String outcome = outcome(strategy, program);
        assertOutcome(outcome.startsWith("pass "), name, strategy, "pass", outcome);
    }

    /**
     * Asserts that trust refuses the class. The second thread uses it after or during its
     * initialisation, which gives two messages.
     */
    private static void assertRefused(String name, Class<?> late, Program program)
            throws InterruptedException {
        String outcome = outcome("trust", program);
        String start = "refused: not supported: class " + late.getName();
        assertOutcome(
                outcome.equals(
                                start
                                        + " is first used after a thread was started, by two"
                                        + " tasks")
                        || outcome.equals(
                                start + " is used by a task while another task initializes it"),
                name,
                "trust",
                start,
                outcome);
    }

    @Test
    void initRaceRacyRandom() throws InterruptedException {
        assertViolation(
                "JavaStaticInitRaceRacy", "random", () -> new JavaStaticInitRaceRacy().run());
    }

    @Test
    void initRaceRacyPct() throws InterruptedException {
        assertViolation("JavaStaticInitRaceRacy", "pct", () -> new JavaStaticInitRaceRacy().run());
    }

    @Test
    void initRaceRacyTrust() throws InterruptedException {
        assertRefused(
                "JavaStaticInitRaceRacy",
                JavaStaticInitRaceRacy.Snapshot.class,
                () -> new JavaStaticInitRaceRacy().run());
    }

    @Test
    void initRaceSafeRandom() throws InterruptedException {
        assertPasses("JavaStaticInitRaceSafe", "random", () -> new JavaStaticInitRaceSafe().run());
    }

    @Test
    void initRaceSafePct() throws InterruptedException {
        assertPasses("JavaStaticInitRaceSafe", "pct", () -> new JavaStaticInitRaceSafe().run());
    }

    @Test
    void initRaceSafeTrust() throws InterruptedException {
        assertRefused(
                "JavaStaticInitRaceSafe",
                JavaStaticInitRaceSafe.Once.class,
                () -> new JavaStaticInitRaceSafe().run());
    }

    @Test
    void holderRacyRandom() throws InterruptedException {
        assertViolation("JavaStaticHolderRacy", "random", () -> new JavaStaticHolderRacy().run());
    }

    @Test
    void holderRacyPct() throws InterruptedException {
        assertViolation("JavaStaticHolderRacy", "pct", () -> new JavaStaticHolderRacy().run());
    }

    @Test
    void holderRacyTrust() throws InterruptedException {
        assertViolation("JavaStaticHolderRacy", "trust", () -> new JavaStaticHolderRacy().run());
    }

    @Test
    void holderSafeRandom() throws InterruptedException {
        assertPasses("JavaStaticHolderSafe", "random", () -> new JavaStaticHolderSafe().run());
    }

    @Test
    void holderSafePct() throws InterruptedException {
        assertPasses("JavaStaticHolderSafe", "pct", () -> new JavaStaticHolderSafe().run());
    }

    @Test
    void holderSafeTrust() throws InterruptedException {
        assertPasses("JavaStaticHolderSafe", "trust", () -> new JavaStaticHolderSafe().run());
    }

    @Test
    void defaultRacyRandom() throws InterruptedException {
        assertViolation("JavaStaticDefaultRacy", "random", () -> new JavaStaticDefaultRacy().run());
    }

    @Test
    void defaultRacyPct() throws InterruptedException {
        assertViolation("JavaStaticDefaultRacy", "pct", () -> new JavaStaticDefaultRacy().run());
    }

    @Test
    void defaultRacyTrust() throws InterruptedException {
        assertViolation("JavaStaticDefaultRacy", "trust", () -> new JavaStaticDefaultRacy().run());
    }

    @Test
    void defaultSafeRandom() throws InterruptedException {
        assertPasses("JavaStaticDefaultSafe", "random", () -> new JavaStaticDefaultSafe().run());
    }

    @Test
    void defaultSafePct() throws InterruptedException {
        assertPasses("JavaStaticDefaultSafe", "pct", () -> new JavaStaticDefaultSafe().run());
    }

    @Test
    void defaultSafeTrust() throws InterruptedException {
        assertPasses("JavaStaticDefaultSafe", "trust", () -> new JavaStaticDefaultSafe().run());
    }
}
