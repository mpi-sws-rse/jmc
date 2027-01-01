package org.mpi_sws.jmc.mp.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.Premise;
import org.mpi_sws.jmc.mp.fixtures.MustSection13;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

/** Every result of {@code must} and {@code mp-state} says that nothing checks what the processes share. */
@Timeout(120)
class PremiseTest {

    private static final List<String> BOTH = List.of("must", "mp-state");

    private static final String LAUNCHER = "org.mpi_sws.jmc.mp.cli.MpLauncher";
    private static final String PROGRAM = "org.mpi_sws.jmc.mp.fixtures.MustSection13";
    private static final String LINE =
            "premise:    processes are assumed to share nothing outside the API; this is not checked";
    private static final String LOG = "Premise of this result: " + Premise.NOTHING_SHARED;

    private static final List<String> OPTIONS =
            List.of("jmc.agent.instrumentationLevel", "jmc.agent.readValues", "jmc.must.ownership", "jmc.must.memory");

    private final List<String> before = OPTIONS.stream().map(o -> System.getProperty(o, "")).toList();

    @TempDir Path reports;

    @AfterEach
    void restore() {
        for (int i = 0; i < OPTIONS.size(); i++) {
            set(i, before.get(i));
        }
    }

    private static void set(int option, String value) {
        if (value.isEmpty()) {
            System.clearProperty(OPTIONS.get(option));
        } else {
            System.setProperty(OPTIONS.get(option), value);
        }
    }

    private static String premise(String level, String readValues, String ownership) {
        set(0, level);
        set(1, readValues);
        set(2, ownership);
        return MustStrategy.premiseNow();
    }

    private JmcModelCheckerReport check(String strategy, Runnable body) throws Exception {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy)
                .numIterations(strategy.equals("mp-random") ? 5 : 0).timeout(Duration.ofSeconds(60)).seed(1L)
                .reportPath(reports.toString()).build())
                .check(new JmcFunctionalTestTarget("premise", () -> MpProcess.runMain(body)));
    }

    /** What the checker logs while it runs a check that does not pass. */
    private List<String> logOfAFailure(String strategy, Runnable body) {
        List<String> lines = new CopyOnWriteArrayList<>();
        AbstractAppender capture = new AbstractAppender("premise", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                lines.add(event.getMessage().getFormattedMessage());
            }
        };
        Logger logger = (Logger) LogManager.getLogger(JmcModelChecker.class);
        Throwable thrown = null;
        capture.start();
        logger.addAppender(capture);
        try {
            check(strategy, () -> MpProcess.spawn("p", body).await());
        } catch (Throwable e) {
            thrown = e;
        } finally {
            logger.removeAppender(capture);
            capture.stop();
        }
        assertNotNull(thrown, "the check did not fail");
        return lines;
    }

    /** It is a line of its own: the result has no limit, no assumption, and is not incomplete. */
    @Test
    void aCheckThatPassesStatesIt() throws Exception {
        for (String strategy : BOTH) {
            JmcModelCheckerReport report = check(strategy, () -> MpProcess.spawn("p", () -> {}).await());
            assertEquals(Premise.NOTHING_SHARED, report.getPremise(), strategy);
            assertNull(report.getIncomplete(), strategy);
            assertNull(report.getAssumption(), strategy);
            assertEquals(List.of(), report.getLimits(), strategy);
        }
    }

    @Test
    void aCheckThatFailsStatesIt() {
        for (String strategy : BOTH) {
            List<String> log = logOfAFailure(strategy, () -> {
                throw new IllegalStateException("the program fails");
            });
            assertTrue(log.contains(LOG), strategy + ": " + log);
            log = logOfAFailure(strategy, () -> JmcRefusal.refuse("the call"));
            assertTrue(log.contains(LOG), strategy + ", refused: " + log);
        }
    }

    /** Stopped by its number of executions, with others left. */
    @Test
    void aCheckThatIsStoppedStatesIt() throws Exception {
        for (String strategy : BOTH) {
            JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                    .strategyType(strategy).numIterations(1).seed(1L).reportPath(reports.toString()).build())
                    .check(new JmcFunctionalTestTarget("stopped", () -> MpProcess.runMain(new MustSection13())));
            assertNotNull(report.getIncomplete(), strategy);
            assertEquals(Premise.NOTHING_SHARED, report.getPremise(), strategy);
        }
    }

    /** It runs the processes on the real memory, one order at a time. */
    @Test
    void mpRandomStatesNothing() throws Exception {
        assertNull(check("mp-random", () -> MpProcess.spawn("p", () -> {}).await()).getPremise());
    }

    /** The options as the agent and the user set them. */
    @Test
    void mustSaysWhatItChecks() {
        assertEquals(Premise.NOTHING_SHARED, premise("", "", ""), "without the agent");
        assertEquals(Premise.NOTHING_SHARED, premise("FULL", "false", ""), "by default");
        assertEquals(Premise.REPORTED_MEMORY_SHARED, premise("FULL", "true", ""));
        assertEquals(Premise.REPORTED_MEMORY_SHARED, premise("FULL", "true", "true"));
        assertEquals(Premise.NOTHING_SHARED_UNREPORTED, premise("FULL", "false", "true"));
        set(3, "true");
        assertEquals(Premise.NOTHING_SHARED_UNREPORTED, premise("FULL", "false", ""));
        assertEquals(Premise.REPORTED_MEMORY_SHARED, premise("FULL", "true", ""));
        set(3, "");
        // No access is reported.
        assertEquals(Premise.NOTHING_SHARED, premise("SYNC_POINTS_ONLY", "true", ""));
        assertEquals(Premise.NOTHING_SHARED, premise("SYNC_POINTS_ONLY", "false", "true"));
    }

    @Test
    void theLauncherPrintsIt() throws Exception {
        for (String strategy : List.of("must", "mp-state", "mp-random")) {
            MpLauncherTest.Out out = MpLauncherTest.launch(
                    LAUNCHER, PROGRAM, strategy, strategy.equals("must") ? "0" : "1000", "1", reports.toString());
            assertEquals(0, out.exit(), out.text());
            assertEquals(!strategy.equals("mp-random"), out.text().lines().anyMatch(LINE::equals), out.text());
        }
    }

    @Test
    void theLauncherPrintsItForASplitCheck() throws Exception {
        MpLauncherTest.Out out = MpLauncherTest.launch(LAUNCHER, PROGRAM, "must", "0", "1", reports.toString(),
                "--split", "1");
        assertEquals(0, out.exit(), out.text());
        assertTrue(out.text().lines().anyMatch(LINE::equals), out.text());
    }
}
