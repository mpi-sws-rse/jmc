package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.OneCheck;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.CheckAssumptions;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * An obligation in a JVM of its own without a test engine, whose threads JMC would leave out. The thread of the path
 * solver lives when JMC looks for threads that it does not control.
 */
class C6LastLookTest {

    private static final String RESULT = "OBLIGATION ";

    @TempDir
    Path directory;

    private String run(String name) throws Exception {
        Path out = directory.resolve(name.replace('/', '-'));
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), name)
                .redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(120, TimeUnit.SECONDS), name + ": the child does not end");
        } finally {
            p.destroyForcibly();
        }
        String all = Files.readString(out);
        String line = all.lines().filter(l -> l.startsWith(RESULT)).findFirst().orElse("no result\n" + all);
        System.out.println(name + ": " + line);
        return line;
    }

    @Test
    void threadOfTheSolver_isLeftOut() throws Exception {
        assertEquals(RESULT + "PROVED_UNDER_THE_ASSUMPTIONS solver alive true", run("ordinary"));
    }

    /** The control: a thread of the user is not left out, and nothing is proved. */
    @Test
    void timerOfTheUser_isUnsupported() throws Exception {
        String line = run("timer");
        assertTrue(line.startsWith(RESULT + "UNSUPPORTED solver alive true"), line);
        assertTrue(line.contains("java.util.TimerThread \"left timer\""), line);
    }

    /** A thread for which the user vouches is a limit of the result, and nothing is proved. */
    @Test
    void limitThatIsNoted_isUnsupported() throws Exception {
        String line = run("vouched");
        assertTrue(line.startsWith(RESULT + "UNSUPPORTED solver alive true"), line);
        assertTrue(line.contains("a proof would hold only under a limit: a thread that JMC does not control could still"
                + " run at the end of the check (java.util.TimerThread \"left timer\""), line);
    }

    /** A check that JMC notes as incomplete, without a limit: nothing is proved. A failure stays one. */
    @Test
    void incompleteThatIsNoted_isUnsupported() throws Exception {
        unsupported("notes/incomplete", "a proof would hold only for an incomplete check: something not seen");
        assertEquals(RESULT + "FAILED solver alive true", run("notes/incomplete/fails"));
    }

    /** An assumption that JMC notes, without a limit: nothing is proved. A failure stays one. */
    @Test
    void assumptionThatIsNoted_isUnsupported() throws Exception {
        unsupported("notes/assumption", "a proof would hold only under an assumption: something holds");
        assertEquals(RESULT + "FAILED solver alive true", run("notes/assumption/fails"));
    }

    @Test
    void limit_isNamedFirst() throws Exception {
        unsupported("notes/assumption+incomplete+limit",
                "a proof would hold only under a limit: something not covered");
        unsupported("notes/assumption+incomplete",
                "a proof would hold only for an incomplete check: something not seen");
    }

    /** JMC refuses the check, not a call of the program: this thread holds a lock of JMC from before. */
    @Test
    void checkThatIsRefused_isNoCallOfTheProgram() throws Exception {
        unsupported("lock", "JMC refused the check before the program began: not supported: a check that starts"
                + " while a thread holds a lock");
    }

    private static final String ANOTHER = "not supported: a check while another one runs in this JVM";
    private static final String INSIDE = "not supported: a check inside the program of another check";

    /** The user starts a check on another thread before each check of the runner: it is refused, the answer stays. */
    @Test
    void checkBetweenTwoOfTheRunner_isRefused() throws Exception {
        assertEquals(RESULT + "PROVED_UNDER_THE_ASSUMPTIONS, other checks: [" + ANOTHER + "]", run("between"));
    }

    /** The code of a process starts a check, or a runner, and catches what it throws. */
    @Test
    void checkInTheProgram_isUnsupported() throws Exception {
        unsupported("inside/check", INSIDE);
        unsupported("inside/runner", INSIDE);
    }

    /** The same on a thread that is no process. The scan finds the code, and nothing runs. */
    @Test
    void checkOnAPlainThreadOfTheProgram_isUnsupported() throws Exception {
        Report r = S5ScanTest.run(new StartsACheck(), 3);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertTrue(r.results().get(0).reason().contains("java.lang.Thread"), r.toString());
    }

    private static final class StartsACheck extends S5Loop {
        @Override
        protected int number() {
            new Thread(Child::anotherCheck, "other-check").start();
            return 0;
        }
    }

    /** What the scan does not see is a limit of the check that runs: a check and a runner that the thread starts. */
    @Test
    void attemptOnAPlainThread_isUnsupported() throws Exception {
        unsupported("inside/thread", "executions by length {1=2}: a proof would hold only under a limit: the"
                + " thread \"other-check\" tried to begin another check during this one");
        unsupported("inside/runner-thread", "executions by length {1=2}: a proof would hold only under a limit: the"
                + " thread \"other-check\" tried to run obligations during this check");
    }

    /** A thread wants to begin a check when the report is made already; the look comes after it. */
    @Test
    void attemptDuringTheLook_isUnsupported() throws Exception {
        unsupported("late", "executions by length {1=2}: a proof would hold only under a limit: the thread"
                + " \"other-check\" tried to begin another check during this one");
    }

    /** The same with the first cutoff run of the JVM: it finds that a check has run, and none that runs. */
    @Test
    void cutoffRunDuringTheLook_isUnsupported() throws Exception {
        unsupported("late/cutoff", "executions by length {1=2}: a proof would hold only under a limit: the thread"
                + " \"other-check\" tried to begin a cutoff run during this check");
    }

    /** Each check deletes the notes of the one before, so they have to be read after each. */
    @Test
    void attemptDuringTheFirstOfTwoChecks_isUnsupported() throws Exception {
        String line = run("first");
        assertTrue(line.startsWith(RESULT + "UNSUPPORTED, [UNSUPPORTED a proof would hold only under a limit: the"
                + " thread \"other-check\" tried to begin another check during this one"), line);
        assertTrue(line.endsWith(", PROVED_UNDER_THE_ASSUMPTIONS null]"), line);
        // A thread that waits for its turn during both: the first has seen it begin, the second has the limit.
        String waits = run("first-waits");
        assertTrue(waits.startsWith(RESULT + "UNSUPPORTED, [UNSUPPORTED the thread \"other-check\" began during the run"
                + " and is no process; the code of a process may start no thread, UNSUPPORTED a proof would hold only"
                + " under a limit: the thread \"other-check\" tried to begin another check"), waits);
    }

    @Test
    void runnerWhileAnotherHasTheHold_isRefused() throws Exception {
        String line = run("held");
        assertTrue(line.startsWith(RESULT + "threw java.lang.IllegalStateException: this JVM already runs a check, and"
                + " JMC runs one at a time: " + ANOTHER + ", on the thread \"main\""), line);
    }

    private void unsupported(String name, String why) throws Exception {
        String line = run(name);
        assertTrue(line.startsWith(RESULT + "UNSUPPORTED solver alive true"), line);
        assertTrue(line.contains(why), line);
    }

    static final class Child {

        public static void main(String[] args) {
            String out;
            try {
                if (args[0].equals("vouched")) {
                    System.setProperty("jmc.threads.vouched", "left timer");
                }
                String[] c = args[0].split("/");
                if (c[0].equals("between") || c[0].equals("inside") || c[0].equals("held")
                        || c[0].equals("first") || c[0].equals("late")) {
                    // How long a check waits for the end of another one.
                    System.setProperty("jmc.reset.threadWaitMillis", "1000");
                }
                if (c[0].equals("first-waits")) {
                    // The other check must still wait when the second one begins.
                    System.setProperty("jmc.reset.threadWaitMillis", "60000");
                }
                if (c[0].equals("held")) {
                    OneCheck.hold();
                }
                if (c[0].equals("timer") || c[0].equals("vouched")) {
                    new Timer("left timer", true).schedule(new TimerTask() {
                        @Override
                        public void run() { }
                    }, TimeUnit.HOURS.toMillis(1));
                }
                if (c[0].equals("lock")) {
                    new JmcReentrantLock().lock();
                }
                boolean[] alive = new boolean[1];
                ObligationRunner runner = c[0].equals("notes") ? noting(c[1], c.length > 2)
                        : c[0].equals("inside") ? startingAnother(c[1])
                        : c[0].startsWith("first") ? startingAnotherInTheFirst(c[0].endsWith("waits"))
                        : c[0].equals("late") ? startingAnother("none")
                        : C5SmokeTest.runner(TsExamples.requestReply(), 1, TsExamples.requestReplyTemplates());
                runner.onStrategy = s -> alive[0] |= Thread.getAllStackTraces().keySet().stream()
                        .anyMatch(t -> t.getName().equals("jmc-path-solver"));
                Set<String> others = new TreeSet<>();
                if (c[0].equals("late")) {
                    Exploration.beforeTheLook = () -> onAThread(c.length > 1 ? Child::cutoffRun : Child::anotherCheck);
                }
                if (c[0].equals("between")) {
                    runner.onStrategy = s -> others.add(onAThread(Child::anotherCheck));
                }
                Report r = runner.run();
                out = c[0].equals("between") ? r.answer().name() + ", other checks: " + others
                        : c[0].startsWith("first") ? r.answer().name() + ", " + r.results().stream()
                                .map(x -> x.answer().name() + " " + x.reason()).toList()
                        : r.answer().name() + " solver alive " + alive[0]
                        + (r.answer() == Answer.UNSUPPORTED ? " " + r.toString().replace('\n', ' ') : "");
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }

        /** The begin of what a check of the user says. */
        private static String anotherCheck() {
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random").numIterations(1)
                        .seed(1L).reportPath("build/test-results/c6-last-look-other").build())
                        .check(new JmcFunctionalTestTarget("other", () -> { }));
                return "it ran";
            } catch (JmcCheckerException e) {
                return e.getMessage().split(",")[0];
            }
        }

        private static String cutoffRun() {
            try {
                return LifecycleBridge.runCutoffEngine(() -> { }, new LifecycleBridge.Setting(60_000, 60_000, 1_000, 1,
                        List.of(AssertionError.class), null), 1).toString();
            } catch (IllegalStateException e) {
                return e.getMessage();
            }
        }

        private static String anotherRunner() {
            try {
                return noting("limit", false).run().toString();
            } catch (IllegalStateException e) {
                // A program can do this.
                return e.getMessage();
            }
        }

        /** Two templates of one obligation each; only the code of the first starts another check. */
        private static ObligationRunner startingAnotherInTheFirst(boolean waits) {
            State first = State.of("S");
            State second = State.of("S2");
            Operation choice = Operation.choose(Value.of("a"), Value.of("b"));
            return C5SmokeTest.unscanned(C5SmokeTest.one(first, s -> choice, (s, v) -> {
                if (s.equals(first) && waits) {
                    Thread t = new Thread(Child::anotherCheck, "other-check");
                    t.start();
                    while (t.getState() != Thread.State.TIMED_WAITING) {
                        Thread.onSpinWait();
                    }
                } else if (s.equals(first)) {
                    onAThread(Child::anotherCheck);
                }
                return s;
            }), 1, C5SmokeTest.at("T", first), C5SmokeTest.at("T2", second));
        }

        /**
         * Returns when the thread has ended. The result is there a little earlier, and JMC names a thread that still
         * lives then as one of the program, in place of the limit that these tests ask for.
         */
        private static String onAThread(Callable<String> what) {
            FutureTask<String> check = new FutureTask<>(what);
            Thread t = new Thread(check, "other-check");
            t.start();
            try {
                String said = check.get();
                t.join();
                return said;
            } catch (InterruptedException | ExecutionException e) {
                throw new IllegalStateException(e);
            }
        }

        /** One process that chooses. Its code starts another check, and goes on whatever that throws. */
        private static ObligationRunner startingAnother(String how) {
            State start = State.of("S");
            Operation choice = Operation.choose(Value.of("a"), Value.of("b"));
            ObligationRunner runner = C5SmokeTest.unscanned(C5SmokeTest.one(start, s -> choice, (s, v) -> {
                switch (how) {
                    case "check" -> anotherCheck();
                    case "thread" -> onAThread(Child::anotherCheck);
                    case "runner-thread" -> onAThread(Child::anotherRunner);
                    case "runner" -> anotherRunner();
                    default -> { }
                }
                return start;
            }), 1, C5SmokeTest.at("T", start));
            return runner;
        }

        /** One process that chooses. Its code has the notes made that {@code names} lists, while the check runs. */
        private static ObligationRunner noting(String names, boolean fails) {
            State start = State.of("S");
            Operation choice = Operation.choose(Value.of("a"), Value.of("b"));
            return C5SmokeTest.unscanned(C5SmokeTest.one(start, s -> choice, (s, v) -> {
                for (String name : names.split("\\+")) {
                    switch (name) {
                        case "limit" -> CheckLimits.note("something not covered");
                        case "incomplete" -> JmcRuntime.noteEndedByALimit("something not seen");
                        case "assumption" -> CheckAssumptions.note("something holds");
                        default -> throw new IllegalArgumentException(name);
                    }
                }
                return fails ? State.of("other") : start;
            }), 1, C5SmokeTest.at("T", start));
        }
    }
}
