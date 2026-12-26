package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

/**
 * A direct call of {@link Thread#run()} under {@code must} with shared memory: the body is a part of
 * the calling process, and the search explores the same graphs as for a method call.
 */
public class DirectRunMustTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report";

    /** A shared cell. */
    static final class Cell {
        int x = 0;

        void increment() {
            int read = x;
            x = read + 1;
        }
    }

    /** Runs the body by a direct call of the run method, or by a method call. */
    private static void run(boolean direct, Runnable body) {
        if (direct) {
            new Thread(body).run();
        } else {
            body.run();
        }
    }

    /** The results of all executions, sorted; each graph is explored once. */
    private static List<Integer> results(boolean direct, boolean mainToo) throws Exception {
        List<Integer> results = new ArrayList<>();
        MustStrategy s = MustStrategy.create(1L, REPORT_PATH);
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("must")
                                .strategyConstructor(c -> s)
                                .numIterations(0)
                                .timeout(Duration.ofSeconds(60))
                                .seed(1L)
                                .reportPath(REPORT_PATH)
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "direct-run",
                                () ->
                                        MpProcess.runMain(
                                                () -> results.add(program(direct, mainToo)))));
        assertTrue(s.exhausted());
        assertEquals(s.distinctCompleteGraphs(), results.size());
        return results.stream().sorted().toList();
    }

    private static int program(boolean direct, boolean mainToo) {
        Cell c = new Cell();
        MpProcess.Handle a = MpProcess.spawn("a", () -> run(direct, c::increment));
        MpProcess.Handle b = null;
        if (mainToo) {
            run(direct, c::increment);
        } else {
            b = MpProcess.spawn("b", () -> run(direct, c::increment));
        }
        a.await();
        if (b != null) {
            b.await();
        }
        return c.x;
    }

    /** Two increments: one is lost in two of the four graphs. */
    @Test
    void inTwoProcesses() throws Exception {
        assertEquals(List.of(1, 1, 2, 2), results(false, false));
        assertEquals(List.of(1, 1, 2, 2), results(true, false));
    }

    @Test
    void inMainBesideAProcess() throws Exception {
        assertEquals(List.of(1, 1, 2, 2), results(false, true));
        assertEquals(List.of(1, 1, 2, 2), results(true, true));
    }
}
