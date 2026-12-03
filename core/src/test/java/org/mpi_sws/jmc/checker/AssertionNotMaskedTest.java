package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * An assertion that fails in the main thread must be reported as that assertion. With the {@code trust} strategy in
 * debug mode, the end of every iteration checks the explored graph's consistency, which requires each task to end with
 * a finish event; a main thread stopped by the assertion has none. That check ran in the checker's {@code finally}
 * block and its failure ("Explored an inconsistent execution graph") replaced the assertion in flight.
 */
class AssertionNotMaskedTest {

    private static JmcCheckerConfiguration config(boolean debug, int iterations) throws Exception {
        Path report = Files.createTempDirectory("jmc-assert-mask");
        return new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .numIterations(iterations)
                .seed(1L)
                .reportPath(report.toString())
                .debug(debug)
                .build();
    }

    private static String failureOf(JmcCheckerConfiguration config) {
        JmcModelChecker checker = new JmcModelChecker(config);
        JmcCheckerException thrown = assertThrows(JmcCheckerException.class,
                () -> checker.check(new JmcFunctionalTestTarget("main-assert", () -> {
                    throw new AssertionError("main failed its check");
                })),
                "a failed assertion must fail the run");
        return String.valueOf(thrown.getMessage());
    }

    @Test
    void mainThreadAssertion_isReported_inDebugMode() throws Exception {
        for (int iterations : new int[] {1, 5}) {
            String m = failureOf(config(true, iterations));
            assertTrue(m.contains("Assertion error") && m.contains("main failed its check"),
                    iterations + " iterations: the assertion must be what is reported, was: " + m);
            assertFalse(m.contains("inconsistent"), iterations + " iterations: " + m);
        }
    }

    @Test
    void mainThreadAssertion_isReported_withoutDebug() throws Exception {
        String m = failureOf(config(false, 5));
        assertTrue(m.contains("Assertion error") && m.contains("main failed its check"), m);
    }
}
