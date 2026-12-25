package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of the strategy {@code jmt} on programs whose failure has a text that is code of the
 * program. The strategy must report such a failure without running that code.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtFailureTextTest {

    /**
     * The failure of an execution is of a class of the program whose text reads a volatile
     * field. The check ends with the failure; it does not wait for an event that the text
     * raises.
     */
    @Test
    public void failureWhoseTextReadsAFieldIsReported() throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "failure-text", () -> new JmtFailureTextProgram().failsAfterTheJoin());
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(60),
                                        () -> new JmcModelChecker(config).check(target)));
        // The text of the failure is not asked for here either.
        boolean found = false;
        for (Throwable t = thrown; t != null && !found; t = t.getCause()) {
            found = t instanceof JmtFailureTextProgram.ReadingFailure;
        }
        assertTrue(found, "the failure of the program is not in " + thrown.getClass().getName());
    }
}
