package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.TestorStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * Trust on programs that can deadlock on locks. A check explores each complete execution once, ends
 * each deadlocked execution, and counts it as blocked. The expected executions are those of all the
 * interleavings of the steps of the program.
 */
@JmcIgnoreInstrumentation
public class LockDeadlockTest {

    private static final String OPPOSITE = "l0 l1 u1 u0|l1 l0 u0 u1";

    /** The different executions of a program, found by trying every interleaving of its steps. */
    @JmcIgnoreInstrumentation
    private static final class Interleavings {
        final Set<String> complete = new TreeSet<>();
        final Set<String> deadlocked = new TreeSet<>();
        /** The number of complete executions in which an assumption does not hold. */
        int stopped = 0;
        private final Set<String> seen = new TreeSet<>();
        private final List<String[]> threads = new ArrayList<>();

        Interleavings(List<String> scripts) {
            scripts.forEach(s -> threads.add(s.split(" ")));
            Map<String, String> result = new TreeMap<>();
            result.put("x", "0");
            explore(new int[threads.size()], result, Map.of(), "");
        }

        private void explore(
                int[] at, Map<String, String> result, Map<Character, Integer> held, String writes) {
            // Two executions are the same if each lock is taken in the same order, each read sees
            // the same write, and the writes are in the same order.
            String state = Arrays.toString(at) + result + writes;
            if (!seen.add(state)) {
                return;
            }
            boolean ended = true;
            boolean moved = false;
            for (int t = 0; t < at.length; t++) {
                if (at[t] == threads.get(t).length) {
                    continue;
                }
                ended = false;
                String step = threads.get(t)[at[t]];
                Map<String, String> next = new TreeMap<>(result);
                Map<Character, Integer> nextHeld = new TreeMap<>(held);
                String nextWrites = writes;
                if (step.startsWith("l")) {
                    if (held.containsKey(step.charAt(1))) {
                        continue;
                    }
                    nextHeld.put(step.charAt(1), t);
                    next.merge(step, "" + (t + 1), String::concat);
                } else if (step.startsWith("u")) {
                    nextHeld.remove(step.charAt(1));
                } else if (step.equals("r")) {
                    long before =
                            Arrays.stream(threads.get(t), 0, at[t])
                                    .filter("r"::equals)
                                    .count();
                    next.put("r" + (t + 1) + (before + 1), result.get("x"));
                } else if (step.equals("s")) {
                    long number =
                            1
                                    + Arrays.stream(threads.get(t), 0, at[t])
                                            .filter("s"::equals)
                                            .count();
                    int[] nextAt = at.clone();
                    nextAt[t]++;
                    next.put("s" + (t + 1) + number, "0");
                    explore(nextAt, next, nextHeld, nextWrites);
                    next.put("s" + (t + 1) + number, "1");
                } else if (step.equals("a")) {
                    next.put("a" + (t + 1), result.get("x"));
                } else {
                    next.put("x", "" + (t + 1));
                    nextWrites += t + 1;
                }
                moved = true;
                int[] nextAt = at.clone();
                nextAt[t]++;
                if (step.equals("a") && !result.get("x").equals("0")) {
                    // The thread ends here, and keeps its locks.
                    nextAt[t] = threads.get(t).length;
                }
                explore(nextAt, next, nextHeld, nextWrites);
            }
            if (ended) {
                complete.add(result.toString());
                stopped +=
                        result.entrySet().stream()
                                        .anyMatch(
                                                e ->
                                                        e.getKey().startsWith("a")
                                                                && !e.getValue().equals("0"))
                                ? 1
                                : 0;
            } else if (!moved) {
                deadlocked.add(state);
            }
        }
    }

