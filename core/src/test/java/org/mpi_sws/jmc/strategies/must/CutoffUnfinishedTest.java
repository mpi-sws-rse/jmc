package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Processes that have not ended when an iteration ends. In the other modes {@code must} fails an execution if main
 * returns while a started process has neither ended nor blocked. A cutoff run has no such main; its rule is that an
 * iteration ends only if every process that was created has ended or is held at a request ({@link RunControl}).
 */
class CutoffUnfinishedTest {

    private static final String REPORT = "build/test-results/cutoff-unfinished";
    private static final String RESULT = "UNFINISHED ";

    /** Runs a case in a JVM of its own, since a cutoff run needs one. */
    private static void expect(String name, String result) throws Exception {
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-Djmc.must.checkCutoff=true", "-cp", System.getProperty("java.class.path"), Child.class.getName(),
                name).redirectErrorStream(true).start();
        String out;
        try {
            p.getOutputStream().close();
            // Read beside the wait: a child that hangs keeps its output open, and the limit would not be reached.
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
            assertTrue(p.waitFor(60, TimeUnit.SECONDS), "the child does not end");
            out = new String(read.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
        } finally {
            p.destroyForcibly();
        }
        String line = out.lines().filter(l -> l.startsWith(RESULT)).findFirst().orElse("no result\n" + out);
        System.out.println(name + ": " + line);
        assertEquals(RESULT + result, line);
    }

    /** One case; it ends the JVM, also if threads of the program are left. */
    static final class Child {

        public static void main(String[] args) {
            String out;
            try {
                CutoffRun.Options options = CutoffRun.Options.defaults().withReportPath(REPORT);
                CutoffRun.Result r = switch (args[0]) {
                    case "endedEarly" -> CutoffRun.run(program(args[0]), options, control -> endingAfter(control, 0));
                    case "endedAfterOne" ->
                            CutoffRun.run(program(args[0]), options, control -> endingAfter(control, 1));
                    case "noRequest" -> CutoffRun.run(program(args[0]), options.withLimits(30_000, 3_000, 2_000));
                    case "declaredFailure" -> CutoffRun.run(program("undeclaredFailure"),
                            options.withFailures(List.of(IllegalStateException.class)));
                    default -> CutoffRun.run(program(args[0]), options);
                };
                Verdict v = r.verdict();
                out = v.kind() + (v.reason() == null ? "" : " " + v.reason() + " process " + v.process() + " "
                        + v.detail()) + (v.kind() == Verdict.Kind.SAFE ? " complete " + r.complete() + ", blocked "
                        + r.blocked() + " (" + r.receiveDeadlock() + " at a receive, " + r.assumeOnly()
                        + " at assumes only), cut " + r.cut()
                        : v.failureClass() == null ? "" : " " + v.failureClass());
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }

        /** The engine with a defect: it makes {@code choices} choices, and then ends the iteration. */
        private static MustStrategy endingAfter(RunControl control, int choices) {
            return new MustStrategy(control) {
                private int made;

                @Override
                public SchedulingChoice<?> nextTask() {
                    return made++ < choices ? super.nextTask() : SchedulingChoice.blockTask(1L);
                }
            };
        }
    }

    private static void endless() {
        while (true) {
            MpProcess.checkpoint(0);
            Nondet.chooseIndex(2);
        }
    }

    private static void receive() {
        Channel.recv(CommunicationModel.ASYN);
    }

    private static void spawn(Runnable... bodies) {
        for (int i = 0; i < bodies.length; i++) {
            MpProcess.create("p" + i).start(bodies[i]);
        }
    }

