package org.mpi_sws.jmc.api.util.statements;

import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.strategies.mp.AssertionSummariser;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;

/**
 * Assertion statements for use in JMC tests.
 *
 * <p>The concrete-boolean overloads throw an {@link AssertionError} when the condition is false —
 * this is the checker's "bug found" path (the model checker records the offending trace and reports
 * the failure). The {@link org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula} overloads instead
 * report a {@code SYMB_ASSERT_EVENT}, yield to obtain a concrete boolean result from the (symbolic)
 * strategy, and then assert that result.
 */
public class JmcAssert {

    /**
     * Asserts that a concrete condition holds, throwing an {@link AssertionError} otherwise.
     *
     * @param condition the condition that must be {@code true}
     */
    public static void check(boolean condition) {
        if (!condition) {
            AssertionError e = new AssertionError("Assertion failed");
            reportToMessagePassing(e);
            throw e;
        }
    }

    /**
     * Asserts that a concrete condition holds, throwing an {@link AssertionError} with the given
     * message otherwise.
     *
     * @param condition the condition that must be {@code true}
     * @param message the failure message
     */
    public static void check(boolean condition, String message) {
        if (!condition) {
            AssertionError e = new AssertionError(message);
            reportToMessagePassing(e);
            throw e;
        }
    }

    /**
     * Hands a failed check to the message-passing runtime, which summarises it as the failing process's status when
     * the run's strategy does. {@link MpThread} is touched only then: under a shared-memory strategy this call does not
     * initialise it, so its class initialisation (which can fail, e.g. with {@link MpThread#VIRTUAL_THREADS_PROPERTY}
     * set on a JDK without virtual threads) cannot replace the {@link AssertionError}.
     *
     * @param error the error about to be thrown
     */
    private static void reportToMessagePassing(AssertionError error) {
        if (JmcRuntime.strategy() instanceof AssertionSummariser s && s.summarisesAssertions()) {
            MpThread.reportAssertion(error);
        }
    }

    /**
     * Asserts a symbolic boolean formula.
     *
     * <p>Reports a {@code SYMB_ASSERT_EVENT} carrying the formula and yields; the answer of the strategy is
     * then asserted via {@link #check(boolean)}. No strategy of JMC answers this event at present, so the check
     * fails with {@link org.mpi_sws.jmc.runtime.JmcUnsupportedEventException}.
     *
     * @param formula the symbolic boolean formula that must hold
     */
    public static void check(JmcBooleanFormula formula) {
        check(ask(formula));
    }

    /**
     * Asserts a symbolic boolean formula, reporting the given message on failure.
     *
     * <p>Like {@link #check(JmcBooleanFormula)} but the resolved result is asserted via {@link
     * #check(boolean, String)} with {@code message}.
     *
     * @param formula the symbolic boolean formula that must hold
     * @param message the failure message
     */
    public static void check(JmcBooleanFormula formula, String message) {
        check(ask(formula), message);
    }

    /** Asks the strategy whether the formula holds. Without an answer the check fails. */
    private static boolean ask(JmcBooleanFormula formula) {
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.SYMB_ASSERT_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("booleanFormula", formula)
                        .build();
        Object answer = JmcRuntime.updateEventAndYield(event);
        if (answer instanceof PrimitiveValue value) {
            return value.asBoolean();
        }
        throw JmcRuntime.unanswered(
                JmcRuntimeEvent.Type.SYMB_ASSERT_EVENT, "the strategy (it gave no answer: " + answer + ")");
    }
}
