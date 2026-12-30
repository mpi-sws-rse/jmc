package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A request for a random number and the assertion of a formula, which {@code must} cannot answer: in a check, and in a
 * cutoff run. S5-TESTS.md 26. Never a success, whoever asks and whatever the program does with the exception.
 */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S5RefusedEventTest {

    private static final String REPORT = "build/test-results/s5-refused-event";
    private static final List<String> EVENTS = List.of("random", "formula", "formula-text");
    private static final List<String> IN_A_GUARD = List.of("random", "lock", "formula", "choose", "send");
    private static final List<String> ENDS = List.of("alone", "return", "ok", "timeout");

    @TempDir
    Path dir;

    /** A message. */
    record Num(int n) implements MpMessage {}

    private static void event(String event) {
        switch (event) {
            case "random" -> new JmcRandom().nextInt(2);
            case "lock" -> new JmcReentrantLock().lock();
            case "choose" -> Nondet.chooseIndex(2);
            case "send" -> Channel.send(CommunicationModel.P2P, MpProcess.self(), new Num(2));
            case "formula" -> JmcAssert.check(new JmcBooleanFormula());
            case "formula-text" -> JmcAssert.check(new JmcBooleanFormula(), "s5");
            default -> { }
        }
    }

    private static void act(String event, String end) {
        try {
            event(event);
        } catch (RuntimeException | Error e) {
            switch (end) {
                case "alone" -> throw e;
                case "ok" -> throw HaltCheckerException.ok();
                case "timeout" -> throw HaltCheckerException.timeout();
                default -> { }
            }
        }
    }

    private static void inAGuard(String event, String end) {
        Channel.recv(CommunicationModel.P2P, m -> {
            act(event, end);
            return true;
        });
    }

    /** Main of the check: a sender, and a process that asks, in its body or in a guard; or main asks. */
    private static void program(String who, String event, String end) {
        if (who.equals("main")) {
            act(event, end);
            return;
        }
        MpProcess.Handle p = MpProcess.spawn("asks", () -> body(who, event, end));
        MpProcess.spawn("sends", () -> Channel.send(CommunicationModel.P2P, p.tid(), new Num(1))).await();
        p.await();
    }

    private static void body(String who, String event, String end) {
        if (who.equals("guard")) {
            inAGuard(event, end);
        } else if (who.startsWith("variant")) {
            variant(who, event);
        } else if (who.equals("guard-then-check")) {
            boolean[] failed = new boolean[1];
            Channel.recv(CommunicationModel.P2P, m -> {
                try {
                    event(event);
                } catch (RuntimeException e) {
                    failed[0] = true;
                }
                return true;
            });
            JmcAssert.check(!failed[0], "only because JMC refused the call");
        } else if (who.equals("stopped")) {
            try {
                MpProcess.assume(false);
            } finally {
                event(event);
            }
        } else {
            act(event, end);
        }
    }

    /**
     * Of a guard that catches the exception; with "check" the process fails because of it, which in Java it does not.
     */
    private static void variant(String who, String event) {
        // In the first iteration the choice is 0, so the call is in a later one.
        boolean calls = !who.contains("later") || Nondet.chooseIndex(2) == 1;
        boolean[] failed = new boolean[1];
        Channel.recv(CommunicationModel.P2P, m -> {
            if (!calls) {
                return true;
            }
            if (who.contains("method")) {
                failed[0] = caughtInAMethod(event);
                return true;
            }
            try {
                event(event);
            } catch (Throwable e) {
                failed[0] = true;
            }
            return true;
        });
        JmcAssert.check(!who.contains("check") || !failed[0], "only because JMC refused the call");
    }

    private static boolean caughtInAMethod(String event) {
        try {
            event(event);
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static String check(String solver, String who, String event, String end) {
        MustStrategy s;
        if (solver.equals("memory")) {
            String old = System.setProperty("jmc.must.memory", "true");
            try {
                s = MustStrategy.create(1L, REPORT);
            } finally {
                if (old == null) {
                    System.clearProperty("jmc.must.memory");
                } else {
                    System.setProperty("jmc.must.memory", old);
                }
            }
        } else {
            s = new MustStrategy(1L, REPORT);
            s.setSolver(solver);
        }
        String result = "no error";
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                    .numIterations(50).seed(1L).reportPath(REPORT).build()).check(new JmcFunctionalTestTarget("asks",
                            () -> MpProcess.runMain(() -> program(who, event, end))));
        } catch (Throwable t) {
            result = S1RefusalTest.chain(t);
        }
        return result + " complete=" + s.distinctCompleteGraphs() + " exhausted=" + s.exhausted();
    }

    @Test
    void re1_check() {
        List<String> wrong = new ArrayList<>();
        for (String solver : List.of("off", "z3", "memory")) {
            for (String who : List.of("process", "main", "guard")) {
                assertEquals("no error complete=1 exhausted=true", check(solver, who, "none", "return"), who);
                for (String event : EVENTS) {
                    for (String end : ENDS) {
                        String r = check(solver, who, event, end);
                        String what = solver + " " + who + " " + event + " " + end + ": ";
                        System.out.println("S5 EVENT " + what + r);
                        if (who.equals("guard") && end.equals("return")) {
                            continue;
                        }
                        if (r.startsWith("no error") || !who.equals("guard") && !(event.equals("random")
                                ? r.contains("RANDOM_VALUE") : r.contains("not supported"))) {
                            wrong.add(what + r);
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * A guard must not call JMC. If it does and catches the exception, that is still to be reported. A scheduling
     * step evaluates the guard; no task is current then, so each of the five calls throws "No current task" before it
     * gives an event, and JMC records that as a failure of the check.
     */
    @Test
    void re5_caughtInAGuard_check() {
        List<String> wrong = new ArrayList<>();
        for (String event : IN_A_GUARD) {
            for (String solver : List.of("off", "z3", "memory")) {
                String r = check(solver, "guard", event, "return");
                System.out.println("S5 EVENT " + solver + " guard " + event + " return: " + r);
                if (r.startsWith("no error")) {
                    wrong.add(solver + " " + event + ": " + r);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * RED ON PURPOSE until JMC records a call that is made without a current task as a failure of the check, or {@code
     * JmcRuntime.currentTask()} calls {@code ApiCallers.noteEvaluation()}; either is enough.
     *
     * <p>The same in a cutoff run: never SAFE. Only the random number and the lock fail; the API itself reports the
     * other calls to the run.
     */
    @Test
    void re5_caughtInAGuard_cutoffRun() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String event : IN_A_GUARD) {
            String r = cutoff("guard", event, "return");
            if (!r.contains("verdict=UNKNOWN ")) {
                wrong.add(event + ": " + r);
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * RED ON PURPOSE until {@code JmcRuntime.currentTask()} calls {@code ApiCallers.noteEvaluation()}, which tells the
     * run of the call. A record of the call as a failure of the check is not enough here.
     *
     * <p>The same, and the process then fails because the call of the guard has failed, which in Java it does not.
     * Without that line the random number and the lock give UNSAFE.
     */
    @Test
    void re6_failureAfterACaughtCall_cutoffRun() throws Exception {
        assertTrue(cutoff("guard-then-check", "none", "return").contains("verdict=SAFE "));
        List<String> wrong = new ArrayList<>();
        for (String event : IN_A_GUARD) {
            String r = cutoff("guard-then-check", event, "return");
            if (!r.contains("verdict=UNKNOWN ")) {
                wrong.add(event + ": " + r);
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * RED ON PURPOSE until {@code JmcRuntime.currentTask()} calls {@code ApiCallers.noteEvaluation()}, which tells the
     * run of the call. Only the random number and the lock fail; the API itself reports the other calls to the run.
     *
     * <p>The guard catches {@code Throwable}, a method that it calls catches, or the call is in a later iteration; each
     * also with the failure of the process.
     */
    @Test
    void re7_otherWaysToCatch_cutoffRun() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String how : List.of("throwable", "method", "later")) {
            for (String then : List.of("", "-check")) {
                String who = "variant-" + how + then;
                String control = cutoff(who, "none", "return");
                if (!control.contains("verdict=SAFE ")) {
                    wrong.add("control " + who + ": " + control);
                }
                for (String event : IN_A_GUARD) {
                    String r = cutoff(who, event, "return");
                    if (!r.contains("verdict=UNKNOWN ")) {
                        wrong.add(who + " " + event + ": " + r);
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * JMC's rule: {@code MpProcess.assume(false)} stops the process for ever, and what it asks for in its clean-up
     * is no part of an execution. {@code JmcAssume} differs.
     */
    @Test
    void re3_stoppedProcess_check() {
        for (String solver : List.of("off", "z3")) {
            String none = check(solver, "stopped", "none", "return");
            String random = check(solver, "stopped", "random", "return");
            System.out.println("S5 EVENT stopped " + solver + ": " + none + " | " + random);
            assertEquals(none, random);
        }
    }

    /** Runs a check in which a clean-up sets the flag, for re8 and re9. */
    private static String cleanUp(boolean[] ran, int maxEvents, Runnable main) {
        MustStrategy s = new MustStrategy(1L, REPORT);
        String result = "no error";
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                    .numIterations(50).maxEvents(maxEvents).seed(1L).reportPath(REPORT).build())
                    .check(new JmcFunctionalTestTarget("cleans", () -> MpProcess.runMain(main)));
        } catch (Throwable t) {
            result = S1RefusalTest.chain(t);
        }
        assertTrue(ran[0], "the clean-up was not run");
        return result + " complete=" + s.distinctCompleteGraphs() + " blocked=" + s.distinctBlockedGraphs()
                + " exhausted=" + s.exhausted();
    }

    private static Runnable cleaning(boolean[] ran, boolean asks, Runnable body) {
        return () -> {
            try {
                body.run();
            } finally {
                ran[0] = true;
                if (asks) {
                    event("random");
                }
            }
        };
    }

    private static void waits() {
        Channel.recv(CommunicationModel.P2P);
    }

    /**
     * JMC's rule: a process that JMC itself has stopped, here at a receive for which nobody sends, may ask for a
     * random number in its clean-up.
     */
    @Test
    void re8_stoppedByJmc_check() {
        List<String> wrong = new ArrayList<>();
        for (boolean daemon : new boolean[] {true, false}) {
            String[] results = new String[2];
            for (int asks = 0; asks <= 1; asks++) {
                boolean[] ran = new boolean[1];
                Runnable p = cleaning(ran, asks == 1, S5RefusedEventTest::waits);
                results[asks] = cleanUp(ran, 10_000, () -> {
                    if (daemon) {
                        MpProcess.spawnDaemon(p);
                    } else {
                        MpProcess.spawn("p", p).await();
                    }
                });
            }
            System.out.println("S5 EVENT stopped by JMC, daemon " + daemon + ": " + String.join(" | ", results));
            assertTrue(results[0].startsWith("no error"), results[0]);
            if (!results[0].equals(results[1])) {
                wrong.add("daemon " + daemon + ": " + results[1] + " instead of " + results[0]);
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** JMC's rule: once the execution has ended, no request of a clean-up is refused or replaces the reason. */
    @Test
    void re9_afterTheExecution_check() {
        for (boolean asks : new boolean[] {false, true}) {
            boolean[] ran = new boolean[1];
            String failed = cleanUp(ran, 10_000, () -> {
                MpProcess.Handle p = MpProcess.spawn("waits", cleaning(ran, asks, S5RefusedEventTest::waits));
                MpProcess.spawn("fails", () -> JmcAssert.check(false, "s5 assertion")).await();
                p.await();
            });
            System.out.println("S5 EVENT after a failure, asks " + asks + ": " + failed);
            assertTrue(failed.contains("s5 assertion") && !failed.contains("RANDOM_VALUE"), failed);
            boolean[] ranToo = new boolean[1];
            String bound = cleanUp(ranToo, 60, () -> MpProcess.spawn("runs", cleaning(ranToo, asks, () -> {
                while (true) {
                    Channel.tryRecv(CommunicationModel.P2P);
                }
            })).await());
            System.out.println("S5 EVENT after the bound, asks " + asks + ": " + bound);
            assertTrue(bound.contains("more than 60 events") && !bound.contains("RANDOM_VALUE"), bound);
        }
    }

    /** A strategy that gives no answer to a symbolic condition. JMC has none; a user can write one. */
    private static final class NoAnswer extends RandomSchedulingStrategy {
        NoAnswer() {
            super(1L, REPORT);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            if (event.getType() != JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT) {
                super.updateEvent(event);
            }
        }
    }

    /**
     * KNOWN LIMIT, not a wanted result: if the strategy gives no answer to a symbolic condition, the exception fails
     * the check, but a program that catches it passes. For the other calls JMC records it. If this test fails because
     * the check fails, the limit is gone.
     */
    @Test
    void re4_noAnswerToACondition() {
        for (boolean caught : new boolean[] {false, true}) {
            String result = "no error";
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random")
                        .strategyConstructor(c -> new NoAnswer()).numIterations(3).seed(1L).reportPath(REPORT).build())
                        .check(new JmcFunctionalTestTarget("no-answer", () -> MpProcess.runMain(() -> {
                            try {
                                Symbolic.eval(SymInt.variable("x").gt(0));
                            } catch (RuntimeException e) {
                                if (!caught) {
                                    throw e;
                                }
                            }
                        })));
            } catch (Throwable t) {
                result = S1RefusalTest.chain(t);
            }
            System.out.println("S5 EVENT no answer, caught " + caught + ": " + result);
            assertEquals(caught, result.equals("no error"), result);
        }
    }

    /** A cutoff run needs a JVM of its own. */
    static final class CutoffChild {
        private CutoffChild() {}

        /**
         * Runs it and prints the verdict.
         *
         * @param args who asks, for what, and what it does then
         */
        public static void main(String[] args) {
            CutoffRun.reportAndHalt(CutoffRun.run(() -> {
                MpProcess.Pending p = MpProcess.create("asks");
                MpProcess.Pending q = MpProcess.create("sends");
                p.start(() -> {
                    body(args[0], args[1], args[2]);
                    if (args[0].equals("process")) {
                        Channel.recv(CommunicationModel.P2P);
                    }
                });
                q.start(() -> Channel.send(CommunicationModel.P2P, p.tid(), new Num(1)));
            }, CutoffRun.Options.defaults().withReportPath(REPORT)));
        }
    }

    private String cutoff(String who, String event, String end) throws Exception {
        Path out = Files.createTempFile(dir, "out", ".txt");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-Djmc.must.checkCutoff=true", "-cp", System.getProperty("java.class.path"),
                CutoffChild.class.getName(), who, event, end).redirectErrorStream(true).redirectOutput(out.toFile())
                .start();
        try {
            assertTrue(p.waitFor(100, TimeUnit.SECONDS), "the child does not end");
        } finally {
            p.destroyForcibly().waitFor();
        }
        String text = Files.readString(out);
        String line = text.lines().filter(l -> l.startsWith("CUTOFF-RESULT")).findFirst().orElse("no result " + text);
        System.out.println("S5 EVENT cutoff " + who + " " + event + " " + end + ": " + line);
        return line;
    }

    @Test
    void re2_cutoffRun() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String who : List.of("process", "guard")) {
            String control = cutoff(who, "none", "return");
            if (!control.contains("verdict=SAFE ")) {
                wrong.add("control " + who + ": " + control);
            }
            for (String event : EVENTS) {
                for (String end : ENDS) {
                    if (who.equals("guard") && end.equals("return") && event.equals("random")) {
                        continue;
                    }
                    String r = cutoff(who, event, end);
                    if (!r.contains("verdict=UNKNOWN ")) {
                        wrong.add(who + " " + event + " " + end + ": " + r);
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * SAFE, as without the request. The process stays at its failed assumption until the execution has ended. Only then
     * JMC stops it and its {@code finally} runs; a stopped task gets its random number without an event, so the run
     * never sees a request.
     */
    @Test
    void re3_stoppedProcess_cutoffRun() throws Exception {
        String none = cutoff("stopped", "none", "return");
        assertTrue(none.contains("verdict=SAFE ") && none.contains(" assumeOnly=1 "), none);
        assertEquals(none, cutoff("stopped", "random", "return"));
    }
}