    /** The initialisers; the processes are the tasks 2, 3, ... */
    private static Runnable program(String name) {
        return switch (name) {
            case "neverStarted" -> () -> MpProcess.create("p");
            case "neverStartedThread" -> () -> new MpThread(CutoffUnfinishedTest::receive);
            case "neverStartedBesideOthers" -> () -> {
                spawn(CutoffUnfinishedTest::endless, () -> { });
                MpProcess.create("never");
            };
            case "endedEarly", "endedAfterOne" -> () -> spawn(CutoffUnfinishedTest::receive,
                    () -> JmcAssert.check(false));
            case "noRequest" -> () -> spawn(CutoffUnfinishedTest::receive, () -> {
                while (true) {
                    Thread.onSpinWait();
                }
            });
            case "failedAssertion" -> () -> spawn(CutoffUnfinishedTest::endless,
                    () -> JmcAssert.check(Nondet.chooseIndex(2) == 0));
            case "undeclaredFailure" -> () -> spawn(CutoffUnfinishedTest::endless, () -> {
                if (Nondet.chooseIndex(2) == 1) {
                    throw new IllegalStateException();
                }
            });
            case "assume" -> () -> spawn(() -> MpProcess.assume(false));
            case "assumeAndReceive" -> () -> spawn(() -> MpProcess.assume(false), CutoffUnfinishedTest::receive);
            case "assumeAndCut" -> () -> spawn(() -> MpProcess.assume(false), CutoffUnfinishedTest::endless);
            case "assumeAfterACutoff" -> () -> spawn(() -> {
                MpProcess.checkpoint(0);
                Nondet.chooseIndex(2);
                MpProcess.checkpoint(0);
                MpProcess.assume(false);
            });
            case "daemon" -> () -> MpProcess.spawnDaemon(CutoffUnfinishedTest::receive);
            default -> throw new IllegalArgumentException(name);
        };
    }

    /** Refused when the initialiser returns, before a body runs. */
    @Test
    void createdAndNeverStarted_isUnknown() throws Exception {
        expect("neverStarted", "UNKNOWN REFUSED process 2 created and not started");
        // refused already for the use of MpThread
        expect("neverStartedThread", "UNKNOWN DIRECT_ENTRY process 0 ");
        expect("neverStartedBesideOthers", "UNKNOWN REFUSED process 4 created and not started");
    }

    /** The other modes fail such an execution as well. */
    @Test
    void createdAndNeverStarted_failsWithoutTheCutoff() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> new JmcModelChecker(
                new JmcCheckerConfiguration.Builder().strategyType("must")
                        .strategyConstructor(c -> new MustStrategy(1L, REPORT)).numIterations(0)
                        .timeout(Duration.ofSeconds(60)).seed(1L).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("never started", program("neverStarted")::run)));
        assertTrue(e.getMessage().contains("was created by create() but never started"), e.getMessage());
    }

    /**
     * A process that has not come to its first request. The engine always resumes it, so only an engine with a defect
     * can end the iteration before; the second process fails when it runs. A process that never comes to a request
     * ends the run by the time limit.
     */
    @Test
    void startedWithoutARequest_isUnknown() throws Exception {
        String early = "UNKNOWN ENGINE process 0 the iteration was ended before every process was at a request or"
                + " ended";
        expect("endedEarly", early);
        expect("endedAfterOne", early);
        expect("noRequest", "UNKNOWN TIME process 0 limit of ITERATION");
    }

    /** A process that ended by an exception is a verdict, whatever the other one does. */
    @Test
    void failedProcess_isNoNormalEnd() throws Exception {
        expect("failedAssertion", "UNSAFE java.lang.AssertionError");
        expect("declaredFailure", "UNSAFE java.lang.IllegalStateException");
        expect("undeclaredFailure", "UNKNOWN UNDECLARED_FAILURE process 3  java.lang.IllegalStateException");
    }

    /** A false assumption blocks its process. */
    @Test
    void falseAssumption_isCountedAsBlocked() throws Exception {
        expect("assume", "SAFE complete 0, blocked 1 (0 at a receive, 1 at assumes only), cut 0");
        expect("assumeAndReceive", "SAFE complete 0, blocked 1 (1 at a receive, 0 at assumes only), cut 0");
    }

    /**
     * If a process is cut, the iteration counts as cut. A process is cut for its last event, whatever its request is,
     * so also at a false assumption.
     */
    @Test
    void falseAssumption_inAnIterationWithACut() throws Exception {
        expect("assumeAndCut", "SAFE complete 0, blocked 0 (0 at a receive, 0 at assumes only), cut 2");
        expect("assumeAfterACutoff", "SAFE complete 0, blocked 0 (0 at a receive, 0 at assumes only), cut 2");
    }

    /** Daemons are not supported. */
    @Test
    void daemon_isUnknown() throws Exception {
        expect("daemon", "UNKNOWN REFUSED process 0 daemon");
    }
}
