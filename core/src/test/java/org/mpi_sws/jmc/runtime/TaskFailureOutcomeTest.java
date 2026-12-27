package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackTasks;

/**
 * How a check ends when a strategy fails on an event of a task, refuses it, gives no answer or
 * stops the task, and when an iteration in which a task has failed ends in another way than by
 * the return of main. The strategy of each test does what the test names; apart from that it
 * runs the first thread of the program, the worker (task 2), whenever it can run.
 */
@Timeout(120)
class TaskFailureOutcomeTest {

    /** The task of main. */
    private static final long MAIN = 1L;
    /** The task of the first thread that the program creates. */
    private static final long WORKER = 2L;

    /**
     * Ends a check that has not ended within the bound of its test. The runtime is shared, and
     * the tasks of the next check would be numbered on from those of the unfinished one. The
     * released check may park again and stay alive; this happens only after a failed test.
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

    /** What the strategy does once instead of its next choice of a task. */
    private enum Step {
        /** Halts the worker. */
        BLOCK_WORKER,
        /** Halts main. */
        BLOCK_MAIN,
        /** Stops all tasks and asks for a new execution. */
        NEW_EXECUTION
    }

    /** A strategy that takes one prescribed step, and can answer questions of a task. */
    private static class Prescribed extends RecStrategy {
        /** The step to take next; {@code null} for a choice of a task. */
        volatile Step step;
        /** The answer to every question about a lock or a formula; {@code null} for none. */
        volatile Boolean answer;
        /** The task whose question is open; {@code null} for none. */
        private volatile Long asking;
        /** The report of the check. */
        volatile JmcModelCheckerReport report;

        /** Creates the strategy; it tracks tasks only. */
        Prescribed() {
            super(List.of(new TrackTasks()));
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            super.initIteration(iteration, report);
            this.report = report;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            super.updateEvent(event);
            switch (event.getType()) {
                case UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT:
                case FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT:
                case IS_LOCKED_EVENT:
                case IS_LOCK_OWNER_EVENT:
                case SYMBOLIC_EVENT:
                    asking = event.getTaskId();
                    break;
                default:
                    break;
            }
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            Step now = step;
            step = null;
            if (now == Step.BLOCK_WORKER) {
                return SchedulingChoice.blockTask(WORKER);
            }
            if (now == Step.BLOCK_MAIN) {
                return SchedulingChoice.blockTask(MAIN);
            }
            if (now == Step.NEW_EXECUTION) {
                return SchedulingChoice.blockExecution();
            }
            SchedulingChoice<?> choice = super.nextTask();
            if (choice != null && answer != null && choice.getTaskId().equals(asking)) {
                asking = null;
                return SchedulingChoice.task(choice.getTaskId(), new PrimitiveValue(answer));
            }
            return choice;
        }
    }

    /** A strategy that reports failures itself, and keeps what it is offered. */
    private static final class Reporting extends Prescribed
            implements ExecutionReportingStrategy {
        /** Every failure offered, in order. */
        final List<Throwable> offered = Collections.synchronizedList(new ArrayList<>());
        /** Whether the strategy takes over what it is offered. */
        private final boolean takes;

        /** Creates the strategy; {@code takes} says whether it takes failures over. */
        Reporting(boolean takes) {
            this.takes = takes;
        }

        @Override
        public boolean deferFailure(Throwable failure) {
            offered.add(failure);
            return takes;
        }

        @Override
        public int exploredExecutions() {
            return 1;
        }
    }

    /** The questions that need an answer of the strategy. */
    private enum Question {
        /** An attempt to take a lock. */
        LOCK_ATTEMPT(JmcRuntimeEvent.Type.UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT),
        /** A timed attempt to take a lock. */
        FAIR_LOCK_ATTEMPT(JmcRuntimeEvent.Type.FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT),
        /** Whether a lock is taken. */
        IS_LOCKED(JmcRuntimeEvent.Type.IS_LOCKED_EVENT),
        /** Whether the task holds a lock. */
        IS_LOCK_OWNER(JmcRuntimeEvent.Type.IS_LOCK_OWNER_EVENT),
        /** Whether a formula holds. */
        FORMULA(JmcRuntimeEvent.Type.SYMBOLIC_EVENT);

        /** The event that asks the question. */
        final JmcRuntimeEvent.Type event;

        /** Creates the question asked by the event. */
        Question(JmcRuntimeEvent.Type event) {
            this.event = event;
        }

        /** Asks the strategy on the calling task. */
        boolean ask() {
            Object lock = LeftoverSupport.FIELD_HOLDER;
            String owner = LeftoverSupport.OWNER;
            switch (this) {
                case LOCK_ATTEMPT:
                    return JmcRuntimeUtils.unfairNonblockingLockAcquireEvent(
                            owner, "token", 0, "I", lock);
                case FAIR_LOCK_ATTEMPT:
                    return JmcRuntimeUtils.fairNonblockingLockAcquireEvent(
                            owner, "token", 0, "I", lock);
                case IS_LOCKED:
                    return JmcRuntimeUtils.isLockedEvent(owner, "token", 0, "I", lock);
                case IS_LOCK_OWNER:
                    return JmcRuntimeUtils.isLockOwnerEvent(owner, "token", 0, "I", lock);
                default:
                    return JmcRuntimeUtils.SymEvent(null);
            }
        }
    }

