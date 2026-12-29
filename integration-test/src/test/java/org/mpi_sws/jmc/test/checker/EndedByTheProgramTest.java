package org.mpi_sws.jmc.test.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;

/** Main ends the check itself. JMC has not explored every execution then, and says so. */
public class EndedByTheProgramTest {

    private static final String NOTE = "the program ended the check with HaltCheckerException";

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(5)
                                .seed(1L)
                                .reportPath("build/test-results/ended-by-the-program")
                                .build())
                .check(new JmcFunctionalTestTarget("end", program::run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust", "must", "mp-state"})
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

    /** A thread cannot end the check: its halt is not taken for the end of the exploration. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aThreadThatSaysItIsDone(String strategy) throws Exception {
        String result;
        try {
            result =
                    String.valueOf(
                            check(
                                            strategy,
                                            () ->
                                                    new Thread(
                                                                    () -> {
                                                                        throw HaltCheckerException.ok();
                                                                    })
                                                            .start())
                                    .getIncomplete());
        } catch (JmcCheckerException e) {
            result = "failed: " + e.getMessage();
        }
        assertTrue(!result.equals("null"), "a silent pass");
    }
}
