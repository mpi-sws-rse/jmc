package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.security.Permission;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.xml.sax.SAXException;

/**
 * The record of the first failure of a task in an iteration: {@link JmcRuntime#taskFailed},
 * {@link JmcRuntime#taskFailure} and {@link JmcRuntime#textOf}.
 *
 * <p>Failures are an {@link Error} that is no {@link ThreadExit}, an operation that the strategy
 * refused, and a halt of type {@code PROGRAM_ERROR}. A halt is one by its exact class: an object
 * of a subclass is an exception like any other. Nothing else is a failure, and nothing is one
 * after the runtime told the task to stop. No method that a program can override is called.
 *
 * <p>No iteration is started; the test thread plays the failing task.
 */
@Timeout(60)
class TaskFailedTest {

    /** The report directory of the runtime. */
    private static final String REPORT = "build/test-results/jmc-report";

    /** The strategy of the runtime; a test sets its hook to answer an event with a throwable. */
    private RecStrategy strategy;

    /** An error of a class of the program. */
    private static final class ProgramError extends Error {}

    /** An error of the program that ends a thread silently. */
    private static final class OwnExit extends Error implements ThreadExit {}

    /** Counts a forbidden call, and does not return before the time limit interrupts it. */
    private static <T> T neverReturns(AtomicInteger calls) {
        calls.incrementAndGet();
        while (!Thread.currentThread().isInterrupted()) {
            Thread.onSpinWait();
        }
        throw new IllegalStateException("a method of the program's throwable was called");
    }

    /** An error none of whose methods returns. */
    private static class HostileError extends Error {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        @Override
        public String getMessage() {
            return neverReturns(calls);
        }

        @Override
        public String getLocalizedMessage() {
            return neverReturns(calls);
        }

        @Override
        public String toString() {
            return neverReturns(calls);
        }

        @Override
        public synchronized Throwable getCause() {
            return neverReturns(calls);
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            return neverReturns(calls);
        }

        @Override
        public int hashCode() {
            return TaskFailedTest.<Integer>neverReturns(calls);
        }

        @Override
        public boolean equals(Object other) {
            return TaskFailedTest.<Boolean>neverReturns(calls);
        }
    }

    /** An error that inherits the methods of {@link HostileError}. */
    private static final class InheritingHostileError extends HostileError {}

    /** An exception none of whose methods returns. */
    private static final class HostileException extends RuntimeException {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        @Override
        public String getMessage() {
            return neverReturns(calls);
        }

        @Override
        public String getLocalizedMessage() {
            return neverReturns(calls);
        }

        @Override
        public String toString() {
            return neverReturns(calls);
        }

        @Override
        public synchronized Throwable getCause() {
            return neverReturns(calls);
        }
    }

    /** An error each of whose methods throws. */
    private static final class ThrowingError extends Error {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Counts a call and returns what the method throws. */
        private RuntimeException called() {
            calls.incrementAndGet();
            return new IllegalStateException("called");
        }

        @Override
        public String getMessage() {
            throw called();
        }

        @Override
        public String getLocalizedMessage() {
            throw called();
        }

        @Override
        public String toString() {
            throw called();
        }

        @Override
        public synchronized Throwable getCause() {
            throw called();
        }
    }

    /** A halt of the execution of a class of the program, none of whose methods returns. */
    private static final class HostileExecutionHalt extends HaltExecutionException {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Creates an error halt. */
        HostileExecutionHalt() {
            super(Type.PROGRAM_ERROR, "halt");
        }

        @Override
        public Type getType() {
            return neverReturns(calls);
        }

        @Override
        public boolean isReexecutionNeeded() {
            return TaskFailedTest.<Boolean>neverReturns(calls);
        }

        @Override
        public synchronized Throwable getCause() {
            return neverReturns(calls);
        }

        @Override
        public String getMessage() {
            return neverReturns(calls);
        }

        @Override
        public String toString() {
            return neverReturns(calls);
        }
    }

    /** A halt of a task of a class of the program, none of whose methods returns. */
    private static final class HostileTaskHalt extends HaltTaskException {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Creates a halt of task 2. */
        HostileTaskHalt() {
            super(2L, Type.BLOCKED);
        }

        @Override
        public boolean isBlocked() {
            return TaskFailedTest.<Boolean>neverReturns(calls);
        }

        @Override
        public boolean isTaskError() {
            return TaskFailedTest.<Boolean>neverReturns(calls);
        }

        @Override
        public Long getTaskId() {
            return neverReturns(calls);
        }

        @Override
        public synchronized Throwable getCause() {
            return neverReturns(calls);
        }

        @Override
        public String getMessage() {
            return neverReturns(calls);
        }

        @Override
        public String toString() {
            return neverReturns(calls);
        }
    }

    /** An exception of the program that counts the questions for its message. */
    private static final class CountingException extends Exception {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        @Override
        public String getMessage() {
            calls.incrementAndGet();
            return "asked";
        }
    }

    /** A class of the program that takes {@code getMessage} from a class of the platform. */
    private static final class OwnNullPointer extends NullPointerException {
        /** Creates the exception with a message. */
        OwnNullPointer() {
            super("message");
        }
    }

    /** An error of the program that has a message and overrides nothing. */
    private static final class PlainError extends Error {
        /** Creates the error with a message. */
        PlainError() {
            super("message");
        }
    }

    /** An exception of the program that has a message and overrides nothing. */
    private static final class PlainException extends RuntimeException {
        /** Creates the exception with a message. */
        PlainException() {
            super("message");
        }
    }

    /** A refusal of a class of the program that overrides nothing. */
    private static final class PlainRefusal extends JmcUnsupportedEventException {
        /** Creates the refusal of an event. */
        PlainRefusal() {
            super(JmcRuntimeEvent.Type.READ_EVENT, "the test");
        }
    }

