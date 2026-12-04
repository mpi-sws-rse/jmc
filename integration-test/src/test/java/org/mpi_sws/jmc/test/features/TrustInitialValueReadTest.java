package org.mpi_sws.jmc.test.features;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * Trust must execute a read of a field's initial value when that read races a write by another thread, also when the
 * writing thread is started first. The replay of such a graph must run the read before the location's first write;
 * if it ran the write first, the program would read the written value while the graph says the initial one, and the
 * initial-value outcome would never be executed.
 */
public class TrustInitialValueReadTest {

    /** A cap that trust's exploration of these programs never reaches. */
    static final int CAP = 100_000;

    static final class Cell {
        int x;
        int y;
    }

    private static JmcCheckerConfiguration config() throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .numIterations(CAP)
                .reportPath(Files.createTempDirectory("jmc-trust-init-read").toString())
                .debug(false)
                .build();
    }

    private static void joinAll(Thread... threads) {
        try {
            for (Thread t : threads) {
                t.join();
            }
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    /** One writer, started first, and one reader: the reader sees 0 in one execution and 1 in the other. */
    @Test
    void writerStartedFirst_readerSeesBothValues() throws Exception {
        Set<Integer> seen = new TreeSet<>();
        JmcModelCheckerReport report = new JmcModelChecker(config()).check(
                new JmcFunctionalTestTarget("init-read-1w", () -> {
                    Cell c = new Cell();
                    int[] r = {-1};
                    Thread writer = new Thread(() -> c.x = 1);
                    Thread reader = new Thread(() -> r[0] = c.x);
                    writer.start();
                    reader.start();
                    joinAll(writer, reader);
                    seen.add(r[0]);
                }));
        assertEquals(Set.of(0, 1), seen, "values the reader saw");
        assertEquals(2, report.getTotalIterations(), "one execution per value");
    }

    /**
     * Two writers (1 and 2), both started before the reader: the reader sees 0, 1 and 2. Six executions: two coherence
     * orders of the writes times three sources of the read.
     */
    @Test
    void twoWritersStartedFirst_readerSeesEveryValue() throws Exception {
        Set<Integer> seen = new TreeSet<>();
        JmcModelCheckerReport report = new JmcModelChecker(config()).check(
                new JmcFunctionalTestTarget("init-read-2w", () -> {
                    Cell c = new Cell();
                    int[] r = {-1};
                    Thread w1 = new Thread(() -> c.x = 1);
                    Thread w2 = new Thread(() -> c.x = 2);
                    Thread reader = new Thread(() -> r[0] = c.x);
                    w1.start();
                    w2.start();
                    reader.start();
                    joinAll(w1, w2, reader);
                    seen.add(r[0]);
                }));
        assertEquals(Set.of(0, 1, 2), seen, "values the reader saw");
        assertEquals(6, report.getTotalIterations(), "2 coherence orders x 3 read sources");
    }

    /**
     * Initial-value reads of two locations: the writer (started first) writes x then y, the reader reads y then x.
     * Under sequential consistency the reader sees (y, x) = (0, 0), (0, 1) or (1, 1), never (1, 0); three executions.
     */
    @Test
    void twoLocations_readerSeesEverySequentiallyConsistentPair() throws Exception {
        Set<String> seen = new TreeSet<>();
        JmcModelCheckerReport report = new JmcModelChecker(config()).check(
                new JmcFunctionalTestTarget("init-read-2loc", () -> {
                    Cell c = new Cell();
                    int[] r = {-1, -1};
                    Thread writer = new Thread(() -> {
                        c.x = 1;
                        c.y = 1;
                    });
                    Thread reader = new Thread(() -> {
                        r[0] = c.y;
                        r[1] = c.x;
                    });
                    writer.start();
                    reader.start();
                    joinAll(writer, reader);
                    seen.add(r[0] + "," + r[1]);
                }));
        assertEquals(Set.of("0,0", "0,1", "1,1"), seen, "(y, x) pairs the reader saw");
        assertEquals(3, report.getTotalIterations(), "one execution per pair");
    }
}
