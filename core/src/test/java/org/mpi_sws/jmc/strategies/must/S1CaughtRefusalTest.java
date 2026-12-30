package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.concurrent.JmcAtomicInteger;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.mp.GraphReplayStrategy;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpRecordingStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * A program that catches the refusal of {@code Symbolic.eval} and goes on must not get a successful check, whatever the
 * strategy: its executions are not those of the program. Every verdict here is that of the checker.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1CaughtRefusalTest {

    private static final String REPORT = "build/test-results/s1-caught";
    static final String REFUSED = "MP_CONSTRAINT_EVENT";
    private static final String AFTER = "the assertion after the refusal";
    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final int ITERATIONS = 6;

    /** A message. */
    @Tag("num")
    record Num(int n) implements MpMessage {}

    enum Shape {
        /** Messages. */
        MESSAGES,
        /** Threads and shared memory. */
        THREADS,
        /** The same without a lock: the DAG estimators refuse one, also that of an atomic variable. */
        THREADS_WITHOUT_A_LOCK,
        /** The main task alone. */
        MAIN
    }

    /** Creates the strategy of one check. */
    interface Maker {
        SchedulingStrategy make(SchedulingStrategyConfiguration c) throws Exception;
    }

    /** A strategy with the kind of program that it can run. */
    record Family(String name, Shape shape, Maker maker) {
        /**
         * Whether two checks of one program make the same number of executions. The estimators of {@code trust} do not:
         * their choices are not those of the seed. They also give up executions before the program ends.
         */
        boolean repeatable() {
            return !List.of("trust-estimation", "wg-trust-estimation", "testor").contains(name);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    private static Family named(String name, Shape shape) {
        return new Family(name, shape, c -> SchedulingStrategyFactory.createSchedulingStrategy(name, c));
    }

    static List<Family> families() {
        List<Family> l = new ArrayList<>();
        for (String s : List.of("random", "pct", "fair-pct", "pestor", "abs-dag-estimation", "fj-pestor", "trust",
                "trust-estimation", "wg-trust-estimation", "testor")) {
            l.add(named(s, List.of("pestor", "abs-dag-estimation", "fj-pestor").contains(s)
                    ? Shape.THREADS_WITHOUT_A_LOCK : Shape.THREADS));
        }
        for (String s : List.of("jmt", "jmt-well-behaved", "jmt-blocked")) {
            // without the agent only the main task can run
            l.add(named(s, Shape.MAIN));
        }
        l.add(named("must", Shape.MESSAGES));
        l.add(named("mp-state", Shape.MESSAGES));
        l.add(named("mp-random", Shape.MESSAGES));
        l.add(new Family("mp-recording", Shape.MESSAGES,
                c -> new MpRecordingStrategy(1L, REPORT, List.of("q", "p"), List.of("q"))));
        l.add(new Family("graph replay", Shape.MAIN, c -> new GraphReplayStrategy(JsonParser.parseString(
                "[{\"name\":\"main\",\"events\":[{\"e\":\"BEGIN\"},{\"e\":\"END\"}]}]").getAsJsonArray(), 1L, REPORT)));
        l.add(new Family("measure(random)", Shape.THREADS, c -> new MeasureGraphCoverageStrategy(
                SchedulingStrategyFactory.createSchedulingStrategy("random", c),
                MeasureGraphCoverageStrategyConfig.builder().recordPath(REPORT).recordPerIteration().build())));
        // the coverage graph has no receives, with or without a condition
        l.add(new Family("measure(mp-random)", Shape.MAIN, c -> new MeasureGraphCoverageStrategy(
                new MpRandomSchedulingStrategy(1L, REPORT),
                MeasureGraphCoverageStrategyConfig.builder().recordPath(REPORT).recordPerIteration().build())));
        return l;
    }

    /** The names of the factory that this class does not cover would be a gap of the test. */
    @Test
    void everyNamedStrategy_isCovered() throws Exception {
        Field f = SchedulingStrategyFactory.class.getDeclaredField("validStrategies");
        f.setAccessible(true);
        List<String> covered = families().stream().map(Family::name).toList();
        List<Object> missing = new ArrayList<>((java.util.Set<?>) f.get(null));
        missing.removeAll(covered);
        assertEquals(List.of(), missing);
    }

    // ------------------------------------------------------------------ programs

    /** The refusals caught in the current check. */
    static final AtomicInteger CAUGHT = new AtomicInteger();

    /** Asks for a symbolic condition and forgets the answer; says whether it was refused. */
    static boolean caught() {
        try {
            Symbolic.eval(SymInt.variable("x").lt(0));
            return false;
        } catch (Throwable t) {
            CAUGHT.incrementAndGet();
            return true;
        }
    }

    /** What the program does in one execution: nothing symbolic, a caught refusal, or an uncaught one. */
    enum Act {
        CLEAN, IN_MAIN, IN_MAIN_LATE, IN_A_TASK, THEN_ASSERT, UNCAUGHT, UNCAUGHT_IN_A_TASK
    }

    private static void act(Act wanted, Act here) {
        if (wanted == here) {
            assertRefusal(caught());
        }
    }

    /** Not an assertion error, which would hide what is tested. */
    private static void assertRefusal(boolean refused) {
        if (!refused) {
            throw new IllegalStateException("the strategy answered the symbolic condition");
        }
    }

    private static void before(Act a) {
        act(a, Act.IN_MAIN);
        if (a == Act.UNCAUGHT) {
            Symbolic.eval(SymInt.variable("x").lt(0));
        }
    }

    private static void inATask(Act a) {
        act(a, Act.IN_A_TASK);
        if (a == Act.UNCAUGHT_IN_A_TASK) {
            Symbolic.eval(SymInt.variable("x").lt(0));
        }
    }

    private static void after(Act a) {
        act(a, Act.IN_MAIN_LATE);
        if (a == Act.THEN_ASSERT) {
            assertRefusal(caught());
            JmcAssert.check(false, AFTER);
        }
    }

    /** The increment of a new variable, a read and a write, as the agent reports them; its first write is made here. */
    private static Runnable plain() {
        Object holder = new Object();
        int[] value = new int[1];
        JmcRuntimeUtils.writeEvent(0, "Holder", "value", "I", holder);
        return () -> {
            JmcRuntimeUtils.readEvent("Holder", "value", "I", holder);
            int next = value[0] + 1;
            JmcRuntimeUtils.writeEvent(next, "Holder", "value", "I", holder);
            value[0] = next;
        };
    }

    /** The program: more than one execution under the exhaustive strategies, except for the shape MAIN. */
    static void program(Shape shape, Act a) {
        switch (shape) {
            case MAIN -> {
                before(a);
                inATask(a);
                after(a);
            }
            case THREADS, THREADS_WITHOUT_A_LOCK -> {
                before(a);
                Runnable increment = shape == Shape.THREADS ? new JmcAtomicInteger(0)::incrementAndGet : plain();
                List<JmcThread> ts = new ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    int n = i;
                    ts.add(new JmcThread(() -> {
                        increment.run();
                        if (n == 0) {
                            inATask(a);
                        }
                        increment.run();
                    }));
                }
                ts.forEach(Thread::start);
                for (JmcThread t : ts) {
                    try {
                        t.join1();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                after(a);
            }
            default -> MpProcess.runMain(() -> {
                before(a);
                MpProcess.Handle q = MpProcess.spawn("q", () -> {
                    Channel.recv(ASYN);
                    Channel.tryRecv(ASYN);
                });
                MpProcess.Handle p = MpProcess.spawn("p", () -> {
                    Channel.send(ASYN, q.tid(), new Num(Nondet.chooseIndex(2)));
                    inATask(a);
                    Channel.send(ASYN, q.tid(), new Num(2));
                });
                p.await();
                q.await();
                after(a);
            });
        }
    }

    // ------------------------------------------------------------------ running

    /** The result of one check: the executions started, the refusals caught, and the exception of the checker. */
    record Outcome(int runs, int refused, Throwable thrown) {
        String text() {
            return "runs=" + runs + " caught=" + refused + " " + S1RefusalTest.chain(thrown);
        }

        boolean names(String what) {
            return S1RefusalTest.chain(thrown).contains(what);
        }
    }

    /**
     * One check.
     *
     * @param act what the program does in its {@code at}-th execution, from 1; otherwise it is clean; 0: in each
     */
    private static Outcome check(Family f, Act act, int at, int iterations) {
        return check(f, f.maker(), act, at, iterations);
    }

    static Outcome check(Family f, Maker maker, Act act, int at, int iterations) {
        Outcome o = run(f, maker, iterations, false, n -> program(f.shape(), at == 0 || at == n ? act : Act.CLEAN));
        System.out.println("S1 caught: " + f + " " + act + " at " + at + " of " + iterations + ": " + o.text());
        return o;
    }

    /** One check or replay of a program that gets the number of its execution, from 1. */
    static Outcome run(Family f, Maker maker, int iterations, boolean replay, IntConsumer body) {
        AtomicInteger runs = new AtomicInteger();
        CAUGHT.set(0);
        boolean jmt = f.name().startsWith("jmt");
        String property = "jmc.agent.readValues";
        String old = System.getProperty(property);
        if (jmt) {
            System.setProperty(property, "true");
        }
        Throwable thrown = null;
        try {
            JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random")
                    .strategyConstructor(c -> {
                        try {
                            return maker.make(c);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }).numIterations(iterations).budget(3).seed(5L).timeout(Duration.ofSeconds(60))
                    .reportPath(REPORT).build());
            JmcFunctionalTestTarget target =
                    new JmcFunctionalTestTarget("caught", () -> body.accept(runs.incrementAndGet()));
            if (replay) {
                checker.replay(target);
            } else {
                checker.check(target);
            }
        } catch (Throwable t) {
            thrown = t;
        } finally {
            if (jmt) {
                if (old == null) {
                    System.clearProperty(property);
                } else {
                    System.setProperty(property, old);
                }
            }
        }
        return new Outcome(runs.get(), CAUGHT.get(), thrown);
    }

    static void report(List<String> wrong) {
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " wrong:\n" + String.join("\n", wrong));
    }

    /** The control of this class: without the condition every family gives a successful check. */
    @Test
    void control_cleanProgram_succeeds() {
        List<String> wrong = new ArrayList<>();
        for (Family f : families()) {
            Outcome o = check(f, Act.CLEAN, 0, ITERATIONS);
            if (o.thrown() != null || o.runs() < 1) {
                wrong.add(f + ": " + o.text());
            }
        }
        report(wrong);
    }

    /** Why the programs of these three have no lock (see {@link Shape#THREADS_WITHOUT_A_LOCK}). */
    @Test
    void theDagEstimators_refuseAnAtomicVariable() {
        for (Family f : families()) {
            if (f.shape() == Shape.THREADS_WITHOUT_A_LOCK) {
                Outcome o = run(f, f.maker(), 2, false, n -> program(Shape.THREADS, Act.CLEAN));
                assertEquals(1, o.runs(), f + ": " + o.text());
                assertTrue(o.thrown() != null, f.toString());
                assertEquals("not supported: a lock under pestor, fj-pestor or abs-dag-estimation, also that of a"
                        + " monitor, an atomic variable or a concurrent collection: the estimate would be wrong",
                        o.thrown().getMessage(), f.toString());
            }
        }
    }

    private static void caughtIsReported(Act act) {
        List<String> wrong = new ArrayList<>();
        for (Family f : families()) {
            for (int iterations : new int[] {1, ITERATIONS}) {
                Outcome o = check(f, act, 0, iterations);
                if (o.thrown() == null || !o.names(REFUSED) || o.names("answered the symbolic")) {
                    wrong.add(f + ", " + iterations + " iterations: " + o.text());
                }
            }
        }
        report(wrong);
    }

    @Test
    void caughtInMain_isReported() {
        caughtIsReported(Act.IN_MAIN);
    }

    /** The last action of the program. */
    @Test
    void caughtAtTheEndOfMain_isReported() {
        caughtIsReported(Act.IN_MAIN_LATE);
    }

    @Test
    void caughtInATask_isReported() {
        caughtIsReported(Act.IN_A_TASK);
    }

    /** The refusal ends a thread that is not main; it is reported, and not the failure of that thread. */
    @Test
    void uncaughtInATask_isReported() {
        caughtIsReported(Act.UNCAUGHT_IN_A_TASK);
        String text = check(families().get(0), Act.UNCAUGHT_IN_A_TASK, 0, 1).text();
        assertFalse(text.contains("failed in iteration"), text);
    }

    /** The error is the refusal or the assertion, never a success. Which of the two is printed. */
    @Test
    void assertionAfterTheCaughtRefusal_isAnError() {
        List<String> wrong = new ArrayList<>();
        for (Family f : families()) {
            Outcome o = check(f, Act.THEN_ASSERT, 0, ITERATIONS);
            if (o.thrown() == null || !o.names(REFUSED) && !o.names(AFTER)) {
                wrong.add(f + ": " + o.text());
            }
            System.out.println("S1 caught, then assertion: " + f + " reports "
                    + (o.names(REFUSED) ? "the refusal" : "the assertion"));
        }
        report(wrong);
    }

    /** Only one execution is refused: the first, one in the middle, or the last one of the check. */
    @Test
    void refusalInOneIteration_endsTheCheckThere() {
        List<String> wrong = new ArrayList<>();
        int several = 0;
        for (Family f : families()) {
            int last = check(f, Act.CLEAN, 0, ITERATIONS).runs();
            several += last > 1 ? 1 : 0;
            for (int at : new TreeSet<>(List.of(1, (last + 1) / 2, last))) {
                for (Act act : List.of(Act.IN_MAIN, Act.IN_MAIN_LATE)) {
                    Outcome o = check(f, act, at, ITERATIONS);
                    for (int k = 0; k < 50 && o.refused() == 0 && !f.repeatable(); k++) {
                        // this check was shorter, or its execution was given up before the condition
                        o = check(f, act, at, ITERATIONS);
                    }
                    if (o.refused() == 0 && o.thrown() == null && !f.repeatable()
                            && (at > 1 || act == Act.IN_MAIN_LATE)) {
                        System.out.println("S1 caught: " + f + " never came to " + act + " in execution " + at);
                        continue;
                    }
                    if (o.refused() != 1 || !o.names(REFUSED) || o.runs() != at) {
                        wrong.add(f + " " + act + ", refused in execution " + at + " of " + last + ": " + o.text());
                    }
                }
            }
        }
        report(wrong);
        assertTrue(several >= 14, "families with several executions: " + several);
    }

    /** A refused check leaves nothing behind for the next one, whether the program caught the refusal or not. */
    @Test
    void theNextCheck_isNotAffected() {
        List<String> wrong = new ArrayList<>();
        for (Family f : families()) {
            Outcome first = check(f, Act.CLEAN, 0, ITERATIONS);
            for (Act a : List.of(Act.IN_MAIN, Act.IN_A_TASK, Act.THEN_ASSERT, Act.UNCAUGHT,
                    Act.UNCAUGHT_IN_A_TASK)) {
                assertFalse(check(f, a, 0, ITERATIONS).thrown() == null, f + " " + a);
                Outcome next = check(f, Act.CLEAN, 0, ITERATIONS);
                if (next.thrown() != null || f.repeatable() && next.runs() != first.runs()) {
                    wrong.add(f + " after " + a + ": " + next.text() + ", before " + first.text());
                }
            }
        }
        report(wrong);
    }

    /** One check, in a thread of its own; the test fails if it does not end in time. */
    static Outcome bounded(Family f, Maker maker, Act act, String what) {
        return inTime(f, what, () -> check(f, maker, act, 0, 2));
    }

    static Outcome inTime(Family f, String what, Supplier<Outcome> check) {
        AtomicReference<Outcome> out = new AtomicReference<>();
        Thread t = new Thread(() -> out.set(check.get()), "bounded-check");
        t.setDaemon(true);
        t.start();
        try {
            // Without a limit, which is that of the class: a thread that waits with one goes on, and the check refuses.
            t.join();
        } catch (InterruptedException e) {
            System.out.println("S1 the check does not end: " + f + ", " + what);
            throw new IllegalStateException(e);
        }
        // The runtime is static, so nothing can be tested in this JVM after a check that does not end. That is only so
        // when the test fails; a test that expects it runs in a JVM of its own.
        assertTrue(out.get() != null, "the check does not end: " + f + ", " + what);
        return out.get();
    }

    /**
     * The same with one strategy object for two checks, for the families that allow this after a clean first check. The
     * others are must, which refuses it (see the next test), trust, its estimators and testor, jmt and jmt-blocked;
     * mp-state, graph replay and measure(mp-random) were not examined. The checker makes a new object for each check.
     * {@code jmt-well-behaved} is left out too: its object keeps the first refusal of any event for good, as on main.
     */
    @Test
    void theNextCheck_withTheSameStrategyObject() {
        List<String> reusable = List.of("random", "pct", "fair-pct", "pestor", "abs-dag-estimation", "fj-pestor",
                "mp-random", "mp-recording", "measure(random)");
        List<String> wrong = new ArrayList<>();
        int tested = 0;
        for (Family f : families()) {
            if (!reusable.contains(f.name())) {
                continue;
            }
            tested++;
            for (Act a : List.of(Act.CLEAN, Act.IN_MAIN, Act.IN_A_TASK, Act.THEN_ASSERT, Act.UNCAUGHT,
                    Act.UNCAUGHT_IN_A_TASK)) {
                Maker used = once(f.maker());
                Outcome first = bounded(f, used, a, "the first check, " + a);
                assertEquals(a == Act.CLEAN, first.thrown() == null, f + " " + a);
                Outcome next = bounded(f, used, Act.CLEAN, "a clean check after " + a);
                if (next.thrown() != null) {
                    wrong.add(f + " after " + a + ": " + next.text());
                }
            }
        }
        report(wrong);
        assertEquals(reusable.size(), tested);
    }

    /**
     * An object of {@code must} is for one check: the second one is refused before the program starts, however the
     * first one ended. Each kind starts the program, so the first check counts in each.
     */
    @Test
    void must_refusesTheNextCheckWithTheSameObject() {
        Family must = families().stream().filter(f -> f.name().equals("must")).findFirst().orElseThrow();
        for (Act a : List.of(Act.CLEAN, Act.IN_MAIN, Act.IN_A_TASK, Act.THEN_ASSERT, Act.UNCAUGHT,
                Act.UNCAUGHT_IN_A_TASK)) {
            Maker used = once(must.maker());
            Outcome first = bounded(must, used, a, "the first check, " + a);
            assertEquals(a == Act.CLEAN, first.thrown() == null, a + ": " + first.text());
            assertTrue(first.runs() > 0, a + ": " + first.text());
            Outcome next = bounded(must, used, Act.CLEAN, "a clean check after " + a);
            assertEquals(0, next.runs(), a + ": " + next.text());
            assertTrue(next.thrown() != null, "a second check after " + a + " was not refused");
            assertEquals("must: this strategy object was used for a check before; make a new one for each check",
                    next.thrown().getMessage(), a.toString());
        }
    }

    /** A refused execution leaves the estimator of a strategy as a new one, like a clean execution does. */
    @Test
    void theEstimator_startsAnewAfterARefusal() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (Family f : families()) {
            if (!List.of("pestor", "abs-dag-estimation", "fj-pestor").contains(f.name())) {
                continue;
            }
            for (Act a : List.of(Act.CLEAN, Act.IN_MAIN, Act.IN_A_TASK, Act.UNCAUGHT)) {
                SchedulingStrategy[] made = new SchedulingStrategy[1];
                double[] atFirst = new double[1];
                bounded(f, c -> {
                    made[0] = f.maker().make(c);
                    atFirst[0] = estimate(made[0]);
                    return made[0];
                }, a, a.toString());
                if (estimate(made[0]) != atFirst[0]) {
                    wrong.add(f + " after " + a + ": " + estimate(made[0]) + ", new: " + atFirst[0]);
                }
            }
        }
        report(wrong);
    }

    static double estimate(SchedulingStrategy s) throws ReflectiveOperationException {
        Field f = s.getClass().getDeclaredField("est");
        f.setAccessible(true);
        Object est = f.get(s);
        java.lang.reflect.Method m = est.getClass().getMethod("getExpectedValue");
        m.setAccessible(true);
        return ((Number) m.invoke(est)).doubleValue();
    }

    static Maker once(Maker m) {
        SchedulingStrategy[] made = new SchedulingStrategy[1];
        return c -> made[0] = made[0] == null ? m.make(c) : made[0];
    }

    // ------------------------------------------------------------------ cutoff runs

    /** A cutoff run whose process catches the refusal; a JVM has one such run. */
    static final class CutoffMain {
        private CutoffMain() {}

        /**
         * Runs it and prints the verdict.
         *
         * @param args {@code return}, {@code assert} or {@code second}
         */
        public static void main(String[] args) {
            String out;
            try {
                CutoffRun.Result r = CutoffRun.run(() -> MpProcess.create("p").start(() -> {
                    if (args[0].equals("second") && Nondet.chooseIndex(2) == 0) {
                        return;
                    }
                    assertRefusal(caught());
                    if (args[0].equals("assert")) {
                        JmcAssert.check(false, AFTER);
                    }
                }), CutoffRun.Options.defaults().withReportPath(REPORT + "/cutoff-" + args[0]));
                out = r.verdict().kind() + " " + r.verdict().reason() + " " + r.verdict().detail();
            } catch (Throwable t) {
                out = "threw " + S1RefusalTest.chain(t);
            }
            System.out.println("S1-CUTOFF " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    @Test
    void cutoffRun_isInconclusive() throws Exception {
        for (String how : List.of("return", "assert", "second")) {
            assertEquals("UNKNOWN FOREIGN_EVENT " + REFUSED, S1RefusalTest.cutoff(CutoffMain.class, how), how);
        }
    }

    // ------------------------------------------------------------------ the recorded trace of trust

    private static Object recorded(TrustStrategy s) {
        try {
            Field f = TrustStrategy.class.getDeclaredField("recordedTrace");
            f.setAccessible(true);
            return f.get(s);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** Two threads; the check fails if the first one sees the increment of the second. */
    private static void racing() {
        JmcAtomicInteger x = new JmcAtomicInteger(0);
        int[] seen = new int[1];
        JmcThread a = new JmcThread(() -> seen[0] = x.incrementAndGet());
        JmcThread b = new JmcThread(x::incrementAndGet);
        a.start();
        b.start();
        try {
            a.join1();
            b.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        JmcAssert.check(seen[0] == 1, "the other was first");
    }

    /**
     * While recorded choices remain, {@code trust} gives no event to its algorithm; it must refuse the raw event all
     * the same, and the replay must end with the refusal if the program catches it. The replayed program ends
     * after the event: in commit 7ab24645 the replay of the whole recorded program did not end, with or without it.
     */
    @Test
    void trust_refusesTheRawEventWhileItReplaysATrace() throws Exception {
        String path = REPORT + "/trust-replay";
        Throwable failure = null;
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("trust").numIterations(50).seed(1L)
                    .reportPath(path).strategyConstructor(c -> new TrustStrategy(c.getSeed(),
                            c.getTrustSchedulingPolicy(), c.getDebug(), path, c.getSolver())).build())
                    .check(new JmcFunctionalTestTarget("record", S1CaughtRefusalTest::racing));
        } catch (Throwable t) {
            failure = t;
        }
        assertTrue(S1RefusalTest.chain(failure).contains("the other was first"), S1RefusalTest.chain(failure));

        AtomicReference<TrustStrategy> strategy = new AtomicReference<>();
        AtomicReference<Throwable> refusal = new AtomicReference<>();
        AtomicInteger left = new AtomicInteger(-1);
        Throwable ofTheReplay = null;
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("trust").numIterations(1).seed(1L)
                    .reportPath(path).wipeReportPath(false).strategyConstructor(c -> {
                        strategy.set(new TrustStrategy(c.getSeed(), c.getTrustSchedulingPolicy(), c.getDebug(), path,
                                c.getSolver()));
                        return strategy.get();
                    }).build()).replay(new JmcFunctionalTestTarget("replay", () -> {
                        left.set(((List<?>) recorded(strategy.get())).size());
                        try {
                            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder()
                                    .type(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT).taskId(JmcRuntime.currentTask())
                                    .build());
                        } catch (Throwable t) {
                            refusal.set(t);
                        }
                    }));
        } catch (Throwable t) {
            ofTheReplay = t;
        }
        assertTrue(left.get() > 0, "recorded choices remained: " + left.get());
        assertTrue(S1RefusalTest.chain(refusal.get()).contains(REFUSED + " is not supported by trust"),
                S1RefusalTest.chain(refusal.get()));
        assertTrue(S1RefusalTest.chain(ofTheReplay).contains(REFUSED), "the replay ended without it");
    }
}
