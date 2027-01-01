package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of the strategies {@code jmt}, {@code jmt-blocked} and {@code jmt-well-behaved} on
 * effects of code that a stopped thread passes through after the strategy has ended the run,
 * where the check has to end with an error.
 *
 * <p>The tests need an agent in which a throwing exit of a synchronized block does not re-enter
 * the block's own release handler; without it they do not end. Run with the task {@code
 * testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtAfterEndTest {

    private static boolean mentions(Throwable thrown, String text) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = thrown; t != null && seen.add(t); t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains(text)) {
                return true;
            }
        }
        return false;
    }

    private static JmcCheckerException checkFails(
            String strategy, int iterations, Consumer<JmtAfterEndProgram> program)
            throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(iterations)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "after-end", () -> program.accept(new JmtAfterEndProgram()));
        return assertThrows(
                JmcCheckerException.class,
                () ->
                        assertTimeoutPreemptively(
                                Duration.ofSeconds(60),
                                () -> new JmcModelChecker(config).check(target),
                                strategy + ": the run did not end"));
    }

    /**
     * A static field written inside {@code finally} after the end of a run keeps its value in
     * the next run. The strategy cannot tell the initial value then and says so; it must not go
     * on with the written value as the initial one, which would report the program's assertion
     * failure in an execution that does not exist.
     */
    @Test
    public void staticWriteAfterTheEndIsKnownToTheNextRun() throws Exception {
        JmcCheckerException thrown =
                checkFails("jmt-blocked", 10000, JmtAfterEndProgram::staticWriteInFinally);
        assertTrue(
                mentions(thrown, "cannot tell the initial value of the static field"),
                String.valueOf(thrown));
    }

    private static final AtomicBoolean BEGUN = new AtomicBoolean();

    static boolean isFirstRunOfTheInitializer() {
        return !BEGUN.getAndSet(true);
    }

    /**
     * If a static initializer that begins after the end of the run writes the field, the check is refused too, and
     * names the class of the initializer.
     */
    @Test
    public void staticWriteOfALateInitializerIsKnownToTheNextRun() throws Exception {
        JmcCheckerException thrown =
                checkFails("jmt-blocked", 10000, JmtAfterEndProgram::staticWriteOfALateInitializer);
        assertTrue(
                mentions(
                        thrown,
                        "not supported: the static initializer of class "
                                + JmtAfterEndProgram.WritesOnce.class.getName()
                                + ", which only clean-up code of a stopped thread has used, has written a static"
                                + " field of class "
                                + JmtAfterEndProgram.class.getName()),
                String.valueOf(thrown));
        assertFalse(mentions(thrown, "from the static field"), String.valueOf(thrown));
    }

    /**
     * The same when the {@code finally} block is in a thread other than the main thread: the
     * write of a stopped thread also stays in the field. The check must not report the
     * assertion failure of the next run, which reads the written value.
     */
    @Test
    public void staticWriteAfterTheEndInAnotherThreadIsKnownToTheNextRun() throws Exception {
        JmcCheckerException thrown =
                checkFails(
                        "jmt-blocked",
                        10000,
                        JmtAfterEndProgram::staticWriteInFinallyOfAnotherThread);
        assertFalse(
                mentions(thrown, "from the static field in the thread"), String.valueOf(thrown));
        assertTrue(
                mentions(thrown, "cannot tell the initial value of the static field"),
                String.valueOf(thrown));
    }

    /**
     * The value that a stopped thread leaves in a static field must not hide a failure either:
     * the program fails in one of its two executions, so the check must not pass, whichever of
     * them comes first. The one that reads 0 comes first here.
     */
    @Test
    public void staticWriteOfAStoppedThreadHidesNoFailure() throws Exception {
        JmcCheckerException inTheFirst =
                checkFails("jmt-blocked", 10000, program -> program.hiddenFailure(0));
        assertTrue(mentions(inTheFirst, "fails at 0"), String.valueOf(inTheFirst));
        JmcCheckerException inTheSecond =
                checkFails("jmt-blocked", 10000, program -> program.hiddenFailure(1));
        assertTrue(
                mentions(inTheSecond, "cannot tell the initial value of the static field"),
                String.valueOf(inTheSecond));
    }

    /**
     * The second run is stopped at the read of a static field whose initial value the strategy
     * cannot tell. The check must end with that error, not with the assertion failure of the
     * {@code finally} block the stopped thread passes through.
     */
    @Test
    public void errorOfTheStrategyIsReportedNotTheFailureInFinally() throws Exception {
        JmcCheckerException thrown =
                checkFails("jmt-blocked", 10000, JmtAfterEndProgram::staticReadInsideTry);
        assertTrue(
                mentions(thrown, "cannot tell the initial value of the static field"),
                String.valueOf(thrown));
        assertFalse(mentions(thrown, "unfinished"), String.valueOf(thrown));
    }

    /**
     * The strategy {@code jmt-well-behaved} reports a deadlock as an error of the check. The
     * check must end with the deadlock, not with the assertion failure of the {@code finally}
     * block.
     *
     * <p>With a budget of one iteration the run that finds the deadlock is the last one, and the
     * strategy reports when the checker ends; with the other budgets it reports when the next
     * iteration starts.
     */
    @Test
    public void deadlockIsReportedNotTheFailureInFinally() throws Exception {
        for (int iterations : new int[] {1, 2, 10000}) {
            JmcCheckerException thrown =
                    checkFails(
                            "jmt-well-behaved",
                            iterations,
                            JmtAfterEndProgram::waitThenFailInFinally);
            String label = iterations + " iterations: " + thrown;
            assertTrue(mentions(thrown, "Deadlock"), label);
            assertFalse(mentions(thrown, "reported from finally"), label);
        }
    }

    /**
     * As above for the strategy {@code jmt}, which reports a deadlock as the failure of an
     * execution, with one program in which every thread has finished or waits, and one in which
     * a thread the main thread has started has not finished.
     */
    @Test
    public void deadlockOfAnExecutionIsReportedNotTheFailureInFinally() throws Exception {
        for (int iterations : new int[] {1, 2, 10000}) {
            for (boolean unfinished : new boolean[] {false, true}) {
                JmcCheckerException thrown =
                        checkFails(
                                "jmt",
                                iterations,
                                unfinished
                                        ? JmtAfterEndProgram
                                                ::joinWaiterForOwnMonitorThenFailInFinally
                                        : JmtAfterEndProgram::waitThenFailInFinally);
                String label = iterations + " iterations, unfinished " + unfinished + ": " + thrown;
                assertTrue(mentions(thrown, "Deadlock"), label);
                assertFalse(mentions(thrown, "reported from finally"), label);
            }
        }
    }
}
