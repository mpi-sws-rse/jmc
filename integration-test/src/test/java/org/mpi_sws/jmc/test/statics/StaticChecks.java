package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

/** Runs checks of programs with static state, for the tests of this package. */
@JmcIgnoreInstrumentation
final class StaticChecks {

    /** More iterations than any program here has executions under trust, which ends by itself. */
    private static final int TRUST_BOUND = 50;

    /** The seed of a check that names none. */
    static final long SEED = 1;

    /** How the message starts if {@code trust} finds that an execution was not repeated. */
    private static final String NOT_REPEATED =
            "This is no result about the program: it did not repeat an execution";

    private StaticChecks() {}

    /** Skips the test unless the agent of this JVM manages static initialisation. */
    static void assumeManagedStatics() {
        assumeTrue(
                "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY)),
                "the agent does not manage static initialisation in this JVM");
    }

    /** Skips the test if the agent of this JVM manages static initialisation. */
    static void assumeNoManagedStatics() {
        assumeFalse(
                "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY)),
                "the agent manages static initialisation in this JVM");
    }

    /**
     * The message for a use of a static field that the initialiser of the class has used before
     * it failed with a NumberFormatException, in every execution after that one.
     */
    static String initialiserFailed(Class<?> type) {
        return "not supported: the static initializer of class "
                + type.getName()
                + " has ended with an exception (java.lang.NumberFormatException); JMC cannot run"
                + " it again, so the static fields"
                + " that it has used can hold values that no execution in Java has";
    }

    /**
     * The message of the second execution of the check in which the initialiser has failed with a
     * NumberFormatException.
     */
    static String checkCannotGoOn(Class<?> type) {
        return "not supported: the static initializer of class "
                + type.getName()
                + " has ended with an exception (java.lang.NumberFormatException); JMC cannot run"
                + " it again, so the check cannot go on";
    }

    /** As {@link #checkCannotGoOn}, if JMC has ended the thread inside the initialiser. */
    static String checkCannotGoOnAfterAStop(Class<?> type) {
        return "not supported: the static initializer of class "
                + type.getName()
                + " has ended with JMC ending its thread, not with an exception of the program; JMC"
                + " cannot run it again, so the check cannot go on";
    }

    /** As {@link #initialiserFailed}, if JMC has ended the thread inside the initialiser. */
    static String initialiserStopped(Class<?> type) {
        return "not supported: the static initializer of class "
                + type.getName()
                + " has ended with JMC ending its thread, not with an exception of the program; JMC"
                + " cannot run it again, so the static fields that it has used can hold values that"
                + " no execution in Java has";
    }

    /**
     * The message for a use of a static field of a class whose initialiser failed at a rerun, or
     * of one that this initialiser had used in its first run.
     */
    static String failedWhenRunAgain(Class<?> type, Class<? extends Throwable> thrown) {
        return "not supported: the static initializer of class "
                + type.getName()
                + " has ended with an exception ("
                + thrown.getName()
                + ") when JMC ran it again, so the static fields that it uses can hold values that"
                + " no execution in Java has";
    }

    /** How the message for a use of a field of an interface ends. */
    static final String INTERFACE_FIELD = " is an interface with a field that is not a constant";

    /** The message for a use of a field of the interface. */
    static String fieldOfInterface(Class<?> type) {
        return "not supported: class " + type.getName() + INTERFACE_FIELD;
    }

