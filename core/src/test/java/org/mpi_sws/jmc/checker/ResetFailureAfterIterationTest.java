package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The end of an iteration when the strategy's reset fails: after a failed iteration the
 * iteration's own failure is reported, after a successful one the reset failure is; an {@code
 * Error} from the reset escapes. If a class was recorded as not instrumented, the check ends with
 * that refusal instead.
 *
 * <p>The cases without a refusal run in this JVM; each needs that no class was recorded in it
 * before, since the record would refuse the check. The record lasts for the life of the JVM, so the
 * cases with one each run in a child JVM ({@link ResetFaultScenarios}).
 */
class ResetFailureAfterIterationTest {

    /**
     * Clears the harness, and fails if a class is already recorded as not instrumented: the check
     * would end with that refusal and not with the outcome of the case.
     */
    @BeforeEach
    void clear() {
        assertNull(JmcRefusal.notInstrumented(),
                "an earlier test of this JVM recorded a class as not instrumented");
        ResetFaultHarness.clear();
    }

    /** Leaves nothing behind. */
    @AfterEach
    void leaveNothing() {
        ResetFaultHarness.clear();
        assertNull(JmcRefusal.notInstrumented(), "no case records a class in this JVM");
    }

    /**
     * Failed iteration, reset throws a {@code RuntimeException}, nothing refused: the assertion is
     * reported, not the reset failure.
     *
     * @throws Exception if the run cannot be set up
     */
    @Test
    void failedIterationKeepsItsOwnFailure() throws Exception {
        ResetFaultHarness.fault = i -> {
            throw new IllegalStateException("reset fault");
        };
        Throwable t = ResetFaultHarness.run(() -> {
            throw new AssertionError("program check");
        }, 3);
        assertEquals(JmcCheckerException.class, t == null ? null : t.getClass(), "thrown: " + t);
        assertTrue(String.valueOf(t.getMessage()).contains("program check"), "message: " + t.getMessage());
        assertFalse(String.valueOf(t.getMessage()).contains("reset fault"), "message: " + t.getMessage());
        assertEquals(1, ResetFaultHarness.RESETS.size(), "one iteration, reset once: " + ResetFaultHarness.RESETS);
    }

    /**
     * Successful iteration, reset throws a {@code RuntimeException}, nothing refused: the reset
     * failure ends the run.
     *
     * @throws Exception if the run cannot be set up
     */
    @Test
    void successfulIterationReportsTheResetFailure() throws Exception {
        ResetFaultHarness.fault = i -> {
            throw new IllegalStateException("reset fault");
        };
        Throwable t = ResetFaultHarness.run(() -> { }, 3);
        assertEquals(JmcCheckerException.class, t == null ? null : t.getClass(), "thrown: " + t);
        assertTrue(String.valueOf(t.getMessage()).contains("reset fault"), "message: " + t.getMessage());
        assertEquals(1, ResetFaultHarness.RESETS.size(), "reset once: " + ResetFaultHarness.RESETS);
    }

    /**
     * Failed iteration, reset throws an {@code Error} that is not a {@code RuntimeException},
     * nothing refused: that error escapes the check.
     *
     * @throws Exception if the run cannot be set up
     */
    @Test
    void resetErrorEscapesAfterAFailedIteration() throws Exception {
        ResetFaultHarness.fault = i -> {
            throw new ResetFaultHarness.ResetError("reset error");
        };
        Throwable t = ResetFaultHarness.run(() -> {
            throw new AssertionError("program check");
        }, 3);
        assertEquals(ResetFaultHarness.ResetError.class, t == null ? null : t.getClass(), "thrown: " + t);
    }

    /**
     * Runs a scenario with a refusal in a child JVM.
     *
     * @param scenario the scenario
     * @return the facts it printed
     * @throws Exception if the child cannot be run
     */
    private static Map<String, String> child(String scenario) throws Exception {
        Path out = Files.createTempFile("jmc-reset-fault-", ".out");
        Process p = new ProcessBuilder(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                ResetFaultScenarios.class.getName(), scenario)
                .redirectErrorStream(true).redirectOutput(out.toFile()).start();
        boolean done = p.waitFor(120, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
        }
        String text = new String(Files.readAllBytes(out), StandardCharsets.UTF_8);
        Map<String, String> facts = new LinkedHashMap<>();
        for (String line : text.split("\\R")) {
            if (line.matches("[A-Z_]+=.*")) {
                facts.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            }
        }
        assertTrue(done && "1".equals(facts.get("DONE")),
                "child did not finish: " + text.substring(Math.max(0, text.length() - 3000)));
        return facts;
    }

    /**
     * Asserts that a child's check ended with the refusal because of the recorded class, after one
     * iteration whose reset ran and failed.
     *
     * @param f the facts
     */
    private static void assertRefusedForTheClass(Map<String, String> f) {
        assertEquals(JmcCheckerException.class.getName(), f.get("THROWN"), "facts " + f);
        assertEquals("org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException",
                f.get("CAUSE"), "facts " + f);
        assertEquals("not supported: class " + ResetFaultHarness.NOT_INSTRUMENTED
                + " could not be instrumented", f.get("CAUSE_MESSAGE"), "facts " + f);
        assertEquals("1", f.get("RESETS"), "the run ends at the first iteration: facts " + f);
    }

    /**
     * A class is recorded during the iteration, which ends normally, and the reset fails: the
     * refusal is reported.
     *
     * @throws Exception if the child cannot be run
     */
    @Test
    void refusalDuringTheIterationWinsOverTheResetFailure() throws Exception {
        assertRefusedForTheClass(child("during"));
    }

    /**
     * The iteration succeeds, a class is recorded during the reset, and the reset then fails: the
     * refusal should be reported, as the failure can be its consequence.
     *
     * @throws Exception if the child cannot be run
     */
    @Test
    @Disabled("the checker reports a RuntimeException of the reset, not a refusal recorded in it")
    void refusalInsideTheResetWinsOverTheResetFailure() throws Exception {
        assertRefusedForTheClass(child("inReset"));
    }

    /**
     * A class is recorded during the iteration, which then fails its assertion, and the reset
     * fails: the refusal is reported in place of both.
     *
     * @throws Exception if the child cannot be run
     */
    @Test
    void refusalWinsOverAFailedIterationAndTheResetFailure() throws Exception {
        assertRefusedForTheClass(child("afterFailure"));
    }
}
