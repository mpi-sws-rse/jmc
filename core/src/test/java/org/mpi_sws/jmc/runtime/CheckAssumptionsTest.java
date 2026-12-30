package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** The result of a check states what the replacements that the program used assume. */
class CheckAssumptionsTest {

    private static final String A = "a holds";
    private static final String B = "b holds";

    private static JmcModelCheckerReport check(
            String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10)
                        .reportPath("build/test-results/check-assumptions")
                        .build();
        return new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("assumptions", program));
    }

    private static String assumption(JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        return check("trust", program).getAssumption();
    }

    @Test
    void oneIsStatedAndTheNextCheckForgetsIt() throws JmcCheckerException {
        assertEquals(
                A,
                assumption(
                        () -> {
                            CheckAssumptions.note(A);
                            CheckAssumptions.note(A);
                        }));
        assertNull(assumption(() -> {}));
        assertEquals(A, check("random", () -> CheckAssumptions.note(A)).getAssumption());
        assertNull(check("random", () -> {}).getAssumption());
    }

    @Test
    void theOrderOfTheNotesDoesNotMatter() throws JmcCheckerException {
        String both = "a holds and b holds";
        assertEquals(
                both,
                assumption(
                        () -> {
                            CheckAssumptions.note(A);
                            CheckAssumptions.note(B);
                        }));
        assertEquals(
                both,
                assumption(
                        () -> {
                            CheckAssumptions.note(B);
                            CheckAssumptions.note(A);
                        }));
    }

    /** Clean-up code after a failed assumption runs in Java too, and the other tasks see what it does. */
    @Test
    void cleanUpAfterAFailedAssumptionCounts() throws JmcCheckerException {
        for (String strategy : List.of("trust", "random")) {
            JmcModelCheckerReport report =
                    check(
                            strategy,
                            () -> {
                                JmcThread worker =
                                        new JmcThread(
                                                () -> {
                                                    CheckAssumptions.note(A);
                                                    try {
                                                        JmcAssume.assume(false);
                                                    } finally {
                                                        CheckAssumptions.note(B);
                                                    }
                                                });
                                worker.start();
                                try {
                                    worker.join1();
                                } catch (InterruptedException e) {
                                    throw new IllegalStateException(e);
                                }
                            });
            assertEquals("a holds and b holds", report.getAssumption(), strategy);
        }
    }

    /** What a task does after JMC has stopped it is no part of an execution. */
    @Test
    void aTaskThatJmcHasStoppedNotesNothing() throws JmcCheckerException {
        AtomicBoolean reached = new AtomicBoolean();
        String stated =
                assumption(
                        () -> {
                            JmcThread worker =
                                    new JmcThread(
                                            () -> {
                                                CheckAssumptions.note(A);
                                                JmcRuntime.noteStop();
                                                CheckAssumptions.note(B);
                                                reached.set(true);
                                            });
                            worker.start();
                        });
        assertTrue(reached.get());
        assertEquals(A, stated);
    }

    @Test
    void aCheckThatEndsAtItsTimeLimitStatesIt() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(Integer.MAX_VALUE)
                        .timeout(Duration.ofMillis(300))
                        .reportPath("build/test-results/check-assumptions")
                        .build();
        JmcModelCheckerReport report =
                new JmcModelChecker(config)
                        .check(new JmcFunctionalTestTarget("limit", () -> CheckAssumptions.note(A)));
        assertTrue(report.getTotalIterations() < Integer.MAX_VALUE);
        assertEquals(A, report.getAssumption());
    }

    /** A thread of the first check goes on during the second one. */
    @Test
    void aThreadOfAnEarlierCheckNotesNothing() throws JmcCheckerException {
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch noted = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        String first =
                assumption(
                        () -> {
                            long generation = Generation.current();
                            Thread old =
                                    new Thread(
                                            () -> {
                                                Generation.carry(generation);
                                                try {
                                                    go.await();
                                                    CheckAssumptions.note(A);
                                                } catch (Throwable t) {
                                                    failure.set(t);
                                                }
                                                noted.countDown();
                                            });
                            old.setDaemon(true);
                            old.start();
                        });
        assertNull(first);
        String second =
                assumption(
                        () -> {
                            CheckAssumptions.note(B);
                            go.countDown();
                            try {
                                noted.await();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        });
        assertNull(failure.get());
        assertEquals(B, second);
    }

    @Test
    void anIncompleteCheckStaysIncomplete() throws JmcCheckerException {
        JmcModelCheckerReport report =
                check(
                        "trust",
                        () -> {
                            CheckAssumptions.note(A);
                            JmcRuntime.noteIncomplete("something not seen");
                        });
        assertEquals("something not seen", report.getIncomplete());
        assertEquals(A, report.getAssumption());
    }

    @Test
    void aFailureStaysAFailure() throws JmcCheckerException {
        JmcCheckerException failure =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "trust",
                                        () -> {
                                            CheckAssumptions.note(A);
                                            throw new AssertionError("wrong");
                                        }));
        assertNotNull(failure.getMessage());
        assertTrue(failure.getMessage().contains("wrong"), failure.getMessage());
        assertTrue(!failure.getMessage().contains(A), failure.getMessage());
        assertNull(assumption(() -> {}));
    }
}
