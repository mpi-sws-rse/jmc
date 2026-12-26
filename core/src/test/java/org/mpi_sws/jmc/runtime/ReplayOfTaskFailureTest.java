package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/**
 * What a replay says about the failure of a thread other than main: it is logged as an error and
 * put into the report, or only logged if main fails too. The replay returns nothing; its report
 * is read through the strategy, which gets it, and its log through an appender.
 */
class ReplayOfTaskFailureTest {

    /** The time limit of a replay. */
    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** What the replay says about the worker, the first thread of the program (task 2). */
    private static final String FAILURE =
            "Task 2 failed: java.lang.AssertionError: of the worker";

    /** The strategy random, which keeps the report of the replay and can fail on a read. */
    private static class ReportKeeper extends RandomSchedulingStrategy {
        /** The report that the replay writes. */
        private volatile JmcModelCheckerReport report;
        /** Thrown on the end of main; {@code null} for nothing. */
        private final RuntimeException atTheEnd;

        /** Creates the strategy with a fixed seed. */
        ReportKeeper(RuntimeException atTheEnd) {
            super(1L, "build/test-results/jmc-report");
            this.atTheEnd = atTheEnd;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            super.initIteration(iteration, report);
            this.report = report;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            if (event.getType() == JmcRuntimeEvent.Type.READ_EVENT) {
                throw new IllegalStateException("of the strategy");
            }
            if (atTheEnd != null
                    && event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT
                    && event.getTaskId() == 1L) {
                throw atTheEnd;
            }
            super.updateEvent(event);
        }
    }

    /** The same strategy, which halts the checker as out of time when the iteration is reset. */
    private static final class TimeoutOnReset extends ReportKeeper {
        /** Creates the strategy, which throws nothing on the end of main. */
        TimeoutOnReset() {
            super(null);
        }

        @Override
        public void resetIteration(int iteration) {
            super.resetIteration(iteration);
            throw HaltCheckerException.timeout();
        }
    }

    /** Collects the messages logged as errors. */
    static final class ErrorCapture extends AbstractAppender {
        /** The formatted messages, in order. */
        final List<String> errors = Collections.synchronizedList(new ArrayList<>());

        /** Creates a capture that is not yet started. */
        ErrorCapture() {
            super("replay-errors", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            if (event.getLevel() == Level.ERROR) {
                errors.add(event.getMessage().getFormattedMessage());
            }
        }
    }

    /**
     * What a replay leaves.
     *
     * @param reported the error message of its report
     * @param iteration the error iteration of its report, or {@code null}
     * @param logged the errors it has logged
     * @param thrown what it has thrown, or {@code null}
     */
    private record Outcome(
            String reported, Integer iteration, List<String> logged, Throwable thrown) {
        /** How often the failure of the worker is logged. */
        long timesLogged() {
            return logged.stream().filter(FAILURE::equals).count();
        }
    }

    /** Replays the program once. */
    private static Outcome replay(Runnable program) throws Exception {
        return replay(program, new ReportKeeper(null));
    }

    /** Replays the program once; the strategy throws {@code atTheEnd} on the end of main. */
    private static Outcome replay(Runnable program, RuntimeException atTheEnd)
            throws Exception {
        return replay(program, new ReportKeeper(atTheEnd));
    }

    /** Replays the program once under the given strategy. */
    private static Outcome replay(Runnable program, ReportKeeper strategy) throws Exception {
        return replay(program, strategy, new JmcCheckerConfiguration.Builder());
    }

