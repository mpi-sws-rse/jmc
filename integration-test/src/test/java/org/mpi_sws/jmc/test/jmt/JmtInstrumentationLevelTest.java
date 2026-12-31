package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;

/**
 * At the instrumentation level at which only locks give events, the three strategies of jmt
 * are told of no field. A check would explore the locks alone and could end as completed
 * without one data race of the program: it is refused.
 */
@JmcIgnoreInstrumentation
public class JmtInstrumentationLevelTest {

    int written;

    private void refused(String strategy) {
        String before = System.getProperty(JmtStrategy.LEVEL_PROPERTY);
        System.setProperty(JmtStrategy.LEVEL_PROPERTY, "SYNC_POINTS_ONLY");
        try {
            Exception e =
                    assertThrows(
                            Exception.class,
                            () ->
                                    new JmcModelChecker(
                                                    new JmcCheckerConfiguration.Builder()
                                                            .strategyType(strategy)
                                                            .numIterations(1000)
                                                            .seed(1L)
                                                            .build())
                                            .check(
                                                    new JmcFunctionalTestTarget(
                                                            "level", () -> written = 1)));
            assertTrue(
                    String.valueOf(e.getMessage())
                            .contains("instrumentationLevel=sync_points_only"),
                    e.getMessage());
        } finally {
            if (before == null) {
                System.clearProperty(JmtStrategy.LEVEL_PROPERTY);
            } else {
                System.setProperty(JmtStrategy.LEVEL_PROPERTY, before);
            }
        }
    }

    @Test
    public void jmtRefusesTheLevelWithoutFieldEvents() {
        refused("jmt");
    }

    @Test
    public void jmtBlockedRefusesTheLevelWithoutFieldEvents() {
        refused("jmt-blocked");
    }

    @Test
    public void jmtWellBehavedRefusesTheLevelWithoutFieldEvents() {
        refused("jmt-well-behaved");
    }
}
