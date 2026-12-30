package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.CheckAssumptions;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * The last look of a cutoff run for a thread that JMC does not control. Each case runs in a JVM of its own without a
 * test engine: JMC leaves out the threads of one.
 */
class LastLookTest {

    private static final String RESULT = "LAST-LOOK ";
    /** Set only in the JVM of {@link #checkLongerThanAPoll_inATest_isSafe}: which thread supervises the run. */
    private static final String IN_THE_ENGINE = "jmc.test.lastLookChild";
    private static final String CALLER = "UNKNOWN CALLER a call of JMC by a thread that is no process";

    private static String run(String name) throws Exception {
        String line = PlainThreadTest.run(Child.class, RESULT, name);
        assertTrue(line.startsWith(RESULT), line);
        return line.substring(RESULT.length());
    }

    /** The text of JMC names the thread and can add the code that it runs. */
    private static void refused(String name, String thread) throws Exception {
        leftAtTheEnd(name, run(name), thread);
    }

    private static void leftAtTheEnd(String name, String line, String thread) {
        String text = "UNKNOWN REFUSED not supported: a thread that JMC does not control still runs at the end of the"
                + " check (" + thread;
        assertTrue(line.startsWith(text), name + ": " + line);
        assertTrue(line.endsWith("); what it does later in the program is not seen"), name + ": " + line);
    }

    /** The thread that supervises the run waits with a time limit, several times here. It is not the program's. */
    @Test
    void checkLongerThanAPoll_isSafe() throws Exception {
        assertEquals("SAFE", run("long"));
        assertEquals("SAFE", run("short"));
    }

    /**
     * The same in a test of JUnit, in a JVM of its own, on two threads: one that JUnit has made, which JMC leaves out
     * by itself, and one that the test starts. This method is also the test that runs in that JVM.
     */
    @Test
    void checkLongerThanAPoll_inATest_isSafe() throws Exception {
        String thread = System.getProperty(IN_THE_ENGINE);
        if (thread == null) {
            assertEquals("SAFE", run("engine/its"));
            assertEquals("SAFE", run("engine/own"));
            return;
        }
        FutureTask<String> run = new FutureTask<>(() -> Child.verdict(new String[] {"long"}));
        if (thread.equals("its")) {
            run.run();
        } else {
            new Thread(run, "own").start();
        }
        Child.ofTheTest = run.get();
    }

    /** The same program with a timer that was made before the run, and whose task is not due. */
    @Test
    void timerThatIsLeft_isRefusedByName() throws Exception {
        refused("timer", "java.util.TimerThread \"left timer\"");
    }

    /**
     * The user waits for the run with a limit, on a thread of the program: that thread goes on by itself, so the run is
     * refused and names it. JMC's own thread that supervises the run waits so too, but is left out. Without a limit the
     * user's thread is at rest.
     */
    @Test
    void userThatWaitsWithALimit_isRefusedByName() throws Exception {
        refused("waits/limit", "java.lang.Thread \"main\" in " + Child.class.getName());
        assertEquals("SAFE", run("waits/for-ever"));
    }

    /** A thread that sleeps after the last execution, and then calls JMC: the checker waits for it. */
    @Test
    void callAfterASleep_isNeverSafe() throws Exception {
        for (int i = 0; i < 5; i++) {
            calledOrLeft("sleeps/50", "java.lang.Thread \"sleeps\"");
        }
        refused("sleeps/20000", "java.lang.Thread \"sleeps\"");
    }

    /**
     * The thread waits for the end of the check's own thread, without a time limit: for the checker it is at rest. It
     * goes on after the look of the checker, sleeps, and calls JMC. Only the look of the run itself sees it.
     */
    @Test
    void threadThatWaitsForTheCheck_isNeverSafe() throws Exception {
        for (int i = 0; i < 5; i++) {
            calledOrLeft("joins/50", "java.lang.Thread \"joins\"");
        }
        refused("joins/20000", "java.lang.Thread \"joins\"");
    }