    /** Replays the program once under the given strategy, with the settings of the builder. */
    private static Outcome replay(
            Runnable program, ReportKeeper strategy, JmcCheckerConfiguration.Builder settings)
            throws Exception {
        Throwable thrown = null;
        JmcModelChecker checker =
                new JmcModelChecker(
                        settings.numIterations(1)
                                .strategyConstructor(c -> strategy)
                                .build());
        Logger logger = (Logger) LogManager.getLogger(JmcModelChecker.class);
        ErrorCapture capture = new ErrorCapture();
        capture.start();
        logger.addAppender(capture);
        try {
            assertTimeoutPreemptively(
                    LIMIT,
                    () -> checker.replay(new JmcFunctionalTestTarget("replay", program::run)));
        } catch (Throwable e) {
            thrown = e;
        } finally {
            logger.removeAppender(capture);
            capture.stop();
        }
        assertNotNull(strategy.report, "the strategy got no report");
        return new Outcome(
                strategy.report.getErrorMessage(),
                strategy.report.getErrorIteration(),
                List.copyOf(capture.errors),
                thrown);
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

    /** The body of a worker that fails. */
    private static void fails() {
        throw new AssertionError("of the worker");
    }

    /** The worker fails and main ends normally. */
    @Test
    void failureOfTheWorkerIsReportedAndLogged() throws Exception {
        Outcome outcome = replay(() -> runWorker(ReplayOfTaskFailureTest::fails));
        assertEquals(FAILURE, outcome.reported());
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** The worker fails and main is halted by a false assumption. */
    @Test
    void failureOfTheWorkerIsReportedIfMainIsHalted() throws Exception {
        Outcome outcome =
                replay(
                        () -> {
                            runWorker(ReplayOfTaskFailureTest::fails);
                            JmcAssume.assume(false);
                        });
        assertEquals(FAILURE, outcome.reported());
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** Both fail: the report has the assertion of main, and the log the worker's failure too. */
    @Test
    void failureOfMainIsReportedAndTheWorkersIsLogged() throws Exception {
        Outcome outcome =
                replay(
                        () -> {
                            runWorker(ReplayOfTaskFailureTest::fails);
                            throw new AssertionError("of main");
                        });
        assertEquals(
                "Halting execution due to assertion error: of main", outcome.reported());
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** The worker fails, and the strategy fails on an event of main. */
    @Test
    void errorOfTheStrategyOnMainIsReportedAndTheWorkersIsLogged() throws Exception {
        Outcome outcome =
                replay(
                        () -> {
                            runWorker(ReplayOfTaskFailureTest::fails);
                            LeftoverSupport.parkedRead();
                        });
        assertNotNull(outcome.reported(), "nothing reported");
        assertTrue(
                outcome.reported().contains("of the strategy"),
                "reported: " + outcome.reported());
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** A request for a new execution on the end of main is no failure of main. */
    @Test
    void failureOfTheWorkerIsReportedIfANewExecutionIsRequested() throws Exception {
        Outcome outcome =
                replay(
                        () -> runWorker(ReplayOfTaskFailureTest::fails),
                        HaltExecutionException.reexecutionNeeded());
        assertNull(outcome.thrown(), "thrown by the replay");
        assertEquals(FAILURE, outcome.reported());
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** The request alone leaves nothing in the report. */
    @Test
    void requestForANewExecutionAloneReportsNothing() throws Exception {
        Outcome outcome =
                replay(() -> runWorker(() -> {}), HaltExecutionException.reexecutionNeeded());
        assertNull(outcome.thrown(), "thrown by the replay");
        assertNull(outcome.reported());
        assertEquals(List.of(), outcome.logged());
    }

    /** Throws any throwable without declaring it. */
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable failure) throws E {
        throw (E) failure;
    }

    /** The worker fails, then main throws {@code ofMain}. */
    private static Outcome workerFailsThenMainThrows(Throwable ofMain) throws Exception {
        return replay(
                () -> {
                    runWorker(ReplayOfTaskFailureTest::fails);
                    ReplayOfTaskFailureTest.<RuntimeException>sneakyThrow(ofMain);
                });
    }

    /** The checker is halted without a failure: the failure of the worker is the one reported. */
    @Test
    void failureOfTheWorkerIsReportedIfTheCheckerIsHaltedAsOk() throws Exception {
        Outcome outcome = workerFailsThenMainThrows(HaltCheckerException.ok());
        assertNull(outcome.thrown(), "thrown by the replay");
        assertEquals(FAILURE, outcome.reported());
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** The checker is halted as out of time: the failure of the worker is the one reported. */
    @Test
    void failureOfTheWorkerIsReportedIfTheCheckerIsHaltedByATimeout() throws Exception {
        Outcome outcome = workerFailsThenMainThrows(HaltCheckerException.timeout());
        assertNull(outcome.thrown(), "thrown by the replay");
        assertEquals(FAILURE, outcome.reported());
        assertNull(outcome.iteration(), "the error iteration");
        assertEquals(List.of(FAILURE), outcome.logged());
    }

    /** Nobody fails: the timeout itself is reported and logged as the end of the replay. */
    @Test
    void timeoutHaltOfTheCheckerAloneIsReported() throws Exception {
        Outcome outcome =
                replay(
                        () -> {
                            runWorker(() -> {});
                            throw HaltCheckerException.timeout();
                        });
        assertNull(outcome.thrown(), "thrown by the replay");
        assertEquals("Replaying failed: Timeout", outcome.reported());
        assertEquals(-1, outcome.iteration());
        assertEquals(List.of("Replaying failed: Timeout"), outcome.logged());
    }

    /** Main returns, and the reset is out of time: the worker's failure stays in the report. */
    @Test
    void failureOfTheWorkerIsReportedIfTheResetIsOutOfTime() throws Exception {
        Outcome outcome =
                replay(() -> runWorker(ReplayOfTaskFailureTest::fails), new TimeoutOnReset());
        assertNull(outcome.thrown(), "thrown by the replay");
        assertEquals(FAILURE, outcome.reported());
        assertNull(outcome.iteration(), "the error iteration");
        assertEquals(List.of(FAILURE), outcome.logged());
    }

    /** Nobody fails and the reset is out of time: the timeout itself is reported. */
    @Test
    void timeoutOfTheResetAloneIsReported() throws Exception {
        Outcome outcome = replay(() -> runWorker(() -> {}), new TimeoutOnReset());
        assertNull(outcome.thrown(), "thrown by the replay");
        assertEquals("Replaying failed: Timeout", outcome.reported());
        assertEquals(-1, outcome.iteration());
        assertEquals(List.of("Replaying failed: Timeout"), outcome.logged());
    }

    /** Main joins a worker with the given body and then passes the bound of 500 events. */
    private static Outcome mainPassesTheBoundAfter(Runnable worker) throws Exception {
        return replay(
                () -> {
                    runWorker(worker);
                    Object holder = new Object();
                    for (int i = 0; i < 1000; i++) {
                        JmcRuntimeUtils.writeEvent(i, "Holder", "x", "I", holder);
                    }
                },
                new ReportKeeper(null),
                new JmcCheckerConfiguration.Builder().maxEvents(500));
    }

    /** The run is ended for its number of events: the worker's failure is the one reported. */
    @Test
    void failureOfTheWorkerIsReportedIfTheRunPassesTheBound() throws Exception {
        Outcome outcome = mainPassesTheBoundAfter(ReplayOfTaskFailureTest::fails);
        assertNull(outcome.thrown(), "thrown by the replay");
        assertEquals(FAILURE, outcome.reported());
        assertNull(outcome.iteration(), "the error iteration");
        assertEquals(List.of(FAILURE), outcome.logged());
    }

    /** Nobody fails: the bound is reported and logged, and the replay ends with an exception. */
    @Test
    void boundAloneIsReportedAndThrown() throws Exception {
        Outcome outcome = mainPassesTheBoundAfter(() -> {});
        assertNotNull(outcome.thrown(), "nothing thrown by the replay");
        assertEquals(JmcCheckerException.class, outcome.thrown().getClass());
        String bound = outcome.thrown().getMessage();
        assertTrue(
                bound.startsWith(
                        "The check is incomplete: an execution has more than 500 events"),
                "message: " + bound);
        assertEquals("Replaying failed: " + bound, outcome.reported());
        assertEquals(-1, outcome.iteration());
        assertEquals(List.of("Replaying failed: " + bound), outcome.logged());
    }

    /** The checker is halted with an error: that is reported, the worker's failure is logged. */
    @Test
    void errorHaltOfTheCheckerIsReportedAndTheWorkersFailureIsLogged() throws Exception {
        Outcome outcome =
                workerFailsThenMainThrows(HaltCheckerException.error("of the checker"));
        assertNull(outcome.thrown(), "thrown by the replay");
        assertNotNull(outcome.reported(), "nothing reported");
        assertTrue(
                outcome.reported().contains("of the checker"),
                "reported: " + outcome.reported());
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** The replay passes on the very throwable of main, and logs the worker's failure once. */
    private static void isPassedOnAfterTheLog(Throwable ofMain) throws Exception {
        Outcome outcome = workerFailsThenMainThrows(ofMain);
        assertSame(ofMain, outcome.thrown(), "thrown by the replay");
        assertEquals(1, outcome.timesLogged(), "log: " + outcome.logged());
    }

    /** Main ends with an unchecked exception. */
    @Test
    void failureOfTheWorkerIsLoggedIfMainThrowsAnException() throws Exception {
        isPassedOnAfterTheLog(new IllegalStateException("of main"));
    }

    /** Main ends with a checked exception, thrown without a declaration. */
    @Test
    void failureOfTheWorkerIsLoggedIfMainThrowsACheckedException() throws Exception {
        isPassedOnAfterTheLog(new IOException("of main"));
    }

    /** Main ends with an error that is no failed assertion. */
    @Test
    void failureOfTheWorkerIsLoggedIfMainThrowsAnotherError() throws Exception {
        isPassedOnAfterTheLog(new Error("of main"));
    }

    /** Main ends with a throwable that is neither an exception nor an error. */
    @Test
    void failureOfTheWorkerIsLoggedIfMainThrowsAThrowable() throws Exception {
        isPassedOnAfterTheLog(new Throwable("of main"));
    }

    /** Nobody fails: nothing is reported or logged. */
    @Test
    void replayWithoutFailureReportsNothing() throws Exception {
        Outcome outcome = replay(() -> runWorker(() -> {}));
        assertNull(outcome.reported());
        assertEquals(List.of(), outcome.logged());
    }
}
