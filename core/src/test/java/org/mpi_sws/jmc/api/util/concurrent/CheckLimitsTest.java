package org.mpi_sws.jmc.api.util.concurrent;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Spliterator;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The report of a check names the limits of the replacements that the program used, and no others. */
public class CheckLimitsTest {

    private static List<String> limits(JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        return limits("trust", program);
    }

    private static List<String> limits(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        return report(strategy, program).getLimits();
    }

    private static JmcModelCheckerReport report(
            String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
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
        assertNull(report("trust", () -> JmcThreadLocalRandom.current()).getAssumption());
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
                    report("trust", () -> draw.accept(JmcThreadLocalRandom.current())).getAssumption());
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

    private static void runInAThread(Runnable body) {
        JmcThread thread = new JmcThread(body);
        thread.start();
        try {
            thread.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Only the use by another thread than the one that has made the iterator has the limit. */
    @Test
    public void sharedIteratorsOfTheMaps() throws JmcCheckerException {
        List<Supplier<Map<Integer, Integer>>> maps =
                List.of(
                        () -> new JmcConcurrentHashMap<>(Map.of(1, 1)),
                        () -> new JmcConcurrentSkipListMap<>(Map.of(1, 1)));
        for (Supplier<Map<Integer, Integer>> map : maps) {
            List<Supplier<Runnable>> makers =
                    List.of(
                            () -> {
                                Iterator<Integer> i = map.get().keySet().iterator();
                                return () -> i.hasNext();
                            },
                            () -> {
                                Iterator<Integer> i = map.get().values().iterator();
                                return () -> i.next();
                            },
                            () -> {
                                Iterator<Map.Entry<Integer, Integer>> i =
                                        map.get().entrySet().iterator();
                                i.next();
                                return () -> i.remove();
                            },
                            () -> {
                                Spliterator<Integer> s = map.get().keySet().spliterator();
                                return () -> s.tryAdvance(k -> {});
                            },
                            () -> {
                                Spliterator<Integer> s = map.get().values().spliterator();
                                return () -> s.forEachRemaining(v -> {});
                            });
            for (Supplier<Runnable> maker : makers) {
                sharedOrNot(maker);
            }
        }
        sharedOrNot(
                () -> {
                    Enumeration<Integer> e = new JmcConcurrentHashMap<>(Map.of(1, 1)).keys();
                    return () -> e.nextElement();
                });
    }

    /** Each execution has one user of the iterator, but not each time the same task. */
    @Test
    public void iteratorFromOutsideACheck() throws JmcCheckerException {
        List<Map<Integer, Integer>> maps =
                List.of(
                        new JmcConcurrentHashMap<>(Map.of(1, 1)),
                        new JmcConcurrentSkipListMap<>(Map.of(1, 1)));
        for (Map<Integer, Integer> map : maps) {
            Iterator<Integer> i = map.keySet().iterator();
            int[] execution = new int[1];
            JmcFunctionalTestTarget.Target oneUser =
                    () -> {
                        if (execution[0]++ % 2 == 0) {
                            i.hasNext();
                        } else {
                            runInAThread(() -> i.hasNext());
                        }
                    };
            assertFalse(limits("random", oneUser).contains(JmcIteratorMaker.LIMIT));
            assertEquals(10, execution[0]);
            JmcFunctionalTestTarget.Target twoUsers =
                    () -> {
                        i.hasNext();
                        runInAThread(() -> i.hasNext());
                    };
            assertTrue(limits("random", twoUsers).contains(JmcIteratorMaker.LIMIT));
        }
    }

    private static void sharedOrNot(Supplier<Runnable> maker) throws JmcCheckerException {
        String limit =
                "Several threads share an iterator of a concurrent map: not every result that Java"
                        + " allows there is explored.";
        assertTrue(limits(() -> runInAThread(maker.get())).contains(limit));
        assertFalse(limits(() -> maker.get().run()).contains(limit));
        assertFalse(limits(() -> runInAThread(() -> maker.get().run())).contains(limit));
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
