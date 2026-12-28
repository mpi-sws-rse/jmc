package org.mpi_sws.jmc.api.util.concurrent;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The report of a check names the limits of the replacements that the program used, and no others. */
public class CheckLimitsTest {

    private static List<String> limits(JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        return report(program).getLimits();
    }

    private static JmcModelCheckerReport report(JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .numIterations(10)
                        .reportPath("build/test-results/check-limits")
                        .build();
        return new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("limits", program));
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
                        m -> m.higherEntry(0));
        for (Consumer<JmcConcurrentSkipListMap<Integer, Integer>> call : onEntries) {
            assertEquals(
                    List.of(JmcConcurrentSkipListMap.ENTRY_LIMIT),
                    limits(() -> call.accept(new JmcConcurrentSkipListMap<>(Map.of(1, 1)))));
        }
        List<Consumer<JmcConcurrentSkipListMap<Integer, Integer>>> throughTheMap =
                List.of(
                        m -> m.values().iterator(),
                        m -> m.forEach((k, v) -> {}),
                        m -> m.containsValue(3));
        for (Consumer<JmcConcurrentSkipListMap<Integer, Integer>> call : throughTheMap) {
            assertEquals(
                    Set.of(
                            JmcConcurrentSkipListMap.REMOVED_LIMIT,
                            JmcConcurrentSkipListMap.ENTRY_LIMIT),
                    Set.copyOf(
                            limits(
                                    () ->
                                            call.accept(
                                                    new JmcConcurrentSkipListMap<>(
                                                            Map.of(1, 1))))));
        }
        assertEquals(
                List.of(JmcThreadLocalRandom.LIMIT),
                limits(() -> JmcThreadLocalRandom.current().nextInt()));
    }

    /** Every way to draw a number is assumed to give one sequence; asking for the object is not. */
    @Test
    public void numbersDrawnAreAnAssumption() throws JmcCheckerException {
        assertNull(report(() -> JmcThreadLocalRandom.current()).getAssumption());
        List<Consumer<JmcThreadLocalRandom>> draws =
                List.of(
                        r -> r.nextInt(),
                        r -> r.nextGaussian(),
                        r -> r.ints(1).sum(),
                        r -> r.longs(1).sum(),
                        r -> r.doubles(1).sum());
        for (Consumer<JmcThreadLocalRandom> draw : draws) {
            assertEquals(
                    JmcThreadLocalRandom.ASSUMPTION,
                    report(() -> draw.accept(JmcThreadLocalRandom.current())).getAssumption());
        }
    }

    @Test
    public void limitsOfTheHashMap() throws JmcCheckerException {
        assertEquals(
                List.of(),
                limits(
                        () -> {
                            JmcConcurrentHashMap<Integer, Integer> map = new JmcConcurrentHashMap<>();
                            map.putIfAbsent(1, 1);
                            map.get(1);
                            map.remove(1, 1);
                        }));
        assertEquals(
                List.of(JmcConcurrentHashMap.SIZE_LIMIT),
                limits(() -> new JmcConcurrentHashMap<>().size()));
        assertEquals(
                List.of(JmcConcurrentHashMap.FUNCTION_LIMIT),
                limits(() -> new JmcConcurrentHashMap<>().computeIfAbsent(1, k -> 1)));
        assertEquals(
                List.of(JmcConcurrentHashMap.ORDER_LIMIT),
                limits(() -> new JmcConcurrentHashMap<>().keySet().stream().toList()));
    }

    /** A program cannot call this constructor: the agent refuses that of ThreadPoolExecutor. */
    @Test
    public void nameInAPoolWithoutCoreThreads() throws JmcCheckerException {
        assertEquals(
                List.of(JmcThreadName.NUMBER_LIMIT),
                limits(
                        () -> {
                            JmcExecutorService pool =
                                    new JmcExecutorService(
                                            0, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
                            Runnable read = () -> JmcThread.nameOf(JmcThread.currentThread());
                            try {
                                pool.submit(read).get();
                            } catch (InterruptedException | ExecutionException e) {
                                throw new IllegalStateException(e);
                            }
                            pool.shutdown();
                        }));
    }
}
