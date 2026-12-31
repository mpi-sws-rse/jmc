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
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * Trust on programs with {@code wait}, {@code notify} and {@code notifyAll}. A check explores each
 * complete execution once, and counts an execution as blocked in which a thread waits for ever. The
 * expected executions are those of all the interleavings of the steps of the program.
 */
@JmcIgnoreInstrumentation
public class WaitNotifyTest {

    private static final String SEVERAL =
            "java.lang.Object.notify() while several threads wait on the object, under trust";

    /** The different executions of a program, found by trying every interleaving of its steps. */
    @JmcIgnoreInstrumentation
    private static final class Interleavings {
        /** What a thread does next: the step, a wait it has decided on, nothing, or the monitor. */
        private static final int STEP = 0;

        private static final int MUST_WAIT = 1;
        private static final int WAITS = 2;
        private static final int NOTIFIED = 3;

        /** The results of the complete executions; two executions can have the same one. */
        final List<String> complete = new ArrayList<>();

        final Set<String> blocked = new TreeSet<>();

        /** Whether there is a call of notify that finds several waiting threads. */
        boolean notifyOfSeveral = false;

        /** Whether a thread takes a monitor again after a wait. */
        boolean woken = false;

        private final Set<String> seen = new TreeSet<>();
        private final List<String[]> threads = new ArrayList<>();

        Interleavings(List<String> scripts) {
            scripts.forEach(s -> threads.add(s.split(" ")));
            Map<String, String> result = new TreeMap<>();
            result.put("x", "0");
            explore(new int[threads.size()], new int[threads.size()], result, Map.of(), "");
        }