    /** A halt of the execution of a class of the program that overrides nothing. */
    private static final class PlainExecutionHalt extends HaltExecutionException {
        /** Creates an error halt with a message. */
        PlainExecutionHalt() {
            super(Type.PROGRAM_ERROR, "message");
        }
    }

    /** Overrides {@code getMessage} alone. */
    private static final class OwnMessage extends Error {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        @Override
        public String getMessage() {
            return neverReturns(calls);
        }
    }

    /** Overrides {@code getLocalizedMessage} alone. */
    private static final class OwnLocalizedMessage extends Error {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Creates the error with a message. */
        OwnLocalizedMessage() {
            super("message");
        }

        @Override
        public String getLocalizedMessage() {
            return neverReturns(calls);
        }
    }

    /** Overrides {@code toString} alone. */
    private static final class OwnToString extends Error {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Creates the error with a message. */
        OwnToString() {
            super("message");
        }

        @Override
        public String toString() {
            return neverReturns(calls);
        }
    }

    /** Overrides {@code getCause} alone: its message is the one of {@link Throwable}. */
    private static final class OwnCause extends Error {
        /** How often its methods were called. */
        final transient AtomicInteger calls = new AtomicInteger();

        /** Creates the error with a message. */
        OwnCause() {
            super("message");
        }

        @Override
        public synchronized Throwable getCause() {
            return neverReturns(calls);
        }
    }

    /** Sets the runtime up, with an open record in its current iteration. */
    @BeforeEach
    void setUp() {
        strategy = RecStrategy.withoutExecutors();
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
        nextIteration();
        assertNull(JmcRuntime.taskFailure(), "a record before the test");
        // The question has closed the record of its iteration.
        nextIteration();
    }

