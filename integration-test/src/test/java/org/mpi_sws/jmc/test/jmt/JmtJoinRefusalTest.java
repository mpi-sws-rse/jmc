package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Test of the strategy {@code jmt} on the join of a thread that is not started, which the
 * strategy does not support: the check has to end with an error that says so.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtJoinRefusalTest {

    private static boolean mentions(Throwable thrown, String text) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = thrown; t != null && seen.add(t); t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains(text)) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void joinOfAThreadThatIsNotStartedIsRefused() throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "join-refusal",
                        () -> new JmtJoinRefusalProgram().joinOfAThreadThatIsNotStarted());
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(60),
                                        () -> new JmcModelChecker(config).check(target),
                                        "the check did not end"));
        assertTrue(mentions(thrown, "is not started"), String.valueOf(thrown));
    }
}
