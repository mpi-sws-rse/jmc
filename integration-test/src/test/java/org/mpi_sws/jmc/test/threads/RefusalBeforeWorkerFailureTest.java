package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * What a check reports if, in one iteration, a call that JMC does not model is refused and a thread
 * other than main, a worker, fails an assertion: the refusal, in whatever order the two happen,
 * because the failure can be a consequence of the refusal. Each of the two alone is reported as it
 * is.
 *
 * <p>The class is instrumented, so its {@code static} fields are constants of the compiler only: a
 * static initialiser would report to the runtime, which does not exist when JUnit loads the class.
 */
public class RefusalBeforeWorkerFailureTest {

    /** The bound on the iterations of a check. */
    private static final int ITERATIONS = 50;

    /** The time limit of a check, in seconds. */
    private static final int LIMIT_SECONDS = 60;

    /** What the check says about the refused call. */
    private static final String REFUSAL =
            "not supported: new java.util.concurrent.Semaphore(int)";

    /** Checks the program with the strategy; returns what the check fails with. */
    private static JmcCheckerException failure(
            String strategy, Consumer<RefusalBeforeWorkerFailureProgram> body) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .build());
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "refusal-and-worker-failure",
                        () -> body.accept(new RefusalBeforeWorkerFailureProgram()));
        return assertThrows(
                JmcCheckerException.class,
                () ->
                        assertTimeoutPreemptively(
                                Duration.ofSeconds(LIMIT_SECONDS), () -> checker.check(target)));
    }

    /** The check fails with the refusal, and the failure of a worker is not its cause. */
    private static void reportsRefusal(
            String strategy, Consumer<RefusalBeforeWorkerFailureProgram> body) throws Exception {
        JmcCheckerException thrown = failure(strategy, body);
        assertEquals(REFUSAL, thrown.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getCause().getClass());
    }

    /** The check fails with the assertion of the worker. */
    private static void reportsAssertion(String strategy) throws Exception {
        JmcCheckerException thrown =
                failure(strategy, RefusalBeforeWorkerFailureProgram::assertionAlone);
        String message = thrown.getMessage();
        assertTrue(
                message.matches("(?s)Task \\d+ failed in iteration \\d+: .*worker assertion.*"),
                "message: " + message);
        assertEquals(AssertionError.class, thrown.getCause().getClass());
        assertEquals("worker assertion", thrown.getCause().getMessage());
    }

    // The refusal comes first, and the assertion fails because of it.

    /** A worker is refused, then another one fails; strategy random. */
    @Test
    public void callThenAssertionRandom() throws Exception {
        reportsRefusal("random", RefusalBeforeWorkerFailureProgram::callThenAssertion);
    }

    /** A worker is refused, then another one fails; strategy trust. */
    @Test
    public void callThenAssertionTrust() throws Exception {
        reportsRefusal("trust", RefusalBeforeWorkerFailureProgram::callThenAssertion);
    }

    // The failure is recorded before the call is refused.

    /** A worker fails, then another one is refused; strategy random. */
    @Test
    public void assertionThenCallRandom() throws Exception {
        reportsRefusal("random", RefusalBeforeWorkerFailureProgram::assertionThenCall);
    }

    /** A worker fails, then another one is refused; strategy trust. */
    @Test
    public void assertionThenCallTrust() throws Exception {
        reportsRefusal("trust", RefusalBeforeWorkerFailureProgram::assertionThenCall);
    }

    // The strategy orders the two.

    /** One of two concurrent workers is refused, the other one fails; strategy random. */
    @Test
    public void callBesideAssertionRandom() throws Exception {
        reportsRefusal("random", RefusalBeforeWorkerFailureProgram::callBesideAssertion);
    }

    /** One of two concurrent workers is refused, the other one fails; strategy trust. */
    @Test
    public void callBesideAssertionTrust() throws Exception {
        reportsRefusal("trust", RefusalBeforeWorkerFailureProgram::callBesideAssertion);
    }

    // One worker does both: the assertion error replaces the exception of the refusal.

    /** A worker is refused and fails in its {@code finally} block; strategy random. */
    @Test
    public void assertionInFinallyRandom() throws Exception {
        reportsRefusal("random", RefusalBeforeWorkerFailureProgram::assertionInFinallyOfTheCall);
    }

    /** A worker is refused and fails in its {@code finally} block; strategy trust. */
    @Test
    public void assertionInFinallyTrust() throws Exception {
        reportsRefusal("trust", RefusalBeforeWorkerFailureProgram::assertionInFinallyOfTheCall);
    }

    // Each of the two alone.

    /** Without a refusal the failure of the worker is reported; strategy random. */
    @Test
    public void assertionAloneRandom() throws Exception {
        reportsAssertion("random");
    }

    /** Without a refusal the failure of the worker is reported; strategy trust. */
    @Test
    public void assertionAloneTrust() throws Exception {
        reportsAssertion("trust");
    }

    /** A worker is refused and nothing else fails; strategy random. */
    @Test
    public void callAloneRandom() throws Exception {
        reportsRefusal("random", RefusalBeforeWorkerFailureProgram::callAlone);
    }

    /** A worker is refused and nothing else fails; strategy trust. */
    @Test
    public void callAloneTrust() throws Exception {
        reportsRefusal("trust", RefusalBeforeWorkerFailureProgram::callAlone);
    }
}