    /**
     * Runs a check of five iterations that has to end as not supported after the given execution.
     * What that execution itself finds is no answer of the check and is not looked at. Under
     * {@code trust} a second execution can end while the initialisers are run again, before the
     * program starts: they come at another place than in the first one.
     *
     * @param execution the number of the execution, from 1
     * @param before what the executions before it have to find
     * @return the message
     */
    static <T> String refusalIn(
            int execution, String strategy, List<T> before, Supplier<T> program) {
        int[] started = new int[1];
        List<T> seen = new ArrayList<>();
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        strategy,
                                        5,
                                        () -> {
                                            started[0]++;
                                            seen.add(program.get());
                                        }),
                        () -> strategy + ": not refused, found " + seen);
        assertEquals(
                JmcUnsupportedFeatureException.class,
                thrown.getCause() == null ? null : thrown.getCause().getClass(),
                strategy + ": " + thrown.getMessage() + ", found " + seen);
        boolean endedEarly =
                "trust".equals(strategy) && execution == 2 && started[0] == execution - 1;
        assertTrue(
                started[0] == execution || endedEarly,
                strategy + ": started " + started[0] + ", found " + seen);
        assertTrue(seen.size() >= before.size(), strategy + ": found " + seen);
        assertEquals(before, seen.subList(0, before.size()), strategy + ": before the refusal");
        return thrown.getMessage();
    }

    /**
     * Asserts that the first execution finds the value and that the second one, the first that
     * runs the initialisers again, is refused with the message. Under {@code trust} the check can
     * end there because the initialisers have come at another place.
     */
    static <T> void assertRefusedOnceRunAgain(
            String strategy, T first, Supplier<T> program, String message) {
        String found = refusalIn(2, strategy, List.of(first), program);
        if (!"trust".equals(strategy) || !found.startsWith(NOT_REPEATED)) {
            assertEquals(message, found, strategy);
        }
    }

    /**
     * Runs a check.
     *
     * @param seed the seed of the strategy
     * @param iterations the largest number of iterations
     * @param maxEvents the largest number of events of an execution; 0 for no bound
     */
    private static JmcModelCheckerReport check(
            String strategy, long seed, int iterations, long maxEvents, Runnable program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .seed(seed)
                        .numIterations(iterations)
                        .maxEvents(maxEvents)
                        .reportPath("build/test-results/statics")
                        .build();
        return new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("statics", program::run));
    }

    /** Runs a check with at most the given number of iterations. */
    static JmcModelCheckerReport check(String strategy, int iterations, Runnable program)
            throws JmcCheckerException {
        return check(strategy, SEED, iterations, 0, program);
    }

    /** Runs a check and returns what the program found in each execution, in their order. */
    static <T> List<T> observe(String strategy, int iterations, Supplier<T> program)
            throws JmcCheckerException {
        return observe(strategy, SEED, iterations, program);
    }

    /** As {@link #observe(String, int, Supplier)}, with a seed for the strategy. */
    static <T> List<T> observe(String strategy, long seed, int iterations, Supplier<T> program)
            throws JmcCheckerException {
        List<T> seen = new ArrayList<>();
        check(strategy, seed, iterations, 0, () -> seen.add(program.get()));
        return seen;
    }

    /** Asserts that there was an execution, and that each one found the initial state. */
    static <T> void assertAllInitial(T initial, List<T> seen, String where) {
        assertFalse(seen.isEmpty(), where + ": no execution");
        assertEquals(Collections.nCopies(seen.size(), initial), seen, where);
    }

    /** Runs two checks and asserts that each execution of both found the initial state. */
    static <T> void assertTwoChecksInitial(String strategy, T initial, Supplier<T> program)
            throws JmcCheckerException {
        for (int i = 1; i <= 2; i++) {
            assertAllInitial(initial, observe(strategy, 3, program), strategy + ", check " + i);
        }
    }

    /** Runs a check of a racy program; asserts several executions, all from the initial state. */
    static <T> void assertRacyCheckInitial(
            String strategy, T initial, Supplier<T> program, String where)
            throws JmcCheckerException {
        List<T> seen = observe(strategy, 5, program);
        assertTrue(seen.size() > 1, where + ": executions " + seen.size());
        assertAllInitial(initial, seen, where);
    }

    /** As {@link #assertTwoChecksInitial}, with several executions in each check. */
    static <T> void assertTwoRacyChecksInitial(
            String strategy, T initial, Supplier<T> program) throws JmcCheckerException {
        for (int i = 1; i <= 2; i++) {
            assertRacyCheckInitial(strategy, initial, program, strategy + ", check " + i);
        }
    }

    /**
     * Runs a check under trust to its end.
     *
     * @return by result, the number of executions with it
     */
    static Map<Integer, Integer> explored(IntSupplier program)
            throws JmcCheckerException {
        List<Integer> results = new ArrayList<>();
        JmcModelCheckerReport report =
                check("trust", TRUST_BOUND, () -> results.add(program.getAsInt()));
        assertEquals(report.getTotalIterations().intValue(), results.size(), "executions");
        Map<Integer, Integer> counts = new TreeMap<>();
        results.forEach(result -> counts.merge(result, 1, Integer::sum));
        return counts;
    }

    /** Returns how many of the executions of a check that finds no failure were blocked, as "1 of 2". */
    static String blocked(String strategy, int iterations, Runnable program) throws JmcCheckerException {
        JmcModelCheckerReport report = check(strategy, iterations, program);
        return report.getBlockedIterations() + " of " + report.getTotalIterations();
    }

    /**
     * Asserts that a check ends as not supported.
     *
     * @param parts texts that the message has to contain
     */
    static void assertRefused(String strategy, Runnable program, String... parts) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, 5, program));
        String message = thrown.getMessage();
        assertTrue(message.startsWith("not supported: "), message);
        for (String part : parts) {
            assertTrue(message.contains(part), message + " does not contain: " + part);
        }
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getCause().getClass());
    }

    /**
     * Returns the number of events of the longest execution of a check: the smallest bound on the
     * events of an execution with which the check is complete. The end of a task never passes the
     * bound, so an end that is the last event is not counted.
     */
    static int longestExecution(String strategy, int iterations, Runnable program)
            throws JmcCheckerException {
        int tooSmall = 0;
        int enough = 256;
        assertTrue(isComplete(strategy, iterations, enough, program), "bound " + enough);
        while (enough - tooSmall > 1) {
            int middle = (tooSmall + enough) / 2;
            if (isComplete(strategy, iterations, middle, program)) {
                enough = middle;
            } else {
                tooSmall = middle;
            }
        }
        return enough;
    }

    /** Runs a check, and tells whether no execution has more events than the bound. */
    static boolean isComplete(
            String strategy, int iterations, int maxEvents, Runnable program)
            throws JmcCheckerException {
        try {
            check(strategy, SEED, iterations, maxEvents, program);
            return true;
        } catch (JmcCheckerException e) {
            if (!String.valueOf(e.getMessage()).startsWith("The check is incomplete")) {
                throw e;
            }
            return false;
        }
    }
}
