package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/**
 * What a check and a replay say if a call is refused and a thread other than main, a worker, fails
 * in the same iteration: the refusal is thrown and in the report, and the failure of the worker is
 * not. The programs call {@link JmcRefusal#refuse}, as the agent makes a program do. The report is
 * read through the strategy, which gets it, and the log of the checker through an appender.
 */
class RefusalAndTaskFailureTest {

    /** The time limit of a check or a replay. */
    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** What the exception says about the refused call. */
    private static final String REFUSAL = "not supported: the call";

    /** The strategy random, which keeps the report it gets. */
    private static final class ReportKeeper extends RandomSchedulingStrategy {
        /** The report that the checker writes. */
        private volatile JmcModelCheckerReport report;

        /** Creates the strategy with a fixed seed. */
        ReportKeeper() {
            super(1L, "build/test-results/jmc-report");
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            super.initIteration(iteration, report);
            this.report = report;
        }
    }

    /**
     * What a check or a replay leaves.
     *
     * @param reported the error message of its report
     * @param logged the errors that the checker has logged
     * @param thrown what it has thrown, or {@code null}
     */
    private record Outcome(String reported, List<String> logged, Throwable thrown) {}

    /** Checks the program for one iteration, or replays it. */
    private static Outcome run(boolean replay, Runnable program) throws Exception {
        ReportKeeper strategy = new ReportKeeper();
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(1)
                                .strategyConstructor(c -> strategy)
                                .build());
        JmcFunctionalTestTarget target = new JmcFunctionalTestTarget("refusal", program::run);
        Logger logger = (Logger) LogManager.getLogger(JmcModelChecker.class);
        ReplayOfTaskFailureTest.ErrorCapture capture = new ReplayOfTaskFailureTest.ErrorCapture();
        Throwable thrown = null;
        capture.start();
        logger.addAppender(capture);
        try {
            assertTimeoutPreemptively(
                    LIMIT,
                    () -> {
                        if (replay) {
                            checker.replay(target);
                        } else {
                            checker.check(target);
                        }
                    });
        } catch (Throwable e) {
            thrown = e;
        } finally {
            logger.removeAppender(capture);
            capture.stop();
        }
        assertNotNull(strategy.report, "the strategy got no report");
        return new Outcome(
                strategy.report.getErrorMessage(), List.copyOf(capture.errors), thrown);
    }

    /** Starts a worker with the given body and joins it. */
    private static void runWorker(Runnable body) {
        JmcThread worker = new JmcThread(body);
        worker.start();
        try {
            worker.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The body of a worker that makes the refused call. */
    private static void isRefused() {
        JmcRefusal.refuse("the call");
    }

    /** The body of a worker that fails. */
    private static void fails() {
        throw new AssertionError("of the worker");
    }

    /** A worker is refused, then another one fails. */
    private static void refusedThenFails() {
        runWorker(RefusalAndTaskFailureTest::isRefused);
        runWorker(RefusalAndTaskFailureTest::fails);
    }

    /** A worker fails, then another one is refused. */
    private static void failsThenRefused() {
        runWorker(RefusalAndTaskFailureTest::fails);
        runWorker(RefusalAndTaskFailureTest::isRefused);
    }

    /** What was thrown is the refusal. */
    private static void throwsRefusal(Outcome outcome) {
        assertNotNull(outcome.thrown(), "nothing thrown");
        assertEquals(JmcCheckerException.class, outcome.thrown().getClass());
        assertEquals(REFUSAL, outcome.thrown().getMessage());
    }

    /** The replay throws the refusal, and the text of its report is the refusal. */
    private static void replayReportsRefusal(Runnable program) throws Exception {
        Outcome outcome = run(true, program);
        throwsRefusal(outcome);
        assertEquals(REFUSAL, outcome.reported());
    }

    /** The check throws the refusal; its report and its errors do not name the worker's failure. */
    private static void checkReportsRefusal(Runnable program) throws Exception {
        Outcome outcome = run(false, program);
        throwsRefusal(outcome);
        String reported = String.valueOf(outcome.reported());
        assertTrue(reported.contains(REFUSAL), "reported: " + reported);
        assertFalse(reported.contains("of the worker"), "reported: " + reported);
        assertTrue(
                outcome.logged().stream().noneMatch(e -> e.contains("of the worker")),
                "log: " + outcome.logged());
    }

    /** A replay in which a worker is refused before another one fails. */
    @Test
    void replayWithRefusalThenFailure() throws Exception {
        replayReportsRefusal(RefusalAndTaskFailureTest::refusedThenFails);
    }

    /** A replay in which a worker fails before another one is refused. */
    @Test
    void replayWithFailureThenRefusal() throws Exception {
        replayReportsRefusal(RefusalAndTaskFailureTest::failsThenRefused);
    }

    /** A replay in which main fails too: the refusal takes the place of that failure as well. */
    @Test
    void replayWithRefusalAndFailureOfMain() throws Exception {
        replayReportsRefusal(
                () -> {
                    refusedThenFails();
                    throw new AssertionError("of main");
                });
    }

    /** A check in which a worker is refused before another one fails. */
    @Test
    void checkWithRefusalThenFailure() throws Exception {
        checkReportsRefusal(RefusalAndTaskFailureTest::refusedThenFails);
    }

    /** A check in which a worker fails before another one is refused. */
    @Test
    void checkWithFailureThenRefusal() throws Exception {
        checkReportsRefusal(RefusalAndTaskFailureTest::failsThenRefused);
    }

    /** Without a refusal the check reports the failure of the worker and logs it. */
    @Test
    void checkWithFailureAlone() throws Exception {
        Outcome outcome = run(false, () -> runWorker(RefusalAndTaskFailureTest::fails));
        assertNotNull(outcome.thrown(), "nothing thrown");
        String reported = String.valueOf(outcome.reported());
        assertTrue(reported.contains("of the worker"), "reported: " + reported);
        assertTrue(
                outcome.logged().stream().anyMatch(e -> e.contains("of the worker")),
                "log: " + outcome.logged());
    }
}
