package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.strategies.JmcInvalidStrategyException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * What the end of a thread other than main, a worker, means for the check:
 *
 * <ul>
 *   <li>an {@link Error} that ends the worker fails the check: {@link JmcCheckerException} with
 *       the message {@code "Task <id> failed in iteration <n>: ..."} and the error as its cause;
 *   <li>an operation that the strategy refuses, if the refusal ends the worker, fails the check
 *       in the same way, with the {@link JmcUnsupportedEventException} as the cause;
 *   <li>so does an error of the strategy on an event of the worker;
 *   <li>a call that JMC does not model is refused before it is made, under every strategy: the
 *       check fails with the message {@code "not supported: <call>"} and a {@link
 *       JmcUnsupportedFeatureException} as the cause;
 *   <li>trust refuses {@code tryLock()}, {@code isLocked()} and {@code isHeldByCurrentThread()}
 *       of a lock in the same way, with {@code " under trust"} at the end of the message, also if
 *       the program catches what the call throws;
 *   <li>any other exception ends the worker as in Java: the other threads go on and the check
 *       passes, also when an error or the refusal of an operation by the strategy is the cause
 *       of the exception;
 *   <li>a halt by the runtime is no failure, nor is anything the worker throws after it.
 * </ul>
 *
 * <p>A failure of main in the same iteration is reported in place of the worker's.
 */
@JmcIgnoreInstrumentation
public class WorkerFailureEndsCheckTest {

    /** Iterations under random and pct; trust ends by itself. */
    private static final int ITERATIONS = 50;

    /** The time limit of a check. */
    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** The name of the timed lock attempt, which JMC does not model. */
    private static final String TIMED_LOCK =
            "java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)";

    /** The name of the refused lock attempt without a time under trust. */
    private static final String LOCK_ATTEMPT_TRUST =
            "java.util.concurrent.locks.ReentrantLock.tryLock() under trust";

    /** The name of the refused question whether a lock is taken under trust. */
    private static final String IS_LOCKED_TRUST =
            "java.util.concurrent.locks.ReentrantLock.isLocked() under trust";

    /** The name of the refused question whether the calling thread holds a lock under trust. */
    private static final String IS_HELD_TRUST =
            "java.util.concurrent.locks.ReentrantLock.isHeldByCurrentThread() under trust";

    /** An error of which nothing can be asked. */
    @JmcIgnoreInstrumentation
    static final class UnreadableError extends Error {
        @Override
        public String getMessage() {
            throw new IllegalStateException("no message");
        }

        @Override
        public String toString() {
            throw new IllegalStateException("no text");
        }
    }

    /** An exception of which nothing can be asked. */
    @JmcIgnoreInstrumentation
    static final class UnreadableException extends RuntimeException {
        @Override
        public String getMessage() {
            throw new IllegalStateException("no message");
        }

        @Override
        public String toString() {
            throw new IllegalStateException("no text");
        }
    }

    /** An error of a class of its own. */
    @JmcIgnoreInstrumentation
    static final class CustomError extends Error {
        /** Creates the error with a message. */
        CustomError(String message) {
            super(message);
        }
    }

    /** The configuration of a check: the policy FIFO is read by the trust strategies only. */
    private static JmcCheckerConfiguration.Builder configuration(String strategy) {
        return new JmcCheckerConfiguration.Builder()
                .strategyType(strategy)
                .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                .numIterations(ITERATIONS)
                .seed(1L);
    }

    /** The checker of a check with {@link #configuration}. */
    private static JmcModelChecker checker(String strategy) throws Exception {
        return new JmcModelChecker(configuration(strategy).build());
    }

    /** The program is created inside the run, as its instrumented code needs it. */
    private static JmcFunctionalTestTarget target(Consumer<WorkerFailureEndsCheckProgram> body) {
        return new JmcFunctionalTestTarget(
                "worker-failure", () -> body.accept(new WorkerFailureEndsCheckProgram()));
    }

    /** Runs a check of the program with the strategy, within {@link #LIMIT}. */
    private static JmcModelCheckerReport check(
            String strategy, Consumer<WorkerFailureEndsCheckProgram> body) throws Exception {
        return check(checker(strategy), body);
    }

    /** Runs a check of the program with the checker, within {@link #LIMIT}. */
    private static JmcModelCheckerReport check(
            JmcModelChecker checker, Consumer<WorkerFailureEndsCheckProgram> body) {
        return assertTimeoutPreemptively(LIMIT, () -> checker.check(target(body)));
    }

    /** The check passes, and under random and pct after all its iterations. */
    private static JmcModelCheckerReport passes(
            String strategy, Consumer<WorkerFailureEndsCheckProgram> body) throws Exception {
        JmcModelCheckerReport report = check(strategy, body);
        if (strategy.equals("trust")) {
            assertTrue(report.getTotalIterations() > 0, "no execution");
        } else {
            assertEquals(ITERATIONS, report.getTotalIterations(), "iterations");
        }
        return report;
    }

    /**
     * The worker ends with the exception, and the check passes. In every execution main comes
     * back from the join of the worker, and a thread started after that runs to its end. The
     * joins order all accesses, so the program has one execution under trust.
     */
    private static void endsOnlyItsThread(String strategy, Throwable exception)
            throws Exception {
        int[] wentOn = new int[1];
        JmcModelCheckerReport report =
                passes(
                        strategy,
                        p -> p.workerThrowsAndOthersGoOn(exception, () -> wentOn[0]++));
        int executions = strategy.equals("trust") ? 1 : ITERATIONS;
        assertEquals(executions, report.getTotalIterations(), "executions");
        assertEquals(executions, wentOn[0], "executions in which the others went on");
    }

    /** The check fails with the failure of a worker; returns the cause. */
    private static Throwable failureOfWorker(
            String strategy, Consumer<WorkerFailureEndsCheckProgram> body) {
        return failureOfWorker(() -> check(strategy, body)).getCause();
    }

    /** The check fails with the failure of a worker; returns what it ended with. */
    private static JmcCheckerException failureOfWorker(Executable check) {
        JmcCheckerException thrown = assertThrows(JmcCheckerException.class, check);
        String message = thrown.getMessage();
        assertTrue(
                message.matches("(?s)Task \\d+ failed in iteration \\d+: .*"),
                "message: " + message);
        return thrown;
    }