        private void explore(
                int[] at,
                int[] phase,
                Map<String, String> result,
                Map<Character, Integer> held,
                String writes) {
            // Two executions are the same if each monitor is taken in the same order, each read sees
            // the same write, and the writes are in the same order.
            String state = Arrays.toString(at) + Arrays.toString(phase) + result + writes;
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
                if (phase[t] == WAITS) {
                    continue;
                }
                String step = threads.get(t)[at[t]];
                char kind = step.charAt(0);
                char monitor = step.length() > 1 ? step.charAt(1) : ' ';
                int[] nextAt = at.clone();
                int[] nextPhase = phase.clone();
                Map<String, String> next = new TreeMap<>(result);
                Map<Character, Integer> nextHeld = new TreeMap<>(held);
                String nextWrites = writes;
                if (kind == 'l' || phase[t] == NOTIFIED) {
                    if (held.containsKey(monitor)) {
                        continue;
                    }
                    woken |= phase[t] == NOTIFIED;
                    nextHeld.put(monitor, t);
                    next.merge("l" + monitor, "" + (t + 1), String::concat);
                    nextPhase[t] = STEP;
                    if (kind != 'c') {
                        nextAt[t]++;
                    }
                } else if (kind == 't' || phase[t] == MUST_WAIT) {
                    nextHeld.remove(monitor);
                    nextPhase[t] = WAITS;
                } else if (kind == 'c' || kind == 'r') {
                    next.merge("r" + (t + 1), result.get("x"), String::concat);
                    if (kind == 'c' && result.get("x").equals("0")) {
                        nextPhase[t] = MUST_WAIT;
                    } else {
                        nextAt[t]++;
                    }
                } else if (kind == 'n' || kind == 'N') {
                    int waiting = 0;
                    for (int other = 0; other < at.length; other++) {
                        if (phase[other] == WAITS
                                && threads.get(other)[at[other]].charAt(1) == monitor) {
                            waiting++;
                            nextPhase[other] = NOTIFIED;
                        }
                    }
                    if (kind == 'n' && waiting > 1) {
                        notifyOfSeveral = true;
                        return;
                    }
                    nextAt[t]++;
                } else if (kind == 'u') {
                    nextHeld.remove(monitor);
                    nextAt[t]++;
                } else {
                    next.put("x", "" + (t + 1));
                    nextWrites += t + 1;
                    nextAt[t]++;
                }
                moved = true;
                explore(nextAt, nextPhase, next, nextHeld, nextWrites);
            }
            if (ended) {
                complete.add(result.toString());
            } else if (!moved) {
                blocked.add(state);
            }
        }
    }

    private static JmcCheckerConfiguration.Builder configuration(SchedulingPolicy policy)
            throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .schedulingPolicy(policy)
                .numIterations(100000)
                .seed(1L)
                .reportPath(Files.createTempDirectory("jmc-wait-notify").toString())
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
                                                        "wait", () -> results.add(program.get()))));
        blocked[0] = report.getBlockedIterations();
        return results.stream().sorted().toList();
    }

    private static Interleavings compare(String program, SchedulingPolicy policy, boolean debug)
            throws Exception {
        List<String> scripts = List.of(program.split("\\|"));
        Interleavings expected = new Interleavings(scripts);
        String text = program + " with " + policy;
        if (expected.notifyOfSeveral) {
            refused(policy, () -> WaitNotifyProgram.run(scripts, 2), SEVERAL, text);
            return expected;
        }
        int[] blocked = new int[1];
        List<String> results =
                results(
                        configuration(policy).debug(debug).build(),
                        () -> WaitNotifyProgram.run(scripts, 2),
                        blocked);
        assertEquals(expected.complete.stream().sorted().toList(), results, text);
        assertEquals(expected.blocked.size(), blocked[0], "blocked executions, " + text);
        return expected;
    }

    private static void refused(
            SchedulingPolicy policy, Supplier<String> program, String message, String text)
            throws Exception {
        JmcCheckerConfiguration config = configuration(policy).build();
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> results(config, program, new int[1]),
                        "the check must not pass: " + text);
        assertEquals("not supported: " + message, e.getMessage(), text);
    }

    /**
     * The thread waits first and is woken, or it sees the write and does not wait: by hand. Without
     * the condition, the notification is lost if it comes first, and the thread waits for ever.
     */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void countedByHand(SchedulingPolicy policy) throws Exception {
        Interleavings withCondition = compare("l0 c0 u0|l0 w n0 u0", policy, false);
        assertEquals(
                Set.of("{l0=21, r1=2, x=2}", "{l0=121, r1=02, x=2}"),
                Set.copyOf(withCondition.complete));
        assertEquals(2, withCondition.complete.size());
        assertEquals(0, withCondition.blocked.size());
        Interleavings without = compare("l0 t0 u0|l0 n0 u0", policy, false);
        assertEquals(List.of("{l0=121, x=0}"), without.complete);
        assertEquals(1, without.blocked.size());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                // nobody waits, nobody is notified
                "l0 n0 N0 u0|l0 w u0",
                "l0 t0 u0|l0 w u0|w",
                // two threads are woken, and take the monitor in either order
                "l0 c0 u0|l0 c0 u0|l0 w N0 u0",
                "l0 t0 r u0|l0 t0 u0|l0 N0 u0 w",
                // a third thread takes the monitor before the woken one
                "l0 t0 r u0|l0 N0 u0|l0 w u0",
                "l0 t0 u0|l0 N0 w u0 l0 r u0|l0 u0",
                // two woken threads and another one compete for the monitor
                "l0 t0 u0|l0 t0 u0|l0 N0 u0|l0 u0",
                // two notifications, of which one, both or none finds the thread
                "l0 t0 u0 l0 t0 u0|l0 n0 u0 l0 n0 u0",
                "l0 t0 t0 r u0|l0 N0 u0|l0 N0 w u0",
                // two notifications in one block wake the thread once
                "l0 t0 t0 u0|l0 n0 n0 u0",
                // each thread wakes the other
                "l0 N0 t0 u0|l0 N0 t0 u0",
                "l0 t0 N0 u0|l0 N0 t0 u0",
                // the write is outside the monitor: the notification can be lost
                "l0 c0 u0|w l0 n0 u0",
                "l0 c0 u0|l0 n0 u0 w",
                // the waiting thread keeps the other monitor
                "l1 l0 t0 u0 u1|l1 l0 N0 u0 u1",
                "l1 l0 t0 u0 u1|l0 N0 u0 l1 w u1",
                "l0 l1 t0 u1 u0|l0 N0 u0|l1 r u1 w",
                // two monitors
                "l0 t0 u0 l1 N1 u1|l1 l0 N0 u0 t1 u1",
                // several threads can wait for one notification
                "l0 t0 u0|l0 t0 u0|l0 n0 u0",
                "l0 c0 u0|l0 c0 u0|l0 w n0 n0 u0",
            })
    void everyExecutionOnce(String program) throws Exception {
        for (SchedulingPolicy policy : SchedulingPolicy.values()) {
            compare(program, policy, false);
        }
        // With debug, trust also checks the graph of each execution.
        compare(program, SchedulingPolicy.FIFO, true);
    }

    /** Random programs of two or three threads and two monitors, always the same ones. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void randomPrograms(SchedulingPolicy policy) throws Exception {
        Random random = new Random(11);
        int woken = 0;
        int blocked = 0;
        int refused = 0;
        for (int i = 0; i < 150; i++) {
            Interleavings expected = compare(randomProgram(random), policy, false);
            woken += expected.woken && !expected.notifyOfSeveral ? 1 : 0;
            blocked += expected.blocked.isEmpty() || expected.notifyOfSeveral ? 0 : 1;
            refused += expected.notifyOfSeveral ? 1 : 0;
        }
        String text = woken + " woken, " + blocked + " blocked, " + refused + " refused";
        assertTrue(woken >= 40 && blocked >= 40 && refused >= 3, text);
    }

    private static String randomProgram(Random random) {
        List<String> scripts = new ArrayList<>();
        int threads = 2 + random.nextInt(2);
        for (int t = 0; t < threads; t++) {
            List<String> steps = new ArrayList<>();
            // One write in each thread, so that a value read tells the write.
            boolean[] written = new boolean[1];
            int blocks = 1 + random.nextInt(threads == 2 ? 2 : 1);
            for (int b = 0; b < blocks; b++) {
                int outer = random.nextInt(4) == 0 ? 1 : 0;
                boolean nested = random.nextInt(4) == 0;
                access(random, steps, written);
                steps.add("l" + outer);
                inside(random, steps, written, List.of(outer));
                if (nested) {
                    steps.add("l" + (1 - outer));
                    inside(random, steps, written, List.of(outer, 1 - outer));
                    steps.add("u" + (1 - outer));
                }
                steps.add("u" + outer);
            }
            scripts.add(String.join(" ", steps));
        }
        return String.join("|", scripts);
    }

    private static void inside(
            Random random, List<String> steps, boolean[] written, List<Integer> held) {
        int number = 1 + random.nextInt(2);
        for (int i = 0; i < number; i++) {
            int monitor = held.get(random.nextInt(held.size()));
            switch (random.nextInt(6)) {
                case 0, 1 -> steps.add("t" + monitor);
                case 2 -> steps.add("c" + monitor);
                case 3 -> steps.add("n" + monitor);
                case 4 -> steps.add("N" + monitor);
                default -> access(random, steps, written);
            }
        }
    }

    private static void access(Random random, List<String> steps, boolean[] written) {
        int kind = random.nextInt(3);
        if (kind == 0) {
            steps.add("r");
        } else if (kind == 1 && !written[0]) {
            written[0] = true;
            steps.add("w");
        }
    }

    /** A wait gives up a monitor that is held twice, and takes it twice again. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void monitorHeldTwice(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of("5", "5"),
                results(configuration(policy).build(), WaitNotifyProgram::monitorHeldTwice, blocked));
        assertEquals(0, blocked[0]);
    }

    /** The recorded execution of a failure after a wait fails again. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void replay(SchedulingPolicy policy) throws Exception {
        JmcCheckerConfiguration config = configuration(policy).build();
        List<String> ends = Collections.synchronizedList(new ArrayList<>());
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "wait",
                        () -> {
                            try {
                                ends.add(WaitNotifyProgram.failsAfterTheWait());
                            } catch (AssertionError e) {
                                ends.add(e.getMessage());
                                throw e;
                            }
                        });
        assertThrows(JmcCheckerException.class, () -> new JmcModelChecker(config).check(target));
        assertEquals("the thread did wait", ends.get(ends.size() - 1));
        ends.clear();
        assertTimeoutPreemptively(
                Duration.ofSeconds(60), () -> new JmcModelChecker(config).replay(target));
        assertEquals(List.of("the thread did wait"), ends);
    }

    /** A task of a pool waits, or it sees the write. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void inAPool(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of("false", "true"),
                results(configuration(policy).build(), WaitNotifyProgram::waitsInAPool, blocked));
        assertEquals(0, blocked[0]);
    }

    /** A failure that came first is reported in place of what is not supported. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void failureBeforeTheRefusal(SchedulingPolicy policy) throws Exception {
        failsInTheThread(policy, WaitNotifyProgram::failsBeforeNotifyOfSeveral);
        failsInTheThread(policy, WaitNotifyProgram::failsBeforeAnUnorderedJoin);
    }

    /** The notification of a halted thread wakes nobody, and is not refused. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void notificationOfAHaltedThread(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of(),
                results(
                        configuration(policy).build(),
                        WaitNotifyProgram::notifiesAfterAnAssumption,
                        blocked));
        assertTrue(blocked[0] > 0);
    }

    /**
     * A halted thread keeps the monitor, and its call of wait does not give it up. Main ends only if the halted
     * thread has the monitor last: one execution if the other thread does not wait, and one if it does.
     */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void waitOfAHaltedThread(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of("0", "1"),
                results(
                        configuration(policy).build(),
                        WaitNotifyProgram::waitsAfterAnAssumption,
                        blocked));
        // The halted thread first, or after main, or after the other thread, or last: with a wait and without.
        assertEquals(6, blocked[0]);
    }

    /** As above: main joins the thread that waits in every execution. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void waitOfAHaltedThreadUnordered(String strategy) throws Exception {
        int[] blocked = new int[1];
        List<String> results =
                results(
                        configuration(SchedulingPolicy.FIFO)
                                .strategyType(strategy)
                                .numIterations(500)
                                .build(),
                        WaitNotifyProgram::waitsAfterAnAssumption,
                        blocked);
        assertEquals(Set.of("0", "1"), Set.copyOf(results));
        // The halted thread can also come after the end of main, which has its result then.
        assertTrue(blocked[0] > 0);
    }

    /** The same with a condition: the halted thread takes no signal and keeps the lock. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void awaitOfAHaltedThread(String strategy) throws Exception {
        int[] blocked = new int[1];
        List<String> results =
                results(
                        configuration(SchedulingPolicy.FIFO)
                                .strategyType(strategy)
                                .numIterations(500)
                                .build(),
                        WaitNotifyProgram::awaitsAfterAnAssumption,
                        blocked);
        assertEquals(Set.of("0", "1"), Set.copyOf(results));
        // The halted thread can also come after the end of main, which has its result then.
        assertTrue(blocked[0] > 0);
    }

    /**
     * As above under trust, by hand: the halted thread takes the lock last, whether the other thread waits
     * or not.
     */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void awaitOfAHaltedThreadTrust(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of("0", "1"),
                results(
                        configuration(policy).build(),
                        WaitNotifyProgram::awaitsAfterAnAssumption,
                        blocked));
        // The halted thread first, or after main, or after the other thread, or last: with a wait and without.
        assertEquals(6, blocked[0]);
    }

    /** The signal comes after the wait has begun, or before it and is lost. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void lostSignalOfACondition(SchedulingPolicy policy) throws Exception {
        int[] blocked = new int[1];
        assertEquals(
                List.of("woken"),
                results(configuration(policy).build(), WaitNotifyProgram::awaitsAlways, blocked));
        assertEquals(1, blocked[0]);
    }

    /** The cleanup of the halted thread does not release the lock: main never sees its write. */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    void cleanupOfAHaltedThreadReleasesNoLock(String strategy) throws Exception {
        int[] blocked = new int[1];
        JmcCheckerConfiguration config =
                configuration(SchedulingPolicy.FIFO).strategyType(strategy).numIterations(200).build();
        List<String> results =
                results(
                        config,
                        WaitNotifyProgram::notifiesAndUnlocksAfterAnAssumption,
                        blocked);
        assertEquals(Set.of("0"), Set.copyOf(results));
        assertTrue(blocked[0] > 0);
    }

    /** Coverage is measured of a program with a wait that ends. */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    void coverage(String strategy) throws Exception {
        MeasureGraphCoverageStrategyConfig measure =
                MeasureGraphCoverageStrategyConfig.builder()
                        .debug(false)
                        .recordPath(Files.createTempDirectory("jmc-wait-coverage").toString())
                        .recordPerIteration()
                        .build();
        SchedulingStrategy measured =
                strategy.equals("trust")
                        ? new TrustStrategy(
                                1L,
                                SchedulingPolicy.FIFO,
                                false,
                                Files.createTempDirectory("jmc-wait-notify").toString())
                        : new RandomSchedulingStrategy(
                                1L, Files.createTempDirectory("jmc-wait-notify").toString());
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyConstructor(c -> new MeasureGraphCoverageStrategy(measured, measure))
                        .numIterations(100)
                        .build();
        List<String> scripts = List.of("l0 c0 u0", "l0 w n0 u0");
        List<String> results = results(config, () -> WaitNotifyProgram.run(scripts, 1), new int[1]);
        assertEquals(Set.of("{l0=21, r1=2, x=2}", "{l0=121, r1=02, x=2}"), Set.copyOf(results));
    }

    /** In the replay of the failure, the waiting thread is not woken after the end of the trace. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    void replayWhileAThreadWaits(SchedulingPolicy policy) throws Exception {
        List<String> ends = Collections.synchronizedList(new ArrayList<>());
        JmcCheckerConfiguration config =
                failsInTheThread(
                        policy,
                        () -> {
                            WaitNotifyProgram.failsWhileAThreadWaits(ends);
                            return "complete";
                        });
        ends.clear();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "wait", () -> WaitNotifyProgram.failsWhileAThreadWaits(ends));
        assertTimeoutPreemptively(
                Duration.ofSeconds(60), () -> new JmcModelChecker(config).replay(target));
        assertEquals(List.of("failed"), ends);
    }

    private static JmcCheckerConfiguration failsInTheThread(
            SchedulingPolicy policy, Supplier<String> program) throws Exception {
        JmcCheckerConfiguration config = configuration(policy).build();
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class, () -> results(config, program, new int[1]));
        assertTrue(String.valueOf(e.getMessage()).contains("the thread fails"), e.getMessage());
        return config;
    }

    /** An estimate of a program that waits has not been checked. */
    @ParameterizedTest
    @ValueSource(strings = {"trust-estimation", "wg-trust-estimation", "testor"})
    void refusedByAnEstimator(String strategy) throws Exception {
        JmcCheckerConfiguration config =
                configuration(SchedulingPolicy.FIFO).strategyType(strategy).numIterations(10).build();
        List<String> scripts = List.of("l0 c0 u0", "l0 w n0 u0");
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> results(config, () -> WaitNotifyProgram.run(scripts, 1), new int[1]));
        assertEquals(
                "not supported: java.lang.Object.wait() under an estimator of trust", e.getMessage());
    }

    @Test
    void refusedWaits() throws Exception {
        for (SchedulingPolicy policy : SchedulingPolicy.values()) {
            refused(
                    policy,
                    WaitNotifyProgram::withATimeLimit,
                    "java.lang.Object.wait(long)",
                    "time limit");
            refused(
                    policy,
                    WaitNotifyProgram::onAThread,
                    "java.lang.Object.wait() on a thread, under trust",
                    "thread");
            refused(
                    policy,
                    WaitNotifyProgram::onAThreadInALoop,
                    "java.lang.Object.wait() on a thread, under trust",
                    "thread, in a loop");
        }
    }
}