    /** Ends the iteration and tears the runtime down. */
    @AfterEach
    void cleanUp() {
        nextIteration();
        JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT));
    }

    /** Ends the iteration in progress: the next record is open. */
    private static void nextIteration() {
        JmcRuntime.resetIteration(0);
        JmcRuntime.beginExecutionForTest();
    }

    /** Checks the record without calling a method of the throwable. */
    private static void assertRecorded(long taskId, Throwable error) {
        JmcRuntime.TaskFailure recorded = JmcRuntime.taskFailure();
        assertNotNull(recorded, "nothing recorded");
        assertEquals(taskId, recorded.taskId().longValue());
        assertTrue(recorded.error() == error, "another throwable is recorded");
    }

    /** {@code thrown} is a failure, and {@code recorded} is what the record holds for it. */
    private static void isFailure(Throwable thrown, Throwable recorded) {
        JmcRuntime.taskFailed(2L, thrown);
        assertRecorded(2L, recorded);
        nextIteration();
    }

    /** {@code thrown} is no failure: a failure of another task after it is the first one. */
    private static void isNoFailure(Throwable thrown) {
        Throwable later = new ProgramError();
        JmcRuntime.taskFailed(2L, thrown);
        JmcRuntime.taskFailed(3L, later);
        assertRecorded(3L, later);
        nextIteration();
    }

    /** An operation refused by the strategy. */
    private static JmcUnsupportedEventException refusal() {
        return new JmcUnsupportedEventException(
                JmcRuntimeEvent.Type.FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT, "the test");
    }

    /**
     * After a failed assumption an error of the task says nothing, nor does one of the next task of its worker. A
     * failure of the strategy counts.
     */
    @Test
    void afterAFailedAssumptionOnlyTheStrategyFails() {
        JmcRuntime.noteFailedAssumption();
        JmcRuntime.taskFailed(2L, new ProgramError());
        JmcRuntime.noteNextTask();
        JmcRuntime.taskFailed(2L, new ProgramError());
        JmcRuntime.noteFailedAssumption();
        Throwable ofTheStrategy = HaltExecutionException.error("of the strategy");
        isFailure(ofTheStrategy, ofTheStrategy);
    }

    /** After a stop by JMC nothing counts, also if an assumption has failed before. */
    @Test
    void afterAStopNothingFails() {
        JmcRuntime.noteFailedAssumption();
        JmcRuntime.noteStop();
        JmcRuntime.taskFailed(2L, HaltExecutionException.error("of the strategy"));
        JmcRuntime.taskFailed(2L, refusal());
        assertNull(JmcRuntime.taskFailure());
        nextIteration();
    }

    /** An assumption in the clean-up code of a task that JMC has stopped does not make that code count. */
    @Test
    void anAssumptionAfterAStopChangesNothing() {
        JmcRuntime.noteStop();
        JmcRuntime.noteFailedAssumption();
        assertTrue(JmcRuntime.isPastItsEnd());
        JmcRuntime.noteNextTask();
        JmcRuntime.noteFailedAssumption();
        assertFalse(JmcRuntime.isPastItsEnd());
        nextIteration();
    }

    // Errors.

    /** The simplest failure: a failed assertion. */
    @Test
    void failedAssertionIsFailure() {
        Throwable error = new AssertionError("failed");
        isFailure(error, error);
    }

    /** The class of an error does not matter, nor whether the program declares it. */
    @Test
    void errorOfAnyClassIsFailure() {
        Throwable[] errors = {
            new ProgramError(),
            new StackOverflowError("thrown by the program"),
            new OutOfMemoryError("thrown by the program"),
            new NoSuchFieldError("field"),
            new ExceptionInInitializerError(new IllegalStateException("initializer")),
            new Error("plain")
        };
        for (Throwable error : errors) {
            isFailure(error, error);
        }
    }

    /** The cause of an error is not looked at: the error is recorded itself. */
    @Test
    void errorWithAnyCauseIsRecordedItself() {
        Throwable[] causes = {
            new RuntimeException("ordinary"),
            new AssertionError("error"),
            refusal(),
            HaltTaskException.blocked(2L),
            HaltExecutionException.reexecutionNeeded(),
            HaltExecutionException.error("halt"),
            HaltCheckerException.ok(),
            new LeftoverThreadExit()
        };
        for (Throwable cause : causes) {
            Throwable error = new AssertionError("outer", cause);
            isFailure(error, error);
        }
    }

    /** The runtime ends a thread of an earlier iteration with it. */
    @Test
    void threadExitIsNoFailure() {
        isNoFailure(new LeftoverThreadExit());
        isNoFailure(new OwnExit());
    }

    // Exceptions.

    /** As in Java, an exception ends its thread only. */
    @Test
    void ordinaryExceptionIsNoFailure() {
        isNoFailure(new IllegalStateException("unchecked"));
        isNoFailure(new IOException("checked"));
        isNoFailure(new InterruptedException("interrupted"));
        isNoFailure(new Throwable("neither exception nor error"));
    }

    /** The program has caught the cause and thrown an exception of its own. */
    @Test
    void ordinaryExceptionWithAnyCauseIsNoFailure() {
        Throwable[] causes = {
            new AssertionError("error"),
            refusal(),
            HaltExecutionException.error("halt", refusal()),
            HaltExecutionException.error("halt"),
            HaltTaskException.blocked(2L),
            new LeftoverThreadExit()
        };
        for (Throwable cause : causes) {
            Throwable direct = new IllegalStateException("wrapped", cause);
            isNoFailure(direct);
            isNoFailure(new RuntimeException("wrapped twice", direct));
        }
    }

    /** A call without a throwable records nothing. */
    @Test
    void nullIsNoFailure() {
        isNoFailure(null);
    }

    // Refusals and halts.

    /** The strategy refused an operation of the task. */
    @Test
    void refusalIsFailure() {
        Throwable refusal = refusal();
        isFailure(refusal, refusal);
    }

    /** The halt only carries the refusal, which is the one recorded. */
    @Test
    void refusalAsCauseOfErrorHaltIsRecordedItself() {
        Throwable refusal = refusal();
        isFailure(HaltExecutionException.error("halt", refusal), refusal);
    }

    /** The strategy or the runtime failed on an event of the task. */
    @Test
    void errorHaltIsFailure() {
        Throwable halt = HaltExecutionException.error("halt");
        isFailure(halt, halt);
    }

    /** The strategy failed in another way than by refusing: the halt is recorded. */
    @Test
    void errorHaltWithAnotherCauseIsRecordedItself() {
        Throwable[] causes = {
            new NullPointerException(),
            new AssertionError("of the strategy"),
            new RuntimeException("wrapped refusal", refusal())
        };
        for (Throwable cause : causes) {
            Throwable halt = HaltExecutionException.error("halt", cause);
            isFailure(halt, halt);
        }
    }

    /** The strategy asked for a new execution; nothing failed. */
    @Test
    void haltForNewExecutionIsNoFailure() {
        isNoFailure(HaltExecutionException.reexecutionNeeded());
        isNoFailure(
                new HaltExecutionException(
                        HaltExecutionException.Type.REEXECTION_NEEDED, "halt", refusal()));
    }

    /** The halt that ends an execution normally. */
    @Test
    void haltWithoutErrorIsNoFailure() {
        isNoFailure(HaltExecutionException.ok());
    }

    /** The runtime stopped the task; the task did not fail. */
    @Test
    void haltOfTaskIsNoFailure() {
        isNoFailure(HaltTaskException.blocked(2L));
        isNoFailure(HaltTaskException.error(2L, HaltTaskException.Type.TASK_ERROR));
    }

    /** The end of the checking is no failure of a task. */
    @Test
    void haltOfCheckerIsNoFailure() {
        isNoFailure(HaltCheckerException.ok());
        isNoFailure(HaltCheckerException.timeout());
        isNoFailure(HaltCheckerException.error("halt"));
    }

    /** The types that name a reason other than an error of the strategy or the runtime. */
    @Test
    void haltOfAnotherTypeIsNoFailure() {
        for (HaltExecutionException.Type type :
                List.of(
                        HaltExecutionException.Type.CONSISTENCY_VIOLATION,
                        HaltExecutionException.Type.DEADLOCK,
                        HaltExecutionException.Type.RACE_CONDITION)) {
            isNoFailure(new HaltExecutionException(type, "halt"));
            isNoFailure(new HaltExecutionException(type, "halt", refusal()));
        }
    }

    // Subclasses of the halts are exceptions of the program.

    /** Its type would make it a failure, if it were a halt of the runtime. */
    @Test
    void subclassOfAnExecutionHaltIsNoFailureWithoutACall() {
        HostileExecutionHalt halt = new HostileExecutionHalt();
        assertEquals(
                HostileExecutionHalt.class.getName(), JmcRuntime.taskFailed(2L, halt));
        isNoFailure(halt);
        assertEquals(0, halt.calls.get(), "calls of its methods");
    }

    /** The same for a halt of a task. */
    @Test
    void subclassOfATaskHaltIsNoFailureWithoutACall() {
        HostileTaskHalt halt = new HostileTaskHalt();
        assertEquals(HostileTaskHalt.class.getName(), JmcRuntime.taskFailed(2L, halt));
        isNoFailure(halt);
        assertEquals(0, halt.calls.get(), "calls of its methods");
    }

    /** The cause of a plain exception of the program is not looked at. */
    @Test
    void wrappedSubclassesOfHaltsAreNoFailuresWithoutACall() {
        HostileExecutionHalt execution = new HostileExecutionHalt();
        HostileTaskHalt task = new HostileTaskHalt();
        isNoFailure(new RuntimeException("wrapped", execution));
        isNoFailure(new RuntimeException("wrapped", task));
        assertEquals(0, execution.calls.get() + task.calls.get(), "calls of their methods");
    }

    // Chains of causes: only their first throwable matters.

    /** An error far down the chain of causes of an exception is not looked for. */
    @Test
    void deepChainIsNotSearched() {
        Throwable chain = refusal();
        for (int i = 0; i < 100_000; i++) {
            chain = new IllegalStateException("link", chain);
        }
        isNoFailure(chain);
        Throwable error = new AssertionError("outer", chain);
        isFailure(error, error);
        Throwable halt = HaltExecutionException.error("halt", chain);
        isFailure(halt, halt);
    }

    /** Causes that form a cycle are not followed. */
    @Test
    void cyclicChainEnds() {
        Throwable error = new Error("first");
        Throwable exception = new IllegalStateException("second", error);
        error.initCause(exception);
        isFailure(error, error);
        isNoFailure(exception);
        Throwable halt = HaltExecutionException.error("halt", exception);
        isFailure(halt, halt);
    }

    // Throwables whose methods are code of the program.

    /** No method of the error is called, so its report returns. */
    @Test
    void errorWhoseMethodsNeverReturnIsRecordedWithoutACall() {
        HostileError error = new HostileError();
        String text = JmcRuntime.taskFailed(2L, error);
        assertRecorded(2L, error);
        assertEquals(HostileError.class.getName(), text);
        assertEquals(HostileError.class.getName(), JmcRuntime.taskFailure().text());
        assertEquals(0, error.calls.get(), "calls of its methods");
    }

    /** The same if a superclass overrides the methods. */
    @Test
    void errorThatInheritsSuchMethodsIsRecordedWithoutACall() {
        InheritingHostileError error = new InheritingHostileError();
        String text = JmcRuntime.taskFailed(2L, error);
        assertRecorded(2L, error);
        assertEquals(InheritingHostileError.class.getName(), text);
        assertEquals(0, error.calls.get(), "calls of its methods");
    }

    /** The same for an exception, which is no failure. */
    @Test
    void exceptionWhoseMethodsNeverReturnIsNoFailureWithoutACall() {
        HostileException exception = new HostileException();
        assertEquals(
                HostileException.class.getName(), JmcRuntime.taskFailed(2L, exception));
        assertTrue(JmcRuntime.taskFailure() == null, "the exception is recorded");
        assertEquals(0, exception.calls.get(), "calls of its methods");
    }

    /** The same for methods that throw. */
    @Test
    void errorWhoseMethodsThrowIsRecordedWithoutACall() {
        ThrowingError error = new ThrowingError();
        String text = assertDoesNotThrow(() -> JmcRuntime.taskFailed(2L, error));
        assertRecorded(2L, error);
        assertEquals(ThrowingError.class.getName(), text);
        assertEquals(0, error.calls.get(), "calls of its methods");
    }

    /** The cause of a halt is a throwable of any class; only its class is looked at. */
    @Test
    void haltCausedBySuchAnErrorIsRecordedWithoutACall() {
        HostileError cause = new HostileError();
        Throwable halt = new HaltExecutionException(
                HaltExecutionException.Type.PROGRAM_ERROR, "halt", cause);
        isFailure(halt, halt);
        assertEquals(0, cause.calls.get(), "calls of the methods of the cause");
    }

    /** A report without a task does not throw either. */
    @Test
    void nullTaskDoesNotThrow() {
        assertDoesNotThrow(() -> JmcRuntime.taskFailed(null, new ProgramError()));
        assertDoesNotThrow(() -> JmcRuntime.taskFailed(null, null));
    }

    // The text.

    /** Each class of the platform that is listed keeps its message. */
    @Test
    void textOfAListedPlatformClassIsClassAndMessage() {
        Throwable[] listed = {
            new AssertionError("x"),
            new Error("x"),
            new Exception("x"),
            new RuntimeException("x"),
            new IllegalStateException("x"),
            new IllegalArgumentException("x"),
            new UnsupportedOperationException("x"),
            new StackOverflowError("x"),
            new OutOfMemoryError("x"),
            new NoClassDefFoundError("x"),
            new NoSuchMethodError("x"),
            new NoSuchFieldError("x"),
            new ExceptionInInitializerError("x"),
            new IncompatibleClassChangeError("x"),
            new AbstractMethodError("x"),
            new IllegalAccessError("x"),
            new UnsatisfiedLinkError("x"),
            new VerifyError("x"),
            new ClassCastException("x"),
            new ArithmeticException("x"),
            new IndexOutOfBoundsException("x"),
            new ArrayIndexOutOfBoundsException("x"),
            new ArrayStoreException("x"),
            new NegativeArraySizeException("x"),
            new IllegalMonitorStateException("x"),
            new InterruptedException("x")
        };
        for (Throwable error : listed) {
            assertEquals(error.getClass().getName() + ": x", JmcRuntime.textOf(error));
        }
    }

    /** A class of the platform that is not listed is named by its class alone. */
    @Test
    void textOfAnUnlistedPlatformClassIsTheClass() {
        assertEquals("java.io.IOException", JmcRuntime.textOf(new IOException("x")));
        assertEquals("java.lang.LinkageError", JmcRuntime.textOf(new LinkageError("x")));
        assertEquals("java.lang.Throwable", JmcRuntime.textOf(new Throwable("x")));
    }

    /** A subclass of a listed class is not listed itself, also if it is of the platform. */
    @Test
    void textOfAPlatformSubclassOfAListedClassIsTheClass() {
        assertEquals(
                "java.lang.NumberFormatException",
                JmcRuntime.textOf(new NumberFormatException("x")));
    }

    /** A class of the program is named by its class, although it overrides nothing. */
    @Test
    void textOfAProgramClassIsTheClass() {
        assertEquals(PlainError.class.getName(), JmcRuntime.textOf(new PlainError()));
        assertEquals(PlainException.class.getName(), JmcRuntime.textOf(new PlainException()));
    }

    /** The message of the runtime's refusal names the refused event and who refused it. */
    @Test
    void textOfARefusalIsClassAndMessage() {
        assertEquals(
                "org.mpi_sws.jmc.runtime.JmcUnsupportedEventException: "
                        + "FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT is not supported by the test",
                JmcRuntime.textOf(refusal()));
    }

    /** The message of the runtime's halt of the execution says what failed. */
    @Test
    void textOfAnExecutionHaltIsClassAndMessage() {
        assertEquals(
                "org.mpi_sws.jmc.runtime.HaltExecutionException: x",
                JmcRuntime.textOf(HaltExecutionException.error("x")));
    }

    /** Only the exact class of the refusal keeps its message, not a class of the program. */
    @Test
    void textOfASubclassOfTheRefusalIsTheClass() {
        assertEquals(PlainRefusal.class.getName(), JmcRuntime.textOf(new PlainRefusal()));
    }

    /** Only the exact class of the halt keeps its message, not a class of the program. */
    @Test
    void textOfASubclassOfTheExecutionHaltIsTheClass() {
        assertEquals(
                PlainExecutionHalt.class.getName(),
                JmcRuntime.textOf(new PlainExecutionHalt()));
    }

    /** Without a message the text of a listed class is the class. */
    @Test
    void textWithoutMessageIsTheClass() {
        assertEquals("java.lang.AssertionError", JmcRuntime.textOf(new AssertionError()));
        assertEquals("java.lang.RuntimeException", JmcRuntime.textOf(new RuntimeException()));
        assertEquals(
                "org.mpi_sws.jmc.runtime.HaltExecutionException",
                JmcRuntime.textOf(HaltExecutionException.error(null)));
    }

    /** Also a missing throwable has a text. */
    @Test
    void textOfNullIsNotNull() {
        assertNotNull(JmcRuntime.textOf(null));
        assertNotNull(JmcRuntime.taskFailed(2L, null));
    }

    /** The overriding method would run code of the program. */
    @Test
    void textOfOverriddenGetMessageIsTheClass() {
        OwnMessage error = new OwnMessage();
        assertEquals(OwnMessage.class.getName(), JmcRuntime.textOf(error));
        assertEquals(0, error.calls.get(), "calls");
    }

    /** {@code getLocalizedMessage} is not called for the text. */
    @Test
    void textOfOverriddenGetLocalizedMessageIsTheClass() {
        OwnLocalizedMessage error = new OwnLocalizedMessage();
        assertEquals(OwnLocalizedMessage.class.getName(), JmcRuntime.textOf(error));
        assertEquals(0, error.calls.get(), "calls");
    }

    /** {@code toString} is not called for the text. */
    @Test
    void textOfOverriddenToStringIsTheClass() {
        OwnToString error = new OwnToString();
        assertEquals(OwnToString.class.getName(), JmcRuntime.textOf(error));
        assertEquals(0, error.calls.get(), "calls");
    }

    /** The error of a JUnit assertion is of a subclass of a listed class. */
    @Test
    void textOfAFailedJunitAssertionIsTheClass() {
        AssertionError error = assertThrows(AssertionError.class, () -> assertEquals(1, 2));
        assertEquals(error.getClass().getName(), JmcRuntime.textOf(error));
    }

    /** {@code getCause} is not called for the text. */
    @Test
    void textOfOverriddenGetCauseIsTheClass() {
        OwnCause error = new OwnCause();
        assertEquals(OwnCause.class.getName(), JmcRuntime.textOf(error));
        assertEquals(0, error.calls.get(), "calls");
    }

    /** The class is not listed: its {@code getMessage} takes the monitor of the exception. */
    @Test
    void textOfANullPointerExceptionIsTheClass() {
        assertEquals(
                "java.lang.NullPointerException",
                JmcRuntime.textOf(new NullPointerException("x")));
    }

    /** The same for an exception thrown by the virtual machine, which computes a message. */
    @Test
    void textOfAThrownNullPointerExceptionIsTheClass() {
        AtomicReference<String> nothing = new AtomicReference<>();
        NullPointerException thrown =
                assertThrows(NullPointerException.class, () -> nothing.get().length());
        assertEquals("java.lang.NullPointerException", JmcRuntime.textOf(thrown));
    }

    /** A class of the program that takes {@code getMessage} from a class of the platform. */
    @Test
    void textOfASubclassOfNullPointerExceptionIsTheClass() {
        assertEquals(
                OwnNullPointer.class.getName(), JmcRuntime.textOf(new OwnNullPointer()));
    }

    /** The type that only the unused method of {@link LazyError} names. */
    static final class LazyType {}

    /** An error with a public method whose return type is loaded only if its methods are listed. */
    static final class LazyError extends Error {
        /** Creates the error. */
        public LazyError() {}

        /** Not called by any test. */
        public LazyType unused() {
            return null;
        }
    }

    /** Defines {@link LazyError} itself, and answers a request for {@link LazyType} as told. */
    private static final class LazyLoader extends ClassLoader {
        /** What a request for the type does, instead of loading it. */
        private final Runnable onRequest;

        /** Creates a loader whose parent loads all other classes. */
        LazyLoader(Runnable onRequest) {
            super(TaskFailedTest.class.getClassLoader());
            this.onRequest = onRequest;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve)
                throws ClassNotFoundException {
            if (name.equals(LazyType.class.getName())) {
                onRequest.run();
                throw new ClassNotFoundException(name);
            }
            if (!name.equals(LazyError.class.getName())) {
                return super.loadClass(name, resolve);
            }
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                return loaded;
            }
            String file = name.replace('.', '/') + ".class";
            try (InputStream in = getParent().getResourceAsStream(file)) {
                byte[] code = in.readAllBytes();
                return defineClass(name, code, 0, code.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }

        /** Creates an error of the class that this loader has defined. */
        Error newError() throws ReflectiveOperationException {
            Constructor<?> constructor =
                    loadClass(LazyError.class.getName()).getDeclaredConstructor();
            constructor.setAccessible(true);
            return (Error) constructor.newInstance();
        }
    }

    /** The loader of the program never answers: it is not asked, and the error is recorded. */
    @Test
    void errorWhoseClassLoaderBlocksIsRecordedWithoutARequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        Error error = new LazyLoader(() -> neverReturns(requests)).newError();
        assertEquals(LazyError.class.getName(), JmcRuntime.taskFailed(2L, error));
        assertRecorded(2L, error);
        assertEquals(0, requests.get(), "requests to the loader");
    }

    /** The loader of the program throws an error: it is not asked, and the error is recorded. */
    @Test
    void errorWhoseClassLoaderThrowsIsRecordedWithoutARequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        Error error =
                new LazyLoader(
                                () -> {
                                    requests.incrementAndGet();
                                    throw new AssertionError("of the loader");
                                })
                        .newError();
        assertEquals(LazyError.class.getName(), JmcRuntime.taskFailed(2L, error));
        assertRecorded(2L, error);
        assertEquals(0, requests.get(), "requests to the loader");
        // Asking the class for a method does ask the loader: the test can tell the difference.
        assertThrows(AssertionError.class, () -> error.getClass().getMethod("getMessage"));
        assertTrue(requests.get() > 0, "no request to the loader");
    }

    /** Permits everything, and counts the questions of the thread that created it. */
    @SuppressWarnings("removal")
    private static final class CountingManager extends SecurityManager {
        /** The thread whose questions are counted. */
        private final Thread asking = Thread.currentThread();
        /** How often that thread has asked. */
        final AtomicInteger calls = new AtomicInteger();

        /** Counts a question of the thread. */
        private void count() {
            if (Thread.currentThread() == asking) {
                calls.incrementAndGet();
            }
        }

        @Override
        public void checkPermission(Permission permission) {
            count();
        }

        @Override
        public void checkPermission(Permission permission, Object context) {
            count();
        }

        @Override
        public void checkPackageAccess(String name) {
            count();
        }
    }

    /** A security manager, which may be of the program, is not asked for the text or the record. */
    @Test
    @SuppressWarnings("removal")
    void securityManagerIsNotAsked() throws Exception {
        AssertionError error = new AssertionError("x");
        // The virtual machine may ask the manager when it loads a class: load them all before.
        JmcRuntime.textOf(error);
        JmcRuntime.taskFailed(2L, error);
        assertRecorded(2L, error);
        nextIteration();

        CountingManager manager = new CountingManager();
        SecurityManager previous = System.getSecurityManager();
        try {
            System.setSecurityManager(manager);
        } catch (UnsupportedOperationException e) {
            Assumptions.abort("this virtual machine allows no security manager");
        }
        String text;
        String answer;
        int calls;
        int callsOfLookup;
        try {
            manager.calls.set(0);
            text = JmcRuntime.textOf(error);
            answer = JmcRuntime.taskFailed(2L, error);
            calls = manager.calls.get();
            // Asking the class for a method does ask the manager: the test can tell.
            error.getClass().getMethod("getMessage");
            callsOfLookup = manager.calls.get() - calls;
        } finally {
            System.setSecurityManager(previous);
        }
        assertEquals("java.lang.AssertionError: x", text);
        assertEquals("java.lang.AssertionError: x", answer);
        assertRecorded(2L, error);
        assertEquals(0, calls, "questions to the manager");
        assertTrue(callsOfLookup > 0, "the lookup of a method did not ask the manager");
    }

    /**
     * Reports the failure of task 2 while another thread holds the monitor of the throwable, and
     * releases the monitor only after the report has returned or its bound has run out.
     *
     * @return the answer of the report
     */
    private static String taskFailedWhileHeld(Throwable error) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            threads.submit(
                    () -> {
                        synchronized (error) {
                            held.countDown();
                            release.await();
                        }
                        return null;
                    });
            assertTrue(held.await(10, TimeUnit.SECONDS), "the monitor is not held");
            Future<String> text = threads.submit(() -> JmcRuntime.taskFailed(2L, error));
            return text.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            threads.shutdown();
        }
    }

    /** The cause of the halt is found without its monitor, which {@code getCause} takes. */
    @Test
    void refusalInAHaltWhoseMonitorIsHeldIsRecorded() throws Exception {
        JmcUnsupportedEventException refusal = refusal();
        taskFailedWhileHeld(HaltExecutionException.error("halt", refusal));
        assertRecorded(2L, refusal);
    }

    /** The text of an exception without a message is found without its monitor. */
    @Test
    void nullPointerExceptionWhoseMonitorIsHeldHasItsClassAsText() throws Exception {
        assertEquals(
                "java.lang.NullPointerException",
                taskFailedWhileHeld(new NullPointerException()));
        assertNull(JmcRuntime.taskFailure(), "the exception was recorded");
    }

    /**
     * {@code getMessage} of this class of the platform asks the exception that it wraps, here
     * one of the program. So the text is the class alone, also if there is a message.
     */
    @Test
    void textOfAPlatformClassThatOverridesGetMessageIsTheClass() {
        assertEquals("org.xml.sax.SAXException", JmcRuntime.textOf(new SAXException("x")));
        CountingException wrapped = new CountingException();
        SAXException error = new SAXException(null, wrapped);
        assertEquals("org.xml.sax.SAXException", JmcRuntime.taskFailed(2L, error));
        assertEquals(0, wrapped.calls.get(), "calls of the method of the program");
    }

    /** The answer and the record have the same text, also for what is no failure. */
    @Test
    void taskFailedReturnsTheText() {
        Throwable error = new AssertionError("x");
        assertEquals(JmcRuntime.textOf(error), JmcRuntime.taskFailed(2L, error));
        assertEquals(JmcRuntime.textOf(error), JmcRuntime.taskFailure().text());
        Throwable exception = new IllegalStateException("y");
        assertEquals("java.lang.IllegalStateException: y", JmcRuntime.taskFailed(2L, exception));
    }

    /** The record of a refusal has the text of the refusal, not of the halt around it. */
    @Test
    void recordOfARefusalInAHaltHasTheTextOfTheRefusal() {
        Throwable refusal = refusal();
        JmcRuntime.taskFailed(2L, HaltExecutionException.error("halt", refusal));
        assertEquals(JmcRuntime.textOf(refusal), JmcRuntime.taskFailure().text());
    }

    // The first failure, and the end of a record.

    /** A later failure does not replace the first one. */
    @Test
    void firstFailureIsKept() {
        Throwable first = new AssertionError("first");
        JmcRuntime.taskFailed(3L, first);
        JmcRuntime.taskFailed(2L, new AssertionError("second"));
        assertRecorded(3L, first);
    }

    /** Asking for the record does not remove it. */
    @Test
    void repeatedQuestionsHaveTheSameAnswer() {
        Throwable error = new AssertionError("failure");
        JmcRuntime.taskFailed(2L, error);
        assertRecorded(2L, error);
        JmcRuntime.taskFailed(3L, new AssertionError("later"));
        assertRecorded(2L, error);
        assertRecorded(2L, error);
    }

    /** The first question closes the record of the iteration. */
    @Test
    void failureAfterTheFirstQuestionIsNotRecorded() {
        assertNull(JmcRuntime.taskFailure());
        JmcRuntime.taskFailed(2L, new AssertionError("late"));
        assertNull(JmcRuntime.taskFailure());
        assertNull(JmcRuntime.taskFailure());
    }

    /** Each iteration has a record of its own. */
    @Test
    void closedRecordIsOpenAgainInTheNextIteration() {
        assertNull(JmcRuntime.taskFailure());
        nextIteration();
        Throwable error = new AssertionError("next iteration");
        isFailure(error, error);
    }

    /** Threads that start together; one future per task, all finished when this returns. */
    private static void together(List<Runnable> tasks) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(tasks.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> ends = new ArrayList<>();
            for (Runnable task : tasks) {
                ends.add(
                        threads.submit(
                                () -> {
                                    start.await();
                                    task.run();
                                    return null;
                                }));
            }
            start.countDown();
            for (Future<?> end : ends) {
                end.get(30, TimeUnit.SECONDS);
            }
        } finally {
            threads.shutdownNow();
        }
    }

    /** One of the concurrent failures is recorded, whole: with its own task and text. */
    @Test
    void oneOfConcurrentFailuresIsRecordedWhole() throws Exception {
        int tasks = 8;
        for (int round = 0; round < 100; round++) {
            Throwable[] errors = new Throwable[tasks];
            List<Runnable> failing = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                int task = i;
                errors[i] = new AssertionError("of task " + i);
                failing.add(() -> JmcRuntime.taskFailed((long) task, errors[task]));
            }
            together(failing);
            JmcRuntime.TaskFailure recorded = JmcRuntime.taskFailure();
            assertNotNull(recorded, "nothing recorded");
            Throwable error = errors[recorded.taskId().intValue()];
            assertTrue(recorded.error() == error, "the error of another task");
            assertEquals(JmcRuntime.textOf(error), recorded.text());
            nextIteration();
        }
    }

    /** Concurrent failures do not replace an earlier one. */
    @Test
    void failureBeforeConcurrentOnesIsKept() throws Exception {
        Throwable first = new AssertionError("first");
        JmcRuntime.taskFailed(9L, first);
        List<Runnable> failing = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            long task = i;
            failing.add(() -> JmcRuntime.taskFailed(task, new AssertionError("later")));
        }
        together(failing);
        assertRecorded(9L, first);
    }

    /** Whatever the first question finds while tasks fail, later questions find it again. */
    @Test
    void answerDoesNotChangeWhileTasksFail() throws Exception {
        for (int round = 0; round < 100; round++) {
            Throwable[] seen = new Throwable[200];
            List<Runnable> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                long task = i;
                tasks.add(() -> JmcRuntime.taskFailed(task, new AssertionError("failure")));
            }
            tasks.add(
                    () -> {
                        for (int i = 0; i < seen.length; i++) {
                            JmcRuntime.TaskFailure failed = JmcRuntime.taskFailure();
                            seen[i] = failed == null ? null : failed.error();
                        }
                    });
            together(tasks);
            for (Throwable answer : seen) {
                assertTrue(answer == seen[0], "the answer has changed");
            }
            JmcRuntime.TaskFailure last = JmcRuntime.taskFailure();
            assertTrue((last == null ? null : last.error()) == seen[0], "the last answer");
            nextIteration();
        }
    }

    // A task that the runtime told to stop.

    /** The strategy answers an event of the calling thread's task with {@code answer}. */
    private void eventAnsweredWith(RuntimeException answer) {
        strategy.onEvent =
                event -> {
                    throw answer;
                };
        try {
            assertThrows(
                    RuntimeException.class,
                    () ->
                            JmcRuntime.updateEvent(
                                    new JmcRuntimeEvent.Builder()
                                            .type(JmcRuntimeEvent.Type.READ_EVENT)
                                            .taskId(2L)
                                            .build()));
        } finally {
            strategy.onEvent = null;
        }
    }

    /** What this thread throws is no failure; what another thread throws is one. */
    private static void onlyThisThreadIsStopped() throws Exception {
        JmcRuntime.taskFailed(2L, new AssertionError("on the way out"));
        JmcRuntime.taskFailed(2L, refusal());
        JmcRuntime.taskFailed(2L, HaltExecutionException.error("halt"));
        Throwable ofAnother = new ProgramError();
        together(List.of(() -> JmcRuntime.taskFailed(3L, ofAnother)));
        assertRecorded(3L, ofAnother);
    }

    /** The strategy halts the task at its event. */
    @Test
    void nothingIsFailureAfterTheHaltOfTheTask() throws Exception {
        eventAnsweredWith(HaltTaskException.blocked(2L));
        onlyThisThreadIsStopped();
    }

    /** The strategy asks for a new execution at the event. */
    @Test
    void nothingIsFailureAfterTheRequestForANewExecution() throws Exception {
        eventAnsweredWith(HaltExecutionException.reexecutionNeeded());
        onlyThisThreadIsStopped();
    }

    /** A strategy may pass its halt on inside a plain exception. */
    @Test
    void nothingIsFailureAfterAWrappedHaltOfTheTask() throws Exception {
        eventAnsweredWith(new RuntimeException(HaltTaskException.blocked(2L)));
        onlyThisThreadIsStopped();
    }

    /** The same for the request for a new execution. */
    @Test
    void nothingIsFailureAfterAWrappedRequestForANewExecution() throws Exception {
        eventAnsweredWith(new RuntimeException(HaltExecutionException.reexecutionNeeded()));
        onlyThisThreadIsStopped();
    }

    /** The answer is recorded as the failure, also if the task fails after it. */
    private void answerIsFailure(RuntimeException answer) {
        eventAnsweredWith(answer);
        JmcRuntime.taskFailed(2L, new AssertionError("afterwards"));
        JmcRuntime.TaskFailure recorded = JmcRuntime.taskFailure();
        assertNotNull(recorded, "nothing recorded");
        assertEquals(2L, recorded.taskId().longValue());
        assertEquals(HaltExecutionException.class, recorded.error().getClass());
        assertTrue(recorded.error().getCause() == answer, "another throwable is recorded");
        nextIteration();
    }

    /** Only a plain exception passes a halt on; a wrapped error halt is an error too. */
    @Test
    void otherWrappedAnswersAreFailures() {
        answerIsFailure(new IllegalStateException(HaltTaskException.blocked(2L)));
        answerIsFailure(new RuntimeException(HaltExecutionException.error("halt")));
    }

    /** A thread that was told to stop in one iteration can fail in the next one. */
    @Test
    void stopEndsWithItsIteration() {
        eventAnsweredWith(HaltTaskException.blocked(2L));
        nextIteration();
        Throwable error = new AssertionError("next iteration");
        isFailure(error, error);
    }

    /** An error of the strategy is recorded at the event: the program can catch it. */
    @Test
    void anErrorOfTheStrategyIsAFailure() {
        answerIsFailure(new IllegalStateException("of the strategy"));
    }

    // The record belongs to one iteration of one check.

    /** The end of an iteration forgets its failure. */
    @Test
    void resetClearsTheRecord() {
        JmcRuntime.taskFailed(2L, new AssertionError("first iteration"));
        nextIteration();
        assertNull(JmcRuntime.taskFailure());
    }

    /** The end of a check forgets the failure. */
    @Test
    void tearDownClearsTheRecord() {
        JmcRuntime.taskFailed(2L, new AssertionError("of this check"));
        JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT));
        Object afterTearDown = JmcRuntime.taskFailure();
        // The clean-up tears down what is set up here.
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
        assertNull(afterTearDown);
    }

    /** A new check begins without a failure. */
    @Test
    void setupClearsTheRecord() {
        JmcRuntime.taskFailed(2L, new AssertionError("of the check before"));
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
        assertNull(JmcRuntime.taskFailure());
    }

    /** A replay begins without a failure. */
    @Test
    void replaySetupClearsTheRecord() throws Exception {
        JmcRuntime.taskFailed(2L, new AssertionError("of the check before"));
        JmcRuntime.setupReplay(
                new JmcRuntimeConfiguration.Builder()
                        .strategy(new RandomSchedulingStrategy(1L, REPORT))
                        .build());
        assertNull(JmcRuntime.taskFailure());
    }

    /** A thread that carries an earlier generation belongs to an iteration that has ended. */
    private static void failsAsLeftover(long generation) {
        long before = Generation.carry(generation);
        try {
            JmcRuntime.taskFailed(2L, new AssertionError("late"));
        } finally {
            Generation.restore(before);
        }
    }

    /** A thread of an earlier iteration does not fail the current one. */
    @Test
    void failureOfLeftoverThreadIsNotRecorded() {
        long earlier = Generation.current();
        nextIteration();
        failsAsLeftover(earlier);
        assertNull(JmcRuntime.taskFailure());
    }

    /** Nor does it hide a failure of the current one. */
    @Test
    void failureOfLeftoverThreadDoesNotTakeThePlaceOfACurrentOne() {
        long earlier = Generation.current();
        nextIteration();
        failsAsLeftover(earlier);
        Throwable current = new AssertionError("current");
        isFailure(current, current);
    }

    /** Threads of an earlier iteration fail while the current one records and is read. */
    @Test
    void concurrentLeftoverFailuresDoNotDisturbTheCurrentRecord() throws Exception {
        for (int round = 0; round < 100; round++) {
            long earlier = Generation.current();
            nextIteration();
            Throwable current = new AssertionError("current");
            List<Runnable> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> failsAsLeftover(earlier));
            }
            tasks.add(() -> JmcRuntime.taskFailed(7L, current));
            together(tasks);
            assertRecorded(7L, current);
        }
    }
}
