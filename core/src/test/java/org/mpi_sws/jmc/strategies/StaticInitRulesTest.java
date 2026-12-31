package org.mpi_sws.jmc.strategies;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;

import java.nio.file.Path;

/** What each strategy answers about classes that are initialized at their first use. */
class StaticInitRulesTest {

    @TempDir
    Path reports;

    private void answers(StaticInitRules expected, String... names) throws Exception {
        for (String name : names) {
            SchedulingStrategy strategy = SchedulingStrategyFactory.createSchedulingStrategy(
                    name,
                    new SchedulingStrategyConfiguration.Builder().seed(1L).reportPath(reports.toString()).build());
            assertEquals(expected, strategy.staticInitRules(), name);
        }
    }

    @Test
    void strategiesThatCompareNoExecutions() throws Exception {
        answers(StaticInitRules.ORDERED, "random", "pct", "fair-pct");
    }

    @Test
    void trust() throws Exception {
        answers(StaticInitRules.SAME_EVENTS, "trust");
    }

    /** The graph that it measures has no order for the initialization of a class. */
    @Test
    void theCoverageWrapperRefuses() throws Exception {
        SchedulingStrategy inner = SchedulingStrategyFactory.createSchedulingStrategy(
                "random",
                new SchedulingStrategyConfiguration.Builder().seed(1L).reportPath(reports.toString()).build());
        SchedulingStrategy measuring = new MeasureGraphCoverageStrategy(
                inner,
                MeasureGraphCoverageStrategyConfig.builder()
                        .recordPath(reports.toString()).recordPerIteration().build());
        assertEquals(StaticInitRules.NONE, measuring.staticInitRules());
    }

    /** Also those that extend the strategy of random or of trust. */
    @Test
    void theOthersRefuse() throws Exception {
        answers(StaticInitRules.NONE, "mp-random", "mp-state", "must", "jmt");
        answers(StaticInitRules.NONE, "pestor", "abs-dag-estimation", "fj-pestor");
        answers(StaticInitRules.NONE, "trust-estimation", "wg-trust-estimation", "testor");
    }
}