    /** Starts the worker with the given body and joins it. */
    private static void runWorker(Runnable body) {
        JmcThread worker = new JmcThread(body);
        worker.start();
        try {
            worker.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The check failed with the failure of the worker in the iteration; returns the cause. */
    private static Throwable failureOfWorker(Throwable result, int iteration) {
        JmcCheckerException thrown =
                assertInstanceOf(JmcCheckerException.class, result, "the end of the check");
        String start = "Task " + WORKER + " failed in iteration " + iteration + ": ";
        assertTrue(thrown.getMessage().startsWith(start), "message: " + thrown.getMessage());
        assertNotNull(thrown.getCause(), "no cause");
        return thrown.getCause();
    }

    // The strategy fails on an event of the worker.

    /** The strategy answers the read of the worker with {@code answer}. */
    private static Throwable readOfWorkerAnsweredWith(Throwable answer) {
        Prescribed s = new Prescribed();
        answer(s, JmcRuntimeEvent.Type.READ_EVENT, WORKER, answer);
        return LeftoverSupport.runCheck(1, s, i -> runWorker(LeftoverSupport::parkedRead));
    }

    /** Lets the strategy answer each event of the type and the task with {@code answer}. */
    private static void answer(
            Prescribed s, JmcRuntimeEvent.Type type, long task, Throwable answer) {
        s.onEvent =
                event -> {
                    if (event.getType() == type && event.getTaskId() == task) {
                        TaskFailureOutcomeTest.<RuntimeException>sneakyThrow(answer);
                    }
                };
    }

    /** Throws any throwable without declaring it. */
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable failure) throws E {
        throw (E) failure;
    }

    /** An exception of the strategy arrives as the cause of an error halt. */
    @Test
    void exceptionOfTheStrategyFailsTheCheck() {
        Throwable ofStrategy = new IllegalStateException("of the strategy");
        Throwable cause = failureOfWorker(readOfWorkerAnsweredWith(ofStrategy), 0);
        assertInstanceOf(HaltExecutionException.class, cause);
        assertSame(ofStrategy, cause.getCause());
    }

    /** An error halt of the strategy is reported as it is. */
    @Test
    void errorHaltOfTheStrategyFailsTheCheck() {
        Throwable halt = HaltExecutionException.error("of the strategy");
        assertSame(halt, failureOfWorker(readOfWorkerAnsweredWith(halt), 0));
    }

    /** A refusal is reported itself, not the halt that carries it. */
    @Test
    void refusalOfTheStrategyFailsTheCheck() {
        Throwable refusal =
                new JmcUnsupportedEventException(JmcRuntimeEvent.Type.READ_EVENT, "the test");
        assertSame(refusal, failureOfWorker(readOfWorkerAnsweredWith(refusal), 0));
    }

    /**
     * An error, unlike an exception, reaches the worker unchanged: a strategy may run code of the
     * program while it handles an event. The check fails with the error itself.
     */
    @Test
    void errorOfTheStrategyFailsTheCheck() {
        Throwable error = new AssertionError("of the strategy");
        assertSame(error, failureOfWorker(readOfWorkerAnsweredWith(error), 0));
    }

    /** The strategy fails where the worker reports its start. */
    @Test
    void exceptionOnTheStartOfTheWorkerFailsTheCheck() {
        failsOnEventOfWorker(JmcRuntimeEvent.Type.START_EVENT);
    }

    /** The strategy fails where the worker reports its end. */
    @Test
    void exceptionOnTheEndOfTheWorkerFailsTheCheck() {
        failsOnEventOfWorker(JmcRuntimeEvent.Type.FINISH_EVENT);
    }

    /**
     * The strategy throws {@code ofStrategy} on this event of a worker without a body; the check
     * ends. The strategy takes note of the event first, so it does not choose a worker that has
     * ended.
     *
     * @return what the check ended with, or {@code null} if it passed
     */
    private static Throwable resultOnEventOfWorker(
            JmcRuntimeEvent.Type type, Throwable ofStrategy) {
        Prescribed s =
                new Prescribed() {
                    @Override
                    public void updateEvent(JmcRuntimeEvent event) {
                        super.updateEvent(event);
                        if (event.getType() == type && event.getTaskId() == WORKER) {
                            TaskFailureOutcomeTest.<RuntimeException>sneakyThrow(ofStrategy);
                        }
                    }
                };
        return LeftoverSupport.runCheck(1, s, i -> runWorker(() -> {}));
    }

    /** The cause of the failure that {@link #resultOnEventOfWorker} reports for the worker. */
    private static Throwable causeOnEventOfWorker(
            JmcRuntimeEvent.Type type, Throwable ofStrategy) {
        return failureOfWorker(resultOnEventOfWorker(type, ofStrategy), 0);
    }

    /**
     * An error on the start of the worker counts as one of the program: the check reports that
     * the worker failed, and the cause is the error itself, not a halt around it.
     */
    @Test
    void errorOnTheStartOfTheWorkerFailsTheCheck() {
        Throwable error = new AssertionError("of the strategy");
        assertSame(error, causeOnEventOfWorker(JmcRuntimeEvent.Type.START_EVENT, error));
    }

    /** An error on the end of the worker is reported in the same way, as the cause itself. */
    @Test
    void errorOnTheEndOfTheWorkerFailsTheCheck() {
        Throwable error = new AssertionError("of the strategy");
        assertSame(error, causeOnEventOfWorker(JmcRuntimeEvent.Type.FINISH_EVENT, error));
    }

    /** An exception on this event of the worker is reported as the cause of a halt. */
    private static void failsOnEventOfWorker(JmcRuntimeEvent.Type type) {
        Throwable ofStrategy = new IllegalStateException("of the strategy");
        Throwable cause = causeOnEventOfWorker(type, ofStrategy);
        assertEquals(HaltExecutionException.class, cause.getClass());
        assertSame(ofStrategy, cause.getCause());
    }

    // A strategy that reports failures itself is offered the failed assertions of the program.

    /**
     * The strategy throws an assertion error on this event, is offered it and takes it over: the
     * check passes. This pins a stated limit: an error of the strategy's own code is not told
     * apart from one of the program that the strategy runs while it handles an event.
     */
    private static void ownAssertionIsOffered(
            JmcRuntimeEvent.Type type, long task, Runnable program) {
        Throwable error = new AssertionError("of the strategy");
        Reporting s = new Reporting(true);
        answer(s, type, task, error);
        Throwable result = LeftoverSupport.runCheck(1, s, i -> program.run());
        assertNull(result, "the check failed");
        assertEquals(1, s.offered.size(), "failures offered");
        assertSame(error, s.offered.get(0));
    }

    /** Pins the stated limit of {@link #ownAssertionIsOffered} on an event of the worker. */
    @Test
    void assertionOfAReportingStrategyOnTheWorkerIsOffered() {
        ownAssertionIsOffered(
                JmcRuntimeEvent.Type.READ_EVENT,
                WORKER,
                () -> runWorker(LeftoverSupport::parkedRead));
    }

    /** Pins the stated limit of {@link #ownAssertionIsOffered} on an event of main. */
    @Test
    void assertionOfAReportingStrategyOnMainIsOffered() {
        ownAssertionIsOffered(
                JmcRuntimeEvent.Type.READ_EVENT, MAIN, LeftoverSupport::parkedRead);
    }

    /** Pins the stated limit of {@link #ownAssertionIsOffered} on the first event of main. */
    @Test
    void assertionOfAReportingStrategyOnTheStartOfMainIsOffered() {
        ownAssertionIsOffered(JmcRuntimeEvent.Type.START_EVENT, MAIN, () -> {});
    }

    /** The check of a worker that throws {@code failure}, under the given strategy. */
    private static Throwable workerThrows(Reporting s, Throwable failure) {
        return LeftoverSupport.runCheck(
                3,
                s,
                i ->
                        runWorker(
                                () -> {
                                    if (i == 0) {
                                        TaskFailureOutcomeTest.<RuntimeException>sneakyThrow(
                                                failure);
                                    }
                                }));
    }

    /** An error that is no failed assertion is not offered: it fails the check at once. */
    @Test
    void otherErrorOfTheWorkerIsNotOffered() {
        Throwable error = new Error("of the worker");
        Reporting s = new Reporting(true);
        assertSame(error, failureOfWorker(workerThrows(s, error), 0));
        assertEquals(List.of(), s.offered, "offered to the strategy");
        assertEquals(0, s.iteration, "the last iteration");
    }

    /** The strategy takes the assertion over; the check goes on, and the strategy holds it. */
    @Test
    void assertionOfTheWorkerIsLeftToTheStrategyThatTakesIt() {
        Throwable error = new AssertionError("of the worker");
        Reporting s = new Reporting(true);
        assertNull(workerThrows(s, error), "the check failed");
        assertEquals(1, s.offered.size(), "failures offered");
        assertSame(error, s.offered.get(0));
        assertEquals(2, s.iteration, "the last iteration");
    }

    /** The strategy declines the assertion: the check fails with it. */
    @Test
    void assertionOfTheWorkerThatTheStrategyDeclinesFailsTheCheck() {
        Throwable error = new AssertionError("of the worker");
        Reporting s = new Reporting(false);
        assertSame(error, failureOfWorker(workerThrows(s, error), 0));
        assertEquals(1, s.offered.size(), "failures offered");
    }

    /**
     * The worker runs {@code body} and is joined; main then throws {@code ofMain}. The strategy
     * is offered that assertion first.
     */
    private static Throwable bothFail(Reporting s, Runnable body, AssertionError ofMain) {
        return LeftoverSupport.runCheck(
                1,
                s,
                i -> {
                    runWorker(body);
                    throw ofMain;
                });
    }

    /** The strategy may drop what it takes over, so the worker's assertion is offered as well. */
    @Test
    void bothAssertionsAreOfferedIfTheStrategyTakesMains() {
        AssertionError ofMain = new AssertionError("of main");
        AssertionError ofWorker = new AssertionError("of the worker");
        Reporting s = new Reporting(true);
        Throwable result =
                bothFail(
                        s,
                        () -> {
                            throw ofWorker;
                        },
                        ofMain);
        assertNull(result, "the check failed");
        assertEquals(2, s.offered.size(), "failures offered");
        assertSame(ofMain, s.offered.get(0));
        assertSame(ofWorker, s.offered.get(1));
    }

    /** The strategy takes main's assertion; the worker's other error is reported at once. */
    @Test
    void otherErrorOfTheWorkerIsReportedIfTheStrategyTakesMainsAssertion() {
        Error ofWorker = new Error("of the worker");
        AssertionError ofMain = new AssertionError("of main");
        Reporting s = new Reporting(true);
        Throwable result =
                bothFail(
                        s,
                        () -> {
                            throw ofWorker;
                        },
                        ofMain);
        assertSame(ofWorker, failureOfWorker(result, 0));
        assertEquals(1, s.offered.size(), "failures offered");
        assertSame(ofMain, s.offered.get(0));
    }

    /** The same for an operation of the worker that the strategy refused. */
    @Test
    void refusalOfTheWorkerIsReportedIfTheStrategyTakesMainsAssertion() {
        AssertionError ofMain = new AssertionError("of main");
        Reporting s = new Reporting(true);
        Throwable result = bothFail(s, TaskFailureOutcomeTest::attemptsLock, ofMain);
        assertInstanceOf(JmcUnsupportedEventException.class, failureOfWorker(result, 0));
        assertEquals(1, s.offered.size(), "failures offered");
    }

    /** The strategy declines main's assertion: the checker reports it, and it alone. */
    @Test
    void assertionOfMainIsReportedAloneIfTheStrategyDeclinesIt() {
        AssertionError ofMain = new AssertionError("of main");
        Reporting s = new Reporting(false);
        Throwable result = bothFail(s, TaskFailureOutcomeTest::throwsError, ofMain);
        assertInstanceOf(JmcCheckerException.class, result, "the end of the check");
        assertSame(ofMain, result.getCause());
        assertEquals(1, s.offered.size(), "failures offered");
    }

    // Subclasses of the halts are exceptions of the program: they end their thread only.

    /** A halt of a class of the program; each of its methods counts the call and throws. */
    private static final class OwnExecutionHalt extends HaltExecutionException {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Creates an error halt. */
        OwnExecutionHalt() {
            super(Type.PROGRAM_ERROR, "halt");
        }

        /** Counts a call and returns what the method throws. */
        private RuntimeException called() {
            calls.incrementAndGet();
            return new IllegalStateException("called");
        }

        @Override
        public Type getType() {
            throw called();
        }

        @Override
        public boolean isReexecutionNeeded() {
            throw called();
        }

        @Override
        public synchronized Throwable getCause() {
            throw called();
        }

        @Override
        public String getMessage() {
            throw called();
        }
    }

    /** The same for a halt of a task. */
    private static final class OwnTaskHalt extends HaltTaskException {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Creates a halt of the worker. */
        OwnTaskHalt() {
            super(WORKER, Type.BLOCKED);
        }

        /** Counts a call and returns what the method throws. */
        private RuntimeException called() {
            calls.incrementAndGet();
            return new IllegalStateException("called");
        }

        @Override
        public boolean isBlocked() {
            throw called();
        }

        @Override
        public synchronized Throwable getCause() {
            throw called();
        }

        @Override
        public String getMessage() {
            throw called();
        }
    }

    /** A worker that throws {@code exception} does not fail the check. */
    private static void passesWithWorkerThrowing(RuntimeException exception) {
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        new Prescribed(),
                        i ->
                                runWorker(
                                        () -> {
                                            throw exception;
                                        }));
        assertNull(result, "the check failed");
    }

