package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;

/**
 * Tests of the strategy {@code jmt} on programs in which a thread other than main does not reach
 * its end: a call of the thread that JMC does not model is refused, the strategy refuses an event
 * of the thread, or the thread fails. The check fails in every case.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtWorkerRefusalTest {

    /** Runs the program under the strategy {@code jmt} or a variant of it. */
    private static JmcModelCheckerReport check(
            String strategy, Consumer<JmtWorkerRefusalProgram> program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "worker-refusal", () -> program.accept(new JmtWorkerRefusalProgram()));
        return assertTimeoutPreemptively(
                Duration.ofSeconds(60), () -> new JmcModelChecker(config).check(target));
    }

    /** Runs the program, which must fail, and returns what the check ended with. */
    private static JmcCheckerException failure(Consumer<JmtWorkerRefusalProgram> program) {
        return failure("jmt", program);
    }

    /** Runs the program under the strategy; it must fail. Returns what the check ended with. */
    private static JmcCheckerException failure(
            String strategy, Consumer<JmtWorkerRefusalProgram> program) {
        return assertThrows(JmcCheckerException.class, () -> check(strategy, program));
    }

    /** The first throwable of the class in the chain of causes, or {@code null}. */
    private static <T extends Throwable> T inChain(Throwable thrown, Class<T> type) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }

    /** The check ended with the refusal of the timed lock attempt, and nothing else. */
    private static void assertTimedLockRefused(JmcCheckerException thrown) {
        assertEquals(
                "not supported: java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)",
                thrown.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getCause().getClass());
    }

    /**
     * The strategy refuses the question of the thread about the lock and ends the run; main is
     * stopped at its join of the thread. The check fails with the refusal after that one run.
     */
    private static void reportsRefusedQuestion(boolean mainFails) {
        AtomicInteger stopped = new AtomicInteger();
        JmcCheckerException thrown =
                failure(
                        "jmt-blocked",
                        p ->
                                p.threadAsksWhetherLockedAndMainIsStopped(
                                        stopped::incrementAndGet, mainFails));
        assertEquals(1, stopped.get(), "runs in which main was stopped at the join");
        Throwable cause = thrown.getCause();
        assertNotNull(cause, "no cause: " + thrown);
        assertEquals(JmcUnsupportedEventException.class, cause.getClass());
        assertEquals(
                JmcRuntimeEvent.Type.IS_LOCKED_EVENT,
                ((JmcUnsupportedEventException) cause).type());
    }

    /** JMC does not model a timed lock attempt: the check fails and names the refused call. */
    @Test
    public void timedLockAttemptIsRefused() {
        assertTimedLockRefused(failure(p -> p.lockAttemptThenWrite(true)));
    }

    /** The attempt without a time is supported: the thread goes on and main sees its write. */
    @Test
    public void lockAttemptIsSupported() throws Exception {
        AssertionError failure =
                inChain(failure(p -> p.lockAttemptThenWrite(false)), AssertionError.class);
        assertNotNull(failure, "the failure of main is not in the causes");
        assertEquals("the thread wrote after its lock attempt", failure.getMessage());
    }

    /**
     * The strategy decides whether an execution with a failed assertion is one of the program,
     * and reports the failure in words of its own; the assertion is among the causes.
     */
    @Test
    public void failedAssertionOfAThreadIsReported() throws Exception {
        AssertionError failure =
                inChain(failure(JmtWorkerRefusalProgram::threadFails), AssertionError.class);
        assertNotNull(failure, "the failure of the thread is not in the causes");
        assertEquals("assertion of the thread", failure.getMessage());
    }

    // The thread fails while it holds a lock, and main then waits for that lock without end. The
    // variant jmt-blocked does not report that main waits; the failure of the thread is one.

    /** The thread is refused a timed lock attempt: the refusal is reported. */
    @Test
    public void refusalBeforeMainBlocksIsReported() {
        assertTimedLockRefused(failure("jmt-blocked", p -> p.threadFailsAndMainBlocks(null)));
    }

    /** A failed assertion is offered to the strategy, which has ended the run by then. */
    @Test
    @Disabled(
            "The strategy jmt drops a failure that it is offered after it has ended the run;"
                    + " enabled by the change of the strategy that keeps it.")
    public void failedAssertionBeforeMainBlocksIsReported() {
        AssertionError error = new AssertionError("assertion of the thread");
        JmcCheckerException thrown =
                failure("jmt-blocked", p -> p.threadFailsAndMainBlocks(error));
        assertTrue(
                inChain(thrown, AssertionError.class) == error,
                "the failure of the thread is not in the causes");
    }

    /** An error that is no failed assertion is not offered to the strategy. */
    @Test
    public void errorBeforeMainBlocksIsReported() {
        Error error = new JmtWorkerRefusalProgram.CustomError();
        JmcCheckerException thrown =
                failure("jmt-blocked", p -> p.threadFailsAndMainBlocks(error));
        assertTrue(
                inChain(thrown, JmtWorkerRefusalProgram.CustomError.class) == error,
                "the failure of the thread is not in the causes");
    }

    /**
     * Main is stopped at the lock and fails an assertion on its way out. The strategy takes that
     * one and drops it, as main was stopped; the error of the thread is the one reported.
     */
    @Test
    public void errorBeforeStoppedMainFailsIsReported() {
        Error error = new JmtWorkerRefusalProgram.CustomError();
        JmcCheckerException thrown =
                failure("jmt-blocked", p -> p.threadFailsAndStoppedMainFails(error));
        assertTrue(
                inChain(thrown, JmtWorkerRefusalProgram.CustomError.class) == error,
                "the failure of the thread is not in the causes: " + thrown);
    }

    /** The same with a refused timed lock attempt of the thread. */
    @Test
    public void refusalBeforeStoppedMainFailsIsReported() {
        assertTimedLockRefused(
                failure("jmt-blocked", p -> p.threadFailsAndStoppedMainFails(null)));
    }

    // The strategy refuses an event of the thread. It ends the run at once: main is stopped while
    // it waits for the end of the thread.

    /** Main is stopped and ends by that: the refusal is reported. */
    @Test
    public void strategyRefusalBeforeMainIsStoppedIsReported() {
        reportsRefusedQuestion(false);
    }

    /** Main is stopped and fails an assertion on its way out: the refusal is reported, not that. */
    @Test
    public void strategyRefusalBeforeStoppedMainFailsIsReported() {
        reportsRefusedQuestion(true);
    }

    /**
     * Both fail an assertion in the same execution, and both are offered to the strategy. The
     * check fails with one of them; which one is up to the strategy.
     */
    @Test
    public void oneOfTwoFailedAssertionsIsReported() {
        AssertionError ofThread = new AssertionError("of the thread");
        AssertionError ofMain = new AssertionError("of main");
        JmcCheckerException thrown = failure(p -> p.threadThenMainFail(ofThread, ofMain));
        AssertionError reported = inChain(thrown, AssertionError.class);
        assertNotNull(reported, "no failed assertion in the causes");
        assertTrue(
                List.of("of the thread", "of main").contains(reported.getMessage()),
                "another assertion is reported: " + reported);
    }

    // The strategy may try runs that turn out to be no executions of the program. An assertion
    // that fails in such a run only does not fail the check.

    /** The strategy drops a failed assertion of a run that is no execution. */
    @Test
    public void assertionInARunThatIsNoExecutionPasses() throws Exception {
        Runnable failing =
                () -> {
                    throw new AssertionError("impossible read");
                };
        assertNotNull(check("jmt", p -> p.failureNeedsAnImpossibleRead(failing)));
    }

    /**
     * Another error fails the check in the first run in which it is thrown, also if that run is
     * no execution. Whether the strategy tries such a run is not prescribed: the check passes
     * exactly if no run has thrown the error.
     */
    @Test
    public void errorInARunThatIsNoExecutionFailsTheCheckAtOnce() throws Exception {
        AtomicInteger thrown = new AtomicInteger();
        Error error = new JmtWorkerRefusalProgram.CustomError();
        Runnable failing =
                () -> {
                    thrown.incrementAndGet();
                    throw error;
                };
        JmcCheckerException failure = null;
        try {
            check("jmt", p -> p.failureNeedsAnImpossibleRead(failing));
        } catch (JmcCheckerException e) {
            failure = e;
        }
        assertEquals(failure == null ? 0 : 1, thrown.get(), "runs that threw the error");
        if (failure != null) {
            assertTrue(failure.getCause() == error, "another failure is reported: " + failure);
        }
    }

    /** An error that is no failed assertion fails the check in the first run. */
    @Test
    public void errorOfAThreadIsReportedAtOnce() {
        Error error = new JmtWorkerRefusalProgram.CustomError();
        AtomicInteger runs = new AtomicInteger();
        JmcCheckerException thrown =
                failure(
                        p -> {
                            runs.incrementAndGet();
                            p.threadThrows(error);
                        });
        assertTrue(thrown.getCause() == error, "another failure is reported: " + thrown);
        assertEquals(1, runs.get(), "runs");
    }

    /** Two errors that are the cause of each other: reporting them ends. */
    @Test
    public void errorsWithCyclicCausesAreReported() {
        Error error = new Error("first");
        error.initCause(new Error("second", error));
        JmcCheckerException thrown = failure(p -> p.threadThrows(error));
        assertTrue(thrown.getCause() == error, "another failure is reported");
    }

    // The variants of the strategy.

    /** The assertion of the thread fails the check of the variant. */
    private static void reportsAssertion(String strategy) {
        AssertionError failure =
                inChain(
                        failure(strategy, JmtWorkerRefusalProgram::threadFails),
                        AssertionError.class);
        assertNotNull(failure, "the failure of the thread is not in the causes");
        assertEquals("assertion of the thread", failure.getMessage());
    }

    /** A failed assertion of the thread fails the check under jmt-well-behaved. */
    @Test
    public void failedAssertionIsReportedWellBehaved() {
        reportsAssertion("jmt-well-behaved");
    }

    /** A failed assertion of the thread fails the check under jmt-blocked. */
    @Test
    public void failedAssertionIsReportedBlocked() {
        reportsAssertion("jmt-blocked");
    }

    /** A thread that ends normally does not fail the check under jmt. */
    @Test
    public void normalEndPasses() throws Exception {
        assertNotNull(check("jmt", JmtWorkerRefusalProgram::threadEnds));
    }

    /** A thread that ends normally does not fail the check under jmt-well-behaved. */
    @Test
    public void normalEndPassesWellBehaved() throws Exception {
        assertNotNull(check("jmt-well-behaved", JmtWorkerRefusalProgram::threadEnds));
    }

    /** A thread that ends normally does not fail the check under jmt-blocked. */
    @Test
    public void normalEndPassesBlocked() throws Exception {
        assertNotNull(check("jmt-blocked", JmtWorkerRefusalProgram::threadEnds));
    }

    /**
     * The strategy stops the thread that waits for the lock without end, and counts the execution
     * as blocked. The lock attempt of the thread started on the way out has no answer; that is no
     * failure.
     */
    @Test
    @Disabled(
            "A lock attempt of a thread started by a task that is being stopped waits for the turn"
                    + " of that task, which waits for the thread: the check does not end.")
    public void threadStartedByAStoppedThreadPassesBlocked() throws Exception {
        AtomicInteger stopped = new AtomicInteger();
        check("jmt-blocked", p -> p.stoppedThreadStartsAThread(stopped::incrementAndGet));
        assertTrue(stopped.get() > 0, "no thread was stopped");
    }
}
