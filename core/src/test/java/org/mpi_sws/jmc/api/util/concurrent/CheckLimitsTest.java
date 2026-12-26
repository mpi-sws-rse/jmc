package org.mpi_sws.jmc.api.util.concurrent;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The report of a check names the limits of the replacements that the program used, and no others. */
public class CheckLimitsTest {

    private static List<String> limits(JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .numIterations(10)
                        .reportPath("build/test-results/check-limits")
                        .build();
        return new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("limits", program))
                .getLimits();
    }

    @Test
    public void reportNamesTheLimitsOfThisCheck() throws JmcCheckerException {
        assertEquals(
                List.of(JmcThreadLocalRandom.LIMIT, JmcConcurrentSkipListMap.SIZE_LIMIT),
                limits(
                        () -> {
                            JmcThreadLocalRandom.current().nextInt();
                            Map<Integer, Integer> map = new JmcConcurrentSkipListMap<>();
                            map.size();
                            map.keySet().size();
                        }));
        // Calls on one key and calls that return a key have no limit; the notes of the first check
        // are gone.
        assertEquals(
                List.of(),
                limits(
                        () -> {
                            JmcConcurrentSkipListMap<Integer, Integer> map =
                                    new JmcConcurrentSkipListMap<>(Map.of(1, 1));
                            map.get(1);
                            map.put(2, 2);
                            map.firstKey();
                            map.ceilingKey(2);
                        }));
        List<Consumer<JmcConcurrentSkipListMap<Integer, Integer>>> onEntries =
                List.of(
                        m -> m.pollFirstEntry(),
                        m -> m.pollLastEntry(),
                        m -> m.firstEntry(),
                        m -> m.lastEntry(),
                        m -> m.lowerEntry(2),
                        m -> m.floorEntry(2),
                        m -> m.ceilingEntry(1),
                        m -> m.higherEntry(0),
                        m -> m.values().iterator());
        for (Consumer<JmcConcurrentSkipListMap<Integer, Integer>> call : onEntries) {
            assertEquals(
                    List.of(JmcConcurrentSkipListMap.ENTRY_LIMIT),
                    limits(() -> call.accept(new JmcConcurrentSkipListMap<>(Map.of(1, 1)))));
        }
        assertEquals(
                List.of(JmcThreadLocalRandom.LIMIT),
                limits(() -> JmcThreadLocalRandom.current().nextInt()));
    }
}
