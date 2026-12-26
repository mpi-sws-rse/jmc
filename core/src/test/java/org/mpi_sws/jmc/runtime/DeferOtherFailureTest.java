package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;
import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;

/**
 * Which failures a check offers to its strategy through {@link
 * ExecutionReportingStrategy#deferOtherFailure}, and how the check goes on: a throwable of main
 * that is neither an assertion failure nor a halt of the checker is offered, and nothing else.
 */
@Timeout(120)
class DeferOtherFailureTest {

    /** The number of iterations of each check. */
    private static final int ITERATIONS = 3;

    /**
     * Ends a check that has not ended within the bound of its test: the runtime is shared, and
     * the next check would start while the unfinished one still uses it.
     */
    @AfterEach
    void endUnfinishedCheck() throws InterruptedException {
        for (Thread checker : Thread.getAllStackTraces().keySet()) {
            if (checker.getName().equals("leftover-test-checker")) {
                checker.join(1000);
                if (checker.isAlive()) {
                    JmcRuntime.tearDown(
                            new JmcModelCheckerReport("build/test-results/jmc-report"));
                    checker.join(LeftoverSupport.BOUND_MS);
                }
            }
        }
    }

    /** Reports failures itself, declines every assertion, and leaves the rest to the default. */
    private static class Reporting extends RecStrategy implements ExecutionReportingStrategy {
        /** Every assertion failure offered, in order. */
        final List<Throwable> assertions = Collections.synchronizedList(new ArrayList<>());
        /** The report of the check. */
        volatile JmcModelCheckerReport report;

        /** Creates the strategy; it tracks tasks only. */
        Reporting() {
            super(List.of(new TrackTasks()));
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            super.initIteration(iteration, report);
            this.report = report;
        }

        @Override
        public boolean deferFailure(Throwable failure) {
            assertions.add(failure);
            return false;
        }

        @Override
        public int exploredExecutions() {
            return 1;
        }
    }

    /** Takes over every failure that is offered as another one than an assertion. */
    private static final class TakingOthers extends Reporting {
        /** Every such failure, in order. */
        final List<Throwable> others = Collections.synchronizedList(new ArrayList<>());

        @Override
        public boolean deferOtherFailure(Throwable failure) {
            others.add(failure);
            return true;
        }
    }

    /** The check failed with an exception of the checker, whose cause is {@code failure}. */
    private static JmcCheckerException failedWith(Throwable failure, Throwable result) {
        JmcCheckerException thrown =
                assertInstanceOf(JmcCheckerException.class, result, "the end of the check");
        assertSame(failure, thrown.getCause());
        return thrown;
    }

    /** A strategy that does not override the method: the exception of main ends the check. */
    @Test
    void exceptionOfMainFailsTheCheckByDefault() {
        IllegalStateException ofMain = new IllegalStateException("of main");
        Reporting s = new Reporting();
        Throwable result =
                LeftoverSupport.runCheck(
                        ITERATIONS,
                        s,
                        i -> {
                            throw ofMain;
                        });
        assertEquals("of main", failedWith(ofMain, result).getMessage());
        assertEquals(
                "Model checking failed with unexpected exception: of main",
                s.report.getErrorMessage());
        assertEquals(List.of(), s.assertions, "offered as assertions");
        assertEquals(0, s.iteration, "the last iteration");
    }

    /** The strategy takes the exception of each iteration over: the check uses its budget. */
    @Test
    void exceptionOfMainIsLeftToTheStrategyThatTakesIt() {
        List<IllegalStateException> ofMain = new ArrayList<>();
        for (int i = 0; i < ITERATIONS; i++) {
            ofMain.add(new IllegalStateException("of main in iteration " + i));
        }
        TakingOthers s = new TakingOthers();
        Throwable result =
                LeftoverSupport.runCheck(
                        ITERATIONS,
                        s,
                        i -> {
                            throw ofMain.get(i);
                        });
        assertNull(result, "the check failed");
        // A throwable is equal to itself only.
        assertEquals(ofMain, s.others, "offered as other failures");
        assertEquals(List.of(), s.assertions, "offered as assertions");
        assertNull(s.report.getErrorMessage(), "the reported failure");
        assertEquals(ITERATIONS - 1, s.iteration, "the last iteration");
    }

    /** An assertion failure of main is offered as such only, and declined: the check fails. */
    @Test
    void assertionOfMainIsNotOfferedAsAnotherFailure() {
        AssertionError ofMain = new AssertionError("of main");
        TakingOthers s = new TakingOthers();
        Throwable result =
                LeftoverSupport.runCheck(
                        ITERATIONS,
                        s,
                        i -> {
                            throw ofMain;
                        });
        failedWith(ofMain, result);
        assertEquals(List.of(), s.others, "offered as other failures");
        assertEquals(List.of(ofMain), s.assertions, "offered as assertions");
        assertEquals(0, s.iteration, "the last iteration");
    }

    /** Main halts the checker as done: the check ends in that iteration, without a failure. */
    @Test
    void okHaltOfTheCheckerIsNotOffered() {
        TakingOthers s = new TakingOthers();
        Throwable result =
                LeftoverSupport.runCheck(
                        ITERATIONS,
                        s,
                        i -> {
                            throw HaltCheckerException.ok();
                        });
        assertNull(result, "the check failed");
        assertEquals(List.of(), s.others, "offered as other failures");
        assertEquals(List.of(), s.assertions, "offered as assertions");
        assertEquals(0, s.iteration, "the last iteration");
    }

    /** The first thread of the program ends with an error, and main ends normally. */
    @Test
    void errorOfAnotherTaskIsNotOffered() {
        Error ofWorker = new Error("of the worker");
        TakingOthers s = new TakingOthers();
        Throwable result =
                LeftoverSupport.runCheck(
                        ITERATIONS,
                        s,
                        i ->
                                runWorker(
                                        () -> {
                                            throw ofWorker;
                                        }));
        String message = failedWith(ofWorker, result).getMessage();
        assertTrue(
                message.startsWith("Task 2 failed in iteration 0: java.lang.Error"),
                "message: " + message);
        assertEquals(List.of(), s.others, "offered as other failures");
        assertEquals(List.of(), s.assertions, "offered as assertions");
        assertEquals(0, s.iteration, "the last iteration");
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
}
