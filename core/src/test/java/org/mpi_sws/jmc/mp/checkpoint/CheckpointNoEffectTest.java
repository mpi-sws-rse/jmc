package org.mpi_sws.jmc.mp.checkpoint;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Ck;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Program;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.fixtures.ObservingMpRandomStrategy;
import org.mpi_sws.jmc.mp.fixtures.export.J1Fixture.V;
import org.mpi_sws.jmc.mp.summary.Summary;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.JmcInvalidStrategyException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.mp.CheckpointAware;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@code MpProcess.checkpoint} has no observable effect under any strategy of the factory, nor outside a run
 * (plan/ind/cav/DESIGN-A.md 2.1 and 2.3, commit 2). Derived from the specification before the implementation was read.
 *
 * <p>For a program P let P' be P with checkpoint calls at every position (see {@link CheckpointPrograms}). Required:
 * P' gives the results of P, and no strategy receives an {@code MP_CHECKPOINT_EVENT}. Results of P:
 *
 * <pre>
 * must, (complete, blocked), iterations = complete + blocked, exhausted
 *   nsr(3) p2p            (3,0)  MustCountsTest:108 c1_nsr3_p2p_3
 *   nsrn(3) asyn          (6,0)  MustCountsTest:332 r2_nsrn3_receiverFirst_asyn_6
 *   ssrbr p2p             (4,0)  MustCountsTest:210 c2_ex43_ssrbr_4_optimal
 *   nondet p2p            (6,0)  MustCountsTest:228 c3_nondet3_withSSR_6
 *   blockedAlone p2p      (0,1)  MustCountsTest:199 c2_blockedReceiver_0complete_1blocked
 *   twoFromOne p2p        (1,0)  by hand: p2p delivers one sender's messages in order
 *   twoFromOne asyn       (2,0)  by hand: asyn does not order them: 1,2 or 2,1
 *   mainLoop p2p          (2,0)  by hand: two senders, both orders
 *   createdAndDaemon p2p  (2,0)  by hand: r reads 1 or 2; the daemon has one message to read
 *   nsr(3), guard "is 2"  (1,0)  by hand: one message matches (as MustCountsTest c1_nsrnSel3_p2p_1)
 *   failsOnTwo p2p        the run fails with "r read 2"
 * mp-random, N iterations, fixed seed: the sequence of events, choices and deliveries is a function of the seed
 *   nondet, createdAndDaemon  N iterations, 0 blocked: every receive has a message
 *   blockedAfterOne           N iterations, N blocked: two receives, one message (J1GoldenTest:235)
 * </pre>
 *
 * <p>Every test runs P too, so a wrong derivation is seen as a failure of the plain run. The comparison of the
 * mp-random logs also excludes a yield without an event: one more scheduling point consumes a random choice.
 */
class CheckpointNoEffectTest {

    private static final String REPORT = "build/test-results/checkpoint-no-effect";
    private static final int N = 200;
    private static final long SEED = 20261225L;

    /** The must strategy, recording the event types it receives. */
    static final class MustRecorder extends MustStrategy {
        final List<JmcRuntimeEvent.Type> types = Collections.synchronizedList(new ArrayList<>());

        MustRecorder(List<String> roles) {
            super(1L, REPORT, roles, roles);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            types.add(event.getType());
            super.updateEvent(event);
        }
    }

    record MustResult(int complete, int blocked, int iterations, boolean exhausted, String failure,
                      Map<Summary, Integer> summaries, List<JmcRuntimeEvent.Type> types) {}

    private static String chain(Throwable thrown) {
        StringBuilder out = new StringBuilder();
        for (Throwable t = thrown; t != null && t.getCause() != t; t = t.getCause()) {
            out.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append(" | ");
        }
        return out.toString();
    }