    /**
     * The look waits for the thread for at most 1 s. On a machine that stops the JVM for so long the call comes too
     * late, and the thread is refused instead; both are right, and SAFE is not.
     */
    private static void calledOrLeft(String name, String thread) throws Exception {
        String line = run(name);
        if (!line.equals(CALLER)) {
            leftAtTheEnd(name, line, thread);
        }
    }

    /**
     * A limit that JMC notes for the check, here for a thread for which the user vouches: the run is not SAFE. A
     * failure stays one.
     */
    @Test
    void limitThatIsNoted_isNeverSafe() throws Exception {
        String line = run("vouched");
        assertTrue(line.startsWith("UNKNOWN REFUSED SAFE would hold only under a limit: a thread that JMC does not"
                + " control could still run at the end of the check (java.util.TimerThread \"left timer\""), line);
        assertTrue(line.endsWith("); the system property jmc.threads.vouched says that this does not matter"), line);
        assertEquals("UNSAFE", run("failsWithVouched"));
    }

    /** The look itself notes the limit, for a thread that begins after the check: the report cannot have it. */
    @Test
    void limitThatTheLookNotes_isNeverSafe() throws Exception {
        String line = run("laterVouched");
        assertTrue(line.startsWith("UNKNOWN REFUSED SAFE would hold only under a limit: a thread that JMC does not"
                + " control could still run at the end of the check (java.util.TimerThread \"left timer\""), line);
    }

    private static final String INCOMPLETE = "REFUSED SAFE would hold only for an incomplete check: something not seen";
    private static final String ASSUMPTION = "REFUSED SAFE would hold only under an assumption: something holds";
    private static final String LIMIT = "REFUSED SAFE would hold only under a limit: something not covered";

    /** A check that JMC notes as incomplete, without a limit: the run is not SAFE. A failure stays one. */
    @Test
    void incompleteThatIsNoted_isNeverSafe() throws Exception {
        assertEquals("UNKNOWN " + INCOMPLETE, run("notes/incomplete"));
        assertEquals("UNSAFE", run("failsWithNotes/incomplete"));
    }

    /** An assumption that JMC notes, without a limit: the run is not SAFE. A failure stays one. */
    @Test
    void assumptionThatIsNoted_isNeverSafe() throws Exception {
        assertEquals("UNKNOWN " + ASSUMPTION, run("notes/assumption"));
        assertEquals("UNSAFE", run("failsWithNotes/assumption"));
    }

    /** The check of the declarations: with a note the outcome is not NONE_FOUND. An inconsistency stays one. */
    @Test
    void noteInADeclarationCheck_isNeverNoneFound() throws Exception {
        assertEquals("NONE_FOUND", run("declares/none/same"));
        assertEquals("INCOMPLETE " + LIMIT, run("declares/limit/same"));
        assertEquals("INCOMPLETE " + INCOMPLETE, run("declares/incomplete/same"));
        assertEquals("INCOMPLETE " + ASSUMPTION, run("declares/assumption/same"));
        assertEquals("INCONSISTENT", run("declares/limit/differs"));
        assertEquals("INCONSISTENT", run("declares/incomplete/differs"));
        assertEquals("INCONSISTENT", run("declares/assumption/differs"));
    }

    @Test
    void limit_isNamedFirst() throws Exception {
        assertEquals("UNKNOWN " + LIMIT, run("notes/assumption+incomplete+limit"));
        assertEquals("UNKNOWN " + INCOMPLETE, run("notes/assumption+incomplete"));
    }

    /**
     * Another check runs between the end of the run's check and the look for plain threads. When it begins, JMC forgets
     * the notes of the run's check; its report still has them.
     */
    @Test
    void noteThatAnotherCheckDeletes_isNeverSafe() throws Exception {
        assertEquals("SAFE, notes after the other check: [] null null", run("otherCheck,notes/none"));
        assertEquals("UNKNOWN " + LIMIT + ", notes after the other check: [] null null", run("otherCheck,notes/limit"));
        assertEquals("UNKNOWN " + INCOMPLETE + ", notes after the other check: [] null null",
                run("otherCheck,notes/incomplete"));
        assertEquals("UNKNOWN " + ASSUMPTION + ", notes after the other check: [] null null",
                run("otherCheck,notes/assumption"));
    }

