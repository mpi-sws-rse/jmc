package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.REFUSED;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.concurrent.JmcExecutorService;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimator;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.Testor;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.TestorStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;
import org.mpi_sws.jmc.strategies.tracker.Tracker;
import org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.Act;
import org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.Family;
import org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.Maker;
import org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.Outcome;
import org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.Shape;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The life of a recorded refusal of a symbolic condition: it ends the check of its iteration, on every path, and
 * nothing else. The families whose strategy keeps
 * nothing itself, so that all rests on the record of the checker ({@code JmcRefusal}), are random, pct, fair-pct, the
 * three DAG estimators, and trust with its estimators and testor; jmt has a field of its own besides.
 *
 * <p>Not here: a check after a replay of {@code trust}. In commit 7ab24645 the replay did not end, with or without a
 * symbolic condition; it does now. For the replay itself see {@link
 * S1CaughtRefusalTest#trust_refusesTheRawEventWhileItReplaysATrace}.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1LatchTest {

    private static final List<String> DAG = List.of("pestor", "abs-dag-estimation", "fj-pestor");
    private static final List<String> RANDOM =
            List.of("random", "pct", "fair-pct", "pestor", "abs-dag-estimation", "fj-pestor");
    private static final List<String> TRUST =
            List.of("trust", "trust-estimation", "wg-trust-estimation", "testor");
    private static final List<String> JMT = List.of("jmt", "jmt-well-behaved", "jmt-blocked");

    @SafeVarargs
    private static List<Family> families(List<String>... names) {
        List<String> all = new ArrayList<>();
        for (List<String> l : names) {
            all.addAll(l);
        }
        List<Family> found = S1CaughtRefusalTest.families().stream().filter(f -> all.contains(f.name())).toList();
        assertEquals(all.size(), found.size());
        return found;
    }

    /** A maker that gives one strategy object, and shows it. */
    private static final class Same implements Maker {
        private final Maker maker;
        volatile SchedulingStrategy made;

        Same(Family f) {
            maker = f.maker();
        }

        @Override
        public SchedulingStrategy make(org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration c) throws Exception {
            if (made == null) {
                made = maker.make(c);
            }
            return made;
        }
    }

    private static Outcome print(Family f, String what, Outcome o) {
        System.out.println("S1 latch: " + f + ", " + what + ": " + o.text());
        return o;
    }

    // ------------------------------------------------------------------ a replay before the check

    /**
     * A replay ends without a reset if the program does not catch the refusal. {@code mp-random} and {@code
     * mp-recording} can be replayed too, but are not tested here: any fault of a replay stays in their own field and
     * fails the next check with the same object.
     */
    @Test
    void replayThenCheck() {
        List<String> wrong = new ArrayList<>();
        for (Family f : families(RANDOM)) {
            for (boolean catching : new boolean[] {false, true}) {
                Same same = new Same(f);
                AtomicInteger refused = new AtomicInteger();
                Outcome replay = S1CaughtRefusalTest.inTime(f, "the replay",
                        () -> S1CaughtRefusalTest.run(f, same, 1, true, n -> {
                            try {
                                Symbolic.eval(SymInt.variable("x").lt(0));
                            } catch (RuntimeException e) {
                                refused.incrementAndGet();
                                if (!catching) {
                                    throw e;
                                }
                            }
                        }));
                assertEquals(1, refused.get(), f + ": " + replay.text());
                Outcome next = S1CaughtRefusalTest.bounded(f, same, Act.CLEAN, "the check after the replay");
                if (next.thrown() != null || next.runs() != 2) {
                    wrong.add(f + ", catching " + catching + ": " + next.text());
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    // ------------------------------------------------------------------ a thread that waits for the check

    /**
     * A user runs a check on a thread and waits for it with a limit: the waiting thread goes on by itself, so the check
     * is refused and names it. Without a limit it is at rest.
     */
    @Test
    void threadThatWaitsForTheCheckWithALimit_isRefusedByName() throws Exception {
        for (Family f : families(List.of("random", "trust", "jmt", "must"))) {
            for (boolean limit : new boolean[] {true, false}) {
                FutureTask<Outcome> check = new FutureTask<>(() -> S1CaughtRefusalTest.run(f, f.maker(), 2, false,
                        n -> S1CaughtRefusalTest.program(f.shape(), Act.CLEAN)));
                FutureTask<Outcome> waits = new FutureTask<>(() -> {
                    Thread t = new Thread(check, "runs the check");
                    t.setDaemon(true);
                    t.start();
                    return limit ? check.get(60, TimeUnit.SECONDS) : check.get();
                });
                Thread user = new Thread(waits, "waits for the check");
                user.setDaemon(true);
                user.start();
                Outcome o = print(f, "a thread waits, with a limit " + limit, waits.get());
                if (limit) {
                    String text = o.thrown() == null ? "none" : o.thrown().getMessage();
                    assertTrue(text.startsWith("not supported: a thread that JMC does not control still runs at the end"
                            + " of the check (java.lang.Thread \"waits for the check\" in "
                            + S1LatchTest.class.getName()), f + ": " + text);
                    assertTrue(text.endsWith("); what it does later in the program is not seen"), f + ": " + text);
                } else {
                    assertEquals("none", S1RefusalTest.chain(o.thrown()), f.toString());
                }
            }
        }
    }

    // ------------------------------------------------------------------ a reset that fails

    /**
     * A tracker that makes the reset of a strategy throw, and the tear-down, which resets the trackers too. No program
     * can do that by an executor any more: the reset stops the workers and does not call {@code shutdown} (see {@link
     * S1NormalEndTest#noReset_callsTheExecutor}).
     */
    static final class FailingTracker implements Tracker {
        private RuntimeException thrown;
        private int left;
        private int calls;

        private FailingTracker() {}

        /** Adds one to a strategy; its next {@code times} resets throw. */
        static FailingTracker in(SchedulingStrategy s, RuntimeException thrown, int times) {
            FailingTracker t = new FailingTracker();
            t.thrown = thrown;
            t.left = times;
            try {
                Field f = TrackActiveTasksStrategy.class.getDeclaredField("trackers");
                f.setAccessible(true);
                List<Object> all = new ArrayList<>((List<?>) f.get(s));
                all.add(t);
                f.set(s, all);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            return t;
        }

        /** The resets since then. */
        int calls() {
            return calls;
        }

        /** Restricts nothing. */
        @Override
        public Set<Long> updateEvent(JmcRuntimeEvent event) {
            return new HashSet<>() {
                @Override
                public boolean contains(Object o) {
                    return true;
                }
            };
        }

        @Override
        public void reset() {
            calls++;
            if (left > 0) {
                left--;
                throw thrown;
            }
        }
    }

    /** Its shutdown throws an exception. */
    private static final class Failing extends JmcExecutorService {
        private final RuntimeException thrown;

        Failing(RuntimeException thrown) {
            super(1);
            this.thrown = thrown;
        }

        @Override
        public void shutdown() {
            super.shutdown();
            throw thrown;
        }
    }

    private static int trials(SchedulingStrategy s) {
        try {
            Field f = s.getClass().getDeclaredField("estimationCollector");
            f.setAccessible(true);
            return ((org.mpi_sws.jmc.strategies.estimation.EstimationCollector) f.get(s)).trialCount();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** Checks a program with three executions; the reset after the {@code at}-th one fails. */
    private static Outcome failingReset(Family f, Maker maker, int at, boolean symbolic) {
        return failingReset(f, maker, at, symbolic, new IllegalStateException("of the shutdown"));
    }

    private static Outcome failingReset(Family f, Maker maker, int at, boolean symbolic, RuntimeException thrown) {
        return failing(f, maker, at, symbolic, () -> FailingTracker.in(JmcRuntime.strategy(), thrown, 1));
    }

    private static Outcome failing(Family f, Maker maker, int at, boolean symbolic, Runnable makesItFail) {
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        try {
            return print(f, "failing reset " + at + ", symbolic " + symbolic, S1CaughtRefusalTest.inTime(f,
                    "a failing reset", () -> S1CaughtRefusalTest.run(f, maker, 3, false, n -> {
                        S1CaughtRefusalTest.program(f.shape(), Act.CLEAN);
                        if (n == at) {
                            makesItFail.run();
                            if (symbolic && !S1CaughtRefusalTest.caught()) {
                                throw new IllegalStateException("the condition was answered");
                            }
                        }
                    })));
        } finally {
            endWorkers(before);
        }
    }

    /** Ends the workers of the executors that no reset stopped, if there are any. */
    static void endWorkers(Set<Thread> before) {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (!before.contains(t) && t.getClass().getSimpleName().equals("JmcExecutorWorker")) {
                try {
                    Method m = t.getClass().getMethod("shutdown");
                    m.setAccessible(true);
                    m.invoke(t);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
                t.interrupt();
                ended(t);
            }
        }
    }

    /** The check reports the refusal in place of the failure of the reset, and the refusal does not outlive it. */
    @Test
    void failingReset_hidesNothingFromTheNextCheck() {
        List<String> wrong = new ArrayList<>();
        for (Family f : families(List.of("random", "pct", "fair-pct", "abs-dag-estimation"))) {
            for (int at : new int[] {1, 2}) {
                Same without = new Same(f);
                Outcome plain = failingReset(f, without, at, false);
                Outcome afterPlain = print(f, "then", S1CaughtRefusalTest.bounded(f, without, Act.CLEAN, "plain"));
                Same with = new Same(f);
                Outcome refused = failingReset(f, with, at, true);
                assertEquals(1, refused.refused(), f.toString());
                Outcome after = print(f, "then", S1CaughtRefusalTest.bounded(f, with, Act.CLEAN, "after a refusal"));
                if (!plain.names("of the shutdown") || refused.names("of the shutdown") || !refused.names(REFUSED)
                        || plain.runs() != refused.runs()) {
                    wrong.add(f + " at " + at + ": " + refused.text() + ", without the condition " + plain.text());
                }
                if (after.thrown() != null || afterPlain.thrown() != null || after.runs() != afterPlain.runs()) {
                    wrong.add(f + " at " + at + ", the next check: " + after.text() + ", without the condition "
                            + afterPlain.text());
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** A failing reset and then a clean check with the same strategy object, in a JVM of its own. */
    static final class Child {
        private Child() {}

        /**
         * Prints one line for each of the two checks and ends the JVM, also if the second check still runs.
         *
         * @param args the strategy, and whether the program asks for a symbolic condition
         */
        public static void main(String[] args) {
            try {
                Family f = families(List.of(args[0])).get(0);
                Same same = new Same(f);
                Outcome first = failingReset(f, same, 1, Boolean.parseBoolean(args[1]));
                System.out.println("S1-CAUGHT " + first.refused());
                System.out.println("S1-FIRST runs=" + first.runs() + " " + S1RefusalTest.chain(first.thrown()));
                String second;
                try {
                    second = S1CaughtRefusalTest.bounded(f, same, Act.CLEAN, "the second check").text();
                } catch (AssertionError e) {
                    second = e.getMessage();
                }
                System.out.println("S1-SECOND " + second);
            } catch (Throwable t) {
                t.printStackTrace(System.out);
            }
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    /** The lines of a child that start with {@code S1-}, by their first word. */
    private static Map<String, String> child(String strategy, boolean symbolic) throws Exception {
        Path out = Files.createTempFile("s1-latch", ".log");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), strategy,
                Boolean.toString(symbolic)).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(100, TimeUnit.SECONDS), "the child does not end");
            Map<String, String> lines = new TreeMap<>();
            Files.readAllLines(out).stream().filter(l -> l.matches("S1-[A-Z]+ .*"))
                    .forEach(l -> lines.put(l.substring(0, l.indexOf(' ')), l.substring(l.indexOf(' ') + 1)));
            assertEquals(Set.of("S1-CAUGHT", "S1-FIRST", "S1-SECOND"), lines.keySet(), Files.readString(out));
            System.out.println("S1 latch: " + strategy + ", symbolic " + symbolic + ", child: " + lines);
            return lines;
        } finally {
            p.destroyForcibly().waitFor();
            Files.delete(out);
        }
    }

    /**
     * With a condition the first check reports the refusal, and the second ends as without one, whatever that is. After
     * a reset that failed, the state of {@code pestor} and {@code fj-pestor} is that of the unfinished iteration. In
     * commit 7ab24645 their second check did not end; now it ends with the failure of a task.
     */
    private static void asWithoutACondition(String strategy) throws Exception {
        Map<String, String> plain = child(strategy, false);
        Map<String, String> refused = child(strategy, true);
        assertEquals("0", plain.remove("S1-CAUGHT"));
        assertEquals("1", refused.remove("S1-CAUGHT"));
        assertTrue(plain.remove("S1-FIRST").contains("of the shutdown"));
        String first = refused.remove("S1-FIRST");
        assertTrue(first.contains(REFUSED) && !first.contains("of the shutdown"), first);
        assertEquals(plain, refused);
    }

    @Test
    void failingReset_pestor() throws Exception {
        asWithoutACondition("pestor");
    }

    @Test
    void failingReset_fjPestor() throws Exception {
        asWithoutACondition("fj-pestor");
    }

    /**
     * The reset does not shut the executor of a program down, so that nothing competes with the refusal. An
     * estimator may give the execution up before it comes to the condition; then there is nothing to report.
     */
    @Test
    void failingExecutor_trustAndJmt() {
        List<String> wrong = new ArrayList<>();
        for (Family f : families(TRUST, JMT)) {
            Outcome o = failing(f, f.maker(), 1, true,
                    () -> new Failing(new IllegalStateException("of the shutdown")));
            boolean silent = o.thrown() == null;
            if (silent ? o.refused() > 0 || f.repeatable() : o.refused() > 0 && !o.names(REFUSED)) {
                wrong.add(f + ": " + o.text());
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /**
     * Without a symbolic condition the estimators do what they did before there were any: after a reset that fails they
     * record no estimate and do not start anew. The numbers are MEASURED on commit 97e8c7ce6 with seed 5, not derived,
     * so they say nothing about the estimators being right. For {@code fj-pestor} there is no number because of a known
     * defect of JMC: {@code FjDagEstimationStrategy.nextTask} makes an unseeded generator for each choice, so the
     * estimate differs from run to run. When that is repaired, its value belongs here as well.
     */
    @Test
    void failingReset_withoutACondition_isThatOfTheBase() throws Exception {
        // the second one has the type of the exception that reports a refusal
        failingReset_isThatOfTheBase(new IllegalStateException("of the shutdown"));
        failingReset_isThatOfTheBase(HaltExecutionException.error("of the shutdown"));
    }

    private static void failingReset_isThatOfTheBase(RuntimeException thrown) throws Exception {
        String exception = " | org.mpi_sws.jmc.checker.exceptions.JmcCheckerException: of the shutdown"
                + " | " + thrown.getClass().getName() + ": of the shutdown";
        Map<String, List<Double>> estimates = Map.of("pestor", List.of(0.75, 0.037037037),
                "abs-dag-estimation", List.of(2.0, 0.25));
        List<String> wrong = new ArrayList<>();
        for (Family f : families(DAG)) {
            for (int at : new int[] {1, 2}) {
                Same same = new Same(f);
                Outcome o = failingReset(f, same, at, false, thrown);
                String causes = "";
                for (Throwable t = o.thrown(); t != null; t = t.getCause()) {
                    causes += " | " + t;
                }
                double estimate = S1CaughtRefusalTest.estimate(same.made);
                boolean good = o.runs() == at && trials(same.made) == at - 1 && causes.equals(exception)
                        && (f.name().equals("fj-pestor") ? Double.isFinite(estimate) && estimate > 0
                                : Math.abs(estimate / estimates.get(f.name()).get(at - 1) - 1) < 1e-6);
                if (!good) {
                    wrong.add(f + " at " + at + ": runs " + o.runs() + ", trials " + trials(same.made) + ", estimate "
                            + estimate + causes);
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    // ------------------------------------------------------------------ late refusals

    private static JmcRuntimeEvent event() {
        return new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT).taskId(1L)
                .param("formula", SymInt.variable("x").lt(0)).build();
    }

    private static void generation(String method) {
        call("org.mpi_sws.jmc.runtime.Generation", method, new Class<?>[0]);
    }

    private static Object call(String type, String method, Class<?>[] types, Object... args) {
        try {
            Method m = Class.forName(type).getDeclaredMethod(method, types);
            m.setAccessible(true);
            return m.invoke(null, args);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * A thread is inside a delivery when the first iteration ends, and the event comes to the strategy when the
     * generation has moved so many times: 1 while the reset waits for the delivery, 2 while the tear-down does.
     *
     * @return the end of the check; {@code null} if an estimator has ignored the event and the check has passed
     */
    private static Outcome late(Family f, int moves, int iterations) {
        AtomicReference<String> how = new AtomicReference<>("not delivered");
        Same same = new Same(f);
        AtomicReference<Thread> late = new AtomicReference<>();
        Outcome o = print(f, "late, after " + moves + " moves, iterations " + iterations, S1CaughtRefusalTest.inTime(f,
                "a late event", () -> S1CaughtRefusalTest.run(f, same, iterations, false, n -> {
                    if (n == 1) {
                        // at the start: an estimator may give up the execution before its end
                        late.set(deliverLate(same.made, moves, how));
                    }
                    S1CaughtRefusalTest.program(f.shape(), Act.CLEAN);
                })));
        ended(late.get());
        if (how.get().equals(IGNORED + moves)) {
            assertFalse(f.repeatable(), f + ": " + o.text());
            assertNull(o.thrown(), f + ": " + o.text());
            return null;
        }
        assertEquals("refused after " + moves, how.get(), f + ": " + o.text());
        return o;
    }

    /** What {@link #deliverLate} notes for an event in an execution that the estimator has given up. */
    private static final String IGNORED = "ignored, the execution is given up, after ";

    /**
     * Whether an estimator of {@code trust} has given the execution up to begin the one that it has drawn. It ignores
     * all further events of the old one, since commit aff0e8903.
     */
    private static boolean givenUp(SchedulingStrategy s) {
        return s instanceof TestorStrategy
                ? ((Testor) S3Support.field(TestorStrategy.class, s, "testor")).isReExecutionNeeded()
                : s instanceof TrustEstimationStrategy && ((TrustEstimator) S3Support.field(
                        TrustEstimationStrategy.class, s, "tEst")).isReExecutionNeeded();
    }

    private static void withDeliveryWait(long millis, Runnable test) {
        long wait = (Long) call("org.mpi_sws.jmc.runtime.Generation", "deliveryWaitMillis", new Class<?>[0]);
        call("org.mpi_sws.jmc.runtime.Generation", "setDeliveryWaitMillis", new Class<?>[] {long.class}, millis);
        try {
            test.run();
        } finally {
            call("org.mpi_sws.jmc.runtime.Generation", "setDeliveryWaitMillis", new Class<?>[] {long.class}, wait);
        }
    }

    /**
     * The reset waits for the delivery, and the check fails, whether another iteration would follow or not. An
     * estimator of {@code trust} can have given the execution up; then there is nothing to report. It does not do so in
     * a program with one execution, where it has nothing to draw: there the refusal is demanded of each.
     */
    @Test
    void refusalDuringTheReset_isReported() {
        List<String> wrong = new ArrayList<>();
        List<String> ignored = new ArrayList<>();
        withDeliveryWait(5_000, () -> {
            for (Family f : families(TRUST)) {
                Outcome o = late(new Family(f.name(), Shape.MAIN, f.maker()), 1, 1);
                if (o == null || !o.names(REFUSED) || o.runs() != 1) {
                    wrong.add(f + ", one execution: " + (o == null ? "ignored" : o.text()));
                }
            }
            for (Family f : families(RANDOM, TRUST, JMT)) {
                for (int iterations : new int[] {1, 3}) {
                    Outcome o = late(f, 1, iterations);
                    if (o == null) {
                        ignored.add(f + ", " + iterations + " iterations");
                    } else if (!o.names(REFUSED) || o.runs() != 1) {
                        wrong.add(f + ", " + iterations + " iterations: " + o.text());
                    }
                }
            }
        });
        System.out.println("IGNORED by an estimator that has given the execution up: " + ignored);
        S1CaughtRefusalTest.report(wrong);
    }

    /**
     * A delivery that outlasts the wait of the last reset and is refused in the tear-down: the check reads the record
     * after it. Before commit de248586 it succeeded. The estimators of {@code trust}
     * and {@code testor} are left out: they repeat an execution, so its reset is not the last one.
     */
    @Test
    void refusalAfterTheLastReset_isReported() {
        List<String> other = new ArrayList<>();
        withDeliveryWait(300, () -> {
            for (Family f : families(RANDOM, List.of("trust"), JMT)) {
                Outcome o = late(f, 2, 1);
                if (!o.names(REFUSED) || o.runs() != 1) {
                    other.add(f + ": " + o.text());
                }
            }
        });
        S1CaughtRefusalTest.report(other);
    }

    /**
     * Starts the thread of the late delivery, and returns when it is inside. The thread calls the strategy directly, so
     * that the refusal of the strategy is tested. A real thread that JMC does not control does not come so far: {@code
     * JmcRuntime.updateEvent} refuses it first, whatever an estimator has given up.
     */
    private static Thread deliverLate(SchedulingStrategy s, int moves, AtomicReference<String> how) {
        long from = Generation.current();
        CountDownLatch inside = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            generation("beginDelivery");
            try {
                inside.countDown();
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (Generation.current() < from + moves && System.nanoTime() < end) {
                    Thread.onSpinWait();
                }
                long moved = Generation.current() - from;
                // It stays so until the delivery has ended: the reset waits for it.
                boolean givenUp = givenUp(s);
                try {
                    s.updateEvent(event());
                    how.set((givenUp ? IGNORED : "accepted after ") + moved);
                } catch (RuntimeException e) {
                    boolean refused = S1RefusalTest.chain(e).contains(REFUSED);
                    how.set((refused ? "refused" : S1RefusalTest.chain(e)) + " after " + moved);
                }
            } finally {
                generation("endDelivery");
            }
        }, "late-delivery");
        t.setDaemon(true);
        t.start();
        try {
            assertTrue(inside.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return t;
    }

    /** Waits for the end of a thread of this test, so that none is left in the JVM. */
    private static void ended(Thread t) {
        try {
            t.join(20_000);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        assertFalse(t.isAlive(), "still running: " + t);
    }

    /**
     * After the check is over, a refusal is dropped: the next check with the same object is clean. Not so for {@code
     * jmt-well-behaved}, whose object keeps its first refusal; the checker makes a new object for each check.
     */
    @Test
    void refusalBetweenTwoChecks_isDropped() {
        List<String> wrong = new ArrayList<>();
        for (Family f : families(RANDOM)) {
            Same same = new Same(f);
            assertEquals("none", S1RefusalTest.chain(S1CaughtRefusalTest.bounded(f, same, Act.CLEAN, "").thrown()));
            try {
                same.made.updateEvent(event());
            } catch (RuntimeException e) {
                // the answer to the late thread, not of interest
            }
            Outcome next = S1CaughtRefusalTest.bounded(f, same, Act.CLEAN, "the check after the late event");
            if (next.thrown() != null) {
                wrong.add(f + ": " + next.text());
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /**
     * KNOWN LIMIT, not a wanted result: an event of an earlier check that comes to its strategy while a later check
     * runs fails that later check, although its own program is clean. The record of the refusals belongs to the check
     * that runs, and a thread that carries no generation cannot be told from one of that check. It is a false error,
     * never a false success; it needs a delivery that outlasted the waits of the reset and of the tear-down. If this
     * test fails because the later check succeeds, the limit is gone: then turn the test around.
     */
    @Test
    void knownLimit_refusalOfAnEarlierCheck_failsTheLaterOne() {
        List<Family> families = families(RANDOM, List.of("jmt-well-behaved"));
        eventOfTheFirstCheckInTheSecond(families, true);
    }

    /** The same with a strategy object for each check, as the checker makes them. */
    @Test
    void knownLimit_refusalOfAnEarlierCheck_failsTheLaterOne_ofAnotherObject() {
        eventOfTheFirstCheckInTheSecond(families(RANDOM, List.of("trust"), JMT), false);
    }

    private static void eventOfTheFirstCheckInTheSecond(List<Family> families, boolean oneObject) {
        List<String> other = new ArrayList<>();
        for (Family f : families) {
            Same same = new Same(f);
            Same later = oneObject ? same : new Same(f);
            CountDownLatch secondRuns = new CountDownLatch(1);
            Thread[] late = new Thread[1];
            AtomicBoolean delivered = new AtomicBoolean();
            // It waits without a limit: a check refuses if a thread of the program goes on at its end.
            Outcome first = S1CaughtRefusalTest.inTime(f, "the first check",
                    () -> S1CaughtRefusalTest.run(f, same, 1, false, n -> {
                        late[0] = new Thread(() -> {
                            try {
                                secondRuns.await();
                                same.made.updateEvent(event());
                            } catch (RuntimeException | InterruptedException e) {
                                delivered.set(true);
                            }
                        }, "of-the-first-check");
                        late[0].setDaemon(true);
                        late[0].start();
                    }));
            Outcome second;
            try {
                assertEquals("none", S1RefusalTest.chain(first.thrown()), f.toString());
                second = print(f, "an event of the first check in the second", S1CaughtRefusalTest.inTime(f,
                        "the second check", () -> S1CaughtRefusalTest.run(f, later, 1, false, n -> {
                            secondRuns.countDown();
                            try {
                                late[0].join();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        })));
            } finally {
                secondRuns.countDown();
                ended(late[0]);
            }
            assertTrue(delivered.get(), f.toString());
            if (!second.names(REFUSED)) {
                other.add(f + ": " + second.text());
            }
        }
        S1CaughtRefusalTest.report(other);
    }
}
