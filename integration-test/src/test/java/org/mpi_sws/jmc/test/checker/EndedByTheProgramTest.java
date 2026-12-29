package org.mpi_sws.jmc.test.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;

import java.util.concurrent.atomic.AtomicInteger;

/** Main ends the check itself. JMC has not explored every execution then, and says so. */
public class EndedByTheProgramTest {

    private static final String NOTE = "the program ended the check with HaltCheckerException";

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws JmcCheckerException {
        return check(strategy, 1L, program);
    }

    private static JmcModelCheckerReport check(String strategy, long seed, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(5)
                                .seed(seed)
                                .reportPath("build/test-results/ended-by-the-program")
                                .build())
                .check(new JmcFunctionalTestTarget("end", program::run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust", "must", "mp-state", "mp-random"})
    void mainSaysThatItIsDone(String strategy) throws Exception {
        for (HaltCheckerException halt :
                new HaltCheckerException[] {HaltCheckerException.ok(), HaltCheckerException.timeout()}) {
            JmcModelCheckerReport report =
                    check(
                            strategy,
                            () -> {
                                throw halt;
                            });
            assertEquals(NOTE, report.getIncomplete());
            assertEquals(1, report.getTotalIterations());
            assertNull(report.getErrorMessage());
        }
    }

    /** The next check does not take over the note. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust", "must", "mp-state"})
    void withoutAHaltTheCheckIsComplete(String strategy) throws Exception {
        assertNull(check(strategy, () -> {}).getIncomplete());
    }

    /** What a thread has done wrong before is still reported. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aFailureOfAThreadIsReported(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        strategy,
                                        () -> {
                                            Thread thread =
                                                    new Thread(
                                                            () -> {
                                                                throw new AssertionError("of the thread");
                                                            });
                                            thread.start();
                                            try {
                                                thread.join();
                                            } catch (InterruptedException i) {
                                                throw new IllegalStateException(i);
                                            }
                                            throw HaltCheckerException.ok();
                                        }));
        assertTrue(e.getMessage().contains("of the thread"), e.getMessage());
    }

    /**
     * The same for a process. Main may end the check before the process has run; then nothing has failed yet, and the
     * check is incomplete. With {@code await} it never does.
     */
    @ParameterizedTest
    @CsvSource({"must, false", "must, true", "mp-random, false", "mp-random, true"})
    void aFailureOfAProcessIsReported(String strategy, boolean await) throws Exception {
        int reported = 0;
        for (long seed = 1; seed <= 200; seed++) {
            boolean[] failed = new boolean[1];
            String message = null;
            try {
                JmcModelCheckerReport report =
                        check(
                                strategy,
                                seed,
                                () -> {
                                    // The first draws of small seeds are the same: this one is not looked at.
                                    Nondet.chooseIndex(2);
                                    MpProcess.Handle p =
                                            MpProcess.spawn(
                                                    "p",
                                                    () -> {
                                                        failed[0] = true;
                                                        throw new AssertionError("of the process");
                                                    });
                                    if (await) {
                                        try {
                                            p.await();
                                        } catch (RuntimeException | Error e) {
                                            // main goes on
                                        }
                                    } else {
                                        Nondet.chooseIndex(2);
                                    }
                                    throw HaltCheckerException.ok();
                                });
                assertEquals(NOTE, report.getIncomplete());
            } catch (JmcCheckerException e) {
                message = String.valueOf(e.getMessage());
                assertTrue(message.contains("of the process"), message);
                reported++;
            }
            assertEquals(failed[0], message != null, "failed, and reported");
        }
        if (await || !strategy.equals("must")) {
            // The first execution of must runs main first.
            assertTrue(reported > 0, "the process never ran");
        }
    }

    /** In a thread the halt is an exception like any other: it ends the thread, and the exploration goes on. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void aHaltInAThreadDoesNotEndTheCheck(String strategy) throws Exception {
        JmcModelCheckerReport report =
                check(
                        strategy,
                        () ->
                                new Thread(
                                                () -> {
                                                    throw HaltCheckerException.ok();
                                                })
                                        .start());
        assertEquals(5, report.getTotalIterations());
        assertNull(report.getIncomplete());
    }

    /** The same under a search: it takes as many executions as with an exception of the program. */
    @Test
    void aHaltInAThreadDoesNotEndTheSearch() throws Exception {
        JmcModelCheckerReport halt = search(HaltCheckerException.ok());
        JmcModelCheckerReport exception = search(new IllegalStateException("of the program"));
        assertTrue(exception.getTotalIterations() > 1, "one execution only");
        assertEquals(exception.getTotalIterations(), halt.getTotalIterations());
        assertNull(halt.getIncomplete());
    }

    private static JmcModelCheckerReport search(RuntimeException end) throws JmcCheckerException {
        return check(
                "trust",
                () -> {
                    AtomicInteger x = new AtomicInteger();
                    new Thread(
                                    () -> {
                                        x.set(1);
                                        throw end;
                                    })
                            .start();
                    x.get();
                });
    }
}