    /** Another check reaches the set-up after the run has asked for one, and before the set-up of the run. */
    @Test
    void checkWhileTheRunBegins_isRefused() throws Exception {
        assertEquals("UNKNOWN REFUSED not supported: a cutoff run after another JMC check in this JVM",
                run("checkBefore"));
    }

    /**
     * The engine of {@code must} does not ask for the accesses to array elements. The checker asks the {@link
     * RunControl} around it, which does not pass the question on. On the day that this is true for the engine, {@code
     * RunControl} must pass it on: else JMC makes no note of accesses that it has not seen, and a cutoff run could be
     * SAFE.
     */
    @Test
    void engine_needsNoArrayElements() throws Exception {
        assertEquals("SAFE, array elements needed: false", run("arrays"));
    }

    /** A verdict that was latched before stays. */
    @Test
    void failureBefore_staysUnsafe() throws Exception {
        assertEquals("UNSAFE", run("failsWithTimer"));
    }

    /** The user's code after the run is not of JMC: this thread is left out only during the run. */
    @Test
    void supervisingThread_isLeftOutOnlyInTheRun() throws Exception {
        String line = run("afterTheRun");
        assertTrue(line.startsWith("SAFE, then ") && line.contains("java.lang.Thread \"main\""), line);
    }

    static final class Child {

        private static volatile Thread checkThread;
        private static volatile String ofTheTest = "the test did not run";

        public static void main(String[] args) {
            String out;
            try {
                String[] c = args[0].split("/");
                if (c[0].equals("engine")) {
                    System.setProperty(IN_THE_ENGINE, c[1]);
                    // With this setting the test runs on a thread of JUnit's own pool.
                    LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                            .selectors(DiscoverySelectors.selectMethod(LastLookTest.class,
                                    "checkLongerThanAPoll_inATest_isSafe"))
                            .configurationParameter("junit.jupiter.execution.parallel.enabled", "true")
                            .configurationParameter("junit.jupiter.execution.parallel.mode.default", "concurrent")
                            .build());
                    out = ofTheTest;
                } else if (c[0].equals("waits")) {
                    FutureTask<String> run = new FutureTask<>(() -> verdict(new String[] {"long"}));
                    Thread t = new Thread(run, "runs the check");
                    t.setDaemon(true);
                    t.start();
                    out = c[1].equals("limit") ? run.get(60, TimeUnit.SECONDS) : run.get();
                } else {
                    out = verdict(c);
                }
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }

        private static String verdict(String[] c) throws Exception {
            CutoffRun.Options options =
                    CutoffRun.Options.defaults().withReportPath("build/test-results/cutoff-last-look");
            CountDownLatch over = new CountDownLatch(1);
            if (c[0].endsWith("ouched")) {
                System.setProperty("jmc.threads.vouched", "left timer");
            }
            switch (c[0]) {
                case "timer", "failsWithTimer", "vouched", "failsWithVouched" -> leaveATimer();
                case "laterVouched" -> CutoffRun.beforeTheLook = Child::leaveATimer;
                case "sleeps" -> plain("sleeps", () -> {
                    over.await();
                    return null;
                }, Long.parseLong(c[1]));
                case "joins" -> plain("joins", () -> {
                    while (checkThread == null) {
                        Thread.sleep(1);
                    }
                    checkThread.join();
                    return null;
                }, Long.parseLong(c[1]));
                default -> { }
            }
            if (c[0].equals("declares")) {
                DeclarationCheck d = CutoffRun.checkDeclarations(() -> {
                    note(c[1]);
                    MpProcess.create("p").start(() -> {
                        int answer = Nondet.chooseIndex(2);
                        MpProcess.checkpoint("the same state");
                        Nondet.chooseIndex(c[2].equals("same") ? 2 : 2 + answer);
                    });
                }, options, 4);
                return d.outcome() + (d.stop() == null ? "" : " " + d.stop().reason() + " " + d.stop().detail());
            }
            if (c[0].startsWith("otherCheck")) {
                CutoffRun.beforeTheLook = Child::anotherCheck;
            }
            MustStrategy[] engine = new MustStrategy[1];
            Verdict v = CutoffRun.run(() -> {
                checkThread = Thread.currentThread();
                if (c[0].endsWith("otes")) {
                    note(c[1]);
                }
                MpProcess.create("p").start(() -> {
                    Nondet.chooseIndex(2);
                    if (!c[0].equals("short")) {
                        sleep(200);
                    }
                    if (c[0].startsWith("failsWith")) {
                        throw new AssertionError();
                    }
                });
            }, options, control -> {
                if (c[0].equals("checkBefore")) {
                    setUpAnotherCheck();
                }
                MustStrategy must = new MustStrategy(control) {
                    @Override
                    public void teardown(JmcModelCheckerReport report) {
                        over.countDown();
                        super.teardown(report);
                    }
                };
                engine[0] = must;
                return must;
            }).verdict();
            return v.kind() + (v.reason() == null ? "" : " " + v.reason() + " " + v.detail())
                    + (c[0].equals("afterTheRun") ? ", then " + lookFromAnotherThread() : "")
                    + (c[0].startsWith("otherCheck") ? ", notes after the other check: " + notes : "")
                    + (c[0].equals("arrays") ? ", array elements needed: " + engine[0].needsArrayElements() : "");
        }