    /** The thread that ends does not ask the program's halt of the execution. */
    @Test
    void ownExecutionHaltOfTheWorkerPassesWithoutACall() {
        OwnExecutionHalt halt = new OwnExecutionHalt();
        passesWithWorkerThrowing(halt);
        assertEquals(0, halt.calls.get(), "calls of its methods");
    }

    /** The thread that ends does not ask the program's halt of a task. */
    @Test
    void ownTaskHaltOfTheWorkerPassesWithoutACall() {
        OwnTaskHalt halt = new OwnTaskHalt();
        passesWithWorkerThrowing(halt);
        assertEquals(0, halt.calls.get(), "calls of its methods");
    }

    /** Nor is either asked as the cause of a plain exception. */
    @Test
    void wrappedOwnHaltsOfTheWorkerPassWithoutACall() {
        OwnExecutionHalt execution = new OwnExecutionHalt();
        OwnTaskHalt task = new OwnTaskHalt();
        passesWithWorkerThrowing(new RuntimeException("wrapped", execution));
        passesWithWorkerThrowing(new RuntimeException("wrapped", task));
        assertEquals(0, execution.calls.get() + task.calls.get(), "calls of their methods");
    }

    // A strategy answers an event with an object of a subclass of a halt: an exception like any
    // other, no stop. Each method of the subclasses here counts its calls and throws, so a count
    // of zero also covers methods that do not return.

