package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.concurrent.JmcAtomicInteger;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A symbolic condition that the clean-up code of a stopped process or task asks for, that is, code that runs while JMC
 * unwinds it: after a failed assume, a deadlock, a cutoff, or the bound of the events. No strategy tested here has
 * symbolic conditions.
 *
 * <p>By premise (Clean-up) of the assumptions, clean-up code of a stopped process is no part of an execution. So the
 * condition is not answered, and its refusal does not change the verdict. Each case runs in a JVM of its own.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1StoppedConditionTest {

    private static final String RESULT = "S1-STOPPED ";
    private static final String REPORT = "build/test-results/s1-stopped";

    private static final AtomicInteger ASKED = new AtomicInteger();
    private static final AtomicInteger ANSWERED = new AtomicInteger();

    /** Whether the clean-up code asks for nothing: the control. */
    private static boolean silent;

    private static void ask() {
        if (silent) {
            return;
        }
        ASKED.incrementAndGet();
        Symbolic.eval(SymInt.variable("x").lt(0));
        ANSWERED.incrementAndGet();
    }

    /** Runs the body; if it is stopped, its clean-up code asks for a condition. */
    private static void asking(Runnable body) {
        try {
            body.run();
        } catch (Throwable stop) {
            try {
                ask();
            } catch (Throwable refusal) {
                // caught, as a program may do
            }
            throw stop;
        }
    }

    private static void endless(boolean checkpoints) {
        while (true) {
            if (checkpoints) {
                MpProcess.checkpoint(0);
            }
            Nondet.chooseIndex(2);
        }
    }

    /** The program of a cutoff run. */
    private static Runnable processes(String name) {
        return switch (name) {
            case "stopped" -> () -> MpProcess.create("p").start(
                    () -> asking(() -> MpProcess.assume(Nondet.chooseIndex(2) == 0)));
            case "deadlock" -> () -> {
                for (String p : List.of("p", "q")) {
                    MpProcess.create(p).start(() -> asking(() -> Channel.recv(CommunicationModel.ASYN)));
                }
            };
            case "cut" -> () -> MpProcess.create("p").start(() -> asking(() -> endless(true)));
            // q is at no cut: it waits for a message when p is cut, and only its clean-up code asks
            case "waiting" -> () -> {
                MpProcess.create("p").start(() -> endless(true));
                MpProcess.create("q").start(() -> asking(() -> Channel.recv(CommunicationModel.ASYN)));
            };
            // control: the same, but q asks before it waits
            case "waiting-inside" -> () -> {
                MpProcess.create("p").start(() -> endless(true));
                MpProcess.create("q").start(() -> {
                    try {
                        ask();
                    } catch (RuntimeException e) {
                        // caught, as in the clean-up code
                    }
                    Channel.recv(CommunicationModel.ASYN);
                });
            };
            case "bound" -> () -> MpProcess.create("p").start(() -> asking(() -> endless(false)));
            // control: the same request inside the execution
            case "inside" -> () -> MpProcess.create("p").start(() -> {
                try {
                    ask();
                } catch (RuntimeException e) {
                    // caught, as above
                }
            });
            case "plain-call", "plain-event" -> () -> MpProcess.create("p").start(() -> plain(name));
            default -> throw new IllegalArgumentException(name);
        };
    }

    /** Some of these programs for a check without cutoffs, in which main awaits the processes. */
    private static void awaited(String name) {
        List<MpProcess.Handle> all = switch (name) {
            case "stopped" -> List.of(
                    MpProcess.spawn(() -> asking(() -> MpProcess.assume(Nondet.chooseIndex(2) == 0))));
            case "deadlock" -> List.of(MpProcess.spawn(() -> asking(() -> Channel.recv(CommunicationModel.ASYN))),
                    MpProcess.spawn(() -> asking(() -> Channel.recv(CommunicationModel.ASYN))));
            case "inside" -> List.of(MpProcess.spawn(() -> {
                try {
                    ask();
                } catch (RuntimeException e) {
                    // caught, as above
                }
            }));
            default -> throw new IllegalArgumentException(name);
        };
        all.forEach(MpProcess.Handle::await);
    }

    /** Starts a plain thread that asks for the condition when its execution, the last one, is over. */
    private static void plain(String name) {
        long from = Generation.current();
        Thread t = new Thread(() -> {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (Generation.current() == from && System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            try {
                if (name.equals("plain-call")) {
                    ask();
                } else {
                    ASKED.incrementAndGet();
                    JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder()
                            .type(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT).taskId(1L)
                            .param("formula", SymInt.variable("x").lt(0)).build());
                    ANSWERED.incrementAndGet();
                }
            } catch (RuntimeException e) {
                // the refusal
            }
        }, "plain");
        t.setDaemon(true);
        t.start();
    }

    /** The program of a check with threads. */
    private static void threads(String name) {
        JmcReentrantLock a = new JmcReentrantLock();
        JmcReentrantLock b = new JmcReentrantLock();
        JmcAtomicInteger x = new JmcAtomicInteger(0);
        JmcThread t = new JmcThread(() -> asking(() -> {
            switch (name) {
                case "stopped" -> JmcAssume.assume(false);
                case "deadlock" -> both(b, a);
                default -> {
                    while (true) {
                        x.incrementAndGet();
                    }
                }
            }
        }));
        t.start();
        asking(() -> {
            if (name.equals("deadlock")) {
                both(a, b);
            }
            try {
                t.join1();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static void both(JmcReentrantLock first, JmcReentrantLock second) {
        first.lock();
        second.lock();
        second.unlock();
        first.unlock();
    }

    static final class Child {
        public static void main(String[] args) {
            String out;
            silent = args[1].endsWith("-silent");
            String name = silent ? args[1].substring(0, args[1].length() - "-silent".length()) : args[1];
            try {
                if (args[0].equals("cutoff")) {
                    CutoffRun.Options o = CutoffRun.Options.defaults().withReportPath(REPORT);
                    CutoffRun.Result r = CutoffRun.run(processes(args[1]),
                            args[1].equals("bound") ? o.withMaxEvents(3) : o);
                    Verdict v = r.verdict();
                    out = v.kind() + (v.kind() == Verdict.Kind.SAFE ? " complete " + r.complete() + ", blocked "
                            + r.blocked() + ", cut " + r.cut() : " " + v.reason());
                } else if (args[0].equals("declarations")) {
                    DeclarationCheck r = CutoffRun.checkDeclarations(processes(args[1]),
                            CutoffRun.Options.defaults().withReportPath(REPORT), 3);
                    out = r.outcome() + (r.stop() == null ? "" : " " + r.stop().reason());
                } else {
                    new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                            .strategyType("random").strategyConstructor(c -> {
                                try {
                                    return SchedulingStrategyFactory.createSchedulingStrategy(args[0], c);
                                } catch (Exception e) {
                                    throw new IllegalStateException(e);
                                }
                            }).numIterations(30).budget(3).seed(5L).maxEvents(args[1].equals("bound") ? 40 : 0)
                            .reportPath(REPORT).build())
                            .check(new JmcFunctionalTestTarget("program", () -> {
                                if (List.of("must", "mp-random", "mp-state").contains(args[0])) {
                                    awaited(name);
                                } else {
                                    threads(name);
                                }
                            }));
                    out = "OK";
                }
            } catch (Throwable t) {
                String chain = S1RefusalTest.chain(t);
                out = "FAILED, names the condition " + chain.contains(S1CaughtRefusalTest.REFUSED) + ": " + chain;
            }
            // in a cutoff run the clean-up code has ended; elsewhere the check waits for the threads it released
            System.out.println("\n" + RESULT + out + "; asked " + (ASKED.get() > 0) + ", answered " + ANSWERED);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    private static String run(String strategy, String name) throws Exception {
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), strategy, name)
                .redirectErrorStream(true).start();
        try {
            p.getOutputStream().close();
            CompletableFuture<byte[]> read = new CompletableFuture<>();
            Thread reader = new Thread(() -> {
                try {
                    read.complete(p.getInputStream().readAllBytes());
                } catch (IOException e) {
                    read.completeExceptionally(e);
                }
            }, "child-output");
            reader.setDaemon(true);
            reader.start();
            assertTrue(p.waitFor(60, TimeUnit.SECONDS), "the child does not end: " + strategy + " " + name);
            String out = new String(read.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            String line = out.lines().filter(l -> l.startsWith(RESULT)).findFirst().orElse("no result\n" + out);
            System.out.println("S1 stopped: " + strategy + " " + name + ": " + line);
            return line;
        } finally {
            p.destroyForcibly();
        }
    }

    private static void cutoff(String name, String result) throws Exception {
        assertEquals(RESULT + result + "; asked true, answered 0", run("cutoff", name), name);
    }

    // Premise (Clean-up): clean-up code of a stopped process is no part of an execution. So the next four are SAFE.

    /** (Clean-up): the process is stopped by a failed assume. */
    @Test
    void cutoff_afterAFailedAssume_isSafe() throws Exception {
        cutoff("stopped", "SAFE complete 1, blocked 1, cut 0");
    }

    /** (Clean-up): the processes are stopped after a deadlock. */
    @Test
    void cutoff_afterADeadlock_isSafe() throws Exception {
        cutoff("deadlock", "SAFE complete 0, blocked 1, cut 0");
    }

    /** (Clean-up): the process is stopped after its cut. */
    @Test
    void cutoff_afterTheCut_isSafe() throws Exception {
        cutoff("cut", "SAFE complete 0, blocked 0, cut 2");
    }

    /**
     * (Clean-up): one process is stopped after its cut, and another one because it still waits at a receive when the
     * execution ends. Only the second one asks; the control asks before it waits, that is, inside the execution.
     */
    @Test
    void cutoff_ofAProcessThatWaitsBesideACut_isSafe() throws Exception {
        cutoff("waiting", "SAFE complete 0, blocked 0, cut 2");
        cutoff("waiting-inside", "UNKNOWN FOREIGN_EVENT");
    }

    /** (Clean-up) in the check of the declarations, where a process is stopped at the bound B instead of a cut. */
    @Test
    void declarationCheck_ignoresTheConditionOfAStoppedProcess() throws Exception {
        for (String name : List.of("stopped", "deadlock", "cut", "waiting")) {
            assertEquals(RESULT + "NONE_FOUND; asked true, answered 0", run("declarations", name), name);
        }
        assertEquals(RESULT + "INCOMPLETE FOREIGN_EVENT; asked true, answered 0",
                run("declarations", "waiting-inside"));
    }

    /** The bound of the events ends the run without a verdict, whatever the clean-up code does. */
    @Test
    void cutoff_afterTheEventBound_isUnknown() throws Exception {
        cutoff("bound", "UNKNOWN BUDGET");
    }

    /** The control: a condition inside an execution is refused, also if the process catches the refusal. */
    @Test
    void cutoff_insideAnExecution_isUnknown() throws Exception {
        cutoff("inside", "UNKNOWN FOREIGN_EVENT");
    }

    /** A plain thread is no process, so the premise does not hold for it: the run is refused, whatever the schedule. */
    @Test
    void cutoff_plainThreadAfterTheLastExecution_isUnknown() throws Exception {
        for (String name : List.of("plain-call", "plain-event")) {
            String line = run("cutoff", name);
            assertTrue(line.matches(RESULT + "UNKNOWN (CALLER|REFUSED|LATE_CALLBACK);.*"), line);
        }
    }

    /** The premise in the modes in which the record of the checker ignores a task that JMC has stopped. */
    @Test
    void checks_afterADeadlock_succeed() throws Exception {
        for (String strategy : List.of("random", "pct", "trust")) {
            assertEquals(RESULT + "OK; asked true, answered 0", run(strategy, "deadlock"), strategy);
        }
    }

    /**
     * JMC's rule: after a failed {@code JmcAssume} of its own the clean-up of a task belongs to the execution, since
     * the other tasks go on and can see what it does. So the condition is refused there.
     */
    @Test
    void checks_afterAnAssume_refuseTheCondition() throws Exception {
        for (String strategy : List.of("random", "pct", "trust")) {
            String line = run(strategy, "stopped");
            assertTrue(line.startsWith(RESULT + "FAILED, names the condition true: ")
                    && line.endsWith("; asked true, answered 0"), line);
            assertEquals(RESULT + "OK; asked false, answered 0", run(strategy, "stopped-silent"));
        }
    }

    /**
     * The premise does not hold for {@code must} without cutoffs and for {@code mp-random}: they unwind a blocked
     * process inside the iteration and keep a refusal themselves, so the check fails. This is a false error, never a
     * false success.
     */
    @Test
    void knownLimit_mustAndMpRandom_reportTheConditionOfAStoppedProcess() throws Exception {
        for (String strategy : List.of("must", "mp-random")) {
            for (String name : List.of("stopped", "deadlock")) {
                String line = run(strategy, name);
                assertTrue(line.startsWith(RESULT + "FAILED, names the condition true: ")
                        && line.endsWith("; asked true, answered 0"), line);
                // the control: without the condition the check succeeds
                assertEquals(RESULT + "OK; asked false, answered 0", run(strategy, name + "-silent"));
            }
        }
    }

    /** The premise holds for {@code mp-state}: it ignores the events of a process that it has stopped. */
    @Test
    void mpState_ignoresTheConditionOfAStoppedProcess() throws Exception {
        for (String name : List.of("stopped", "deadlock")) {
            assertEquals(RESULT + "OK; asked true, answered 0", run("mp-state", name), name);
        }
        String line = run("mp-state", "inside");
        assertTrue(line.startsWith(RESULT + "FAILED, names the condition ") && line.contains("MP_CONSTRAINT_EVENT")
                && line.endsWith("; asked true, answered 0"), line);
    }

    /** The bound fails the check by itself; the refusal of the clean-up code is not what is reported. */
    @Test
    void checks_afterTheEventBound_reportTheBound() throws Exception {
        for (String strategy : List.of("random", "pct", "trust")) {
            String line = run(strategy, "bound");
            assertTrue(line.startsWith(RESULT + "FAILED, names the condition false: "), line);
        }
    }
}
