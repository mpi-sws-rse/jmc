package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * Tests of what the strategy {@code jmt} says about the runs it abandons because a read that
 * it has chosen a write for needs an object that the write has not stored yet in the run. The
 * check warns that executions may be missing; for every state in which such a run was abandoned
 * it also says what each task waited for, so that a reader can decide whether the abandoned
 * runs were executions of the program.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtAbandonedRunTest {

    private static final String STRATEGY_LOGGER = "org.mpi_sws.jmc.strategies.jmt.JmtStrategy";
    private static final Pattern TOTAL =
            Pattern.compile("The strategy jmt abandoned (\\d+) runs in which a pinned read .*");
    private static final Pattern STATE =
            Pattern.compile("The strategy jmt abandoned (\\d+) of these runs in this state: (.*)");

    /**
     * Collects the formatted messages of the WARN events it receives. Not instrumented: the
     * strategy calls it while it logs, outside every task of the program.
     */
    @JmcIgnoreInstrumentation
    static final class WarnCapture extends AbstractAppender {
        final List<String> warnings = Collections.synchronizedList(new ArrayList<>());

        WarnCapture() {
            super("jmt-abandoned-run-warnings", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            if (event.getLevel() == Level.WARN) {
                warnings.add(event.getMessage().getFormattedMessage());
            }
        }
    }

    private static List<String> warningsOfTheCheck(int iterations) throws Exception {
        org.apache.logging.log4j.core.Logger logger =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(STRATEGY_LOGGER);
        WarnCapture capture = new WarnCapture();
        capture.start();
        logger.addAppender(capture);
        try {
            JmcCheckerConfiguration config =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType("jmt")
                            .numIterations(iterations)
                            .seed(1L)
                            .build();
            // The program is created inside the run, as its instrumented code needs it.
            JmcFunctionalTestTarget target =
                    new JmcFunctionalTestTarget(
                            "abandoned-run",
                            () -> new JmtAbandonedRunProgram().twoThreadsCreateLazily());
            assertTimeoutPreemptively(
                    Duration.ofSeconds(60), () -> new JmcModelChecker(config).check(target));
        } finally {
            logger.removeAppender(capture);
            capture.stop();
        }
        List<String> warnings = new ArrayList<>(capture.warnings);
        for (String warning : warnings) {
            System.out.println("WARNING " + warning);
        }
        return warnings;
    }

    /**
     * The check abandons runs of the lazy creation. Every abandoned run is counted in exactly
     * one state line, and every state line names the field and the write that a task waited
     * for.
     */
    @Test
    public void everyAbandonedRunIsDescribed() throws Exception {
        describesEveryAbandonedRun(warningsOfTheCheck(10000));
    }

    /**
     * The same when the number of iterations ends the check before the exploration is complete.
     * An abandoned run does not count as an iteration; the complete exploration of this program
     * has five runs that are not abandoned, and the check with four iterations ends after the
     * fourth of them, with fewer abandoned runs than the complete exploration.
     */
    @Test
    public void abandonedRunsAreDescribedWhenTheIterationsRunOut() throws Exception {
        int complete = describesEveryAbandonedRun(warningsOfTheCheck(10000));
        int cut = describesEveryAbandonedRun(warningsOfTheCheck(4));
        assertTrue(cut < complete, "abandoned runs: " + cut + " of " + complete);
    }

    /** Returns the number of abandoned runs. */
    private static int describesEveryAbandonedRun(List<String> warnings) {
        int total = -1;
        int described = 0;
        List<String> states = new ArrayList<>();
        for (String warning : warnings) {
            Matcher all = TOTAL.matcher(warning);
            if (all.matches()) {
                total = Integer.parseInt(all.group(1));
            }
            Matcher state = STATE.matcher(warning);
            if (state.matches()) {
                described += Integer.parseInt(state.group(1));
                states.add(state.group(2));
            }
        }
        assertTrue(total > 0, "no warning with the number of abandoned runs: " + warnings);
        assertFalse(states.isEmpty(), "no state of an abandoned run: " + warnings);
        assertEquals(total, described, "runs in the state lines: " + warnings);
        for (String state : states) {
            assertTrue(
                    state.contains(
                            "waits to read org.mpi_sws.jmc.test.jmt.JmtAbandonedRunProgram.made"
                                    + " from the write "),
                    state);
        }
        return total;
    }

    /**
     * In every state of an abandoned run of this program a thread waits for a write of its own,
     * which follows the read in the thread, or the two threads wait for the write of each
     * other. The state lines say which.
     */
    @Test
    public void everyAbandonedRunHasThreadsThatWaitInACycle() throws Exception {
        Pattern wait =
                Pattern.compile(
                        "task (\\d+) waits to read \\S+ from the write \\S+ of task (\\d+),"
                                + " which waits at a pinned read");
        int states = 0;
        for (String warning : warningsOfTheCheck(10000)) {
            Matcher state = STATE.matcher(warning);
            if (!state.matches()) {
                continue;
            }
            states++;
            Map<String, String> writerOf = new HashMap<>();
            Matcher waits = wait.matcher(state.group(2));
            while (waits.find()) {
                writerOf.put(waits.group(1), waits.group(2));
            }
            boolean cycle = false;
            for (Map.Entry<String, String> entry : writerOf.entrySet()) {
                String reader = entry.getKey();
                String writer = entry.getValue();
                cycle |= reader.equals(writer) || reader.equals(writerOf.get(writer));
            }
            assertTrue(cycle, state.group(2));
        }
        assertTrue(states > 0, "no state of an abandoned run");
    }

    private static JmcModelCheckerReport reportOfTheCheck(
            String strategy, JmcFunctionalTestTarget.Target program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        return assertTimeoutPreemptively(
                Duration.ofSeconds(60),
                () ->
                        new JmcModelChecker(config)
                                .check(new JmcFunctionalTestTarget("abandoned-run", program)));
    }

    /**
     * A check that abandons runs and finds no failure may not have explored every execution:
     * its report says so, and does not call the check completed. The reason is the one of every
     * check in which a read had to wait for an object, as a run is abandoned only after that.
     */
    @Test
    public void aCheckThatAbandonsRunsIsReportedAsIncomplete() throws Exception {
        JmcModelCheckerReport report =
                reportOfTheCheck(
                        "jmt", () -> new JmtAbandonedRunProgram().twoThreadsCreateLazily());
        assertNull(report.getErrorMessage());
        assertEquals(
                "the strategy jmt made a read wait for an object that the run had not yet"
                        + " written, so executions may be missing",
                report.getIncomplete());
    }

    /**
     * The variant that performs one run per execution pins no read and abandons no run: its
     * check of the same program is not incomplete.
     */
    @Test
    public void aCheckWithoutPinnedReadsIsNotIncomplete() throws Exception {
        JmcModelCheckerReport report =
                reportOfTheCheck(
                        "jmt-well-behaved",
                        () -> new JmtAbandonedRunProgram().twoThreadsCreateLazily());
        assertNull(report.getErrorMessage());
        assertNull(report.getIncomplete());
    }
}
