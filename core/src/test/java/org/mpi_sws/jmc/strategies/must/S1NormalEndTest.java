package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.REFUSED;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.concurrent.JmcExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.integrations.junit5.engine.JmcTestExecutor;
import org.mpi_sws.jmc.mp.cli.MpLauncher;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * A caught refusal of a symbolic condition, and then an exception that the checker takes as the normal end of the
 * checking: {@link HaltCheckerException#ok} or {@link HaltCheckerException#timeout}. The refusal is reported all the
 * same if it is in the record of the checker; {@code must} and {@code mp-random} do not use that record for a condition
 * and lose the refusal if the program itself ends so (see the known limits below).
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1NormalEndTest {

    private static final String REPORT = "build/test-results/s1-normal-end";
    private static final JmcRuntimeEvent.Type CONSTRAINT = JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT;
    private static final List<String> RANDOM =
            List.of("random", "pct", "fair-pct", "pestor", "abs-dag-estimation", "fj-pestor");
    private static final List<String> JMT = List.of("jmt", "jmt-well-behaved", "jmt-blocked");
    private static final JmcRuntimeEvent.Type EXECUTOR = JmcRuntimeEvent.Type.EXECUTOR_SHUTDOWN_EVENT;
    private static final List<Supplier<RuntimeException>> NORMAL_ENDS =
            List.of(HaltCheckerException::ok, HaltCheckerException::timeout);

    /** The result of a check: its report, or the exception. */
    private record Result(int runs, JmcModelCheckerReport report, Throwable thrown, SchedulingStrategy strategy) {
        /** The executions counted, the iteration of an error and its message; or the exception. */
        String text() {
            return "runs " + runs + ", " + (thrown != null ? S1RefusalTest.chain(thrown) : "total "
                    + report.getTotalIterations() + ", error iteration " + report.getErrorIteration() + ", message "
                    + report.getErrorMessage());
        }

        boolean refused() {
            return thrown != null && S1RefusalTest.chain(thrown).contains(REFUSED);
        }

        MustStrategy must() {
            return (MustStrategy) strategy;
        }
    }

    /** A check of three executions at most; the program gets the number of its execution, from 1. */
    private static Result check(String strategy, IntConsumer program) {
        AtomicInteger runs = new AtomicInteger();
        SchedulingStrategy[] made = new SchedulingStrategy[1];
        JmcModelCheckerReport report = null;
        Throwable thrown = null;
        // jmt asks for the agent, which the main task alone does not need
        String old = System.getProperty(JmtStrategy.READ_VALUES_PROPERTY);
        if (strategy.startsWith("jmt")) {
            System.setProperty(JmtStrategy.READ_VALUES_PROPERTY, "true");
        }
        try {
            report = new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random")
                    .strategyConstructor(c -> {
                        try {
                            return made[0] = strategy.equals("must") ? new MustStrategy(1L, REPORT)
                                    : SchedulingStrategyFactory.createSchedulingStrategy(strategy, c);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }).numIterations(3).budget(3).seed(5L).reportPath(REPORT).build())
                    .check(new JmcFunctionalTestTarget("end", () -> program.accept(runs.incrementAndGet())));
        } catch (Throwable t) {
            thrown = t;
        } finally {
            if (old == null) {
                System.clearProperty(JmtStrategy.READ_VALUES_PROPERTY);
            } else {
                System.setProperty(JmtStrategy.READ_VALUES_PROPERTY, old);
            }
        }
        return new Result(runs.get(), report, thrown, made[0]);
    }

    private static void refuse() {
        if (!S1CaughtRefusalTest.caught()) {
            throw new IllegalStateException("the condition was answered");
        }
    }

    // ------------------------------------------------------------------ thrown by the reset

    /** An executor whose shutdown throws; counts the calls. */
    private static final class Throwing extends JmcExecutorService {
        private final RuntimeException thrown;
        private final AtomicInteger calls;

        Throwing(RuntimeException thrown, AtomicInteger calls) {
            super(1);
            this.thrown = thrown;
            this.calls = calls;
        }

        @Override
        public void shutdown() {
            calls.incrementAndGet();
            super.shutdown();
            throw thrown;
        }
    }

    /** The reset after the {@code at}-th execution throws. */
    private static Result reset(String strategy, RuntimeException thrown, int at, boolean symbolic,
            AtomicInteger calls) {
        Result r = check(strategy, n -> {
            if (n == at) {
                S1LatchTest.FailingTracker.in(JmcRuntime.strategy(), thrown, 1);
                calls.incrementAndGet();
                if (symbolic) {
                    refuse();
                }
            }
        });
        System.out.println("S1 end: " + strategy + ", " + thrown.getMessage() + " by reset " + at + ", symbolic "
                + symbolic + ": " + r.text());
        return r;
    }

    /** The exception of the reset would be a success, so the refusal is reported in its place. */
    @Test
    void normalEndByTheReset_doesNotHideTheRefusal() {
        List<String> wrong = new ArrayList<>();
        for (String s : RANDOM) {
            for (Supplier<RuntimeException> end : NORMAL_ENDS) {
                for (int at : new int[] {1, 3}) {
                    AtomicInteger calls = new AtomicInteger();
                    Result r = reset(s, end.get(), at, true, calls);
                    if (!r.refused() || r.runs() != at || calls.get() != 1) {
                        wrong.add(s + " at " + at + ": " + r.text());
                    }
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** Without a condition the result is that of commit 7ab24645, where these texts were measured: a report. */
    @Test
    void normalEndByTheReset_withoutACondition_isThatOfTheBase() {
        List<String> wrong = new ArrayList<>();
        for (String s : RANDOM) {
            for (Supplier<RuntimeException> end : NORMAL_ENDS) {
                for (int at : new int[] {1, 3}) {
                    String now = reset(s, end.get(), at, false, new AtomicInteger()).text();
                    String base = "runs " + at + ", total " + (at - 1) + ", error iteration null, message null";
                    if (!now.equals(base)) {
                        wrong.add(s + " at " + at + ": " + now + "; base: " + base);
                    }
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** The refusal is reported in place of a failure of the reset, which can be its consequence. */
    @Test
    void refusal_winsOverAFailureOfTheReset() {
        List<String> wrong = new ArrayList<>();
        for (String s : RANDOM) {
            for (RuntimeException failure : List.of(HaltCheckerException.error("mine"),
                    HaltExecutionException.error("mine"), new IllegalStateException("mine"))) {
                String with = reset(s, failure, 1, true, new AtomicInteger()).text();
                String without = reset(s, failure, 1, false, new AtomicInteger()).text();
                if (!with.contains(REFUSED) || with.contains("mine")
                        || !without.contains("JmcCheckerException: mine")) {
                    wrong.add(s + ", " + failure + ": " + with + "; without the condition: " + without);
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /**
     * The reset of no strategy calls the {@code shutdown} of an executor that the program leaves behind, so no
     * exception of the program competes with the refusal. In commit 7ab24645 the reset of the random family and of
     * {@code jmt} did.
     */
    @Test
    void noReset_callsTheExecutor() {
        List<String> wrong = new ArrayList<>();
        List<String> strategies = new ArrayList<>(RANDOM);
        strategies.addAll(List.of("trust", "trust-estimation", "must"));
        strategies.addAll(JMT);
        for (String s : strategies) {
            AtomicInteger calls = new AtomicInteger();
            // tested outside the program: jmt drops a failure after a refusal
            AtomicReference<Boolean> executor = new AtomicReference<>();
            Set<Thread> before = Thread.getAllStackTraces().keySet();
            try {
                // the condition first: jmt refuses the executor too, and reports the first refusal
                Result r = check(s, n -> {
                    refuse();
                    executor.set(executorRefused(calls));
                });
                if (!r.refused() || calls.get() != 0 || !Boolean.valueOf(JMT.contains(s)).equals(executor.get())) {
                    wrong.add(s + ", calls " + calls + ", executor refused " + executor + ": " + r.text());
                }
            } finally {
                S1LatchTest.endWorkers(before);
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    private static void count(AtomicInteger refusals, boolean refused) {
        if (refused) {
            refusals.incrementAndGet();
        }
    }

    /** Creates an executor whose shutdown throws; whether the strategy refused it. */
    private static boolean executorRefused(AtomicInteger calls) {
        try {
            new Throwing(HaltCheckerException.ok(), calls);
            return false;
        } catch (HaltExecutionException e) {
            assertTrue(e.getMessage().contains(EXECUTOR.name()), e.getMessage());
            return true;
        }
    }

    /**
     * {@code jmt} refuses executors as well, but only the refusal of a condition is in the record of the checker. So if
     * the program catches both, the condition is reported, also if it came second.
     */
    @Test
    void jmt_twoRefusalsInOneRun_theConditionIsReported() {
        List<String> wrong = new ArrayList<>();
        for (String s : JMT) {
            AtomicInteger calls = new AtomicInteger();
            // counted, and tested outside the program: jmt drops a failure after a refusal
            AtomicInteger refusals = new AtomicInteger();
            Set<Thread> before = Thread.getAllStackTraces().keySet();
            try {
                Result r = check(s, n -> {
                    count(refusals, executorRefused(calls));
                    count(refusals, S1CaughtRefusalTest.caught());
                });
                System.out.println("S1 end: " + s + ", executor, then condition: " + r.text());
                if (r.runs() != 1 || calls.get() != 0 || refusals.get() != 2 || !r.refused()) {
                    wrong.add(s + ", calls " + calls + ", refusals " + refusals + ": " + r.text());
                }
            } finally {
                S1LatchTest.endWorkers(before);
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** Asks whether a lock is held, and catches the refusal, if there is one; whether the strategy refused it. */
    private static boolean lockQueryRefused() {
        try {
            new JmcReentrantLock(new Object()).isLocked();
            return false;
        } catch (JmcUnsupportedFeatureException e) {
            return true;
        }
    }

    /**
     * {@code trust} and {@code must} refuse the queries of a lock, too. The checker records that refusal, and under
     * {@code trust} that of the condition as well, and reports the first one in place of everything else. {@code must}
     * keeps the refusal of a condition itself, so there the query is reported in either order. A refusal does not
     * outlast the check: the next one reports its own.
     */
    @Test
    void trustAndMust_lockQueryAndCondition_theFirstRecordedIsReported() {
        List<String> wrong = new ArrayList<>();
        for (String s : List.of("trust", "trust-estimation", "must")) {
            // counted, and tested outside the program: the refusal of the query replaces every failure
            AtomicInteger refusals = new AtomicInteger();
            List<IntConsumer> programs = List.of(n -> {
                count(refusals, lockQueryRefused());
                count(refusals, S1CaughtRefusalTest.caught());
            }, n -> {
                count(refusals, S1CaughtRefusalTest.caught());
                count(refusals, lockQueryRefused());
            }, n -> {
                count(refusals, lockQueryRefused());
                try {
                    Symbolic.eval(SymInt.variable("x").lt(0));
                } catch (JmcUnsupportedEventException | HaltExecutionException e) {
                    count(refusals, true);
                    throw e;
                }
            });
            for (int i = 0; i < programs.size(); i++) {
                refusals.set(0);
                Result r = check(s, programs.get(i));
                System.out.println("S1 end: " + s + ", lock query and condition, " + i + ": " + r.text());
                boolean conditionFirst = i == 1 && !s.equals("must");
                if (r.runs() != 1 || refusals.get() != 2 || r.refused() != conditionFirst || r.thrown() == null
                        || conditionFirst == S1RefusalTest.chain(r.thrown()).contains(
                                "not supported: java.util.concurrent.locks.ReentrantLock.isLocked() under ")) {
                    wrong.add(s + ", program " + i + ", refusals " + refusals + ": " + r.text());
                }
                Result next = check(s, n -> refuse());
                if (!next.refused()) {
                    wrong.add(s + ", after program " + i + ": " + next.text());
                }
            }
        }
        Result random = check("random", n -> {
            assertFalse(lockQueryRefused());
            refuse();
        });
        if (!random.refused()) {
            wrong.add("random: " + random.text());
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** An executor of an earlier check, registered by hand: only {@code jmt} refuses it, and no reset shuts it down. */
    @Test
    void executorRegistration_isRefusedByJmtOnly() throws Exception {
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        try {
            AtomicInteger calls = new AtomicInteger();
            Throwing[] executor = new Throwing[1];
            assertEquals("runs 3, total 3, error iteration null, message null", check("random", n -> {
                if (n == 1) {
                    executor[0] = new Throwing(new IllegalStateException("mine"), calls);
                }
            }).text());
            List<String> strategies = new ArrayList<>(RANDOM);
            strategies.add("trust");
            strategies.addAll(JMT);
            for (String name : strategies) {
                SchedulingStrategy s = SchedulingStrategyFactory.createSchedulingStrategy(name,
                        new SchedulingStrategyConfiguration.Builder().seed(5L).budget(3).reportPath(REPORT).build());
                if (!JMT.contains(name)) {
                    s.initIteration(0, new JmcModelCheckerReport(REPORT));
                }
                s.updateEvent(event(JmcRuntimeEvent.Type.START_EVENT));
                Throwable registered = thrownBy(() -> s.updateEvent(new JmcRuntimeEvent.Builder().type(EXECUTOR)
                        .taskId(1L).param("executor", executor[0]).param("action", "register").build()));
                assertEquals(JMT.contains(name) ? JmcUnsupportedEventException.class : null,
                        registered == null ? null : registered.getClass(), name);
                assertNull(thrownBy(() -> s.resetIteration(0)), name);
            }
            assertEquals(0, calls.get());
        } finally {
            S1LatchTest.endWorkers(before);
        }
    }

    /** The first {@code times} resets throw; the teardown resets once more. */
    private static String unendedReset(String strategy, RuntimeException thrown, int times, boolean symbolic) {
        S1LatchTest.FailingTracker[] tracker = new S1LatchTest.FailingTracker[1];
        Result r = check(strategy, n -> {
            tracker[0] = S1LatchTest.FailingTracker.in(JmcRuntime.strategy(), thrown, times);
            if (symbolic) {
                refuse();
            }
        });
        String text = (r.refused() ? "refused" : r.text()) + ", calls " + tracker[0].calls();
        System.out.println("S1 end: " + strategy + ", " + thrown.getMessage() + " by " + times + " calls, symbolic "
                + symbolic + ": " + text);
        return text;
    }

    /**
     * As for the random strategies. The texts without a condition were measured in commit 7ab24645, but for the total
     * of {@code jmt-well-behaved} at a timeout: there it was 0, and main has since reported the executions explored.
     */
    @Test
    void normalEndByTheReset_ofJmt() {
        List<String> wrong = new ArrayList<>();
        for (String s : JMT) {
            for (Supplier<RuntimeException> end : NORMAL_ENDS) {
                String with = unendedReset(s, end.get(), 1, true);
                String without = unendedReset(s, end.get(), 1, false);
                String base = "runs 1, total " + (s.equals("jmt-well-behaved") ? 1 : 0)
                        + ", error iteration null, message null, calls 2";
                if (!with.equals("refused, calls 2") || !without.equals(base)) {
                    wrong.add(s + ": " + with + "; without the condition: " + without);
                }
            }
            String error = unendedReset(s, HaltCheckerException.error("mine"), 1, true);
            if (!error.equals("refused, calls 2")) {
                wrong.add(s + ", error: " + error);
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /**
     * If the teardown throws too, the refusal is reported in place of its exception. Without a condition that exception
     * leaves {@code check} as it is, also in commit 7ab24645.
     */
    @Test
    void refusal_winsOverANormalEndByTheTeardown() {
        for (String s : List.of("random", "jmt")) {
            assertEquals("runs 1, HaltCheckerException: OK | , calls 2",
                    unendedReset(s, HaltCheckerException.ok(), 2, false), s);
            assertEquals("runs 1, HaltCheckerException: Timeout | , calls 2",
                    unendedReset(s, HaltCheckerException.timeout(), 2, false), s);
            assertEquals("refused, calls 2", unendedReset(s, HaltCheckerException.ok(), 2, true), s);
            assertEquals("refused, calls 2", unendedReset(s, HaltCheckerException.timeout(), 2, true), s);
        }
    }

    /** What a call throws, or {@code null}. */
    private static Throwable thrownBy(Runnable call) {
        try {
            call.run();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static JmcRuntimeEvent event(JmcRuntimeEvent.Type type) {
        return new JmcRuntimeEvent.Builder().type(type).taskId(1L).param("startedBy", 1L).build();
    }

    // ------------------------------------------------------------------ thrown by the program

    /** A refusal that {@code must} had before the symbolic one. */
    private static void refuseMbox() {
        try {
            Channel.send(CommunicationModel.MBOX, Tid.of(1), new S1CaughtRefusalTest.Num(1));
        } catch (RuntimeException e) {
            return;
        }
        throw new IllegalStateException("MBOX was accepted");
    }

    /**
     * KNOWN LIMIT, not a wanted result: main catches the refusal and then itself throws {@link HaltCheckerException#ok}
     * or {@link HaltCheckerException#timeout}. The checker takes this as the end of the checking and only logs the
     * exception of the reset, so {@code check} returns a report without an error, under a strategy that keeps the
     * refusal itself ({@code must}, {@code mp-random}). The others give it to the record of the checker, which reports
     * it. This is the life cycle of the checker for any fault of a strategy, not only the symbolic one: under {@code
     * must} the refusal of MBOX is lost in the same way, also in commit 7ab24645. Since step C3 {@code exhausted()} is
     * false after the refusal of a symbolic condition, but the report still has no error. No method of the
     * API throws these two exceptions; the program has to name the class of the runtime. If this test fails because the
     * refusal is reported, the limit is gone: then turn the test around.
     */
    @Test
    void knownLimit_normalEndByTheProgram_hidesTheRefusal() {
        List<String> wrong = new ArrayList<>();
        for (Supplier<RuntimeException> end : NORMAL_ENDS) {
            for (String s : List.of("random", "pestor", "trust", "jmt-well-behaved", "mp-random", "must")) {
                Result control = check(s, n -> refuse());
                Result r = check(s, n -> {
                    refuse();
                    throw end.get();
                });
                boolean lost = List.of("mp-random", "must").contains(s);
                if (!control.refused() || (lost
                        ? !r.text().equals("runs 1, total 1, error iteration 0, message null") : !r.refused())) {
                    wrong.add(s + ": " + r.text() + "; without the exception: " + control.text());
                }
            }
            for (boolean symbolic : new boolean[] {true, false}) {
                Runnable refusal = symbolic ? S1NormalEndTest::refuse : S1NormalEndTest::refuseMbox;
                for (boolean choice : new boolean[] {false, true}) {
                    MustStrategy m = check("must", n -> {
                        if (choice) {
                            Nondet.chooseIndex(2);
                        }
                        refusal.run();
                        throw end.get();
                    }).must();
                    // what still tells: no graph, a skipped iteration, the kind of the fault
                    assertEquals(List.of(0, 0, 1, 1, MpFailureKind.RULE), List.of(m.distinctCompleteGraphs(),
                            m.distinctBlockedGraphs(), m.iterations(), m.skippedIterations(), m.failureKind()));
                    assertEquals(!choice && !symbolic, m.exhausted(), "no work was left, and no condition refused");
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /**
     * With every other exception the check ends with an error: the refusal, or under {@code must} for some of them the
     * exception of the program.
     */
    @Test
    void otherExceptionsOfTheProgram_leaveAnError() {
        List<String> wrong = new ArrayList<>();
        for (String s : List.of("random", "trust", "must")) {
            for (RuntimeException e : List.of(HaltExecutionException.reexecutionNeeded(),
                    HaltTaskException.blocked(1L))) {
                Result r = check(s, n -> {
                    refuse();
                    throw e;
                });
                if (!r.refused()) {
                    wrong.add(s + ", " + e + ": " + r.text());
                }
            }
            for (RuntimeException e : List.of(HaltCheckerException.error("mine"), HaltExecutionException.ok(),
                    HaltExecutionException.error("mine"), new IllegalStateException(HaltCheckerException.ok()))) {
                Result r = check(s, n -> {
                    refuse();
                    throw e;
                });
                if (s.equals("must") ? r.thrown() == null || !r.thrown().getMessage().equals(e.getMessage())
                        : !r.refused()) {
                    wrong.add(s + ", " + e + ": " + r.text());
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** The body of a test method that JUnit runs; public for the reflective call. */
    public static final class Method {
        /** Catches the refusal and ends the checking. */
        public void body() {
            refuse();
            throw HaltCheckerException.ok();
        }
    }

    /** The limit does not hold for a test method: its exception is wrapped, so the check fails. */
    @Test
    void normalEndByATestMethod_isAFailure() throws Exception {
        Throwable thrown = null;
        try {
            JmcTestExecutor.execute(Method.class.getMethod("body"), new Method(), new JmcCheckerConfiguration.Builder()
                    .strategyType("must").strategyConstructor(c -> new MustStrategy(1L, REPORT)).numIterations(3)
                    .seed(1L).reportPath(REPORT).build());
        } catch (Throwable t) {
            thrown = t;
        }
        assertTrue(S1RefusalTest.chain(thrown).contains("InvocationTargetException: null | HaltCheckerException: OK"),
                S1RefusalTest.chain(thrown));
    }

    /** A program for the launcher; its argument says how it ends after the refusal. */
    public static final class Launched implements Runnable {
        private final String end;

        /**
         * A program.
         *
         * @param args {@code return}, {@code ok}, {@code mbox} (as ok, with the refusal of a send of that model) or
         *     {@code process}, where a process has the refusal and the exception
         */
        public Launched(String... args) {
            end = args[0];
        }

        @Override
        public void run() {
            if (end.equals("process")) {
                MpProcess.spawn("p", Launched::act).await();
            } else if (end.equals("ok")) {
                act();
            } else if (end.equals("mbox")) {
                refuseMbox();
                throw HaltCheckerException.ok();
            } else {
                refuse();
            }
        }

        private static void act() {
            refuse();
            throw HaltCheckerException.ok();
        }
    }

    /**
     * {@code MpLauncher count} says that the exploration is incomplete, with status 3, if the program swallows the
     * refusal of a symbolic condition; without the exception it refuses with status 2. Until step C3 the status was 0.
     */
    @Test
    void launcher_aSwallowedCondition_isIncomplete() throws Exception {
        String none = " graphs:     0 distinct complete, 0 distinct blocked; stack not exhausted";
        assertEquals("2" + none, launch("return"));
        assertEquals("3" + none, launch("ok"));
        assertEquals("3" + none, launch("process"));
        String split = launch(List.of("count", "--program"), "ok", "--split", "1");
        assertFalse(split.startsWith("0 ") || split.contains("stack exhausted"), split);
    }

    /**
     * KNOWN LIMIT, the same one, what remains of it in the launcher: after the refusal of a send of the model MBOX the
     * status is 0, with no graph and an exhausted stack. The positional form has the status 0 for each run that ended
     * without a failure, also after a symbolic condition; there only the line of the graphs tells.
     */
    @Test
    void knownLimit_launcher() throws Exception {
        assertEquals("0 graphs:     0 distinct complete, 0 distinct blocked; stack exhausted", launch("mbox"));
        assertEquals("0 graphs:     0 distinct complete, 0 distinct blocked; stack not exhausted",
                launch(List.of(), "ok"));
    }

    private static String launch(String end) throws Exception {
        return launch(List.of("count", "--program"), end);
    }

    private static String launch(List<String> form, String end, String... options) throws Exception {
        Path dir = Files.createTempDirectory("s1-end");
        Path out = dir.resolve("out");
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-ea", "-cp", System.getProperty("java.class.path"), MpLauncher.class.getName()));
        cmd.addAll(form);
        cmd.add(Launched.class.getName() + ":" + end);
        // the positional form: strategy, iterations, seed, report path
        cmd.addAll(form.isEmpty() ? List.of("must", "0", "1", dir.resolve("report").toString())
                : List.of("--report-dir", dir.resolve("report").toString()));
        cmd.addAll(List.of(options));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(100, TimeUnit.SECONDS), "the child does not end");
            String graphs = Files.readAllLines(out).stream().filter(l -> l.startsWith("graphs:")).findFirst()
                    .orElse("no result\n" + Files.readString(out));
            return p.exitValue() + " " + graphs;
        } finally {
            p.destroyForcibly().waitFor();
            try (var files = Files.walk(dir)) {
                for (Path f : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(f);
                }
            }
        }
    }

    /** A cutoff run whose process catches the refusal and throws the exception, in a JVM of its own. */
    static final class CutoffMain {
        private CutoffMain() {}

        /**
         * Runs it and prints the verdict.
         *
         * @param args {@code ok} or {@code timeout}
         */
        public static void main(String[] args) {
            String out;
            try {
                CutoffRun.Result r = CutoffRun.run(() -> MpProcess.create("p").start(() -> {
                    refuse();
                    throw args[0].equals("ok") ? HaltCheckerException.ok() : HaltCheckerException.timeout();
                }), CutoffRun.Options.defaults().withReportPath(REPORT + "/cutoff-" + args[0]));
                out = r.verdict().kind() + " " + r.verdict().reason();
            } catch (Throwable t) {
                out = "threw " + S1RefusalTest.chain(t);
            }
            System.out.println("S1-CUTOFF " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    /** The limit does not hold for a cutoff run. */
    @Test
    void normalEndInACutoffRun_isInconclusive() throws Exception {
        for (String end : List.of("ok", "timeout")) {
            assertEquals("UNKNOWN FOREIGN_EVENT", S1RefusalTest.cutoff(CutoffMain.class, end), end);
        }
    }
}
