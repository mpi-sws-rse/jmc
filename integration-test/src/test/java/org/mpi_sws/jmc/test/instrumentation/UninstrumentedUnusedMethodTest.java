package org.mpi_sws.jmc.test.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * One method that is too large after the instrumentation leaves its whole class uninstrumented,
 * even if nothing calls the method. The check of a program in such a class ends with "not
 * supported" and the name of the class. For the same program without that method, the check
 * finds the lost update.
 *
 * <p>An uninstrumented class stays loaded, and every later check of its JVM is refused, so each
 * method needs a JVM of its own.
 */
@JmcIgnoreInstrumentation
public class UninstrumentedUnusedMethodTest {

    /** What a check says about the class with the large method. */
    private static final String REFUSAL =
            "not supported: class org.mpi_sws.jmc.test.instrumentation.LargeClassWithUnusedMethod"
                    + " could not be instrumented";

    /**
     * The largest number of executions of a check. The program has few interleavings, and many of
     * them lose an update, so both strategies find one long before this number.
     */
    private static final int ITERATIONS = 1000;

    /** Checks the program with the strategy and returns the exception that ends the check. */
    private static JmcCheckerException failure(
            String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(ITERATIONS)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/jmc-report")
                                .build());
        JmcFunctionalTestTarget target = new JmcFunctionalTestTarget("unused-method", program);
        return assertThrows(JmcCheckerException.class, () -> checker.check(target));
    }

    /** The check of the class with the large method ends with the refusal. */
    private static void largeClassIsRefused(String strategy) throws JmcCheckerException {
        JmcCheckerException e = failure(strategy, LargeClassWithUnusedMethod::run);
        assertEquals(REFUSAL, e.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, e.getCause().getClass());
    }

    /** The check of the class without the large method ends with the error of the program. */
    private static void smallClassLostUpdateIsFound(String strategy) throws JmcCheckerException {
        JmcCheckerException e = failure(strategy, SmallClassWithoutIt::run);
        assertEquals(AssertionError.class, e.getCause().getClass());
        assertEquals("lost update", e.getCause().getMessage());
    }

    /** With the large method; strategy random. */
    @Test
    void largeClassIsRefusedRandom() throws Exception {
        largeClassIsRefused("random");
    }

    /** With the large method; strategy trust. */
    @Test
    void largeClassIsRefusedTrust() throws Exception {
        largeClassIsRefused("trust");
    }

    /** Without the large method; strategy random. */
    @Test
    void smallClassLostUpdateIsFoundRandom() throws Exception {
        smallClassLostUpdateIsFound("random");
    }

    /** Without the large method; strategy trust. */
    @Test
    void smallClassLostUpdateIsFoundTrust() throws Exception {
        smallClassLostUpdateIsFound("trust");
    }
}