    /** The check fails with the very object that the worker throws. */
    private static void reports(String strategy, Throwable failure) {
        Throwable cause = failureOfWorker(strategy, p -> p.workerThrows(failure));
        assertTrue(cause == failure, "the cause is not the throwable of the worker");
    }

    /** The check fails with the assertion of the worker, which main joins or not. */
    private static void reportsAssertion(String strategy, boolean joined) {
        Throwable cause = failureOfWorker(strategy, p -> p.workerAssertionFails(joined));
        assertEquals(AssertionError.class, cause.getClass());
        assertEquals("worker assertion", cause.getMessage());
    }

    /** The check fails with the refusal of the call that JMC does not model, and nothing else. */
    private static void refusesCall(
            String strategy, String call, Consumer<WorkerFailureEndsCheckProgram> body) {
        refusesCall(call, () -> check(strategy, body));
    }

    /** The check fails with the refusal of the call, and nothing else. */
    private static void refusesCall(String call, Executable check) {
        JmcCheckerException thrown = assertThrows(JmcCheckerException.class, check);
        assertEquals("not supported: " + call, thrown.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getCause().getClass());
    }

    /** The check fails with the refusal of the event by the strategy as the cause. */
    private static void reportsRefusal(
            String strategy,
            JmcRuntimeEvent.Type event,
            Consumer<WorkerFailureEndsCheckProgram> body) {
        Throwable cause = failureOfWorker(strategy, body);
        assertEquals(JmcUnsupportedEventException.class, cause.getClass());
        assertEquals(event, ((JmcUnsupportedEventException) cause).type());
    }

    // An assertion of the worker, which main joins.

    /** Main joins the worker, whose assertion fails; strategy random. */
    @Test
    public void joinedAssertionRandom() {
        reportsAssertion("random", true);
    }

    /** Main joins the worker, whose assertion fails; strategy pct. */
    @Test
    public void joinedAssertionPct() {
        reportsAssertion("pct", true);
    }

    /** Main joins the worker, whose assertion fails; strategy trust. */
    @Test
    public void joinedAssertionTrust() {
        reportsAssertion("trust", true);
    }

    // The same without a join: random and pct run the worker in some of their iterations.

    /** Main does not join the worker, whose assertion fails; strategy random. */
    @Test
    public void unjoinedAssertionRandom() {
        reportsAssertion("random", false);
    }

    /** Main does not join the worker, whose assertion fails; strategy pct. */
    @Test
    public void unjoinedAssertionPct() {
        reportsAssertion("pct", false);
    }

    /**
     * With the policy LIFO trust runs the worker before main goes on, so its assertion fails
     * before main ends. No such row for FIFO: there main ends first, the worker does not run,
     * and trust explores no further execution for a thread that is not joined.
     */
    @Test
    public void unjoinedAssertionTrust() throws Exception {
        JmcModelChecker checker = lifo();
        Throwable cause =
                failureOfWorker(() -> check(checker, p -> p.workerAssertionFails(false)))
                        .getCause();
        assertEquals(AssertionError.class, cause.getClass());
        assertEquals("worker assertion", cause.getMessage());
    }

    // Exceptions that are no errors end the worker and nothing else.

    /** An unchecked exception ends only its thread; strategy random. */
    @Test
    public void runtimeExceptionRandom() throws Exception {
        endsOnlyItsThread("random", new IllegalArgumentException("of the worker"));
    }

    /** An unchecked exception ends only its thread; strategy pct. */
    @Test
    public void runtimeExceptionPct() throws Exception {
        endsOnlyItsThread("pct", new IllegalArgumentException("of the worker"));
    }

    /** An unchecked exception ends only its thread; strategy trust. */
    @Test
    public void runtimeExceptionTrust() throws Exception {
        endsOnlyItsThread("trust", new IllegalArgumentException("of the worker"));
    }

    /** A checked exception ends only its thread; strategy random. */
    @Test
    public void checkedExceptionRandom() throws Exception {
        endsOnlyItsThread("random", new IOException("of the worker"));
    }

    /** A checked exception ends only its thread; strategy pct. */
    @Test
    public void checkedExceptionPct() throws Exception {
        endsOnlyItsThread("pct", new IOException("of the worker"));
    }

    /** A checked exception ends only its thread; strategy trust. */
    @Test
    public void checkedExceptionTrust() throws Exception {
        endsOnlyItsThread("trust", new IOException("of the worker"));
    }

    // Such an exception is none of the check either if an error is its cause.

    /** The worker throws an exception that an assertion error has caused. */
    private static void causedByAssertion(String strategy) throws Exception {
        endsOnlyItsThread(
                strategy, new RuntimeException("outer", new AssertionError("inner")));
    }

    /** An assertion error that the program has wrapped is no failure; strategy random. */
    @Test
    public void exceptionCausedByAssertionRandom() throws Exception {
        causedByAssertion("random");
    }

    /** An assertion error that the program has wrapped is no failure; strategy pct. */
    @Test
    public void exceptionCausedByAssertionPct() throws Exception {
        causedByAssertion("pct");
    }

    /** An assertion error that the program has wrapped is no failure; strategy trust. */
    @Test
    public void exceptionCausedByAssertionTrust() throws Exception {
        causedByAssertion("trust");
    }

    // Errors other than a failed assertion.

    /** An error of a class of the program is reported; strategy random. */
    @Test
    public void customErrorRandom() {
        reports("random", new CustomError("of the worker"));
    }

    /** An error of a class of the program is reported; strategy pct. */
    @Test
    public void customErrorPct() {
        reports("pct", new CustomError("of the worker"));
    }

    /** An error of a class of the program is reported; strategy trust. */
    @Test
    public void customErrorTrust() {
        reports("trust", new CustomError("of the worker"));
    }

    /** An error of the virtual machine is reported; strategy random. */
    @Test
    public void stackOverflowErrorRandom() {
        reports("random", new StackOverflowError("of the worker"));
    }

