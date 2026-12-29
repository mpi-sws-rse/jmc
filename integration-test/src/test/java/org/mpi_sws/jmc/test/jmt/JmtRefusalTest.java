package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of the strategy {@code jmt} on programs that use something it does not support. The
 * check has to end with an error that names the refused event, in whichever thread the event
 * occurs and whatever the program does with the exception: a check that passes would say that
 * the program was explored.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtRefusalTest {

    private static int failedRuns;

    /** Called by a program when a run of it fails an assertion in a thread. */
    public static void countFailedRun() {
        failedRuns++;
    }

    private static boolean mentions(Throwable thrown, String text) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = thrown; t != null && seen.add(t); t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains(text)) {
                return true;
            }
        }
        return false;
    }

    private static void check(Consumer<JmtRefusalProgram> program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "refusal", () -> program.accept(new JmtRefusalProgram()));
        new JmcModelChecker(config).check(target);
    }

    private static void refused(String event, Consumer<JmtRefusalProgram> program) {
        endsWith(event + " is not supported by the strategy jmt", program);
    }

    private static void endsWith(String error, Consumer<JmtRefusalProgram> program) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                assertTimeoutPreemptively(
                                        Duration.ofSeconds(60),
                                        () -> check(program),
                                        "the check did not end"));
        assertTrue(mentions(thrown, error), String.valueOf(thrown));
    }

    @Test
    public void joinOfAThreadThatIsNotStartedIsRefused() {
        refused("JOIN_REQUEST_EVENT", JmtRefusalProgram::joinInTheMainThread);
    }

    @Test
    public void joinOfAThreadThatIsNotStartedIsRefusedInAnotherThread() {
        refused("JOIN_REQUEST_EVENT", JmtRefusalProgram::joinInAnotherThread);
    }

    @Test
    public void refusedJoinThatTheProgramCatchesEndsTheCheck() {
        refused("JOIN_REQUEST_EVENT", JmtRefusalProgram::joinInAnotherThreadThatCatches);
    }

    /**
     * A request for a random value has as many answers as values, and the strategy does not
     * explore them. A check that went on with one value of Java's would pass or fail by
     * chance.
     */
    @Test
    public void randomValueIsRefused() {
        refused("REACTIVE_EVENT_RANDOM_VALUE", JmtRefusalProgram::randomValueInTheMainThread);
    }

    @Test
    public void randomValueIsRefusedInAnotherThread() {
        refused("REACTIVE_EVENT_RANDOM_VALUE", JmtRefusalProgram::randomValueInAnotherThread);
    }

    @Test
    public void refusedRandomValueThatTheProgramCatchesEndsTheCheck() {
        refused(
                "REACTIVE_EVENT_RANDOM_VALUE",
                JmtRefusalProgram::randomValueInAnotherThreadThatCatches);
    }

    /** The instrumentation refuses this call, under every strategy. */
    @Test
    public void lockAttemptWithATimeIsRefusedInAnotherThread() {
        endsWith(
                "not supported: java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)",
                JmtRefusalProgram::timedLockAttemptInAnotherThread);
    }

    /** What the task does after the refusal must not replace it: here it unlocks. */
    @Test
    public void errorAfterARefusalDoesNotReplaceIt() {
        refused("JOIN_REQUEST_EVENT", JmtRefusalProgram::joinThenUnlockInAnotherThread);
    }

    /** A failure of the program that follows from the refusal is not a failure of the program. */
    @Test
    public void assertionFailureAfterARefusalDoesNotReplaceIt() {
        refused("JOIN_REQUEST_EVENT", JmtRefusalProgram::mainCatchesTheRefusalAndFails);
    }

    /**
     * A thread that ends with an assertion failure reports that it ends so. That report is no
     * event the strategy refuses: the check of a program whose thread fails only in runs that
     * are no executions passes.
     */
    @Test
    public void threadThatFailsInNoExecutionIsNotARefusal() {
        failedRuns = 0;
        assertTimeoutPreemptively(
                Duration.ofSeconds(60),
                () -> check(JmtRefusalProgram::threadFailsInNoExecution),
                "the check did not end");
        // Without such a run the test would show nothing.
        assertTrue(failedRuns > 0, "no run failed the assertion");
    }
}