    private static JmcCheckerConfiguration.Builder configuration(SchedulingPolicy policy)
            throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .schedulingPolicy(policy)
                .numIterations(10000)
                .seed(1L)
                .reportPath(Files.createTempDirectory("jmc-lock-deadlock").toString())
                .debug(false);
    }

    /** Runs a check, which must end, and returns the results of its complete executions. */
    private static List<String> results(
            JmcCheckerConfiguration config, Supplier<String> program, int[] blocked)
            throws Exception {
        List<String> results = Collections.synchronizedList(new ArrayList<>());
        JmcModelCheckerReport report =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(60),
                        () ->
                                new JmcModelChecker(config)
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "locks", () -> results.add(program.get()))));
        blocked[0] = report.getBlockedIterations();
        return results.stream().sorted().toList();
    }

    private static void compare(String program, SchedulingPolicy policy, boolean debug)
            throws Exception {
        List<String> scripts = List.of(program.split("\\|"));
        Interleavings expected = new Interleavings(scripts);
        int[] blocked = new int[1];
        List<String> results =
                results(
                        configuration(policy)
                                .debug(debug)
                                .solver(program.contains("s") ? "z3" : "off")
                                .build(),
                        () -> LockDeadlockProgram.run(scripts, 3),
                        blocked);
        String text = program + " with " + policy;
        assertEquals(List.copyOf(expected.complete), results, text);
        assertEquals(
                expected.deadlocked.size() + expected.stopped,
                blocked[0],
                "blocked executions, " + text);
    }

    /** The executions of the simplest program: either thread first, or a deadlock. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void twoLocksInOppositeOrders(SchedulingPolicy policy) throws Exception {
        Interleavings expected = new Interleavings(List.of(OPPOSITE.split("\\|")));
        assertEquals(2, expected.complete.size());
        assertEquals(1, expected.deadlocked.size());
        compare(OPPOSITE, policy, false);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                // a value that decides nothing, read before the locks
                "r l0 l1 u1 u0|l1 l0 u0 u1|w",
                // accesses while a lock is held
                "l0 w l1 r u1 u0|l1 r l0 w u0 u1",
                // three threads in a circle
                "l0 l1 u1 u0|l1 l2 u2 u1|l2 l0 u0 u2",
                // a third thread waits for one of the locks
                "l0 l1 u1 u0|l1 l0 u0 u1|l0 u0",
                // a thread ends without releasing its lock
                "l0|l0 u0|w l0 u0",
                // no deadlock: a third lock orders the two threads
                "l2 l0 l1 u1 u0 u2|l2 l1 l0 u0 u1 u2",
                // the threads can deadlock twice
                "l0 l1 u1 u0 l0 l1 u1 u0|l1 l0 u0 u1",
                // a thread that ends at a failed assumption keeps its lock
                "l0 a u0|l0 u0|w",
                "l0 l1 a u1 u0|l1 l0 u0 u1|w",
                // symbolic conditions before, between and inside the locks
                "s l0 l1 u1 u0|l1 l0 u0 u1",
                "l0 s l1 u1 u0|l1 s l0 u0 u1",
                "s l0 l1 s u1 u0|l1 l0 r u0 u1|w"
            })
    void everyExecutionOnce(String program) throws Exception {
        for (SchedulingPolicy policy : SchedulingPolicy.values()) {
            compare(program, policy, false);
        }
        // With debug, trust also checks the graph of each execution.
        compare(program, SchedulingPolicy.FIFO, true);
    }

    /** Random programs of two or three threads and two or three locks, always the same ones. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void randomPrograms(SchedulingPolicy policy) throws Exception {
        Random random = new Random(7);
        int withDeadlock = 0;
        for (int i = 0; i < 60; i++) {
            String program = randomProgram(random);
            withDeadlock +=
                    new Interleavings(List.of(program.split("\\|"))).deadlocked.isEmpty() ? 0 : 1;
            compare(program, policy, false);
        }
        assertTrue(withDeadlock >= 15, "programs that can deadlock: " + withDeadlock);
    }

    private static String randomProgram(Random random) {
        List<String> scripts = new ArrayList<>();
        int threads = 2 + random.nextInt(2);
        int locks = random.nextInt(3) == 0 ? 3 : 2;
        for (int t = 0; t < threads; t++) {
            List<String> steps = new ArrayList<>();
            List<Integer> held = new ArrayList<>();
            boolean written = false;
            for (int i = 0; i < 5; i++) {
                int kind = random.nextInt(6);
                int lock = random.nextInt(locks);
                if (kind == 0) {
                    // At most one write in each of two threads, so that the last value and the
                    // values read tell the executions apart.
                    boolean write = random.nextBoolean() && t < 2 && !written;
                    written |= write;
                    steps.add(write ? "w" : "r");
                } else if (kind == 1 && !held.isEmpty()) {
                    steps.add("u" + held.remove(random.nextInt(held.size())));
                } else if (!held.contains(lock)) {
                    held.add(lock);
                    steps.add("l" + lock);
                }
            }
            while (!held.isEmpty()) {
                steps.add("u" + held.remove(held.size() - 1));
            }
            scripts.add(steps.isEmpty() ? "r" : String.join(" ", steps));
        }
        return String.join("|", scripts);
    }

    /**
     * Main is stopped after the deadlock. An assertion that fails then is not a violation, and what
     * a main that catches the exception goes on to return is not counted.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whatMainDoesAfterTheDeadlock(boolean swallow) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                swallow ? List.of("", "12", "21") : List.of("12", "21"),
                results(
                        configuration(SchedulingPolicy.FIFO).build(),
                        () -> LockDeadlockProgram.assertionAfterTheDeadlock(swallow),
                        blocked));
        assertEquals(1, blocked[0], "deadlocked executions");
    }

    /** Main never reaches the call that JMC does not support. */
    @Test
    void whatIsNotSupportedAfterTheDeadlock() throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of(),
                results(
                        configuration(SchedulingPolicy.FIFO).build(),
                        LockDeadlockProgram::unsupportedAfterTheDeadlock,
                        blocked));
        assertEquals(1, blocked[0], "deadlocked executions");
    }

    private static void refused(Supplier<String> program, String text) throws Exception {
        for (SchedulingPolicy policy : SchedulingPolicy.values()) {
            // Without a bound on the events, which would end a thread that goes on for ever.
            JmcCheckerConfiguration config = configuration(policy).maxEvents(0).build();
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> results(config, program, new int[1]),
                            "the check must not pass with " + policy);
            assertTrue(e.toString().contains(text), e.toString());
        }
    }

    /** Tasks that wait for a notification are not in a deadlock; trust does not model them. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void waitIsNotSupported(boolean swallow) throws Exception {
        refused(() -> LockDeadlockProgram.waitAndNotify(swallow), "java.lang.Object.wait()");
    }

    /** Nor is a task that takes a lock again: it gets it. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void takingALockTwiceIsNoDeadlock(SchedulingPolicy policy) throws Exception {
        for (Supplier<String> program :
                List.<Supplier<String>>of(
                        LockDeadlockProgram::sameLockTwice, LockDeadlockProgram::sameLockTwiceInMain)) {
            int[] blocked = new int[1];
            assertEquals(List.of("complete"), results(configuration(policy).build(), program, blocked));
            assertEquals(0, blocked[0]);
        }
    }

    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void monitorsInOppositeOrders(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of("12", "21"),
                results(configuration(policy).build(), LockDeadlockProgram::monitors, blocked));
        assertEquals(1, blocked[0], "deadlocked executions");
    }

    /**
     * What main does in a {@code finally} block after the deadlock is not part of the execution.
     * The reader sees 0 or 1 in each complete execution, and only 0 in the deadlock.
     */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void mainReleasesInAFinallyBlock(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of("mt 0", "mt 1", "tm 0", "tm 1"),
                results(
                        configuration(policy).build(),
                        LockDeadlockProgram::mainWithFinally,
                        blocked));
        assertEquals(1, blocked[0], "deadlocked executions");
    }

    /**
     * A deadlocked execution counts for the number of iterations, also if there is no other. The
     * writes of main in its {@code finally} block do not count for the bound on the events; the
     * initialisers of classes that other tests in the JVM have used do.
     */
    @Test
    void deadlocksCountAsIterations() throws Exception {
        int[] blocked = new int[1];
        JmcCheckerConfiguration config =
                configuration(SchedulingPolicy.FIFO).numIterations(3).maxEvents(500).build();
        assertEquals(
                List.of(),
                results(config, LockDeadlockProgram::alwaysDeadlocks, blocked),
                "complete executions");
        assertEquals(2, blocked[0], "blocked executions before the last iteration");
    }

    /** The estimates of the number of executions; the mean is close to the real number. */
    private static double mean(List<Double> estimates) {
        assertTrue(estimates.size() >= 300, "number of estimates: " + estimates.size());
        return estimates.stream().mapToDouble(d -> d).average().orElseThrow();
    }

    /** Collects the estimates of {@link TrustEstimationStrategy}. */
    @JmcIgnoreInstrumentation
    private static final class Estimator extends TrustEstimationStrategy {
        private final List<Double> estimates;

        Estimator(SchedulingStrategyConfiguration c, List<Double> estimates) {
            super(c.getSeed(), SchedulingPolicy.FIFO, false, c.getReportPath());
            this.estimates = estimates;
        }

        @Override
        public void recordEstimation() {
            estimates.add((double) tEst.getExpectedValue());
        }
    }

    /** Collects the estimates of {@link TestorStrategy}. */
    @JmcIgnoreInstrumentation
    private static final class StochasticEstimator extends TestorStrategy {
        private final List<Double> estimates;

        StochasticEstimator(SchedulingStrategyConfiguration c, List<Double> estimates) {
            super(c.getSeed(), SchedulingPolicy.FIFO, false, c.getReportPath(), 2);
            this.estimates = estimates;
        }

        @Override
        public void recordEstimation() {
            estimates.add((double) testor.getRealExpectedValue());
        }
    }

    /**
     * The two estimators of trust count the deadlock and the executions found from it. In this
     * program every revisit leads to an execution, so the mean is the number of executions. They draw
     * numbers without the seed; an estimate is off by about 1, so the mean of 300 by about 0.06.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void estimatedNumberOfExecutions(boolean single) throws Exception {
        List<Double> estimates = Collections.synchronizedList(new ArrayList<>());
        JmcCheckerConfiguration config =
                configuration(SchedulingPolicy.FIFO)
                        .numIterations(500)
                        .strategyConstructor(
                                c ->
                                        single
                                                ? new Estimator(c, estimates)
                                                : new StochasticEstimator(c, estimates))
                        .build();
        results(
                config,
                () -> LockDeadlockProgram.run(List.of(OPPOSITE.split("\\|")), 2),
                new int[1]);
        assertEquals(3.0, mean(estimates), 0.4, "mean of the estimates");
    }
}