    private static MustResult must(Program p, Ck ck) {
        MustRecorder s = new MustRecorder(p.roles());
        String failure = null;
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                    .numIterations(10_000).seed(1L).reportPath(REPORT).build())
                    .check(new JmcFunctionalTestTarget(p.name(), () -> p.body().run(ck)));
        } catch (Exception e) {
            failure = chain(e);
        }
        return new MustResult(s.distinctCompleteGraphs(), s.distinctBlockedGraphs(), s.iterations(), s.exhausted(),
                failure, p.roles() == null ? Map.of() : Map.copyOf(s.summaries()), List.copyOf(s.types));
    }

    /** P has the given counts; P' has the results of P, field by field, the event types in order included. */
    private static void sameUnderMust(Program p, Ck on, int complete, int blocked) {
        MustResult plain = must(p, CheckpointPrograms.off());
        assertNull(plain.failure(), "the plain run");
        assertEquals(List.of(complete, blocked, complete + blocked), List.of(plain.complete(), plain.blocked(),
                plain.iterations()), "complete, blocked, iterations of the plain program");
        assertTrue(plain.exhausted(), "the plain search is exhausted");
        AtomicInteger calls = new AtomicInteger();
        MustResult with = must(p, () -> {
            calls.incrementAndGet();
            on.at();
        });
        assertTrue(calls.get() > 0, "the checkpoints were reached");
        assertFalse(with.types().contains(JmcRuntimeEvent.Type.MP_CHECKPOINT_EVENT), "must received the event");
        assertEquals(plain, with, "results with checkpoints");
    }

    @Test
    void must_nsr3_p2p() {
        sameUnderMust(CheckpointPrograms.nsr(3, m -> true), CheckpointPrograms.on(), 3, 0);
    }

    @Test
    void must_nsrn3_asyn_loop() {
        sameUnderMust(CheckpointPrograms.nsrn(3, CommunicationModel.ASYN), CheckpointPrograms.on(), 6, 0);
    }

    @Test
    void must_twoFromOne_p2p() {
        sameUnderMust(CheckpointPrograms.twoFromOne(CommunicationModel.P2P), CheckpointPrograms.on(), 1, 0);
    }

    @Test
    void must_twoFromOne_asyn() {
        sameUnderMust(CheckpointPrograms.twoFromOne(CommunicationModel.ASYN), CheckpointPrograms.on(), 2, 0);
    }

    @Test
    void must_ssrbr_backwardRevisit() {
        sameUnderMust(CheckpointPrograms.ssrbr(), CheckpointPrograms.on(), 4, 0);
    }

    @Test
    void must_nondet() {
        sameUnderMust(CheckpointPrograms.nondet(), CheckpointPrograms.on(), 6, 0);
    }

    @Test
    void must_blockedAlone() {
        sameUnderMust(CheckpointPrograms.blockedAlone(), CheckpointPrograms.on(), 0, 1);
    }

    @Test
    void must_mainLoop() {
        sameUnderMust(CheckpointPrograms.mainLoop(), CheckpointPrograms.on(), 2, 0);
    }

    @Test
    void must_createdAndDaemon() {
        sameUnderMust(CheckpointPrograms.createdAndDaemon(), CheckpointPrograms.on(), 2, 0);
    }

    /** The verdict: the failure, its text and the counts at the failure are those of the plain program. */
    @Test
    void must_failingProgram_sameVerdict() {
        Program p = CheckpointPrograms.failsOnTwo();
        MustResult plain = must(p, CheckpointPrograms.off());
        assertTrue(String.valueOf(plain.failure()).contains("r read 2"), "the plain run fails: " + plain.failure());
        assertEquals(plain, must(p, CheckpointPrograms.on()), "results with checkpoints");
    }

    /** Calls inside a receive guard, which the strategy evaluates: no effect in this commit. */
    @Test
    void must_insideGuard() {
        int[] calls = {0};
        List<Object> states = CheckpointPrograms.fixedStates();
        Program p = CheckpointPrograms.nsr(3, m -> {
            calls[0]++;
            states.forEach(MpProcess::checkpoint);
            return m.equals(new V(2));
        });
        sameUnderMust(p, CheckpointPrograms.on(), 1, 0);
        assertTrue(calls[0] > 0, "the guard was evaluated");
    }

    // ------------------------------------------------------------------ mp-random

    private static List<List<String>> mpRandom(Program p, Ck ck, int blocked) throws Exception {
        ObservingMpRandomStrategy s = new ObservingMpRandomStrategy(SEED, REPORT);
        JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyType("mp-random").strategyConstructor(c -> s).numIterations(N).seed(SEED).reportPath(REPORT)
                .build()).check(new JmcFunctionalTestTarget(p.name(), () -> p.body().run(ck)));
        assertNull(report.getErrorMessage(), "the run recorded an error");
        assertEquals(N, report.getTotalIterations(), "iterations");
        assertEquals(blocked, report.getBlockedIterations(), "blocked iterations");
        return s.iterations;
    }

    private static void sameUnderMpRandom(Program p, int blocked) throws Exception {
        List<List<String>> plain = mpRandom(p, CheckpointPrograms.off(), blocked);
        List<List<String>> with = mpRandom(p, CheckpointPrograms.on(), blocked);
        assertEquals(N, plain.size(), "iterations observed");
        for (int i = 0; i < N; i++) {
            assertEquals(plain.get(i), with.get(i), "events, choices and deliveries of iteration " + i);
        }
    }

    @Test
    void mpRandom_nondet() throws Exception {
        sameUnderMpRandom(CheckpointPrograms.nondet(), 0);
    }

    @Test
    void mpRandom_createdAndDaemon() throws Exception {
        sameUnderMpRandom(CheckpointPrograms.createdAndDaemon(), 0);
    }

    @Test
    void mpRandom_blockedAfterOne() throws Exception {
        sameUnderMpRandom(CheckpointPrograms.blockedAfterOne(), N);
    }

    /** mp-random refuses any event raised while it evaluates a guard; the call raises none. */
    @Test
    void mpRandom_insideGuard() throws Exception {
        List<Object> states = CheckpointPrograms.fixedStates();
        List<List<String>> plain = mpRandom(CheckpointPrograms.nsr(3, m -> m.equals(new V(2))),
                CheckpointPrograms.off(), 0);
        List<List<String>> with = mpRandom(CheckpointPrograms.nsr(3, m -> {
            states.forEach(MpProcess::checkpoint);
            return m.equals(new V(2));
        }), CheckpointPrograms.off(), 0);
        assertEquals(plain, with, "events, choices and deliveries");
    }

    // ------------------------------------------------------------------ the shared-memory strategies

    /** Passes everything to a strategy of the factory and records the events and choices. */
    static final class Watched implements SchedulingStrategy {
        final SchedulingStrategy inner;
        final List<String> log = Collections.synchronizedList(new ArrayList<>());

        Watched(SchedulingStrategy inner) {
            this.inner = inner;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            log.add("INIT " + iteration);
            inner.initIteration(iteration, report);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            log.add(event.getType() + " " + event.getTaskId());
            inner.updateEvent(event);
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            SchedulingChoice<?> c = inner.nextTask();
            if (c != null) {
                log.add("NEXT " + c.getTaskId());
            }
            return c;
        }

        @Override
        public void resetIteration(int iteration) {
            inner.resetIteration(iteration);
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            inner.teardown(report);
        }
    }

    private static SchedulingStrategy create(String name, SchedulingStrategyConfiguration c) {
        try {
            return SchedulingStrategyFactory.createSchedulingStrategy(name, c);
        } catch (JmcInvalidStrategyException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Two threads and main, no shared access, checkpoints everywhere: the log, then the outcome of the run. */
    private static List<String> sharedMemory(String strategy, Ck ck) {
        Watched[] w = new Watched[1];
        String outcome;
        try {
            JmcModelCheckerReport r = new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy)
                    .strategyConstructor(c -> w[0] = new Watched(create(strategy, c))).numIterations(3)
                    .timeout(Duration.ofSeconds(60)).seed(SEED).reportPath(REPORT).build())
                    .check(new JmcFunctionalTestTarget(strategy, () -> {
                        ck.at();
                        JmcThread a = new JmcThread(ck::at);
                        JmcThread b = new JmcThread(ck::at);
                        a.start();
                        ck.at();
                        b.start();
                        ck.at();
                        try {
                            a.join1();
                            ck.at();
                            b.join1();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                        ck.at();
                    }));
            outcome = "total " + r.getTotalIterations() + " blocked " + r.getBlockedIterations() + " error "
                    + r.getErrorMessage();
        } catch (Exception e) {
            outcome = chain(e);
        }
        List<String> log = new ArrayList<>(w[0].log);
        log.add(outcome);
        return log;
    }

    /**
     * For a strategy whose choices are a function of the seed on this program. {@code random}, {@code pct},
     * {@code fair-pct}, {@code pestor}, {@code abs-dag-estimation}: every draw is from the seeded
     * {@code RandomSchedulingStrategy.random}. {@code trust}: from its seeded {@code Random}. {@code trust-estimation},
     * {@code wg-trust-estimation} and {@code testor} also draw without a seed (TrustEstimator.pickNextOption,
     * WgTrustEstimator, Testor.randomSelection), but only over alternatives of a read, a write or a lock; this program
     * has none. The second plain run is the control: if it differs, the comparison means nothing.
     */
    private static void sameUnder(String strategy) {
        AtomicInteger offCalls = new AtomicInteger();
        List<String> plain = sharedMemory(strategy, offCalls::incrementAndGet);
        assertEquals(plain, sharedMemory(strategy, () -> { }), "control: two runs without checkpoints");
        AtomicInteger onCalls = new AtomicInteger();
        List<Object> states = CheckpointPrograms.fixedStates();
        List<String> with = sharedMemory(strategy, () -> {
            onCalls.incrementAndGet();
            states.forEach(MpProcess::checkpoint);
        });
        assertTrue(offCalls.get() >= 7, "at least one whole execution: 5 positions of main and one per thread");
        assertEquals(offCalls.get(), onCalls.get(), "positions reached");
        assertTrue(with.stream().noneMatch(l -> l.startsWith("MP_CHECKPOINT_EVENT")), "a checkpoint event was raised");
        assertEquals(plain, with, "events, choices and outcome");
    }

    @Test
    void random_sameRun() {
        sameUnder("random");
    }

    @Test
    void pct_sameRun() {
        sameUnder("pct");
    }

    @Test
    void fairPct_sameRun() {
        sameUnder("fair-pct");
    }

    @Test
    void trust_sameRun() {
        sameUnder("trust");
    }

    @Test
    void pestor_sameRun() {
        sameUnder("pestor");
    }

    @Test
    void absDagEstimation_sameRun() {
        sameUnder("abs-dag-estimation");
    }

    /** What the scheduler cannot change in one iteration: each task's events in order, and the number of choices. */
    private static List<Map<String, List<String>>> perTask(List<String> log) {
        List<Map<String, List<String>>> out = new ArrayList<>();
        for (String l : log.subList(0, log.size() - 1)) {
            String[] w = l.split(" ");
            if (w[0].equals("INIT")) {
                out.add(new TreeMap<>());
            } else {
                String key = w[0].equals("NEXT") ? "choices" : w[1];
                out.get(out.size() - 1).computeIfAbsent(key, k -> new ArrayList<>())
                        .add(key.equals("choices") ? "NEXT" : w[0]);
            }
        }
        return out;
    }

    /**
     * {@code fj-pestor} takes each choice between threads from a new unseeded generator
     * (FjDagEstimationStrategy.nextTask), so two runs may differ and logs are not compared. Asserted instead, for each
     * of the 3 iterations with checkpoints, by hand: the events of each task, which no schedule changes, and 9 choices,
     * one per yield: main's start 1, the threads' starts 2 and ends 2, request and completion of two joins 4. An event
     * raised for a checkpoint adds to a task's events, a yield adds a choice. The run without checkpoints is the
     * control.
     */
    @Test
    void fjPestor_sameEventsPerTask() {
        Map<String, List<String>> expected = Map.of(
                "1", List.of("START_EVENT", "JOIN_REQUEST_EVENT", "JOIN_COMPLETE_EVENT", "JOIN_REQUEST_EVENT",
                        "JOIN_COMPLETE_EVENT", "FINISH_EVENT"),
                "2", List.of("START_EVENT", "FINISH_EVENT"),
                "3", List.of("START_EVENT", "FINISH_EVENT"),
                "choices", Collections.nCopies(9, "NEXT"));
        assertEquals(Collections.nCopies(3, expected), perTask(sharedMemory("fj-pestor", () -> { })), "control");
        AtomicInteger calls = new AtomicInteger();
        List<Object> states = CheckpointPrograms.fixedStates();
        List<String> with = sharedMemory("fj-pestor", () -> {
            calls.incrementAndGet();
            states.forEach(MpProcess::checkpoint);
        });
        assertEquals(3 * 7, calls.get(), "positions reached: 5 of main and one per thread, 3 iterations");
        assertEquals(Collections.nCopies(3, expected), perTask(with), "with checkpoints");
        assertEquals("total 3 blocked 0 error null", with.get(with.size() - 1), "outcome");
    }

    @Test
    void trustEstimation_sameRun() {
        sameUnder("trust-estimation");
    }

    @Test
    void wgTrustEstimation_sameRun() {
        sameUnder("wg-trust-estimation");
    }

    @Test
    void testor_sameRun() {
        sameUnder("testor");
    }

    /** In this commit no strategy of the factory uses checkpoints. A later commit may change this for must only. */
    @Test
    void factory_noStrategyUsesCheckpoints() {
        SchedulingStrategyConfiguration c =
                new SchedulingStrategyConfiguration.Builder().seed(1L).reportPath(REPORT).build();
        for (String name : List.of("random", "mp-random", "must", "pct", "fair-pct", "trust", "pestor",
                "abs-dag-estimation", "fj-pestor", "trust-estimation", "wg-trust-estimation", "testor", "jmt",
                "jmt-well-behaved", "jmt-blocked")) {
            assertFalse(create(name, c) instanceof CheckpointAware a && a.usesCheckpoints(), name);
        }
    }

    // ------------------------------------------------------------------ outside a run

    /**
     * No run yet: there is no strategy, the call returns. This needs a fresh JVM, that is, this method alone in one
     * Gradle invocation, because {@code JmcRuntime.strategy()} keeps the strategy of the last run of the JVM. After
     * another test the method is skipped, not passed; {@link #afterAMustRun_returns} covers the call after a run.
     */
    @Test
    void outsideAnyRun_returns() {
        assumeTrue(JmcRuntime.strategy() == null, "a run has already installed a strategy in this JVM");
        for (Object state : CheckpointPrograms.fixedStates()) {
            assertDoesNotThrow(() -> MpProcess.checkpoint(state));
        }
    }

    /** After a run has ended, on the thread that ran it and on a fresh thread. */
    @Test
    void afterAMustRun_returns() throws Exception {
        assertEquals(3, must(CheckpointPrograms.nsr(3, m -> true), CheckpointPrograms.on()).complete());
        CheckpointPrograms.fixedStates().forEach(MpProcess::checkpoint);
        Throwable[] thrown = {null};
        Thread t = new Thread(() -> CheckpointPrograms.fixedStates().forEach(MpProcess::checkpoint));
        t.setUncaughtExceptionHandler((x, e) -> thrown[0] = e);
        t.start();
        t.join();
        assertNull(thrown[0], "on a fresh thread");
    }
}
