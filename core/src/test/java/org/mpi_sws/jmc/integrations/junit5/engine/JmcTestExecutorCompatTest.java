package org.mpi_sws.jmc.integrations.junit5.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Compatibility of the two fixed-receiver {@link JmcTestExecutor} entry points, {@code
 * execute(Method, Object, JmcCheckerConfiguration)} and {@code executeReplay(Method, Object,
 * JmcCheckerConfiguration)}: they keep their original meaning — the <b>same</b> receiver in every
 * iteration, nothing constructed — next to the per-iteration {@code …WithInstanceSource} variants
 * the JUnit descriptor uses.
 *
 * <p>Expected behaviour: {@code execute} runs the body once per iteration ({@code
 * JmcModelChecker.check} reports {@code totalIterations = N} for {@code random}); every call sees
 * {@code this == receiver} and runs on main task 1; no constructor of the receiver's class runs, so
 * a class with no no-arg constructor works; a static method runs with a {@code null} receiver.
 * {@code executeReplay} runs exactly one iteration ({@code JmcModelChecker.replay}) with the same
 * receiver, and wraps every reflective failure: a {@code HaltTaskException} from the body escapes
 * as {@code RuntimeException(InvocationTargetException(HaltTaskException))}, since {@code replay()}
 * does not catch {@code RuntimeException}.
 *
 * <p>The construction counter is a static {@link AtomicInteger}, the only way a constructor of
 * another instance can report. This module's tests run without the bytecode agent, so the runtime
 * does not touch it; each test sets it to zero before building its receiver.
 */
class JmcTestExecutorCompatTest {

    /** Iterations of every checked run; replay always runs one. */
    private static final int ITERATIONS = 4;

    /** Constructions of {@link Receiver} and {@link NoNoArg} (any constructor). */
    static final AtomicInteger CONSTRUCTIONS = new AtomicInteger();

    /** Runs of {@link Receiver#staticBody()}. */
    static final AtomicInteger STATIC_RUNS = new AtomicInteger();

    /** The JMC task of each run of {@link Receiver#staticBody()}, in order. */
    static final List<Long> STATIC_TASKS = new ArrayList<>();

    /** The receiver: records every call's {@code this} and task. Public so reflection can call it. */
    public static class Receiver {
        /** The {@code this} of every call of {@link #body()} or {@link #halting()}, in order. */
        final List<Object> seen = new ArrayList<>();

        /** The JMC task of every call of {@link #body()}, in order. */
        final List<Long> tasks = new ArrayList<>();

        /** Distinguishes a receiver built by a test from one built by a constructing source. */
        final int tag;

        /** The no-argument constructor a constructing source would call; counts itself. */
        public Receiver() {
            this(0);
        }

        /**
         * Builds a receiver; every call, direct or through {@link #Receiver()}, counts in {@link
         * #CONSTRUCTIONS}.
         *
         * @param tag a marker kept in {@link #tag}
         */
        public Receiver(int tag) {
            this.tag = tag;
            CONSTRUCTIONS.incrementAndGet();
        }

        /** The test body: records its receiver and the task it runs on. */
        public void body() {
            seen.add(this);
            tasks.add(JmcRuntime.currentTask());
        }

        /** Records its receiver, then halts the main task as a blocked receive would. */
        public void halting() {
            seen.add(this);
            throw HaltTaskException.blocked(1L);
        }

        /** A static test body: counts its runs and records the task of each. */
        public static void staticBody() {
            STATIC_RUNS.incrementAndGet();
            STATIC_TASKS.add(JmcRuntime.currentTask());
        }
    }

    /** A receiver with no no-arg constructor: anything that tries to build one fails. */
    public static class NoNoArg {
        /** The {@code this} of every call of {@link #body()}, in order. */
        final List<Object> seen = new ArrayList<>();

        /**
         * The only constructor; counts in {@link #CONSTRUCTIONS}.
         *
         * @param unused ignored; present only so that no no-argument constructor exists
         */
        public NoNoArg(int unused) {
            CONSTRUCTIONS.incrementAndGet();
        }

        /** The test body: records its receiver. */
        public void body() {
            seen.add(this);
        }
    }

