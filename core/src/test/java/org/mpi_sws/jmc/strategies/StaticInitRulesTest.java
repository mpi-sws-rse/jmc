package org.mpi_sws.jmc.strategies;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    /** Also those that extend the strategy of random or of trust. */
    @Test
    void theOthersRefuse() throws Exception {
        answers(StaticInitRules.NONE, "mp-random", "mp-state", "must", "jmt");
        answers(StaticInitRules.NONE, "pestor", "abs-dag-estimation", "fj-pestor");
        answers(StaticInitRules.NONE, "trust-estimation", "wg-trust-estimation", "testor");
    }
}