    /**
     * The strategy answers the read of the worker; its {@code finally} block throws an error. The
     * failure of the strategy comes first, so it is the one reported.
     */
    private static void answerIsReportedBeforeAnError(RuntimeException answer) {
        AssertionError error = new AssertionError("of the finally block");
        Prescribed s = new Prescribed();
        answer(s, JmcRuntimeEvent.Type.READ_EVENT, WORKER, answer);
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        s,
                        i ->
                                runWorker(
                                        () -> {
                                            try {
                                                LeftoverSupport.parkedRead();
                                            } finally {
                                                TaskFailureOutcomeTest
                                                        .<RuntimeException>sneakyThrow(error);
                                            }
                                        }));
        Throwable reported = failureOfWorker(result, 0);
        assertEquals(HaltExecutionException.class, reported.getClass());
        assertSame(answer, reported.getCause());
    }

    /** A subclass of the halt of a task does not stop the worker, it is a failure. */
    @Test
    void errorAfterASubclassOfATaskHaltFailsTheCheck() {
        OwnTaskHalt answer = new OwnTaskHalt();
        answerIsReportedBeforeAnError(answer);
        assertEquals(0, answer.calls.get(), "calls of its methods");
    }

    /** A subclass of the halt of the execution does not stop the worker, it is a failure. */
    @Test
    void errorAfterASubclassOfAnExecutionHaltFailsTheCheck() {
        OwnExecutionHalt answer = new OwnExecutionHalt();
        answerIsReportedBeforeAnError(answer);
        assertEquals(0, answer.calls.get(), "calls of its methods");
    }

    /** As every exception of a strategy, the answer arrives as the cause of an error halt. */
    private static void isReportedAsAnError(RuntimeException answer) {
        Throwable cause = failureOfWorker(readOfWorkerAnsweredWith(answer), 0);
        assertEquals(HaltExecutionException.class, cause.getClass());
        assertSame(answer, cause.getCause());
    }

    /** The strategy failed on the event of the worker, so the check fails. */
    @Test
    void subclassOfATaskHaltAsAnswerFailsTheCheck() {
        OwnTaskHalt answer = new OwnTaskHalt();
        isReportedAsAnError(answer);
        assertEquals(0, answer.calls.get(), "calls of its methods");
    }

    /** The same for a subclass of the halt of the execution. */
    @Test
    void subclassOfAnExecutionHaltAsAnswerFailsTheCheck() {
        OwnExecutionHalt answer = new OwnExecutionHalt();
        isReportedAsAnError(answer);
        assertEquals(0, answer.calls.get(), "calls of its methods");
    }

    /** The check fails with an error halt caused by the answer, none of whose methods is called. */
    private static void failsWithoutACall(
            JmcRuntimeEvent.Type type, RuntimeException answer, AtomicInteger calls) {
        Throwable cause = causeOnEventOfWorker(type, answer);
        assertEquals(HaltExecutionException.class, cause.getClass());
        assertSame(answer, cause.getCause());
        assertEquals(0, calls.get(), "calls of the methods of the answer");
    }

    /** The answer to the start of the worker is a subclass of the halt of a task. */
    @Test
    void subclassOfATaskHaltOnTheStartOfTheWorkerFailsTheCheck() {
        OwnTaskHalt answer = new OwnTaskHalt();
        failsWithoutACall(JmcRuntimeEvent.Type.START_EVENT, answer, answer.calls);
    }

    /** The answer to the end of the worker is a subclass of the halt of a task. */
    @Test
    void subclassOfATaskHaltOnTheEndOfTheWorkerFailsTheCheck() {
        OwnTaskHalt answer = new OwnTaskHalt();
        failsWithoutACall(JmcRuntimeEvent.Type.FINISH_EVENT, answer, answer.calls);
    }

    /** The answer to the start of the worker is a subclass of the halt of the execution. */
    @Test
    void subclassOfAnExecutionHaltOnTheStartOfTheWorkerFailsTheCheck() {
        OwnExecutionHalt answer = new OwnExecutionHalt();
        failsWithoutACall(JmcRuntimeEvent.Type.START_EVENT, answer, answer.calls);
    }

    /** The answer to the end of the worker is a subclass of the halt of the execution. */
    @Test
    void subclassOfAnExecutionHaltOnTheEndOfTheWorkerFailsTheCheck() {
        OwnExecutionHalt answer = new OwnExecutionHalt();
        failsWithoutACall(JmcRuntimeEvent.Type.FINISH_EVENT, answer, answer.calls);
    }

    // The program interrupts the worker while it waits for its turn: that is no stop.

    /**
     * Main interrupts the worker, which is parked at a read, and lets it end before it goes on:
     * the interrupted worker runs beside main, out of the control of the scheduler.
     */
    private static Throwable workerInterrupted(Runnable read) {
        Prescribed s = new Prescribed();
        return LeftoverSupport.runCheck(
                1,
                s,
                i -> {
                    JmcThread worker =
                            new JmcThread(
                                    () -> {
                                        s.preferMain = true;
                                        read.run();
                                    });
                    worker.start();
                    worker.interrupt();
                    assertTrue(LeftoverSupport.joinBounded(worker), "the worker has not ended");
                });
    }

    /** The worker goes on after the interrupt and fails an assertion. */
    @Test
    void errorAfterAnInterruptFailsTheCheck() {
        AssertionError error = new AssertionError("of the worker");
        Throwable result =
                workerInterrupted(
                        () -> {
                            try {
                                LeftoverSupport.parkedRead();
                            } catch (RuntimeException interrupted) {
                                throw error;
                            }
                        });
        assertSame(error, failureOfWorker(result, 0));
    }

    /** What the worker would have done after the read is not checked, so the check fails. */
    @Test
    void interruptThatEndsTheWorkerFailsTheCheck() {
        Throwable cause =
                failureOfWorker(workerInterrupted(LeftoverSupport::parkedRead), 0);
        assertEquals(HaltExecutionException.class, cause.getClass());
        assertInstanceOf(InterruptedException.class, cause.getCause());
    }

    // The runtime stops the worker; what the worker throws on its way out is no failure.

    /** What the {@code finally} block of a stopped worker does. */
    private static void throwsError() {
        throw new AssertionError("of the finally block");
    }

    /** Attempts a lock; without an answer of the strategy that is refused. */
    private static void attemptsLock() {
        Question.LOCK_ATTEMPT.ask();
    }

    /**
     * The strategy ends the first execution while the worker is stopped at a read, or as {@code
     * answer} says; the {@code finally} block of the worker then runs {@code onTheWayOut}.
     */
    private static void passesWithWorkerStoppedBy(
            Step step, RuntimeException answer, Runnable onTheWayOut) {
        Prescribed s = new Prescribed();
        AtomicInteger stopped = new AtomicInteger();
        s.onEvent =
                event -> {
                    if (answer != null && event.getType() == JmcRuntimeEvent.Type.READ_EVENT) {
                        throw answer;
                    }
                };
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        s,
                        i ->
                                runWorker(
                                        () -> {
                                            boolean ended = false;
                                            try {
                                                s.step = i == 0 ? step : null;
                                                LeftoverSupport.parkedRead();
                                                ended = true;
                                            } finally {
                                                if (!ended) {
                                                    stopped.incrementAndGet();
                                                    onTheWayOut.run();
                                                }
                                            }
                                        }));
        assertNull(result, "the check failed");
        assertEquals(1, stopped.get(), "workers stopped");
    }

    /** The strategy chooses to halt the worker, which then throws an error. */
    @Test
    void workerBlockedByAChoiceThenErrorPasses() {
        passesWithWorkerStoppedBy(
                Step.BLOCK_WORKER, null, TaskFailureOutcomeTest::throwsError);
    }

    /** The strategy chooses to halt the worker, which then attempts a lock. */
    @Test
    void workerBlockedByAChoiceThenLockAttemptPasses() {
        passesWithWorkerStoppedBy(
                Step.BLOCK_WORKER, null, TaskFailureOutcomeTest::attemptsLock);
    }

    /** The halt that the strategy chooses is no failure itself. */
    @Test
    void workerBlockedByAChoicePasses() {
        passesWithWorkerStoppedBy(Step.BLOCK_WORKER, null, () -> {});
    }

    /** The event is answered by a halt; the worker then throws an error. */
    @Test
    void workerHaltedAtItsEventThenErrorPasses() {
        passesWithWorkerStoppedBy(
                null, HaltTaskException.blocked(WORKER), TaskFailureOutcomeTest::throwsError);
    }

    /** The event is answered by a halt; the worker then attempts a lock. */
    @Test
    void workerHaltedAtItsEventThenLockAttemptPasses() {
        passesWithWorkerStoppedBy(
                null, HaltTaskException.blocked(WORKER), TaskFailureOutcomeTest::attemptsLock);
    }

    /** The event is answered by the request; the worker then throws an error. */
    @Test
    void workerToldOfANewExecutionAtItsEventThenErrorPasses() {
        passesWithWorkerStoppedBy(
                null,
                HaltExecutionException.reexecutionNeeded(),
                TaskFailureOutcomeTest::throwsError);
    }

    /** All tasks are stopped; the worker then throws an error. */
    @Test
    void workerStoppedForANewExecutionThenErrorPasses() {
        passesWithWorkerStoppedBy(
                Step.NEW_EXECUTION, null, TaskFailureOutcomeTest::throwsError);
    }

    /** The question of a stopped task has no answer, but no strategy has refused it. */
    @Test
    void workerStoppedForANewExecutionThenLockAttemptPasses() {
        passesWithWorkerStoppedBy(
                Step.NEW_EXECUTION, null, TaskFailureOutcomeTest::attemptsLock);
    }

    /** The halt of the task, passed on by the strategy inside a plain exception. */
    private static RuntimeException wrappedTaskHalt() {
        return new RuntimeException(HaltTaskException.blocked(WORKER));
    }

    /** The request for a new execution, passed on in the same way. */
    private static RuntimeException wrappedNewExecution() {
        return new RuntimeException(HaltExecutionException.reexecutionNeeded());
    }

    /** The wrapped halt itself is no failure. */
    @Test
    void workerHaltedByAWrappedHaltPasses() {
        passesWithWorkerStoppedBy(null, wrappedTaskHalt(), () -> {});
    }

    /** Nor is an error thrown after it. */
    @Test
    void workerHaltedByAWrappedHaltThenErrorPasses() {
        passesWithWorkerStoppedBy(null, wrappedTaskHalt(), TaskFailureOutcomeTest::throwsError);
    }

    /** Nor is a refusal after it. */
    @Test
    void workerHaltedByAWrappedHaltThenLockAttemptPasses() {
        passesWithWorkerStoppedBy(null, wrappedTaskHalt(), TaskFailureOutcomeTest::attemptsLock);
    }

    /** The wrapped request for a new execution itself is no failure. */
    @Test
    void workerToldOfANewExecutionByAWrappedHaltPasses() {
        passesWithWorkerStoppedBy(null, wrappedNewExecution(), () -> {});
    }

    /** Nor is an error thrown after it. */
    @Test
    void workerToldOfANewExecutionByAWrappedHaltThenErrorPasses() {
        passesWithWorkerStoppedBy(
                null, wrappedNewExecution(), TaskFailureOutcomeTest::throwsError);
    }

    /** Nor is a refusal after it. */
    @Test
    void workerToldOfANewExecutionByAWrappedHaltThenLockAttemptPasses() {
        passesWithWorkerStoppedBy(
                null, wrappedNewExecution(), TaskFailureOutcomeTest::attemptsLock);
    }

    /**
     * The scheduler stops all tasks, and the stopped worker starts another thread on its way
     * out. That thread has not been told to stop, but its events reach no strategy.
     */
    private static void passesWithThreadStartedOnTheWayOut(Runnable body) {
        AtomicInteger ran = new AtomicInteger();
        passesWithWorkerStoppedBy(
                Step.NEW_EXECUTION,
                null,
                () ->
                        new JmcThread(
                                        () -> {
                                            ran.incrementAndGet();
                                            body.run();
                                        })
                                .start());
        assertEquals(1, ran.get(), "threads started on the way out");
    }

    /** The thread attempts a lock and gets no answer. */
    @Test
    @Disabled(
            "A lock attempt of a thread started by a task that is being stopped waits for the turn"
                    + " of that task, which waits for the thread: the check does not end.")
    void threadStartedByAStoppedWorkerThenLockAttemptPasses() {
        passesWithThreadStartedOnTheWayOut(TaskFailureOutcomeTest::attemptsLock);
    }

    /** The thread fails an assertion. */
    @Test
    void threadStartedByAStoppedWorkerThenErrorPasses() {
        passesWithThreadStartedOnTheWayOut(TaskFailureOutcomeTest::throwsError);
    }

    /** Main returns in each of three iterations while the worker is parked at a read. */
    private static void passesWithWorkerParkedAtTheEnd(Runnable onTheWayOut) {
        Prescribed s = new Prescribed();
        AtomicInteger stopped = new AtomicInteger();
        ConcurrentLinkedQueue<Thread> workers = new ConcurrentLinkedQueue<>();
        Throwable result =
                LeftoverSupport.runCheck(
                        3,
                        s,
                        i -> {
                            JmcThread worker =
                                    new JmcThread(
                                            () -> {
                                                try {
                                                    s.preferMain = true;
                                                    LeftoverSupport.parkedRead();
                                                } finally {
                                                    stopped.incrementAndGet();
                                                    onTheWayOut.run();
                                                }
                                            });
                            workers.add(worker);
                            worker.start();
                        });
        assertNull(result, "the check failed");
        for (Thread worker : workers) {
            assertTrue(LeftoverSupport.joinBounded(worker), "a worker has not ended");
        }
        assertEquals(3, stopped.get(), "workers stopped");
    }

    /** The worker outlives its iteration and then throws an error. */
    @Test
    void workerParkedAtTheEndThenErrorPasses() {
        passesWithWorkerParkedAtTheEnd(TaskFailureOutcomeTest::throwsError);
    }

    /** The worker outlives its iteration and then attempts a lock. */
    @Test
    void workerParkedAtTheEndThenLockAttemptPasses() {
        passesWithWorkerParkedAtTheEnd(TaskFailureOutcomeTest::attemptsLock);
    }

    // The worker fails, and the iteration ends in another way than by the return of main.

    /** The strategy takes the step after the worker has failed, in the first iteration. */
    private static Throwable workerFailsBefore(Step step, Throwable failure) {
        Prescribed s = new Prescribed();
        s.onEvent =
                event -> {
                    if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT
                            && event.getTaskId() == WORKER
                            && s.iteration == 0) {
                        s.step = step;
                    }
                };
        return LeftoverSupport.runCheck(
                1,
                s,
                i ->
                        runWorker(
                                () -> {
                                    if (i == 0) {
                                        TaskFailureOutcomeTest.<RuntimeException>sneakyThrow(
                                                failure);
                                    }
                                }));
    }

    /** An error of the worker is reported although the execution is repeated. */
    @Test
    void failureBeforeANewExecutionFailsTheCheck() {
        Throwable error = new AssertionError("of the worker");
        assertSame(error, failureOfWorker(workerFailsBefore(Step.NEW_EXECUTION, error), 0));
    }

    /** The same for a refused operation of the worker. */
    @Test
    void refusalBeforeANewExecutionFailsTheCheck() {
        Throwable refusal =
                new JmcUnsupportedEventException(JmcRuntimeEvent.Type.READ_EVENT, "the test");
        assertSame(refusal, failureOfWorker(workerFailsBefore(Step.NEW_EXECUTION, refusal), 0));
    }

    /** An error of the worker is reported although main is halted. */
    @Test
    void failureBeforeMainIsBlockedFailsTheCheck() {
        Throwable error = new AssertionError("of the worker");
        assertSame(error, failureOfWorker(workerFailsBefore(Step.BLOCK_MAIN, error), 0));
    }

    /** The request for a new execution is the answer to the finish event of main. */
    @Test
    void failureBeforeANewExecutionAtTheEndOfMainFailsTheCheck() {
        Throwable error = new AssertionError("of the worker");
        Prescribed s = new Prescribed();
        s.onEvent =
                event -> {
                    if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT
                            && event.getTaskId() == MAIN
                            && s.iteration == 0) {
                        throw HaltExecutionException.reexecutionNeeded();
                    }
                };
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        s,
                        i ->
                                runWorker(
                                        () -> {
                                            if (i == 0) {
                                                throw (AssertionError) error;
                                            }
                                        }));
        assertSame(error, failureOfWorker(result, 0));
    }

    /** The message names the iteration of the failure, which is not the first one here. */
    @Test
    void failureInALaterIterationNamesIt() {
        Throwable error = new AssertionError("of the worker");
        Throwable result =
                LeftoverSupport.runCheck(
                        5,
                        new Prescribed(),
                        i ->
                                runWorker(
                                        () -> {
                                            if (i == 3) {
                                                throw (AssertionError) error;
                                            }
                                        }));
        assertSame(error, failureOfWorker(result, 3));
    }

    // Main fails too: its failure is the one reported.

    /** Main fails on its event: its failure is the one reported. */
    @Test
    void strategyErrorOnMainIsReportedInPlaceOfTheWorkers() {
        Throwable ofMain = new IllegalStateException("on an event of main");
        Prescribed s = new Prescribed();
        s.onEvent =
                event -> {
                    if (event.getType() == JmcRuntimeEvent.Type.READ_EVENT) {
                        throw (IllegalStateException) ofMain;
                    }
                };
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        s,
                        i -> {
                            runWorker(TaskFailureOutcomeTest::throwsError);
                            LeftoverSupport.parkedRead();
                        });
        assertInstanceOf(JmcCheckerException.class, result);
        assertSame(ofMain, result.getCause());
    }

    // Main ends the checking itself, with a halt of the checker.

    /**
     * The worker runs {@code body} and is joined; main then throws the halt, in the first of
     * three iterations.
     */
    private static Throwable mainHaltsTheChecker(
            Prescribed s, Runnable body, HaltCheckerException halt) {
        return LeftoverSupport.runCheck(
                3,
                s,
                i -> {
                    runWorker(body);
                    throw halt;
                });
    }

    /** Main did not fail, so the check fails with the error of the worker, and reports it. */
    private static void failureBeforeAHaltIsReported(HaltCheckerException halt) {
        AssertionError error = new AssertionError("of the worker");
        Prescribed s = new Prescribed();
        Throwable result =
                mainHaltsTheChecker(
                        s,
                        () -> {
                            throw error;
                        },
                        halt);
        assertSame(error, failureOfWorker(result, 0));
        String reported = String.valueOf(s.report.getErrorMessage());
        assertTrue(
                reported.contains(
                        "Task 2 failed in iteration 0: java.lang.AssertionError: of the worker"),
                "reported: " + reported);
    }

    /** The halt says that the checking is done. */
    @Test
    void failureBeforeAnOkHaltOfTheCheckerIsReported() {
        failureBeforeAHaltIsReported(HaltCheckerException.ok());
    }

    /** The halt says that the checking is out of time. */
    @Test
    void failureBeforeATimeoutHaltOfTheCheckerIsReported() {
        failureBeforeAHaltIsReported(HaltCheckerException.timeout());
    }

    /** Nobody fails: the halt ends the checking in the first iteration, without a failure. */
    private static void haltAloneEndsTheCheck(HaltCheckerException halt) {
        Prescribed s = new Prescribed();
        assertNull(mainHaltsTheChecker(s, () -> {}, halt), "the check failed");
        assertEquals(0, s.iteration, "the last iteration");
    }

    /** The halt that says that the checking is done. */
    @Test
    void okHaltOfTheCheckerAloneEndsTheCheck() {
        haltAloneEndsTheCheck(HaltCheckerException.ok());
    }

    /** The halt that says that the checking is out of time. */
    @Test
    void timeoutHaltOfTheCheckerAloneEndsTheCheck() {
        haltAloneEndsTheCheck(HaltCheckerException.timeout());
    }

    /** An error halt is the failure reported; the failure of the worker is only logged. */
    @Test
    void errorHaltOfTheCheckerIsReportedInPlaceOfTheWorkers() {
        Prescribed s = new Prescribed();
        Logger logger = (Logger) LogManager.getLogger(JmcModelChecker.class);
        ReplayOfTaskFailureTest.ErrorCapture capture =
                new ReplayOfTaskFailureTest.ErrorCapture();
        capture.start();
        logger.addAppender(capture);
        Throwable result;
        try {
            result =
                    mainHaltsTheChecker(
                            s,
                            TaskFailureOutcomeTest::throwsError,
                            HaltCheckerException.error("of the checker"));
        } finally {
            logger.removeAppender(capture);
            capture.stop();
        }
        assertInstanceOf(JmcCheckerException.class, result, "the end of the check");
        assertEquals("of the checker", result.getMessage());
        assertTrue(!s.report.getErrorMessage().contains("Task 2"), "the worker is reported");
        long logged =
                capture.errors.stream()
                        .filter(m -> m.startsWith("Task 2 failed in iteration 0: "))
                        .count();
        assertEquals(1, logged, "log: " + capture.errors);
    }

    /** Main throws an exception: its failure is the one reported. */
    @Test
    void exceptionOfMainIsReportedInPlaceOfTheWorkers() {
        IllegalStateException ofMain = new IllegalStateException("of main");
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        new Prescribed(),
                        i -> {
                            runWorker(TaskFailureOutcomeTest::throwsError);
                            throw ofMain;
                        });
        assertInstanceOf(JmcCheckerException.class, result);
        assertSame(ofMain, result.getCause());
    }

    // A thread object whose run method main calls itself.

    /** Main runs the body inline and keeps an error that it catches in {@code caught}. */
    private static Throwable inline(Runnable body, AtomicReference<Throwable> caught) {
        return LeftoverSupport.runCheck(
                1,
                new Prescribed(),
                i -> {
                    try {
                        new JmcThread(body).run();
                    } catch (AssertionError e) {
                        caught.set(e);
                    }
                });
    }

    /** The caller of the run method gets no exception, so the record is needed. */
    @Test
    void refusalInAnInlineRunFailsTheCheck() {
        AtomicReference<Throwable> caught = new AtomicReference<>();
        Throwable result = inline(TaskFailureOutcomeTest::attemptsLock, caught);
        assertInstanceOf(JmcUnsupportedEventException.class, failureOfWorker(result, 0));
        assertNull(caught.get(), "main caught an error");
    }

    /** The caller of the run method gets the error and catches it, as in Java. */
    @Test
    void caughtErrorOfAnInlineRunPasses() {
        AtomicReference<Throwable> caught = new AtomicReference<>();
        assertNull(inline(TaskFailureOutcomeTest::throwsError, caught), "the check failed");
        assertInstanceOf(AssertionError.class, caught.get(), "what main caught");
    }

    /**
     * Main runs a thread object inline, the strategy throws {@code ofStrategy} on this event of
     * that task, and main catches what it gets.
     *
     * @param fails whether the check fails nevertheless
     * @return what main caught
     */
    private static Throwable caughtOnEventOfAnInlineRun(
            JmcRuntimeEvent.Type type, Throwable ofStrategy, boolean fails) {
        AtomicReference<Throwable> caught = new AtomicReference<>();
        Prescribed s = new Prescribed();
        answer(s, type, WORKER, ofStrategy);
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        s,
                        i -> {
                            try {
                                new JmcThread(() -> {}).run();
                            } catch (Throwable e) {
                                caught.set(e);
                            }
                        });
        assertNotNull(caught.get(), "main caught nothing");
        if (fails) {
            assertSame(caught.get(), failureOfWorker(result, 0));
        } else {
            assertNull(result, "the check failed");
        }
        return caught.get();
    }

    /** The caller gets the very error thrown on the start of the task. */
    @Test
    void caughtErrorOnTheStartOfAnInlineRunPasses() {
        Throwable error = new AssertionError("of the strategy");
        assertSame(error, caughtOnEventOfAnInlineRun(JmcRuntimeEvent.Type.START_EVENT, error, false));
    }

    /** The caller gets the very error thrown on the end of the task. */
    @Test
    void caughtErrorOnTheEndOfAnInlineRunPasses() {
        Throwable error = new AssertionError("of the strategy");
        assertSame(error, caughtOnEventOfAnInlineRun(JmcRuntimeEvent.Type.FINISH_EVENT, error, false));
    }

    /** The caller gets an exception on the start of the task in a halt. The check fails with it. */
    @Test
    void caughtExceptionOnTheStartOfAnInlineRunFailsTheCheck() {
        Throwable ofStrategy = new IllegalStateException("of the strategy");
        Throwable caught =
                caughtOnEventOfAnInlineRun(JmcRuntimeEvent.Type.START_EVENT, ofStrategy, true);
        assertEquals(HaltExecutionException.class, caught.getClass());
        assertSame(ofStrategy, caught.getCause());
    }

    /** The caller gets an exception on the end of the task in a halt. The check fails with it. */
    @Test
    void caughtExceptionOnTheEndOfAnInlineRunFailsTheCheck() {
        Throwable ofStrategy = new IllegalStateException("of the strategy");
        Throwable caught =
                caughtOnEventOfAnInlineRun(JmcRuntimeEvent.Type.FINISH_EVENT, ofStrategy, true);
        assertEquals(HaltExecutionException.class, caught.getClass());
        assertSame(ofStrategy, caught.getCause());
    }

    /** The error reaches the end of main: it is a failure of main. */
    @Test
    void uncaughtErrorOfAnInlineRunIsAFailureOfMain() {
        AssertionError error = new AssertionError("of the body");
        Throwable result =
                LeftoverSupport.runCheck(
                        1,
                        new Prescribed(),
                        i ->
                                new JmcThread(
                                                () -> {
                                                    throw error;
                                                })
                                        .run());
        assertInstanceOf(JmcCheckerException.class, result);
        assertTrue(
                result.getMessage().startsWith("Assertion error in iteration 0"),
                "message: " + result.getMessage());
        assertSame(error, result.getCause());
    }

    // Questions that need an answer of the strategy.

    /** {@code refusal} is the refusal of the question. */
    private static void isRefused(Question question, Throwable refusal) {
        assertEquals(
                question.event,
                assertInstanceOf(JmcUnsupportedEventException.class, refusal).type());
    }

    /** Without an answer the question is refused, for the worker and for main. */
    private static void noAnswerOnWorker(Question question) {
        Throwable result =
                LeftoverSupport.runCheck(1, new Prescribed(), i -> runWorker(question::ask));
        isRefused(question, failureOfWorker(result, 0));
    }

    /** As {@link #noAnswerOnWorker}, asked by main. */
    private static void noAnswerOnMain(Question question) {
        Throwable result =
                LeftoverSupport.runCheck(1, new Prescribed(), i -> question.ask());
        assertInstanceOf(JmcCheckerException.class, result);
        isRefused(question, result.getCause());
    }

    /** The answer of the strategy is the result, for the worker and for main. */
    private static void answered(Question question) {
        for (boolean answer : new boolean[] {true, false}) {
            for (boolean onMain : new boolean[] {true, false}) {
                AtomicReference<Boolean> got = new AtomicReference<>();
                Prescribed s = new Prescribed();
                s.answer = answer;
                BooleanSupplier ask = question::ask;
                Runnable body = () -> got.set(ask.getAsBoolean());
                Throwable result =
                        LeftoverSupport.runCheck(
                                1,
                                s,
                                i -> {
                                    if (onMain) {
                                        body.run();
                                    } else {
                                        runWorker(body);
                                    }
                                });
                assertNull(result, "the check failed");
                assertEquals(answer, got.get(), "the result");
            }
        }
    }

    /** Without an answer, an attempt to take a lock by the worker is refused. */
    @Test
    void lockAttemptWithoutAnswerOnWorkerIsRefused() {
        noAnswerOnWorker(Question.LOCK_ATTEMPT);
    }

    /** Without an answer, an attempt to take a lock by main is refused. */
    @Test
    void lockAttemptWithoutAnswerOnMainIsRefused() {
        noAnswerOnMain(Question.LOCK_ATTEMPT);
    }

    /** The answer of the strategy to an attempt to take a lock is the result. */
    @Test
    void lockAttemptGetsTheAnswer() {
        answered(Question.LOCK_ATTEMPT);
    }

    /** Without an answer, a timed attempt to take a lock by the worker is refused. */
    @Test
    void fairLockAttemptWithoutAnswerOnWorkerIsRefused() {
        noAnswerOnWorker(Question.FAIR_LOCK_ATTEMPT);
    }

    /** Without an answer, a timed attempt to take a lock by main is refused. */
    @Test
    void fairLockAttemptWithoutAnswerOnMainIsRefused() {
        noAnswerOnMain(Question.FAIR_LOCK_ATTEMPT);
    }

    /** The answer of the strategy to a timed attempt to take a lock is the result. */
    @Test
    void fairLockAttemptGetsTheAnswer() {
        answered(Question.FAIR_LOCK_ATTEMPT);
    }

    /** Without an answer, the question whether a lock is taken by the worker is refused. */
    @Test
    void isLockedWithoutAnswerOnWorkerIsRefused() {
        noAnswerOnWorker(Question.IS_LOCKED);
    }

    /** Without an answer, the question whether a lock is taken by main is refused. */
    @Test
    void isLockedWithoutAnswerOnMainIsRefused() {
        noAnswerOnMain(Question.IS_LOCKED);
    }

    /** The answer of the strategy to the question whether a lock is taken is the result. */
    @Test
    void isLockedGetsTheAnswer() {
        answered(Question.IS_LOCKED);
    }

    /** Without an answer, the question whether the task holds a lock by the worker is refused. */
    @Test
    void isLockOwnerWithoutAnswerOnWorkerIsRefused() {
        noAnswerOnWorker(Question.IS_LOCK_OWNER);
    }

    /** Without an answer, the question whether the task holds a lock by main is refused. */
    @Test
    void isLockOwnerWithoutAnswerOnMainIsRefused() {
        noAnswerOnMain(Question.IS_LOCK_OWNER);
    }

    /** The answer of the strategy to the question whether the task holds a lock is the result. */
    @Test
    void isLockOwnerGetsTheAnswer() {
        answered(Question.IS_LOCK_OWNER);
    }

    /** Without an answer, the question whether a formula holds by the worker is refused. */
    @Test
    void formulaWithoutAnswerOnWorkerIsRefused() {
        noAnswerOnWorker(Question.FORMULA);
    }

    /** Without an answer, the question whether a formula holds by main is refused. */
    @Test
    void formulaWithoutAnswerOnMainIsRefused() {
        noAnswerOnMain(Question.FORMULA);
    }

    /** The answer of the strategy to the question whether a formula holds is the result. */
    @Test
    void formulaGetsTheAnswer() {
        answered(Question.FORMULA);
    }
}