    /** A {@code random} configuration with a fixed seed and {@link #ITERATIONS} iterations. */
    private static JmcCheckerConfiguration config() throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .numIterations(ITERATIONS)
                .strategyType("random")
                .seed(42L)
                .reportPath("build/test-results/jmc-report")
                .build();
    }

    /** An array of {@code n} copies of {@code v}, the expected task list of {@code n} calls. */
    private static Long[] repeat(long v, int n) {
        Long[] a = new Long[n];
        java.util.Arrays.fill(a, v);
        return a;
    }

    // ---------------------------------------------------------------------- the exact signatures

    /**
     * {@code execute(Method, Object, JmcCheckerConfiguration)} exists, is public static, returns the
     * report and declares exactly {@code JmcCheckerException}.
     */
    @Test
    void executeHasTheOldSignature() throws Exception {
        Method m = JmcTestExecutor.class.getMethod(
                "execute", Method.class, Object.class, JmcCheckerConfiguration.class);
        assertTrue(Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers()),
                "public static");
        assertEquals(JmcModelCheckerReport.class, m.getReturnType());
        assertArrayEquals(new Class<?>[] {JmcCheckerException.class}, m.getExceptionTypes());
    }

    /**
     * {@code executeReplay(Method, Object, JmcCheckerConfiguration)} exists, is public static, returns
     * {@code void} and declares exactly {@code JmcCheckerException}.
     */
    @Test
    void executeReplayHasTheOldSignature() throws Exception {
        Method m = JmcTestExecutor.class.getMethod(
                "executeReplay", Method.class, Object.class, JmcCheckerConfiguration.class);
        assertTrue(Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers()),
                "public static");
        assertEquals(void.class, m.getReturnType());
        assertArrayEquals(new Class<?>[] {JmcCheckerException.class}, m.getExceptionTypes());
    }

    // ------------------------------------------------------------------------------ execute

    /**
     * {@code execute} calls the body once per iteration on the passed receiver itself (identity), on
     * main task 1, and constructs nothing: the construction counter stays at the test's own one.
     */
    @Test
    void executeUsesTheSameReceiverEveryIterationAndConstructsNothing() throws Exception {
        CONSTRUCTIONS.set(0);
        Receiver r = new Receiver(7);
        assertEquals(1, CONSTRUCTIONS.get());

        JmcModelCheckerReport report =
                JmcTestExecutor.execute(Receiver.class.getMethod("body"), r, config());

        assertEquals(ITERATIONS, (int) report.getTotalIterations(), "total iterations");
        assertEquals(ITERATIONS, r.seen.size(), "the body ran once per iteration on this receiver");
        for (Object o : r.seen) {
            assertSame(r, o, "every iteration's receiver is the passed object (identity)");
        }
        assertArrayEquals(repeat(1L, ITERATIONS), r.tasks.toArray(), "on main task 1");
        assertEquals(1, CONSTRUCTIONS.get(), "no constructor of the receiver's class ran");
    }

    /**
     * {@code execute} runs a receiver whose class has no no-argument constructor: it never tries to
     * build one, so every iteration sees the passed object and no constructor runs.
     */
    @Test
    void executeWorksOnAClassWithoutANoArgConstructor() throws Exception {
        CONSTRUCTIONS.set(0);
        NoNoArg r = new NoNoArg(3);

        JmcModelCheckerReport report =
                JmcTestExecutor.execute(NoNoArg.class.getMethod("body"), r, config());

        assertEquals(ITERATIONS, (int) report.getTotalIterations(), "total iterations");
        assertEquals(ITERATIONS, r.seen.size());
        for (Object o : r.seen) {
            assertSame(r, o);
        }
        assertEquals(1, CONSTRUCTIONS.get(), "no constructor ran");
    }

    /**
     * {@code execute} with a {@code null} receiver runs a static body once per iteration on main task
     * 1 and constructs nothing.
     */
    @Test
    void executeRunsAStaticMethodWithANullReceiver() throws Exception {
        CONSTRUCTIONS.set(0);
        STATIC_RUNS.set(0);
        STATIC_TASKS.clear();

        JmcModelCheckerReport report =
                JmcTestExecutor.execute(Receiver.class.getMethod("staticBody"), null, config());

        assertEquals(ITERATIONS, (int) report.getTotalIterations(), "total iterations");
        assertEquals(ITERATIONS, STATIC_RUNS.get(), "the static body ran once per iteration");
        assertArrayEquals(repeat(1L, ITERATIONS), STATIC_TASKS.toArray(), "on main task 1");
        assertEquals(0, CONSTRUCTIONS.get(), "nothing constructed for a static method");
    }

    // ------------------------------------------------------------------------ executeReplay

    /**
     * {@code executeReplay} runs exactly one iteration on the passed receiver itself (identity), on
     * main task 1, and constructs nothing.
     */
    @Test
    void executeReplayUsesTheSameReceiverAndConstructsNothing() throws Exception {
        CONSTRUCTIONS.set(0);
        Receiver r = new Receiver(7);

        JmcTestExecutor.executeReplay(Receiver.class.getMethod("body"), r, config());

        assertEquals(1, r.seen.size(), "replay runs exactly one iteration");
        assertSame(r, r.seen.get(0), "the replayed receiver is the passed object (identity)");
        assertEquals(Long.valueOf(1L), r.tasks.get(0), "on main task 1");
        assertEquals(1, CONSTRUCTIONS.get(), "no constructor of the receiver's class ran");
    }

    /**
     * {@code executeReplay} with a {@code null} receiver runs a static body exactly once on main task
     * 1 and constructs nothing.
     */
    @Test
    void executeReplayRunsAStaticMethodWithANullReceiver() throws Exception {
        CONSTRUCTIONS.set(0);
        STATIC_RUNS.set(0);
        STATIC_TASKS.clear();

        JmcTestExecutor.executeReplay(Receiver.class.getMethod("staticBody"), null, config());

        assertEquals(1, STATIC_RUNS.get(), "replay runs exactly one iteration");
        assertEquals(Long.valueOf(1L), STATIC_TASKS.get(0), "on main task 1");
        assertEquals(0, CONSTRUCTIONS.get(), "nothing constructed for a static method");
    }

    /**
     * Contrast twin (discriminating power of the identity assertions above): through the new API
     * with a constructing source, every iteration gets a distinct receiver and the constructor runs
     * once per iteration, so the {@code assertSame}/{@code CONSTRUCTIONS == 1} checks of
     * {@link #executeUsesTheSameReceiverEveryIterationAndConstructsNothing} would fail on an
     * {@code execute} that constructed per iteration.
     */
    @Test
    void contrastFreshSourceGivesDistinctReceivers() throws Exception {
        CONSTRUCTIONS.set(0);
        List<Receiver> built = new ArrayList<>();

        JmcModelCheckerReport report = JmcTestExecutor.executeWithInstanceSource(
                Receiver.class.getMethod("body"),
                () -> {
                    Receiver r = new Receiver();
                    built.add(r);
                    return r;
                },
                config());

        assertEquals(ITERATIONS, (int) report.getTotalIterations(), "total iterations");
        assertEquals(ITERATIONS, CONSTRUCTIONS.get(), "one construction per iteration");
        assertEquals(ITERATIONS, built.size());
        for (int i = 0; i < built.size(); i++) {
            assertEquals(1, built.get(i).seen.size(), "each receiver used by exactly one iteration");
            assertSame(built.get(i), built.get(i).seen.get(0));
            for (int j = 0; j < i; j++) {
                assertTrue(built.get(i) != built.get(j), "distinct receivers");
            }
        }
    }

    /** Replay wraps every reflective failure, a halt from the body too. */
    @Test
    void executeReplayWrapsAHaltTaskException() throws Exception {
        CONSTRUCTIONS.set(0);
        Receiver r = new Receiver(7);

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> JmcTestExecutor.executeReplay(Receiver.class.getMethod("halting"), r, config()));

        assertEquals(RuntimeException.class, e.getClass(), "a plain RuntimeException wrapper");
        assertInstanceOf(InvocationTargetException.class, e.getCause());
        assertInstanceOf(HaltTaskException.class, e.getCause().getCause());
        assertEquals(1, r.seen.size());
        assertSame(r, r.seen.get(0));
        assertEquals(1, CONSTRUCTIONS.get());
    }
}
