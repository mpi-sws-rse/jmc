package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.cli.MpLauncher;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Forward branching on symbolic conditions in {@code must}: the programs of DESIGN-P1, section 12, C3, and more. */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C3SmokeTest {

    private static final String REPORT = "build/test-results/c3-smoke";
    private static final CommunicationModel ASYN = CommunicationModel.ASYN;

    record Val(SymInt v) implements MpMessage {}

    /** A check, its solver and how it ended. */
    private static final class Run {
        final MustStrategy must;
        PathSolver solver;
        Throwable thrown;

        Run() {
            this(new MustStrategy(1L, REPORT));
        }

        Run(MustStrategy must) {
            this.must = must;
            must.setSolver("z3");
            must.newSolver = () -> solver = new PathSolver(JmcRefusal::ownThread);
        }

        Run check(Runnable program) {
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> must)
                        .numIterations(100).reportPath(REPORT).build())
                        .check(new JmcFunctionalTestTarget("c3", program::run));
            } catch (Throwable t) {
                thrown = t;
            }
            return this;
        }

        /** Complete and blocked executions, each explored once, and a complete exploration. */
        void counts(int complete, int blocked) throws InterruptedException {
            assertNull(thrown, () -> S1RefusalTest.chain(thrown));
            assertEquals(List.of(complete, blocked),
                    List.of(must.distinctCompleteGraphs(), must.distinctBlockedGraphs()));
            assertEquals(complete + blocked, must.iterations());
            assertTrue(must.exhausted());
            assertNull(must.unknown());
            assertFalse(must.emptyTemplate());
            closed();
        }

        void failed(String text) throws InterruptedException {
            assertNotNull(thrown);
            assertTrue(S1RefusalTest.chain(thrown).contains(text), S1RefusalTest.chain(thrown));
            assertEquals(MpFailureKind.RULE, must.failureKind());
            closed();
        }

        private void closed() throws InterruptedException {
            for (int i = 0; solver != null && !solver.terminated() && i < 500; i++) {
                Thread.sleep(10);
            }
            assertTrue(solver == null || solver.terminated());
        }
    }

    /** Main starts the processes in this order and awaits them. */
    private static Runnable processes(Runnable... bodies) {
        return () -> MpProcess.runMain(() -> {
            List<MpProcess.Handle> all = new ArrayList<>();
            for (Runnable b : bodies) {
                all.add(MpProcess.spawn(b));
            }
            all.forEach(MpProcess.Handle::await);
        });
    }

    private static Runnable withReceiver(Runnable receiver, Consumer<MpProcess.Handle> sender) {
        return () -> MpProcess.runMain(() -> {
            MpProcess.Handle r = MpProcess.spawn(receiver);
            MpProcess.Handle s = MpProcess.spawn(() -> sender.accept(r));
            r.await();
            s.await();
        });
    }

    private static SymInt x() {
        return SymInt.variable("x");
    }

    private static boolean eval(SymBool f) {
        return Symbolic.eval(f);
    }

    @Test
    void oneCondition() throws Exception {
        new Run().check(processes(() -> eval(x().gt(0)))).counts(2, 0);
    }

    @Test
    void twoConditions_secondForcedOnOneSide() throws Exception {
        new Run().check(processes(() -> {
            eval(x().gt(0));
            eval(x().gt(1));
        })).counts(3, 0);
        new Run().check(processes(() -> {
            eval(x().gt(0));
            eval(x().lt(0));
        })).counts(3, 0);
    }

    @Test
    void validCondition_hasOneSide() throws Exception {
        new Run().check(processes(() -> assertTrue(eval(x().lt(x().plus(1)))))).counts(1, 0);
    }

    @Test
    void assume_blocksTheFalseSide() throws Exception {
        new Run().check(processes(() -> {
            Symbolic.assume(x().gt(0));
            assertFalse(eval(x().lt(0)));
        })).counts(1, 1);
    }

    @Test
    void baseConstraint_leavesOneSide() throws Exception {
        Run r = new Run();
        r.must.setBaseConstraint(x().gt(0));
        r.check(processes(() -> assertFalse(eval(x().lt(0))))).counts(1, 0);
    }

    @Test
    void symbolicMessage() throws Exception {
        new Run().check(withReceiver(() -> eval(((Val) Channel.recv(ASYN)).v().gt(0)),
                to -> Channel.send(ASYN, to.tid(), new Val(x())))).counts(2, 0);
    }

    @Test
    void twoProcesses_sameCondition() throws Exception {
        boolean[] seen = new boolean[2];
        new Run().check(() -> {
            processes(() -> seen[0] = eval(x().gt(0)), () -> seen[1] = eval(x().gt(0))).run();
            assertEquals(seen[0], seen[1]);
        }).counts(2, 0);
    }

    /** Unsupported up to C3; since C4 two sources x two outcomes. More in {@link C4SmokeTest}. */
    @Test
    void revisitOverACondition() throws Exception {
        new Run().check(withReceiver(() -> {
            Channel.tryRecv(ASYN);
            eval(x().gt(0));
        }, to -> Channel.send(ASYN, to.tid(), new Val(x())))).counts(4, 0);
    }

    /**
     * The revisit keeps the sender's condition, whose process replays it after the worker has asked a new one. By hand:
     * for each answer of the receive, choice 0 leaves both sides of the sender's condition and choice 1 two of the four
     * pairs. A solver without the kept conditions at the start finds 10.
     */
    @Test
    void keptCondition_ofAProcessThatReplaysLater() throws Exception {
        new Run().check(() -> MpProcess.runMain(() -> {
            MpProcess.Handle r = MpProcess.spawn(() -> Channel.tryRecv(ASYN));
            MpProcess.Handle w = MpProcess.spawn(() -> {
                if (Nondet.chooseIndex(2) == 1) {
                    eval(x().gt(0));
                }
            });
            MpProcess.Handle s = MpProcess.spawn(() -> {
                eval(x().le(0));
                Channel.send(ASYN, r.tid(), new Val(x()));
            });
            r.await();
            w.await();
            s.await();
        })).counts(8, 0);
    }

    @Test
    void failedCheck_isTheProgramsFailure() throws Exception {
        Run r = new Run().check(processes(() -> Symbolic.check(x().gt(0))));
        assertNotNull(r.thrown);
        assertEquals(MpFailureKind.PROCESS, r.must.failureKind());
        assertNull(r.must.unknown());
        r.closed();
    }

    /** Each of the first four questions of the check in turn; the program catches what it can. */
    @Test
    void unknown_endsTheRun() throws Exception {
        for (int k = 0; k < 4; k++) {
            int skip = k;
            Run r = new Run();
            r.must.newSolver = () -> {
                r.solver = new PathSolver(JmcRefusal::ownThread);
                r.solver.injectUnknown(skip);
                return r.solver;
            };
            r.check(processes(() -> {
                for (int i = 0; i < 2; i++) {
                    try {
                        eval(x().gt(i));
                    } catch (RuntimeException e) {
                        // caught, as a program may do
                    }
                }
            }));
            r.failed("must: verdict unknown: ");
            assertNotNull(r.must.unknown());
            assertFalse(r.must.exhausted());
            assertEquals(1, r.must.iterations());
        }
    }

    @Test
    void solverThatFails_isUnknown() throws Exception {
        Run r = new Run();
        r.check(processes(() -> {
            r.solver.close();
            eval(x().gt(0));
        }));
        r.failed("must: verdict unknown: ");
        assertNotNull(r.must.unknown());
    }

    @Test
    void baseConstraint_unsatisfiableOrUnknownOrWithoutSolver() throws Exception {
        AtomicInteger started = new AtomicInteger();
        Run empty = new Run();
        empty.must.setBaseConstraint(x().gt(0).and(x().lt(0)));
        empty.check(started::incrementAndGet);
        empty.failed("must: nothing was checked: the base constraint");
        assertTrue(empty.must.emptyTemplate());
        assertNull(empty.must.unknown());
        assertFalse(empty.must.exhausted());
        assertEquals(0, empty.must.iterations());

        Run unknown = new Run();
        unknown.must.newSolver = () -> {
            unknown.solver = new PathSolver(JmcRefusal::ownThread);
            unknown.solver.injectUnknown(0);
            return unknown.solver;
        };
        unknown.must.setBaseConstraint(x().gt(0));
        unknown.check(started::incrementAndGet);
        unknown.failed("must: verdict unknown: ");
        assertNotNull(unknown.must.unknown());

        Run off = new Run();
        off.must.setSolver("off");
        off.must.setBaseConstraint(x().gt(0));
        off.check(started::incrementAndGet);
        off.failed("must: a base constraint without a path solver");
        assertEquals(0, started.get());
    }

    @Test
    void withoutASolver_theConditionIsRefused() throws Exception {
        Run r = new Run();
        r.must.setSolver("off");
        r.check(processes(() -> eval(x().gt(0))));
        r.failed("is not supported yet by must without a path solver");
        assertNull(r.solver);
        assertNull(r.must.unknown());
    }

    @Test
    void mainAndGuards_areRefused() throws Exception {
        new Run().check(() -> MpProcess.runMain(() -> eval(x().gt(0)))).failed("evaluated by main is not supported");
        new Run().check(withReceiver(() -> Channel.recv(ASYN, m -> eval(((Val) m).v().gt(0))),
                to -> Channel.send(ASYN, to.tid(), new Val(x())))).failed("inside a receive guard is not supported");
    }

    /** The configuration's setting reaches the strategy. */
    @Test
    void byConfiguration() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").solver("z3").numIterations(100)
                .timeout(Duration.ofSeconds(60)).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("c3", () -> {
                    runs.incrementAndGet();
                    processes(() -> eval(x().gt(0))).run();
                }));
        assertEquals(2, runs.get());
    }

    /** The modes that exclude conditions do so with a solver too, and start none. */
    @Test
    void refusedModes_startNoSolver() throws Exception {
        for (String mode : List.of("export", "declared", "ownership", "memory")) {
            String property = mode.equals("ownership") || mode.equals("memory") ? "jmc.must." + mode : null;
            String old = property == null ? null : System.setProperty(property, "true");
            Run r;
            try {
                r = new Run(mode.equals("export") ? new MustStrategy(1L, REPORT, List.of("p"), List.of("p"))
                        : new MustStrategy(1L, REPORT));
            } finally {
                if (old != null) {
                    System.setProperty(property, old);
                } else if (property != null) {
                    System.clearProperty(property);
                }
            }
            if (mode.equals("declared")) {
                r.must.recordDeclarations();
            }
            r.check(processes(() -> eval(x().gt(0))));
            r.failed(switch (mode) {
                case "export" -> "in an export is not supported by must";
                case "declared" -> "with recorded declared states is not supported by must";
                case "ownership" -> "with the ownership check (jmc.must.ownership) is not supported by must";
                default -> "with shared memory (jmc.must.memory, jmc.agent.readValues) is not supported by must";
            });
            assertNull(r.solver);
        }
    }

    /**
     * The iteration ends while a process waits for the solver, since the check thread is interrupted. The process gets
     * no answer, catches all it can, and nothing of it counts as a verdict or a failure.
     */
    @Test
    void iterationThatEndsDuringAQuestion_leavesNoTrace() throws Exception {
        AtomicReference<Throwable> seen = new AtomicReference<>();
        Run r = new Run();
        Thread[] check = new Thread[1];
        r.must.newSolver = () -> {
            check[0] = Thread.currentThread();
            r.solver = new PathSolver(JmcRefusal::ownThread);
            r.solver.beforeQuery(() -> {
                check[0].interrupt();
                Thread.sleep(3_000);
            });
            return r.solver;
        };
        r.check(processes(() -> {
            try {
                eval(x().gt(0));
            } catch (Throwable t) {
                seen.set(t);
                throw t;
            }
        }));
        assertNotNull(r.thrown);
        assertTrue(S1RefusalTest.chain(r.thrown).contains("Interrupted"), S1RefusalTest.chain(r.thrown));
        assertNull(r.must.unknown());
        for (int i = 0; seen.get() == null && i < 1000; i++) {
            Thread.sleep(10);
        }
        assertTrue(seen.get() instanceof ThreadExit, String.valueOf(seen.get()));
        r.closed();
    }

    private static void raise(String kind) {
        switch (kind) {
            case "memory" -> throw new OutOfMemoryError("injected");
            case "stack" -> throw new StackOverflowError("injected");
            case "halt" -> throw HaltExecutionException.error("injected");
            default -> throw new IllegalStateException("injected");
        }
    }

    /**
     * Something is thrown between the answer and the push, and the program catches it. The solver may keep
     * {@code x > 0} then, which the graph does not have, so the second condition could be forced and the failure
     * missed: no verdict.
     */
    @Test
    void failureBetweenAnswerAndPush_isUnknown() throws Exception {
        for (MustStrategy.SolverStep step : List.of(MustStrategy.SolverStep.ANSWERED, MustStrategy.SolverStep.KEPT,
                MustStrategy.SolverStep.APPENDED)) {
            for (String kind : List.of("memory", "stack", "halt", "other")) {
                AtomicInteger calls = new AtomicInteger();
                Run r = new Run();
                r.must.solverHook = at -> {
                    if (at == step && calls.getAndIncrement() == 0) {
                        raise(kind);
                    }
                };
                r.check(processes(() -> {
                    try {
                        eval(x().gt(0));
                    } catch (Throwable t) {
                        // caught, as a program may do
                    }
                    if (eval(x().le(0))) {
                        Symbolic.check(x().gt(0));
                    }
                }));
                r.failed("must: verdict unknown: ");
                assertEquals(1, calls.get());
                assertTrue(r.must.unknown().contains("injected"), r.must.unknown());
                assertFalse(r.must.exhausted());
                assertEquals(1, r.must.iterations());
            }
        }
    }

    /** The details cannot be written, as for lack of memory: "unknown" and the fault are recorded without them. */
    @Test
    void unknownWithoutDetails() throws Exception {
        MustStrategy must = new MustStrategy(1L, REPORT);
        Method noVerdict = MustStrategy.class.getDeclaredMethod("noVerdict", String.class, SymBool.class, Object.class);
        noVerdict.setAccessible(true);
        Object why = new Object() {
            @Override
            public String toString() {
                throw new OutOfMemoryError("injected");
            }
        };
        Throwable thrown = (Throwable) noVerdict.invoke(must, "text", x().gt(0), why);
        assertEquals("a symbolic condition or the start of the path solver failed", must.unknown());
        assertEquals("must: verdict unknown: " + must.unknown(), thrown.getMessage());
        assertEquals("verdict unknown: " + must.unknown(), S1RefusalTest.field(must, "fault"));
        assertEquals(MpFailureKind.RULE, must.failureKind());
        assertFalse(must.exhausted());
    }

    /** As {@link #iterationThatEndsDuringAQuestion_leavesNoTrace}, with an error after the solver kept it. */
    @Test
    void errorInAnEndedIteration_leavesNoTrace() throws Exception {
        AtomicReference<Throwable> seen = new AtomicReference<>();
        Run r = new Run();
        Thread[] check = new Thread[1];
        r.must.solverHook = at -> {
            if (at == MustStrategy.SolverStep.RESET) {
                check[0] = Thread.currentThread();
            } else if (at == MustStrategy.SolverStep.KEPT) {
                check[0].interrupt();
                try {
                    Thread.sleep(3_000);
                } catch (InterruptedException e) {
                    // goes on
                }
                raise("memory");
            }
        };
        r.check(processes(() -> {
            try {
                eval(x().gt(0));
            } catch (Throwable t) {
                seen.set(t);
                throw t;
            }
        }));
        assertTrue(S1RefusalTest.chain(r.thrown).contains("Interrupted"), S1RefusalTest.chain(r.thrown));
        for (int i = 0; seen.get() == null && i < 1000; i++) {
            Thread.sleep(10);
        }
        assertTrue(seen.get() instanceof ThreadExit, String.valueOf(seen.get()));
        assertNull(r.must.unknown());
        r.closed();
    }

    /** The stack is empty when the check ends with a refusal; still it is no complete exploration. */
    @Test
    void refusalWithAnEmptyStack_isNotExhausted() throws Exception {
        Run main = new Run().check(() -> MpProcess.runMain(() -> eval(x().gt(0))));
        main.failed("evaluated by main is not supported");

        Run off = new Run();
        off.must.setSolver("off");
        off.check(processes(() -> eval(x().gt(0))));
        off.failed("is not supported yet by must without a path solver");
        for (Run r : List.of(main, off)) {
            assertTrue(((Deque<?>) S1RefusalTest.field(r.must, "stack")).isEmpty());
            assertEquals(1, r.must.iterations());
            assertNull(r.must.unknown());
            assertFalse(r.must.exhausted());
        }
    }

    /** Faults of a replay: {@code exhausted()} is false if a condition is concerned, else as without conditions. */
    @Test
    void replayDrift_isNotExhaustedOnlyWithACondition() throws Exception {
        List<Runnable> first = List.of(() -> eval(x().gt(0)), () -> Nondet.chooseIndex(2));
        for (Runnable expected : first) {
            for (Runnable got : List.<Runnable>of(() -> eval(x().gt(1)), () -> Nondet.chooseIndex(3), () -> { })) {
                AtomicInteger starts = new AtomicInteger();
                Run r = new Run().check(processes(() -> (starts.getAndIncrement() == 0 ? expected : got).run()));
                r.failed("replay drift: ");
                assertEquals(2, r.must.iterations());
                assertTrue(((Deque<?>) S1RefusalTest.field(r.must, "stack")).isEmpty());
                assertNull(r.must.unknown());
                boolean symbolic = expected == first.get(0) || S1RefusalTest.chain(r.thrown).contains("condition");
                assertEquals(!symbolic, r.must.exhausted(), S1RefusalTest.chain(r.thrown));
            }
        }
    }

    /** A refusal that concerns no condition leaves {@code exhausted()} as it was before symbolic conditions. */
    @Test
    void otherRefusal_staysExhausted() throws Exception {
        for (String setting : List.of("z3", "off")) {
            Run r = new Run();
            r.must.setSolver(setting);
            r.check(withReceiver(() -> { }, to -> Channel.send(CommunicationModel.MBOX, to.tid(), new Val(x()))));
            r.failed("MBOX");
            assertTrue(r.must.exhausted());
        }
    }

    /**
     * Main ends the check by {@code ok()}, without a refusal: what the program ends itself is not exhausted, and the
     * launcher says so, with the status for an incomplete run.
     */
    @Test
    void okByMainWithoutARefusal_isIncomplete(@TempDir Path dir) throws Exception {
        Run r = new Run().check(() -> {
            processes(() -> Nondet.chooseIndex(1)).run();
            throw HaltCheckerException.ok();
        });
        assertNull(r.thrown, () -> S1RefusalTest.chain(r.thrown));
        assertFalse(r.must.exhausted());

        Path spec = dir.resolve("spec");
        assertEquals("0 graphs: 1 distinct complete, 0 distinct blocked; stack exhausted",
                launch(dir, "export", "none,return,one", "--out", spec.toString()));
        String nothing = "3 graphs: 0 distinct complete, 0 distinct blocked; stack not exhausted";
        Path out = dir.resolve("out");
        assertEquals(nothing, launch(dir, "export", "none,ok,one", "--out", out.toString()));
        assertTrue(Files.readAllLines(out).get(0).replace(" ", "").contains("\"enumeration\":\"bounded\""),
                Files.readString(out));
        assertEquals(nothing + " verdict: partial",
                launch(dir, "online", "none,ok,one", "--spec", spec.toString()));
        assertEquals(nothing, launch(dir, "count", "none,ok,one"));
    }

    /** The status of the launcher, and its lines on the graphs and the verdict. */
    private static String launch(Path dir, String command, String program, String... options) throws Exception {
        Path log = Files.createTempFile(dir, "launch", ".log");
        List<String> args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), MpLauncher.class.getName(), command, "--program",
                S1LauncherLimitTest.Program.class.getName() + ":" + program, "--report-dir",
                dir.resolve("report").toString()));
        args.addAll(List.of(options));
        Process p = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(p.waitFor(60, TimeUnit.SECONDS), "the launcher does not end");
        } finally {
            p.destroyForcibly().waitFor();
        }
        StringBuilder s = new StringBuilder().append(p.exitValue());
        for (String line : Files.readAllLines(log)) {
            if (line.startsWith("graphs:") || line.startsWith("verdict:")) {
                s.append(' ').append(line.replaceAll(" +", " "));
            }
        }
        return s.toString();
    }

    /** An error while the solver is made, at its first reset, and at the reset for the last item. */
    @Test
    void errorWhileTheSolverIsMadeOrReset_isUnknown() throws Exception {
        Run made = new Run();
        made.must.newSolver = () -> {
            throw new NoClassDefFoundError("injected");
        };
        made.check(processes(() -> eval(x().gt(0))));
        List<Run> runs = new ArrayList<>(List.of(made));
        for (int k = 0; k < 2; k++) {
            int skip = k;
            AtomicInteger resets = new AtomicInteger();
            Run r = new Run();
            r.must.solverHook = at -> {
                if (at == MustStrategy.SolverStep.RESET && resets.getAndIncrement() == skip) {
                    throw new NoClassDefFoundError("injected");
                }
            };
            r.check(processes(() -> eval(x().gt(0))));
            assertNotNull(r.solver);
            assertEquals(skip, r.must.iterations());
            runs.add(r);
        }
        for (Run r : runs) {
            r.failed("must: verdict unknown: ");
            assertTrue(r.must.unknown().contains("injected"), r.must.unknown());
            assertFalse(r.must.exhausted());
        }
    }

    /** A cutoff run while a solver lives, in a JVM of its own, since no other check may have run in it before. */
    static final class CutoffMain {
        private CutoffMain() {}

        /**
         * Runs it and prints the verdict, and whether the solver has ended.
         *
         * @param args not used
         */
        public static void main(String[] args) {
            String out;
            try (PathSolver other = new PathSolver(JmcRefusal::ownThread)) {
                Verdict v = CutoffRun.run(() -> MpProcess.create("p").start(() -> Nondet.chooseIndex(2)),
                        CutoffRun.Options.defaults().withReportPath("build/test-results/c3-cutoff")).verdict();
                out = v.kind() + " " + v.reason() + " " + v.detail() + " terminated=" + other.terminated();
            } catch (Throwable t) {
                out = "threw " + S1RefusalTest.chain(t);
            }
            System.out.println("S1-CUTOFF " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    /** The solver lives before the cutoff run, so its thread is no plain thread of the program. */
    @Test
    void cutoffRun_whileASolverLives() throws Exception {
        String result = S1RefusalTest.cutoff(CutoffMain.class, "solver");
        assertTrue(result.startsWith("SAFE "), result);
        assertTrue(result.endsWith(" terminated=false"), result);
    }

    /** Not reachable in a run, since split runs refuse conditions: a branch on the stack is refused by name. */
    @Test
    @SuppressWarnings("unchecked")
    void splitView_refusesABranch() throws Exception {
        MustStrategy must = new MustStrategy(1L, REPORT);
        Constructor<?> branch = Class.forName(MustStrategy.class.getName() + "$Branch").getDeclaredConstructors()[0];
        branch.setAccessible(true);
        Object item = branch.newInstance(new Graph(), 2L, x().gt(0), Set.of());
        ((Deque<Object>) S1RefusalTest.field(must, "stack")).push(item);
        Method view = MustStrategy.class.getDeclaredMethod("splitView");
        view.setAccessible(true);
        Throwable refused = assertThrows(InvocationTargetException.class, () -> view.invoke(must)).getCause();
        assertEquals("a symbolic condition among the entries of a split run", refused.getMessage());
    }
}