        private static void leaveATimer() {
            TimerTask nothing = new TimerTask() {
                @Override
                public void run() { }
            };
            new Timer("left timer", true).schedule(nothing, TimeUnit.HOURS.toMillis(1));
        }

        private static volatile String notes;

        /** A whole check that uses nothing of {@code api.mp}, on a thread that ends before the look. */
        private static void anotherCheck() {
            FutureTask<Integer> check = new FutureTask<>(() -> new JmcModelChecker(other())
                    .check(new JmcFunctionalTestTarget("other", () -> { })).getTotalIterations());
            Thread t = new Thread(check, "other-check");
            t.start();
            try {
                t.join();
                assertEquals(1, check.get());
            } catch (InterruptedException | ExecutionException e) {
                throw new IllegalStateException(e);
            }
            notes = CheckLimits.noted() + " " + JmcRuntime.incomplete() + " " + CheckAssumptions.noted();
        }

        /** The begin and the end of a check without an execution; not by the checker, which this thread is in. */
        private static void setUpAnotherCheck() {
            try {
                JmcRuntime.setup(other().toRuntimeConfiguration());
                JmcRuntime.tearDown(new JmcModelCheckerReport(OTHER));
            } catch (JmcCheckerException e) {
                throw new IllegalStateException(e);
            }
        }

        private static final String OTHER = "build/test-results/cutoff-last-look-other";

        private static JmcCheckerConfiguration other() throws JmcCheckerException {
            return new JmcCheckerConfiguration.Builder().strategyType("random").numIterations(1).seed(1L)
                    .reportPath(OTHER).build();
        }

        /** Makes the notes that {@code names} lists, as JMC makes them while the check runs. */
        private static void note(String names) {
            for (String name : names.split("\\+")) {
                switch (name) {
                    case "limit" -> CheckLimits.note("something not covered");
                    case "incomplete" -> JmcRuntime.noteEndedByALimit("something not seen");
                    case "assumption" -> CheckAssumptions.note("something holds");
                    case "none" -> { }
                    default -> throw new IllegalArgumentException(name);
                }
            }
        }

        /** What JMC says while this thread waits with a time limit. */
        private static String lookFromAnotherThread() throws Exception {
            FutureTask<String> look = new FutureTask<>(JmcRefusal::plainThreadLeft);
            Thread t = new Thread(look, "looks");
            t.setDaemon(true);
            t.start();
            return look.get(30, TimeUnit.SECONDS);
        }

        private interface Wait {
            Void until() throws InterruptedException, ExecutionException;
        }

        private static void plain(String name, Wait first, long millis) {
            Thread t = new Thread(() -> {
                try {
                    first.until();
                } catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException(e);
                }
                sleep(millis);
                Nondet.chooseIndex(2);
            }, name);
            t.setDaemon(true);
            t.start();
        }

        private static void sleep(long millis) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