    /** An error of the virtual machine is reported; strategy pct. */
    @Test
    public void stackOverflowErrorPct() {
        reports("pct", new StackOverflowError("of the worker"));
    }

    /** An error of the virtual machine is reported; strategy trust. */
    @Test
    public void stackOverflowErrorTrust() {
        reports("trust", new StackOverflowError("of the worker"));
    }

    // Linkage errors thrown by the program.

    /** A linkage error thrown by the program is reported; strategy random. */
    @Test
    public void thrownLinkageErrorRandom() {
        reports("random", new NoSuchFieldError("of the worker"));
    }

    /** A linkage error thrown by the program is reported; strategy pct. */
    @Test
    public void thrownLinkageErrorPct() {
        reports("pct", new NoSuchFieldError("of the worker"));
    }

    /** A linkage error thrown by the program is reported; strategy trust. */
    @Test
    public void thrownLinkageErrorTrust() {
        reports("trust", new NoSuchFieldError("of the worker"));
    }

    // Calls that JMC does not model: they are refused under every strategy, on main and on a
    // worker.

    /** The worker calls {@code AtomicInteger.lazySet}: the call is refused. */
    private static void refusesLazySet(String strategy) {
        refusesCall(
                strategy,
                "java.util.concurrent.atomic.AtomicInteger.lazySet(int)",
                WorkerFailureEndsCheckProgram::workerCallsLazySet);
    }

    /** The call of {@code lazySet} is refused; strategy random. */
    @Test
    public void lazySetRandom() {
        refusesLazySet("random");
    }

    /** The call of {@code lazySet} is refused; strategy pct. */
    @Test
    public void lazySetPct() {
        refusesLazySet("pct");
    }

    /** The call of {@code lazySet} is refused; strategy trust. */
    @Test
    public void lazySetTrust() {
        refusesLazySet("trust");
    }

    /** The worker attempts a lock with a time: the call is refused, and the attempt never made. */
    private static void refusesTimedLockAttempt(String strategy) {
        int[] locked = new int[1];
        refusesCall(strategy, TIMED_LOCK, p -> p.workerAttemptsLock(true, () -> locked[0]++));
        assertEquals(0, locked[0], "successful attempts");
    }

    /** The timed lock attempt of the worker is refused; strategy random. */
    @Test
    public void timedLockAttemptRandom() {
        refusesTimedLockAttempt("random");
    }

    /** The timed lock attempt of the worker is refused; strategy trust. */
    @Test
    public void timedLockAttemptTrust() {
        refusesTimedLockAttempt("trust");
    }

    /** The timed lock attempt of main is refused; strategy trust. */
    @Test
    public void timedLockAttemptOfMainTrust() {
        refusesCall("trust", TIMED_LOCK, p -> mainAttemptsLock(p, true));
    }

    // The strategy trust has no event for a lock attempt or for a question about a lock: the call
    // is refused before any event, wherever the program makes it.

    /** Under trust the attempt of the worker to take a lock is refused. */
    @Test
    public void lockAttemptTrust() {
        refusesCall("trust", LOCK_ATTEMPT_TRUST, p -> p.workerAttemptsLock(false, () -> {}));
    }

    /** Under trust the question of the worker whether a lock is taken is refused. */
    @Test
    public void isLockedTrust() {
        refusesCall(
                "trust", IS_LOCKED_TRUST, WorkerFailureEndsCheckProgram::workerAsksWhetherLocked);
    }

    /** Under trust the question of the worker whether it holds a lock is refused. */
    @Test
    public void isHeldByCurrentThreadTrust() {
        refusesCall(
                "trust",
                IS_HELD_TRUST,
                WorkerFailureEndsCheckProgram::workerAsksWhetherItHoldsTheLock);
    }

    /**
     * The worker catches what the refused lock attempt throws and ends by an exception of its
     * own, which has the refusal as its cause: the check fails with the refusal all the same.
     */
    @Test
    public void wrappedRefusalTrust() {
        refusesCall(
                "trust",
                LOCK_ATTEMPT_TRUST,
                WorkerFailureEndsCheckProgram::workerWrapsWhatLockAttemptThrows);
    }

    /** Lets main attempt a lock; no interrupt is expected. */
    private static void mainAttemptsLock(WorkerFailureEndsCheckProgram program, boolean timed) {
        try {
            program.mainAttemptsLock(timed);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Under trust the attempt of main to take a lock is refused. */
    @Test
    public void lockAttemptOfMainTrust() {
        refusesCall("trust", LOCK_ATTEMPT_TRUST, p -> mainAttemptsLock(p, false));
    }

    /** Under trust the question of main whether a lock is taken is refused. */
    @Test
    public void isLockedOfMainTrust() {
        refusesCall(
                "trust", IS_LOCKED_TRUST, WorkerFailureEndsCheckProgram::mainAsksWhetherLocked);
    }

    /** Under trust the question of main whether it holds a lock is refused. */
    @Test
    public void isHeldByCurrentThreadOfMainTrust() {
        refusesCall(
                "trust",
                IS_HELD_TRUST,
                WorkerFailureEndsCheckProgram::mainAsksWhetherItHoldsTheLock);
    }

    // The strategy trust refuses the event of a choice of the message-passing API.

    /** Trust refuses the choice of the worker: the check fails with that. */
    @Test
    public void choiceTrust() {
        reportsRefusal(
                "trust",
                JmcRuntimeEvent.Type.ND_EVENT,
                WorkerFailureEndsCheckProgram::workerChooses);
    }

    /** Trust refuses the choice of main: the check fails with that as an exception of main. */
    @Test
    public void choiceOfMainTrust() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check("trust", WorkerFailureEndsCheckProgram::mainChooses));
        assertEquals(JmcUnsupportedEventException.class, thrown.getCause().getClass());
        assertEquals(
                JmcRuntimeEvent.Type.ND_EVENT,
                ((JmcUnsupportedEventException) thrown.getCause()).type());
    }

    /**
     * The worker catches what the refused choice throws and ends by an exception of its own: the
     * check passes, as the refusal of an event counts only if the worker ends by it.
     */
    @Test
    public void wrappedRefusalOfAChoicePassesTrust() throws Exception {
        passes("trust", WorkerFailureEndsCheckProgram::workerWrapsWhatChoiceThrows);
    }

