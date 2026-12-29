package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mpi_sws.jmc.test.statics.StaticChecks.initialiserFailed;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;
import static org.mpi_sws.jmc.test.statics.StaticChecks.refusalIn;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.test.statics.FailedInitialiserPrograms.Bad;
import org.mpi_sws.jmc.test.statics.FailedInitialiserPrograms.InnerFails;

/**
 * Static initialisers that end with a throwable, under an agent that does not manage static
 * initialisation. The JVM runs such an initialiser once and JMC does not run it again, while the
 * classes that it wrote get their initial values again. So the execution in which it fails is the
 * JVM's and counts, and every execution after it in the JVM is refused.
 *
 * <p>The record of the failure lasts for the life of the JVM: each method needs a JVM of its own.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class FailedInitialiserTest {

    @BeforeEach
    void onlyWithoutManagedStatics() {
        StaticChecks.assumeNoManagedStatics();
    }

    /** Asserts that a check of a program that uses no class of the others is refused at once. */
    private static void assertLaterCheckRefused(String strategy, Class<?> failed) {
        assertEquals(
                initialiserFailed(failed),
                refusalIn(1, strategy, List.of(), FailedInitialiserPrograms::harmless));
    }

    /**
     * Execution 1: the JVM initialises Table (0), Bad sets it to 7 and throws, the program catches
     * the error and finds 7. Execution 2: Table is set to 0 again and Bad does nothing any more,
     * so the program finds 0, which Java never gives; the check has to end as not supported.
     */
    private static void caught(String strategy) {
        assertEquals(
                initialiserFailed(Bad.class),
                refusalIn(2, strategy, List.of(7), FailedInitialiserPrograms::catchesTheError));
        assertLaterCheckRefused(strategy, Bad.class);
    }

    @Test
    void caughtRandom() {
        caught("random");
    }

    @Test
    void caughtPct() {
        caught("pct");
    }

    @Test
    void caughtTrust() {
        caught("trust");
    }

    /** The only execution of a check is the one in which the initialiser fails: no refusal. */
    @Test
    void onlyExecution() throws JmcCheckerException {
        assertEquals(
                List.of(7), observe("random", 1, FailedInitialiserPrograms::catchesTheError));
        assertLaterCheckRefused("random", Bad.class);
    }

    /**
     * The program does not catch the error: main ends with it in execution 1. It is neither an
     * assertion failure nor a halt nor an {@code Exception}, so the checker passes it on as it is.
     */
    private static void uncaught(String strategy) {
        ExceptionInInitializerError thrown =
                assertThrows(
                        ExceptionInInitializerError.class,
                        () ->
                                observe(
                                        strategy,
                                        5,
                                        FailedInitialiserPrograms::doesNotCatchTheError));
        assertEquals(NumberFormatException.class, thrown.getCause().getClass());
        assertLaterCheckRefused(strategy, Bad.class);
    }

    @Test
    void uncaughtRandom() {
        uncaught("random");
    }

    @Test
    void uncaughtPct() {
        uncaught("pct");
    }

    @Test
    void uncaughtTrust() {
        uncaught("trust");
    }

    /**
     * The outer initialiser catches the error of the inner one and completes with 5. The inner one
     * has failed all the same, and is the one that the message names.
     */
    private static void nested(String strategy) {
        assertEquals(
                initialiserFailed(InnerFails.class),
                refusalIn(2, strategy, List.of(5), FailedInitialiserPrograms::outerCatches));
        assertLaterCheckRefused(strategy, InnerFails.class);
    }

    @Test
    void nestedRandom() {
        nested("random");
    }

    @Test
    void nestedPct() {
        nested("pct");
    }

    @Test
    void nestedTrust() {
        nested("trust");
    }

    /** Both initialisers fail, the inner one first: the message keeps the first name. */
    @Test
    void bothFail() {
        assertEquals(
                initialiserFailed(InnerFails.class),
                refusalIn(2, "random", List.of(3), FailedInitialiserPrograms::bothFail));
    }

    /**
     * Two initialisers need each other, and the inner one throws after it has read the outer
     * class; with it the outer one fails. A later check of other classes is refused for the
     * failure, whose class is the inner one.
     */
    private static void cycle(String strategy, Class<?> failed) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertEquals(List.of("unusable"), observe(strategy, 1, programs::throwingPair), strategy);
        Supplier<String> others = programs::pairAfterThrowing;
        assertEquals(initialiserFailed(failed), refusalIn(1, strategy, List.of(), others));
    }

    @Test
    void cycleRandom() throws JmcCheckerException {
        cycle("random", InitOrderUnderRandom.ThrowingNested.class);
    }

    @Test
    void cyclePct() throws JmcCheckerException {
        cycle("pct", InitOrderUnderPct.ThrowingNested.class);
    }

    @Test
    void cycleTrust() throws JmcCheckerException {
        cycle("trust", InitOrderUnderTrust.ThrowingNested.class);
    }
}
