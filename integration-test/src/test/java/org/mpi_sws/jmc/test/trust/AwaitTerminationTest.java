package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A task that waits in {@code awaitTermination} in a deadlock ends the check under trust and the
 * estimators built on it: in Java the time runs out and the program goes on, which JMC does not
 * explore. Other deadlocks do not end the check.
 */
@JmcIgnoreInstrumentation
public class AwaitTerminationTest {

    private static final String REFUSED =
            "not supported: awaitTermination of a thread pool in a deadlock, under trust";

    /** The estimators do not support {@code jmcManagedStatics=on}. */
    private static final String FIRST_USE =
            "is initialized at its first use, not supported by this strategy";

    private interface Program {
        void run() throws InterruptedException;
    }

    private static void check(String strategy, Program program) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(50)
                                .seed(1L)
                                .reportPath(Files.createTempDirectory("jmc-await").toString())
                                .debug(false)
                                .build());
        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () ->
                        checker.check(
                                new JmcFunctionalTestTarget(
                                        "await-termination",
                                        () -> {
                                            try {
                                                program.run();
                                            } catch (InterruptedException e) {
                                                throw new IllegalStateException(e);
                                            }
                                        })));
    }

    private static void refused(String strategy, Program program) {
        refused(strategy, REFUSED, program);
    }

    private static void refused(String strategy, String text, Program program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program));
        assertTrue(e.toString().contains(text), e.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "trust-estimation", "wg-trust-estimation", "testor"})
    void mainHoldsTheLock(String strategy) {
        // With the agent option the estimators end the check before, at the first use of a class.
        String text =
                "on".equals(System.getProperty("jmc.managedStatics")) && !strategy.equals("trust")
                        ? FIRST_USE
                        : REFUSED;
        refused(strategy, text, () -> AwaitTerminationProgram.mainHoldsTheLock(false));
        refused(strategy, text, () -> AwaitTerminationProgram.mainHoldsTheLock(true));
    }

    @Test
    void someExecutionsAreDeadlocks() {
        refused("trust", () -> AwaitTerminationProgram.oppositeOrders(true));
    }

    @Test
    void anotherThreadWaits() {
        refused("trust", AwaitTerminationProgram::inAThread);
    }

    @Test
    void nobodyWaits() throws Exception {
        check("trust", () -> AwaitTerminationProgram.oppositeOrders(false));
    }

    @Test
    void theWaitHasEnded() throws Exception {
        check("trust", AwaitTerminationProgram::deadlockAfterTheWait);
    }

    @Test
    void anAssumptionIsFalse() {
        refused("trust", AwaitTerminationProgram::assumptionAfterTheWait);
        refused("trust", AwaitTerminationProgram::falseAssumption);
    }
}
