package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.solver.SolverUtil;
import org.mpi_sws.jmc.solver.incremental.IncrementalSolver;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.test.trust.RevisitProgram.Formulas;

/**
 * Trust with a solver and nested backward revisits: every execution has possible results of the
 * formulas, and each possible outcome is explored once per coherence order. Without a solver, the
 * same holds for the values read.
 */
@JmcIgnoreInstrumentation
public class SolverValuesAfterRevisitTest {

    /** The possible results of main, the readers and the writers: one u from each range. */
    private static Set<List<Boolean>> possibleResults(
            int writers, int readers, Formulas formulas) {
        Set<List<Boolean>> results = new HashSet<>();
        for (int u : new int[] {42, 0, 101, 151, 201, 251, 301, 351}) {
            List<Boolean> result = new ArrayList<>();
            result.add(formulas != Formulas.NONE && u == 42);
            for (int i = 1; i <= readers; i++) {
                result.add(
                        formulas == Formulas.EQUAL && u == 42
                                || readersCompare(formulas) && u > 100 * i);
            }
            for (int i = 1; i <= writers; i++) {
                result.add(formulas == Formulas.WRITERS_TOO && u > 100 * i + 50);
            }
            results.add(result);
        }
        return results;
    }

    private static boolean readersCompare(Formulas formulas) {
        return formulas == Formulas.GREATER || formulas == Formulas.WRITERS_TOO;
    }

    /** All outcomes of the program, each with the number of coherence orders of the writes. */
    private static Map<String, Integer> expected(
            int writers, int readers, Formulas formulas) {
        Map<String, Integer> outcomes = new TreeMap<>();
        int orders = 1;
        for (int i = 2; i <= writers; i++) {
            orders *= i;
        }
        int reads = (int) Math.pow(writers + 1, readers);
        for (List<Boolean> result : possibleResults(writers, readers, formulas)) {
            for (int code = 0; code < reads; code++) {
                StringBuilder outcome = new StringBuilder().append(result.get(0));
                int rest = code;
                for (int i = 1; i <= readers; i++) {
                    outcome.append(" " + result.get(i) + " " + rest % (writers + 1));
                    rest /= writers + 1;
                }
                for (int i = 1; i <= writers; i++) {
                    outcome.append(" " + result.get(readers + i));
                }
                outcomes.put(outcome.toString(), orders);
            }
        }
        return outcomes;
    }

    /** The number of solver states: one, and one per backward revisit that is being explored. */
    private static int states() {
        IncrementalSolver solver = SolverUtil.getIncrementalSolver();
        int states = 0;
        for (int id = 1; solver != null && id <= solver.getLastProverId(); id++) {
            states += solver.findProverState(id) == null ? 0 : 1;
        }
        return states;
    }

    @ParameterizedTest
    @CsvSource({
        "1, 1, EQUAL, FIFO", "2, 1, EQUAL, FIFO", "3, 1, EQUAL, FIFO",
        "2, 1, EQUAL, LIFO", "3, 1, EQUAL, LIFO",
        "2, 1, GREATER, FIFO", "3, 1, GREATER, FIFO", "3, 1, GREATER, LIFO",
        "1, 2, GREATER, FIFO", "2, 2, EQUAL, FIFO", "2, 2, GREATER, FIFO", "2, 2, GREATER, LIFO",
        "3, 2, GREATER, FIFO", "3, 2, GREATER, LIFO", "2, 3, GREATER, FIFO", "2, 3, GREATER, LIFO",
        "2, 1, WRITERS_TOO, FIFO", "2, 1, WRITERS_TOO, LIFO",
        "2, 2, WRITERS_TOO, FIFO", "2, 2, WRITERS_TOO, LIFO",
        "3, 1, WRITERS_TOO, FIFO", "3, 1, WRITERS_TOO, LIFO",
        "3, 2, NONE, FIFO", "3, 2, NONE, LIFO", "2, 3, NONE, FIFO", "2, 3, NONE, LIFO"
    })
    void everyPossibleOutcomeOncePerCoherenceOrder(
            int writers, int readers, Formulas formulas, TrustStrategy.SchedulingPolicy policy)
            throws Exception {
        List<String> seen = new ArrayList<>();
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .solver(formulas == Formulas.NONE ? "off" : "z3")
                        .schedulingPolicy(policy)
                        .seed(1L)
                        .numIterations(5000)
                        .reportPath(Files.createTempDirectory("jmc-revisit").toString())
                        .debug(false)
                        .build();
        Throwable error = null;
        int[] states = new int[1];
        try {
            new JmcModelChecker(config)
                    .check(
                            new JmcFunctionalTestTarget(
                                    "revisit",
                                    () ->
                                            RevisitProgram.execute(
                                                    writers,
                                                    readers,
                                                    formulas,
                                                    s -> {
                                                        seen.add(s);
                                                        states[0] = Math.max(states[0], states());
                                                    })));
        } catch (Throwable e) {
            error = e;
        }
        Map<String, Integer> counts = new TreeMap<>();
        seen.forEach(s -> counts.merge(s, 1, Integer::sum));
        Map<String, Integer> expected = expected(writers, readers, formulas);
        assertEquals(null, error);
        assertEquals(expected, counts);
        if (formulas != Formulas.NONE && writers > 1) {
            // Three nested revisits at least; those of the writers' lock count, too.
            assertTrue(states[0] > 3, "too few nested revisits, solver states: " + states[0]);
        }
    }
}
