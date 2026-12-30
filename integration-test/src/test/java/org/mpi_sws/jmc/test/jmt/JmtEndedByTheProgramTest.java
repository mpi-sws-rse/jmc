package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntime;

/**
 * The main thread ends the check itself, with {@code HaltCheckerException}, under the strategies
 * {@code jmt}, {@code jmt-blocked} and {@code jmt-well-behaved}. The run it cuts is no execution:
 * the check ends as incomplete, and not with an error about the run. Run with the task {@code
 * testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtEndedByTheProgramTest {

    private static final String NOTE = JmcRuntime.ENDED_BY_THE_PROGRAM;

    private static final String[] STRATEGIES = {"jmt", "jmt-blocked", "jmt-well-behaved"};

    private static JmcModelCheckerReport check(
            String strategy, Consumer<JmtEndedByTheProgramProgram> program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(1000)
                        .seed(1L)
                        .reportPath("build/test-results/jmt-ended-by-the-program")
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "end", () -> program.accept(new JmtEndedByTheProgramProgram()));
        // The assertion passes an exception of the check on as it is.
        return assertTimeoutPreemptively(
                Duration.ofSeconds(60),
                () -> new JmcModelChecker(config).check(target),
                strategy + ": the check did not end");
    }

    private static HaltCheckerException[] halts() {
        return new HaltCheckerException[] {
            HaltCheckerException.ok(), HaltCheckerException.timeout()
        };
    }

    private static void endsAsIncomplete(
            BiConsumer<JmtEndedByTheProgramProgram, HaltCheckerException> program)
            throws Exception {
        for (String strategy : STRATEGIES) {
            for (HaltCheckerException halt : halts()) {
                JmcModelCheckerReport report = check(strategy, p -> program.accept(p, halt));
                assertEquals(NOTE, report.getIncomplete(), strategy);
                // The report of these strategies counts executions, and the cut run is none.
                assertEquals(0, report.getTotalIterations(), strategy);
                assertNull(report.getErrorMessage(), strategy);
            }
        }
    }

    @Test
    public void mainSaysThatItIsDone() throws Exception {
        endsAsIncomplete(JmtEndedByTheProgramProgram::endsAtOnce);
    }

    @Test
    public void mainSaysThatItIsDoneAfterAJoinedThread() throws Exception {
        endsAsIncomplete(JmtEndedByTheProgramProgram::endsAfterAJoinedThread);
    }

    /** The cut run is not held against the rule that every started thread is joined. */
    @Test
    public void mainSaysThatItIsDoneWithoutJoining() throws Exception {
        endsAsIncomplete(JmtEndedByTheProgramProgram::endsWithoutJoining);
    }

    /** What a thread has done wrong before is still reported. */
    @Test
    public void aFailureOfAThreadIsReported() {
        for (String strategy : STRATEGIES) {
            for (HaltCheckerException halt : halts()) {
                JmcCheckerException e =
                        assertThrows(
                                JmcCheckerException.class,
                                () -> check(strategy, p -> p.endsAfterAThreadHasFailed(halt)),
                                strategy);
                assertTrue(
                        String.valueOf(e.getMessage()).contains("of the thread")
                                || String.valueOf(e.getCause()).contains("of the thread"),
                        strategy + ": " + e);
            }
        }
    }

    /** The check is ended in a later run: the executions before it stay counted. */
    @Test
    public void mainSaysThatItIsDoneInALaterRun() throws Exception {
        for (String strategy : STRATEGIES) {
            JmcModelCheckerReport report =
                    check(strategy, JmtEndedByTheProgramProgram::endsWhenItReadsOne);
            assertEquals(NOTE, report.getIncomplete(), strategy);
            assertEquals(1, report.getTotalIterations(), strategy);
            assertNull(report.getErrorMessage(), strategy);
        }
    }

    /**
     * No task can go on, the strategy ends the run, and the main thread throws the halt from a
     * {@code finally} block on its way out. The run is an execution and a deadlock; what the
     * stopped thread throws is not code of the execution.
     */
    @Test
    public void aDeadlockIsReportedThoughMainThrowsTheHaltOnItsWayOut() {
        for (String strategy : new String[] {"jmt", "jmt-well-behaved"}) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> check(strategy, JmtEndedByTheProgramProgram::endsInFinally),
                            strategy);
            assertTrue(String.valueOf(e.getMessage()).contains("Deadlock"), strategy + ": " + e);
        }
    }

    /**
     * The main thread ends the check in a run with a pinned read, after a thread has failed and
     * while another thread still runs. The failure is one of a thread, not of the main thread:
     * the strategy must not keep the run going to see whether the others end, and must not say
     * that the main thread failed. The run is no execution, so its failure is not reported; the
     * check ends as incomplete.
     */
    @Test
    public void aFailureInACutRunWithAPinnedReadIsNotTakenForOneOfMain() throws Exception {
        String bound = System.getProperty("jmc.jmt.eventsAfterFailure");
        System.setProperty("jmc.jmt.eventsAfterFailure", "100");
        try {
            for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
                JmcModelCheckerReport report =
                        check(strategy, p -> p.endsWhenAThreadHasReadALaterWrite(1000));
                assertEquals(NOTE, report.getIncomplete(), strategy);
                assertNull(report.getErrorMessage(), strategy);
            }
        } finally {
            if (bound == null) {
                System.clearProperty("jmc.jmt.eventsAfterFailure");
            } else {
                System.setProperty("jmc.jmt.eventsAfterFailure", bound);
            }
        }
    }

    /** The same while another thread has not finished. */
    @Test
    public void aFailureOfAThreadIsReportedWhileAnotherRuns() {
        for (String strategy : STRATEGIES) {
            for (HaltCheckerException halt : halts()) {
                JmcCheckerException e =
                        assertThrows(
                                JmcCheckerException.class,
                                () ->
                                        check(
                                                strategy,
                                                p ->
                                                        p.endsAfterAThreadHasFailedWhileAnotherRuns(
                                                                halt)),
                                strategy);
                assertTrue(
                        String.valueOf(e.getMessage()).contains("of the thread")
                                || String.valueOf(e.getCause()).contains("of the thread"),
                        strategy + ": " + e);
            }
        }
    }

    /**
     * Under the strategy that counts the executions in which no task can go on, the same run
     * is such an execution: it is counted, and the check ends as incomplete without an error.
     */
    @Test
    public void aBlockedRunIsCountedThoughMainThrowsTheHaltOnItsWayOut() throws Exception {
        JmcModelCheckerReport report =
                check("jmt-blocked", JmtEndedByTheProgramProgram::endsInFinally);
        assertEquals(NOTE, report.getIncomplete());
        assertEquals(1, report.getTotalIterations());
        assertNull(report.getErrorMessage());
    }

    /** The next check does not take over the note. */
    @Test
    public void withoutAHaltTheCheckIsComplete() throws Exception {
        for (String strategy : STRATEGIES) {
            assertNull(
                    check(strategy, JmtEndedByTheProgramProgram::endsNormally).getIncomplete(),
                    strategy);
        }
    }
}