    /**
     * Limit: the refusal of an event is an exception like any other for the program. A worker
     * that catches it does not end by it, so the check passes, although the strategy has not
     * explored what follows a choice that is answered.
     */
    @Test
    public void caughtRefusalOfAChoicePassesTrust() throws Exception {
        int[] caught = new int[1];
        JmcModelCheckerReport report =
                passes("trust", p -> p.workerCatchesWhatChoiceThrows(() -> caught[0]++));
        assertEquals(report.getTotalIterations(), caught[0], "refusals caught");
    }

    // Main calls the run method of a thread object itself. The policy LIFO runs the task of that
    // object, not main, which is not waiting for a turn.

    /** A checker of the strategy trust that runs the youngest task that can run. */
    private static JmcModelChecker lifo() throws Exception {
        return new JmcModelChecker(
                configuration("trust")
                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.LIFO)
                        .build());
    }

    /** Main runs the thread object itself; the refusal of the lock attempt in it is reported. */
    @Test
    public void refusalInAnInlineRunTrust() throws Exception {
        JmcModelChecker checker = lifo();
        refusesCall(
                LOCK_ATTEMPT_TRUST,
                () -> check(checker, WorkerFailureEndsCheckProgram::inlineRunAttemptsLock));
    }

    /**
     * Main runs the thread object itself, whose choice trust refuses. The run method passes no
     * exception on to main; the refusal is reported as the failure of the task of that object.
     */
    @Test
    public void refusedChoiceInAnInlineRunTrust() throws Exception {
        JmcModelChecker checker = lifo();
        Throwable cause =
                failureOfWorker(
                                () ->
                                        check(
                                                checker,
                                                WorkerFailureEndsCheckProgram::inlineRunChooses))
                        .getCause();
        assertEquals(JmcUnsupportedEventException.class, cause.getClass());
        assertEquals(
                JmcRuntimeEvent.Type.ND_EVENT, ((JmcUnsupportedEventException) cause).type());
    }

    /** Main runs the thread object itself and catches its error. */
    @Test
    public void caughtErrorOfAnInlineRunPassesTrust() throws Exception {
        int[] caught = new int[1];
        check(lifo(), p -> p.inlineRunFailsAndMainCatches(() -> caught[0]++));
        assertEquals(1, caught[0], "errors caught by main");
    }

    /** The worker catches what the refused lock attempt throws: the check still fails with it. */
    @Test
    public void caughtRefusalTrust() {
        int[] caught = new int[1];
        refusesCall(
                "trust",
                LOCK_ATTEMPT_TRUST,
                p -> p.workerCatchesWhatLockAttemptThrows(() -> caught[0]++));
        assertEquals(1, caught[0], "refusals caught");
    }

    // The strategy random answers a lock attempt; the lock is free in every iteration.

    /** The strategy random answers an attempt to take a lock: the worker takes it. */
    @Test
    public void lockAttemptRandom() throws Exception {
        int[] locked = new int[1];
        passes("random", p -> p.workerAttemptsLock(false, () -> locked[0]++));
        assertEquals(ITERATIONS, locked[0], "successful attempts");
    }

    /** The strategy random answers whether a lock is taken. */
    @Test
    public void isLockedRandom() throws Exception {
        int[] right = new int[1];
        passes("random", p -> p.workerAsksBeforeAndAfterUnlock(() -> right[0]++));
        assertEquals(ITERATIONS, right[0], "iterations with the right answers");
    }

    // The strategies that track the holder of each lock answer the question whether the calling
    // thread holds a lock.

    /** The worker gets the right answers in every iteration, and the check passes. */
    private static void answersWhetherHeld(String strategy) throws Exception {
        int[] right = new int[1];
        passes(strategy, p -> p.workerAsksWhetherItHoldsItsLock(() -> right[0]++));
        assertEquals(ITERATIONS, right[0], "iterations with the right answers");
    }

    /** The strategy random answers whether the worker holds a lock. */
    @Test
    public void isHeldByCurrentThreadRandom() throws Exception {
        answersWhetherHeld("random");
    }

    /** The strategy pct answers whether the worker holds a lock. */
    @Test
    public void isHeldByCurrentThreadPct() throws Exception {
        answersWhetherHeld("pct");
    }

    /** The strategy fair-pct answers whether the worker holds a lock. */
    @Test
    public void isHeldByCurrentThreadFairPct() throws Exception {
        answersWhetherHeld("fair-pct");
    }

    // The text of a failure runs no code of the program.

    /** The report has the class and the message of the error. */
    @Test
    public void messageOfAnAssertionIsReportedRandom() {
        String message =
                failureOfWorker(
                                () -> check("random", p -> p.workerThrows(new AssertionError("x"))))
                        .getMessage();
        assertTrue(message.endsWith(": java.lang.AssertionError: x"), "message: " + message);
    }

    /** The report has the class alone if the program overrides the message. */
    @Test
    public void errorWithItsOwnTextIsReportedByItsClassRandom() {
        String message =
                failureOfWorker(
                                () -> check("random", p -> p.workerThrows(new UnreadableError())))
                        .getMessage();
        assertTrue(
                message.endsWith(": " + UnreadableError.class.getName()), "message: " + message);
    }

    /** An error whose text cannot be read is reported. */
    @Test
    public void errorWithoutTextRandom() {
        reports("random", new UnreadableError());
    }

    /** An exception whose text cannot be read ends only its thread. */
    @Test
    public void exceptionWithoutTextRandom() throws Exception {
        endsOnlyItsThread("random", new UnreadableException());
    }

    /** The text of the error would read a shared field: it is not asked for. */
    @Test
    public void errorWhoseTextReadsAFieldRandom() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "random",
                                        WorkerFailureEndsCheckProgram
                                                ::workerErrorTextReadsField));
        // The cause is not asked for its text: that would read the field outside a check.
        assertEquals(
                WorkerFailureEndsCheckProgram.ReadingError.class, thrown.getCause().getClass());
        String message = thrown.getMessage();
        assertTrue(
                message.endsWith(
                        ": " + WorkerFailureEndsCheckProgram.ReadingError.class.getName()),
                "message: " + message);
    }

    /** The text of the exception would read a shared field: it is not asked for. */
    @Test
    public void exceptionWhoseTextReadsAFieldRandom() throws Exception {
        passes("random", WorkerFailureEndsCheckProgram::workerExceptionTextReadsField);
    }

    // Workers that do not fail.

    /** The worker catches its own exception, and the check passes. */
    private static void passesWithCaughtException(String strategy) throws Exception {
        boolean[] caught = new boolean[1];
        passes(strategy, p -> p.workerCatchesItsException(caught));
        assertTrue(caught[0], "the worker did not catch its exception");
    }

    /** An exception that the worker catches has no effect; strategy random. */
    @Test
    public void caughtExceptionRandom() throws Exception {
        passesWithCaughtException("random");
    }

    /** An exception that the worker catches has no effect; strategy pct. */
    @Test
    public void caughtExceptionPct() throws Exception {
        passesWithCaughtException("pct");
    }

    /** An exception that the worker catches has no effect; strategy trust. */
    @Test
    public void caughtExceptionTrust() throws Exception {
        passesWithCaughtException("trust");
    }

    /** The worker catches its own error, and the check passes. */
    private static void passesWithCaughtError(String strategy) throws Exception {
        boolean[] caught = new boolean[1];
        passes(strategy, p -> p.workerCatchesItsError(caught));
        assertTrue(caught[0], "the worker did not catch its error");
    }

    /** An error that the worker catches is no failure; strategy random. */
    @Test
    public void caughtErrorRandom() throws Exception {
        passesWithCaughtError("random");
    }

    /** An error that the worker catches is no failure; strategy pct. */
    @Test
    public void caughtErrorPct() throws Exception {
        passesWithCaughtError("pct");
    }

    /** An error that the worker catches is no failure; strategy trust. */
    @Test
    public void caughtErrorTrust() throws Exception {
        passesWithCaughtError("trust");
    }

    /** A worker that ends normally does not fail the check under random. */
    @Test
    public void normalEndRandom() throws Exception {
        passes("random", WorkerFailureEndsCheckProgram::workerEndsNormally);
    }

    /** A worker that ends normally does not fail the check under pct. */
    @Test
    public void normalEndPct() throws Exception {
        passes("pct", WorkerFailureEndsCheckProgram::workerEndsNormally);
    }

    /** A worker that ends normally does not fail the check under trust. */
    @Test
    public void normalEndTrust() throws Exception {
        passes("trust", WorkerFailureEndsCheckProgram::workerEndsNormally);
    }

    // Workers that the runtime halts.

    /**
     * The check passes, and in at least one of its executions the worker was stopped at the lock
     * that main holds. The policy of trust is LIFO: the worker goes to the lock before main ends.
     *
     * @param body the program; it runs its second argument in the worker when that is stopped
     */
    private static void passesWithWorkerStopped(
            String strategy, BiConsumer<WorkerFailureEndsCheckProgram, Runnable> body)
            throws Exception {
        CountDownLatch stopped = new CountDownLatch(1);
        boolean trust = strategy.equals("trust");
        JmcModelCheckerReport report =
                check(
                        trust ? lifo() : checker(strategy),
                        p -> body.accept(p, stopped::countDown));
        assertEquals(trust ? 1 : ITERATIONS, report.getTotalIterations(), "executions");
        // The worker leaves after the end of its iteration, beside the checker.
        assertTrue(stopped.await(10, TimeUnit.SECONDS), "no worker was stopped at the lock");
    }

    /** A worker stopped at the end of the iteration is no failure under random. */
    @Test
    public void stoppedAtTheEndRandom() throws Exception {
        passesWithWorkerStopped(
                "random", (p, stopped) -> p.workerStoppedAtTheEnd(false, stopped));
    }

    /** A worker stopped at the end of the iteration is no failure under pct. */
    @Test
    public void stoppedAtTheEndPct() throws Exception {
        passesWithWorkerStopped(
                "pct", (p, stopped) -> p.workerStoppedAtTheEnd(false, stopped));
    }

    /** A worker stopped at the end of the iteration is no failure under trust. */
    @Test
    public void stoppedAtTheEndTrust() throws Exception {
        passesWithWorkerStopped(
                "trust", (p, stopped) -> p.workerStoppedAtTheEnd(false, stopped));
    }

    /** What a worker throws after its iteration has ended is no failure of any iteration. */
    @Test
    public void stoppedAtTheEndAndWrappedRandom() throws Exception {
        passesWithWorkerStopped(
                "random", (p, stopped) -> p.workerStoppedAtTheEnd(true, stopped));
    }

    /** The {@code finally} block of the stopped worker throws an error. */
    private static void passesWithErrorOnTheWayOut(String strategy) throws Exception {
        AssertionError error = new AssertionError("of the finally block");
        passesWithWorkerStopped(
                strategy, (p, stopped) -> p.workerStoppedAtTheEndThenFinally(error, stopped));
    }

    /** An error of the {@code finally} block is no failure under random. */
    @Test
    public void stoppedAtTheEndThenFinallyThrowsErrorPassesRandom() throws Exception {
        passesWithErrorOnTheWayOut("random");
    }

    /** An error of the {@code finally} block is no failure under pct. */
    @Test
    public void stoppedAtTheEndThenFinallyThrowsErrorPassesPct() throws Exception {
        passesWithErrorOnTheWayOut("pct");
    }

    /** An error of the {@code finally} block is no failure under trust. */
    @Test
    public void stoppedAtTheEndThenFinallyThrowsErrorPassesTrust() throws Exception {
        passesWithErrorOnTheWayOut("trust");
    }

    /** A refused lock attempt on the way out is no failure under random. */
    @Test
    public void stoppedAtTheEndThenFinallyAttemptsLockPassesRandom() throws Exception {
        passesWithWorkerStopped(
                "random", (p, stopped) -> p.workerStoppedAtTheEndThenFinally(null, stopped));
    }

    /** A refused lock attempt on the way out is no failure under pct. */
    @Test
    public void stoppedAtTheEndThenFinallyAttemptsLockPassesPct() throws Exception {
        passesWithWorkerStopped(
                "pct", (p, stopped) -> p.workerStoppedAtTheEndThenFinally(null, stopped));
    }

    /** A refused lock attempt on the way out is no failure under trust. */
    @Test
    public void stoppedAtTheEndThenFinallyAttemptsLockPassesTrust() throws Exception {
        passesWithWorkerStopped(
                "trust", (p, stopped) -> p.workerStoppedAtTheEndThenFinally(null, stopped));
    }

    /** A false assumption halts the worker; that is no failure. */
    @Test
    public void haltedByAssumptionRandom() throws Exception {
        passes("random", WorkerFailureEndsCheckProgram::workerHaltedByAssumption);
    }

    /** An exception that a worker throws only because it was halted is no failure. */
    @Test
    public void haltedByAssumptionAndWrappedRandom() throws Exception {
        passes("random", WorkerFailureEndsCheckProgram::workerWrapsHaltOfAssumption);
    }

    /** An error by which a worker passes on its halt is no failure either. */
    @Test
    public void haltedByAssumptionAndWrappedInErrorRandom() throws Exception {
        passes("random", WorkerFailureEndsCheckProgram::workerWrapsHaltOfAssumptionInError);
    }

    /** The halted worker throws an exception on its way out. */
    @Test
    public void haltedByAssumptionThenFinallyThrowsExceptionRandom() throws Exception {
        IllegalStateException exception = new IllegalStateException("of the finally block");
        passes("random", p -> p.workerThrowsAfterHaltOfAssumption(exception));
    }

    /**
     * The false assumption has ended this execution for the worker. What a {@code finally} block
     * throws after that is not a behaviour of the program.
     */
    @Test
    public void haltedByAssumptionThenFinallyThrowsErrorPassesRandom() throws Exception {
        AssertionError error = new AssertionError("of the finally block");
        passes("random", p -> p.workerThrowsAfterHaltOfAssumption(error));
    }

    // The worker fails, and the iteration ends in another way than by the return of main.

    /** The worker fails, then a false assumption halts main. */
    @Test
    public void failureBeforeMainIsHaltedRandom() {
        Error error = new CustomError("of the worker");
        assertSame(error, failureOfWorker("random", p -> p.workerThrowsAndMainIsHalted(error)));
    }

    // These strategies stop and repeat executions while they estimate. The workers fail in every
    // execution, so the check fails, whichever way its first execution ends.

    /** The check fails with the assertion of one of two racing workers. */
    private static void reportsRacingWorkers(String strategy, boolean written) {
        Throwable cause = failureOfWorker(strategy, p -> p.racingWorkersFail(written));
        assertEquals(AssertionError.class, cause.getClass());
        assertEquals("worker assertion", cause.getMessage());
    }

    /** One of two racing workers fails its assertion and is reported; strategy trust-estimation. */
    @Test
    public void racingWorkersTrustEstimation() {
        reportsRacingWorkers("trust-estimation", false);
    }

    /**
     * One of two racing workers fails its assertion and is reported; strategy wg-trust-estimation.
     */
    @Test
    public void racingWorkersWgTrustEstimation() {
        reportsRacingWorkers("wg-trust-estimation", false);
    }

    /** One of two racing workers fails its assertion and is reported; strategy testor. */
    @Test
    public void racingWorkersTestor() {
        reportsRacingWorkers("testor", false);
    }

    /** One of two racing workers fails its assertion and is reported; strategy fair-pct. */
    @Test
    public void racingWorkersFairPct() {
        reportsRacingWorkers("fair-pct", false);
    }

    /** Main has written the field: pestor takes a read of a field only after a write of it. */
    @Test
    public void racingWorkersPestor() {
        reportsRacingWorkers("pestor", true);
    }

    /**
     * Pestor fails on a read of a field that no event has written. Each worker begins with such
     * a read, so none reaches its assertion; the check fails with the error of the strategy.
     * This holds only while the strategy rejects such reads.
     */
    @Test
    public void readOfAnUnwrittenFieldPestor() {
        Throwable cause = failureOfWorker("pestor", p -> p.racingWorkersFail(false));
        assertEquals(HaltExecutionException.class, cause.getClass());
        assertTrue(cause.getCause() != null, "the error of the strategy is not the cause");
    }

    /** The strategy takes a read of a field only after a write of it, as pestor does. */
    @Test
    public void racingWorkersAbsDagEstimation() {
        reportsRacingWorkers("abs-dag-estimation", true);
    }

    /** Main starts all workers before it joins one, as this strategy requires. */
    @Test
    public void racingWorkersFjPestor() {
        reportsRacingWorkers("fj-pestor", true);
    }

    /** The strategy for message passing also runs threads that share memory. */
    @Test
    public void racingWorkersMpRandom() {
        reportsRacingWorkers("mp-random", false);
    }

    /** A checker of the strategy random whose explored graphs are counted. */
    private static JmcModelChecker coverage() throws Exception {
        MeasureGraphCoverageStrategyConfig measure =
                MeasureGraphCoverageStrategyConfig.builder()
                        .recordPerIteration()
                        .recordPath("build/test-results/worker-failure-coverage")
                        .build();
        return new JmcModelChecker(
                configuration("random")
                        .strategyConstructor(
                                c ->
                                        new MeasureGraphCoverageStrategy(
                                                new RandomSchedulingStrategy(
                                                        c.getSeed(), c.getReportPath()),
                                                measure))
                        .build());
    }

    /** The wrapper of another strategy passes the failure on. */
    @Test
    public void racingWorkersGraphCoverage() throws Exception {
        JmcModelChecker checker = coverage();
        Throwable cause =
                failureOfWorker(() -> check(checker, p -> p.racingWorkersFail(true))).getCause();
        assertEquals(AssertionError.class, cause.getClass());
        assertEquals("worker assertion", cause.getMessage());
    }

    // The same workers without a failure: the check passes.

    /** Both workers reach their ends in each of the iterations, and the check passes. */
    private static void racingWorkersPass(JmcModelChecker checker) {
        AtomicInteger ends = new AtomicInteger();
        JmcModelCheckerReport report =
                check(checker, p -> p.racingWorkers(true, ends::incrementAndGet));
        assertEquals(ITERATIONS, report.getTotalIterations(), "iterations");
        assertEquals(2 * ITERATIONS, ends.get(), "ends of workers");
    }

    /** Racing workers without a failure pass under fair-pct. */
    @Test
    public void racingWorkersPassFairPct() throws Exception {
        racingWorkersPass(checker("fair-pct"));
    }

    /** Racing workers without a failure pass under mp-random. */
    @Test
    public void racingWorkersPassMpRandom() throws Exception {
        racingWorkersPass(checker("mp-random"));
    }

    /** Racing workers without a failure pass under pestor. */
    @Test
    public void racingWorkersPassPestor() throws Exception {
        racingWorkersPass(checker("pestor"));
    }

    /** Racing workers without a failure pass under abs-dag-estimation. */
    @Test
    public void racingWorkersPassAbsDagEstimation() throws Exception {
        racingWorkersPass(checker("abs-dag-estimation"));
    }

    /** Racing workers without a failure pass under fj-pestor. */
    @Test
    public void racingWorkersPassFjPestor() throws Exception {
        racingWorkersPass(checker("fj-pestor"));
    }

    /** Racing workers without a failure pass under the measuring wrapper of random. */
    @Test
    public void racingWorkersPassGraphCoverage() throws Exception {
        racingWorkersPass(coverage());
    }

    /**
     * These strategies stop the workers of some executions, so the ends are not counted. A
     * stopped worker starts a thread that makes a choice: that choice has no answer, and it is
     * no failure either.
     *
     * @return how many workers were stopped
     */
    private static int stoppedWorkersPass(String strategy) throws Exception {
        AtomicInteger stopped = new AtomicInteger();
        check(strategy, p -> p.stoppedWorkersStartAThread(stopped::incrementAndGet));
        return stopped.get();
    }

    /** The estimator picks at random; 50 estimates without a stop are practically excluded. */
    @Test
    @Disabled(
            "A choice of a thread started by a task that is being stopped waits for the turn"
                    + " of that task, which waits for the thread: the check does not end.")
    public void stoppedWorkersStartAThreadTrustEstimation() throws Exception {
        assertTrue(stoppedWorkersPass("trust-estimation") > 0, "no worker was stopped");
    }

    /** The same under wg-trust-estimation. */
    @Test
    @Disabled(
            "A choice of a thread started by a task that is being stopped waits for the turn"
                    + " of that task, which waits for the thread: the check does not end.")
    public void stoppedWorkersStartAThreadWgTrustEstimation() throws Exception {
        assertTrue(stoppedWorkersPass("wg-trust-estimation") > 0, "no worker was stopped");
    }

    /** The same under testor. */
    @Test
    @Disabled(
            "A choice of a thread started by a task that is being stopped waits for the turn"
                    + " of that task, which waits for the thread: the check does not end.")
    public void stoppedWorkersStartAThreadTestor() throws Exception {
        assertTrue(stoppedWorkersPass("testor") > 0, "no worker was stopped");
    }

    /** The worker fails in the iteration with this index only, and is reported for it. */
    private static void reportsIteration(String strategy, int index) {
        Error error = new CustomError("of the worker");
        int[] runs = new int[1];
        JmcCheckerException thrown =
                failureOfWorker(
                        () ->
                                check(
                                        strategy,
                                        p -> {
                                            if (runs[0]++ == index) {
                                                p.workerThrows(error);
                                            } else {
                                                p.workerEndsNormally();
                                            }
                                        }));
        assertSame(error, thrown.getCause());
        assertTrue(
                thrown.getMessage().contains(" failed in iteration " + index + ": "),
                "message: " + thrown.getMessage());
        assertEquals(index + 1, runs[0], "iterations run");
    }

    /** The worker fails in the third iteration only; strategy random. */
    @Test
    public void laterIterationRandom() {
        reportsIteration("random", 2);
    }

    /** The worker fails in the third iteration only; strategy pct. */
    @Test
    public void laterIterationPct() {
        reportsIteration("pct", 2);
    }

    /** The worker fails in the last iteration only; strategy random. */
    @Test
    public void lastIterationRandom() {
        reportsIteration("random", ITERATIONS - 1);
    }

    /** The worker fails in the last iteration only; strategy pct. */
    @Test
    public void lastIterationPct() {
        reportsIteration("pct", ITERATIONS - 1);
    }

    /** A checker whose time is up when its first iteration ends. */
    private static JmcModelChecker shortTime(String strategy) throws Exception {
        return new JmcModelChecker(
                configuration(strategy).timeout(Duration.ofMillis(1)).build());
    }

    /** Lets at least 20 ms pass, on a clock that no schedule depends on. */
    private static void outlastTheTime() {
        long end = System.nanoTime() + 20_000_000L;
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }

    /** The worker fails in an iteration that outlasts the time limit: the failure is reported. */
    private static void reportsWorkerInPlaceOfTimeLimit(String strategy) throws Exception {
        JmcModelChecker checker = shortTime(strategy);
        Error error = new CustomError("of the worker");
        JmcCheckerException thrown =
                failureOfWorker(
                        () ->
                                check(
                                        checker,
                                        p -> {
                                            p.workerThrows(error);
                                            outlastTheTime();
                                        }));
        assertSame(error, thrown.getCause());
    }

    /** The failure is reported, not the time limit; strategy random. */
    @Test
    public void failureInTheIterationThatExceedsTheTimeRandom() throws Exception {
        reportsWorkerInPlaceOfTimeLimit("random");
    }

    /** The failure is reported, not the time limit; strategy trust. */
    @Test
    public void failureInTheIterationThatExceedsTheTimeTrust() throws Exception {
        reportsWorkerInPlaceOfTimeLimit("trust");
    }

    /** Without a failure the time limit ends the same check after its first iteration. */
    @Test
    public void timeLimitWithoutFailurePassesRandom() throws Exception {
        JmcModelCheckerReport report =
                check(
                        shortTime("random"),
                        p -> {
                            p.workerEndsNormally();
                            outlastTheTime();
                        });
        assertEquals(1, report.getTotalIterations(), "iterations");
        assertTrue(
                report.getErrorMessage().contains("timeout"),
                "message: " + report.getErrorMessage());
    }

    // The failing schedule is stored for a replay, as for a failure of main.

    /** The strategy, with the directory it stores the schedule in. */
    private static SchedulingStrategy strategy(String name, String reports)
            throws JmcInvalidStrategyException {
        return SchedulingStrategyFactory.createSchedulingStrategy(
                name,
                new SchedulingStrategyConfiguration.Builder()
                        .seed(1L)
                        .trustSchedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                        .reportPath(reports)
                        .build());
    }

    /** The check fails with an assertion of the worker and stores its schedule. */
    private static void storesTheTrace(String strategy) throws Exception {
        // A directory of its own: other classes that run at the same time clear the default one. The
        // strategy gets it from here, because a check without debug mode does not pass it on.
        String reports = "build/test-results/worker-failure-trace-" + strategy;
        Path trace = Path.of(reports, "replay_trace.json");
        Files.deleteIfExists(trace);
        SchedulingStrategy storing = strategy(strategy, reports);
        JmcModelChecker checker =
                new JmcModelChecker(
                        configuration(strategy)
                                .reportPath(reports)
                                .strategyConstructor(c -> storing)
                                .build());
        Throwable cause =
                failureOfWorker(() -> check(checker, p -> p.workerAssertionFails(true))).getCause();
        assertEquals("worker assertion", cause.getMessage());
        assertTrue(Files.isRegularFile(trace), "no trace");
        assertTrue(Files.size(trace) > 2, "the trace is empty");
    }

    /** The schedule of the failing iteration is stored; strategy random. */
    @Test
    public void traceIsStoredRandom() throws Exception {
        storesTheTrace("random");
    }

    /** The schedule of the failing iteration is stored; strategy pct. */
    @Test
    public void traceIsStoredPct() throws Exception {
        storesTheTrace("pct");
    }

    /** The schedule of the failing iteration is stored; strategy trust. */
    @Test
    public void traceIsStoredTrust() throws Exception {
        storesTheTrace("trust");
    }

    // Failures of main.

    /** The check fails with the assertion of main, reported as such. */
    private static void reportsMain(
            String strategy, AssertionError failure, Consumer<WorkerFailureEndsCheckProgram> body) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, body));
        assertEquals("Assertion error in iteration 0: of main", thrown.getMessage());
        assertSame(failure, thrown.getCause());
    }

    /** Main fails and the worker does not. */
    private static void reportsMainAlone(String strategy) {
        AssertionError failure = new AssertionError("of main");
        reportsMain(strategy, failure, p -> p.mainFails(failure));
    }

    /** Main alone fails, and is reported as before; strategy random. */
    @Test
    public void mainFailsRandom() {
        reportsMainAlone("random");
    }

    /** Main alone fails, and is reported as before; strategy pct. */
    @Test
    public void mainFailsPct() {
        reportsMainAlone("pct");
    }

    /** Main alone fails, and is reported as before; strategy trust. */
    @Test
    public void mainFailsTrust() {
        reportsMainAlone("trust");
    }

    /** Both fail in the same iteration, the worker first: the failure of main is reported. */
    private static void reportsMainBesideWorker(String strategy) {
        Error ofWorker = new CustomError("of the worker");
        AssertionError ofMain = new AssertionError("of main");
        reportsMain(strategy, ofMain, p -> p.workerThenMainFail(ofWorker, ofMain));
    }

    /** Main and the worker fail: main is the one reported; strategy random. */
    @Test
    public void bothFailRandom() {
        reportsMainBesideWorker("random");
    }

    /** Main and the worker fail: main is the one reported; strategy pct. */
    @Test
    public void bothFailPct() {
        reportsMainBesideWorker("pct");
    }

    /** Main and the worker fail: main is the one reported; strategy trust. */
    @Test
    public void bothFailTrust() {
        reportsMainBesideWorker("trust");
    }

    /** The failure of main counts, also if it is an exception and the worker's an error. */
    @Test
    public void mainExceptionBesideWorkerErrorRandom() {
        IllegalStateException ofMain = new IllegalStateException("of main");
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "random",
                                        p ->
                                                p.workerThenMainThrow(
                                                        new CustomError("of the worker"),
                                                        ofMain)));
        assertSame(ofMain, thrown.getCause());
    }

    // A failure belongs to one iteration of one check.

    /** A check without a failure passes after a check with one. */
    private static void nextCheckPasses(String strategy) throws Exception {
        reports(strategy, new CustomError("of the worker"));
        passes(strategy, WorkerFailureEndsCheckProgram::workerEndsNormally);
    }

    /** The next check in the same virtual machine is not affected; strategy random. */
    @Test
    public void checkAfterWorkerFailureRandom() throws Exception {
        nextCheckPasses("random");
    }

    /** The next check in the same virtual machine is not affected; strategy pct. */
    @Test
    public void checkAfterWorkerFailurePct() throws Exception {
        nextCheckPasses("pct");
    }

    /** The next check in the same virtual machine is not affected; strategy trust. */
    @Test
    public void checkAfterWorkerFailureTrust() throws Exception {
        nextCheckPasses("trust");
    }

    /** The failure of the worker that was not reported beside main's stays in its check. */
    @Test
    public void checkAfterBothFailedRandom() throws Exception {
        reportsMainBesideWorker("random");
        passes("random", WorkerFailureEndsCheckProgram::workerEndsNormally);
    }

    /** A replay in which the worker and main fail leaves nothing to the next check. */
    @Test
    public void checkAfterReplayWithBothFailedRandom() throws Exception {
        Error ofWorker = new CustomError("of the worker");
        AssertionError ofMain = new AssertionError("of main");
        JmcModelChecker checker = checker("random");
        assertTimeoutPreemptively(
                LIMIT,
                () -> checker.replay(target(p -> p.workerThenMainFail(ofWorker, ofMain))));
        passes("random", WorkerFailureEndsCheckProgram::workerEndsNormally);
    }
}
