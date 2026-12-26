package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;

/**
 * Tests of the strategy {@code jmt} on a main thread that ends with a throwable that is no
 * assertion failure. The throwable reaches the checker as it does from a test method that is
 * called reflectively: inside an {@code InvocationTargetException} inside a {@code
 * RuntimeException}.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtMainFailureTest {

    private static JmcModelCheckerReport check(
            String strategy, Consumer<JmtMainFailureProgram> program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "main-failure",
                        () -> {
                            try {
                                program.accept(new JmtMainFailureProgram());
                            } catch (HaltTaskException | HaltExecutionException halt) {
                                throw halt;
                            } catch (Throwable thrown) {
                                throw new RuntimeException(new InvocationTargetException(thrown));
                            }
                        });
        return assertTimeoutPreemptively(
                Duration.ofSeconds(60), () -> new JmcModelChecker(config).check(target));
    }

    private static boolean inChain(Throwable thrown, Throwable sought) {
        int followed = 0;
        for (Throwable t = thrown; t != null && followed < 100; t = t.getCause(), followed++) {
            if (t == sought) {
                return true;
            }
        }
        return false;
    }

    private static boolean mentions(Throwable thrown, String text) {
        int followed = 0;
        for (Throwable t = thrown; t != null && followed < 100; t = t.getCause(), followed++) {
            if (String.valueOf(t.getMessage()).contains(text)) {
                return true;
            }
        }
        return false;
    }

    /** No execution reaches the exception: the check passes. */
    @Test
    public void exceptionOfAStoppedMainIsNotReported() throws Exception {
        RuntimeException failure = new IllegalStateException("of stopped main");
        assertNotNull(check("jmt-blocked", p -> p.mainBlocksAndThrowsWhenStopped(failure)));
    }

    /** An error of the virtual machine fails the check wherever it is thrown. */
    @Test
    public void virtualMachineErrorOfAStoppedMainFailsTheCheck() {
        Error failure = new StackOverflowError("of stopped main");
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check("jmt-blocked", p -> p.mainBlocksAndThrowsWhenStopped(failure)));
        assertTrue(inChain(thrown, failure), "the error is not in the causes: " + thrown);
    }

    /** As before, for an error of the virtual machine that has a cause. */
    @Test
    public void virtualMachineErrorWithACauseFailsTheCheck() {
        Error failure = new InternalError("of stopped main", new IOException("cause"));
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check("jmt-blocked", p -> p.mainBlocksAndThrowsWhenStopped(failure)));
        assertTrue(inChain(thrown, failure), "the error is not in the causes: " + thrown);
    }

    /** The exception of an execution fails the check and is named itself, not its cause. */
    @Test
    public void exceptionOfAnExecutionIsReportedByItsClass() {
        RuntimeException failure = new IllegalStateException("of main", new IOException("cause"));
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class, () -> check("jmt", p -> p.mainThrows(failure)));
        assertTrue(inChain(thrown, failure), "the exception is not in the causes: " + thrown);
        assertTrue(
                mentions(thrown, "Exception: java.lang.IllegalStateException"),
                "the exception is not named: " + thrown);
    }
}
