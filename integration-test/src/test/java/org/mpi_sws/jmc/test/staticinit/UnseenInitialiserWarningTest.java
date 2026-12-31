package org.mpi_sws.jmc.test.staticinit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * With managed static initialisation, each check and each replay warns once, before its first execution, of the
 * static initialisers that it can miss; without it none does.
 */
@JmcIgnoreInstrumentation
class UnseenInitialiserWarningTest {

    private static final String LOGGER = "org.mpi_sws.jmc.checker.OneCheck";

    @TempDir Path reports;

    /** Notes the warnings, and the executions between them. */
    @JmcIgnoreInstrumentation
    private static final class Capture extends AbstractAppender {
        final List<String> steps = Collections.synchronizedList(new ArrayList<>());

        Capture() {
            super("unseen-initialiser-warnings", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            if (event.getLevel() == Level.WARN) {
                steps.add(event.getMessage().getFormattedMessage());
            }
        }
    }

    private interface Run {
        void with(Capture capture) throws Exception;
    }

    private static List<String> stepsOf(Run run) throws Exception {
        org.apache.logging.log4j.core.Logger logger =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(LOGGER);
        Capture capture = new Capture();
        capture.start();
        logger.addAppender(capture);
        try {
            run.with(capture);
        } finally {
            logger.removeAppender(capture);
            capture.stop();
        }
        return new ArrayList<>(capture.steps);
    }

    private JmcModelChecker checker(String strategy) throws JmcCheckerException {
        return new JmcModelChecker(
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(3)
                        .seed(1L)
                        .reportPath(reports.toString())
                        .build());
    }

    private static boolean isManaged() {
        return "on".equals(System.getProperty("jmc.managedStatics"));
    }

    /** Asserts that the warning, if there is one, comes once, before the executions. */
    private static void assertSteps(List<String> steps, int executions) {
        List<String> rest = new ArrayList<>(steps);
        if (isManaged()) {
            String warning = rest.remove(0);
            assertTrue(warning.startsWith("With jmcManagedStatics=on, "), warning);
            assertTrue(warning.contains("extends the class and has a static initialiser of its own"), warning);
        }
        assertEquals(Collections.nCopies(executions, "execution"), rest);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void eachCheckWarnsOnce(String strategy) throws Exception {
        for (int check = 0; check < 2; check++) {
            assertSteps(
                    stepsOf(
                            capture ->
                                    checker(strategy)
                                            .check(
                                                    new JmcFunctionalTestTarget(
                                                            "warning", () -> capture.steps.add("execution")))),
                    3);
        }
    }

    /** The number of executions is that of the strategy; the program has one. */
    @Test
    void trustWarnsOnce() throws Exception {
        assertSteps(
                stepsOf(
                        capture ->
                                checker("trust")
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "warning", () -> capture.steps.add("execution")))),
                1);
    }

    /** The warning is no limit of the result: the program of most checks has no such class. */
    @Test
    void theReportNamesNoLimit() throws Exception {
        JmcModelCheckerReport[] report = new JmcModelCheckerReport[1];
        stepsOf(
                capture ->
                        report[0] =
                                checker("random").check(new JmcFunctionalTestTarget("warning", () -> {})));
        assertEquals(List.of(), report[0].getLimits());
    }

    @Test
    void aReplayWarnsOnce() throws Exception {
        List<String> steps = new ArrayList<>();
        JmcFunctionalTestTarget fails =
                new JmcFunctionalTestTarget(
                        "warning",
                        () -> {
                            steps.add("execution");
                            throw new AssertionError("on purpose");
                        });
        assertSteps(
                withExecutions(
                        steps, () -> assertThrows(JmcCheckerException.class, () -> checker("random").check(fails))),
                1);
        assertSteps(
                withExecutions(
                        steps, () -> assertThrows(JmcCheckerException.class, () -> checker("random").replay(fails))),
                1);
    }

    private static List<String> withExecutions(List<String> executions, Runnable run) throws Exception {
        executions.clear();
        List<String> steps = stepsOf(capture -> run.run());
        steps.addAll(executions);
        return steps;
    }
}
