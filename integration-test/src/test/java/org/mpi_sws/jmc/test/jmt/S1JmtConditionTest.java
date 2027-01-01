package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A symbolic condition of the message-passing API under the strategy {@code jmt} follows the
 * rules of {@link JmtRefusalTest} for every refused event.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class S1JmtConditionTest {

    private static final String REFUSED =
            "MP_CONSTRAINT_EVENT is not supported by the strategy jmt";

    private static String error(Consumer<S1JmtConditionProgram> program) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(60),
                                        () ->
                                                new JmcModelChecker(
                                                                new JmcCheckerConfiguration.Builder()
                                                                        .strategyType("jmt")
                                                                        .numIterations(10000)
                                                                        .seed(1L)
                                                                        .build())
                                                        .check(
                                                                new JmcFunctionalTestTarget(
                                                                        "condition",
                                                                        () ->
                                                                                program.accept(
                                                                                        new S1JmtConditionProgram()))),
                                        "the check did not end"));
        System.out.println("S1 jmt: " + thrown.getMessage());
        return String.valueOf(thrown.getMessage());
    }

    @Test
    public void refusalCaughtInAnotherThreadEndsTheCheck() {
        assertTrue(error(S1JmtConditionProgram::inAnotherThread).contains(REFUSED));
    }

    /** A failure of the program that follows from the refusal is not a failure of the program. */
    @Test
    public void assertionFailureAfterTheRefusalDoesNotReplaceIt() {
        String error = error(S1JmtConditionProgram::thenMainFails);
        assertTrue(error.contains(REFUSED), error);
        assertFalse(error.contains(S1JmtConditionProgram.AFTER), error);
    }

    /**
     * The refusal is reported also if an earlier run has shown a certain failure of the
     * program: the checker reads its record first. For the events whose refusal jmt keeps
     * itself it is the other way round. Which order is explored first is not fixed here, so
     * both are tested: the failure comes first in one of the two programs.
     */
    @Test
    public void refusalIsReportedInPlaceOfACertainFailureOfAnEarlierRun() {
        Set<String> reported = new TreeSet<>();
        for (int failing : new int[] {0, 1}) {
            String error = error(p -> p.inOneOrderOnly(failing));
            reported.add(
                    error.contains(REFUSED)
                            ? "refusal"
                            : error.contains(S1JmtConditionProgram.CERTAIN) ? "failure" : error);
        }
        assertEquals(Set.of("refusal"), reported);
    }

    private static final AtomicInteger ASKED = new AtomicInteger();

    private static volatile boolean asks;

    /** Called by the clean-up code of the program: whether it is to ask for a condition. */
    static boolean asks() {
        ASKED.incrementAndGet();
        return asks;
    }

    /** The outcome of a check in which only clean-up code of a stopped task asks for a condition. */
    private static String stopped(
            String name, boolean ask, long maxEvents, Consumer<S1JmtConditionProgram> program) {
        ASKED.set(0);
        asks = ask;
        String outcome =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(60),
                        () -> {
                            try {
                                JmcModelCheckerReport report =
                                        new JmcModelChecker(
                                                        new JmcCheckerConfiguration.Builder()
                                                                .strategyType("jmt")
                                                                .numIterations(10000)
                                                                .maxEvents(maxEvents)
                                                                .seed(1L)
                                                                .build())
                                                .check(
                                                        new JmcFunctionalTestTarget(
                                                                "stopped",
                                                                () ->
                                                                        program.accept(
                                                                                new S1JmtConditionProgram())));
                                return "OK " + report.getErrorMessage();
                            } catch (JmcCheckerException e) {
                                return "FAILED " + e.getMessage();
                            }
                        },
                        "the check did not end");
        System.out.println("S1 jmt stopped: " + name + ", asks " + ask + ", stopped " + ASKED + ": " + outcome);
        return outcome;
    }

    /**
     * After a deadlock and after the bound of the events jmt fails the check by itself. By premise
     * (Clean-up) the code that a stopped task then runs is no part of an execution: the condition
     * that it asks for does not change the result.
     */
    @Test
    public void conditionOfAStoppedTaskIsIgnored() {
        for (boolean ask : new boolean[] {false, true}) {
            String deadlock = stopped("deadlock", ask, 0, S1JmtConditionProgram::afterADeadlock);
            assertTrue(deadlock.startsWith("FAILED Deadlock: "), deadlock);
            assertTrue(ASKED.get() > 0, "no clean-up code ran");
            String bound = stopped("bound", ask, 60, S1JmtConditionProgram::afterTheEventBound);
            assertTrue(bound.startsWith("FAILED The check is incomplete: "), bound);
            assertTrue(ASKED.get() > 0, "no clean-up code ran");
        }
    }

    /**
     * jmt does not support an assume, so its refusal stops no task: what comes after it is a part
     * of the execution, and the check fails with or without the condition.
     */
    @Test
    public void failedAssumeIsRefusedItself() {
        String plain = stopped("assume", false, 0, S1JmtConditionProgram::afterAFailedAssume);
        assertTrue(plain.contains("ASSUME_EVENT is not supported by the strategy jmt"), plain);
        String asking = stopped("assume", true, 0, S1JmtConditionProgram::afterAFailedAssume);
        assertEquals("FAILED " + REFUSED, asking);
    }
}
