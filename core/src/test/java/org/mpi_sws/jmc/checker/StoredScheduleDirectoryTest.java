package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** The schedule of a failing iteration is stored in the report directory of the check, and a replay reads it there. */
class StoredScheduleDirectoryTest {

    private static final Path DEFAULT = Path.of("build/test-results/jmc-report", "replay_trace.json");

    private static JmcCheckerConfiguration configuration(String strategy, Path reports, boolean debug)
            throws Exception {
        return new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(1000).seed(1L)
                .reportPath(reports.toString()).debug(debug).build();
    }

    /** Fails if the other thread takes the lock first. */
    private static void otherThreadFirst(AtomicInteger failures) {
        JmcReentrantLock lock = new JmcReentrantLock();
        int[] first = new int[1];
        JmcThread other = new JmcThread(() -> {
            lock.lock();
            first[0] = first[0] == 0 ? 2 : first[0];
            lock.unlock();
        });
        other.start();
        lock.lock();
        first[0] = first[0] == 0 ? 1 : first[0];
        boolean fails = first[0] == 2;
        lock.unlock();
        try {
            other.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (fails) {
            failures.incrementAndGet();
            throw new AssertionError("the other thread was first");
        }
    }

    private static void stored(String strategy, boolean debug, Path reports) throws Exception {
        Files.deleteIfExists(DEFAULT);
        assertThrows(JmcCheckerException.class, () -> new JmcModelChecker(configuration(strategy, reports, debug))
                .check(new JmcFunctionalTestTarget("stored", () -> otherThreadFirst(new AtomicInteger()))));
        assertTrue(Files.size(reports.resolve("replay_trace.json")) > 2, "the schedule is empty");
        assertFalse(Files.exists(DEFAULT), "stored in the default directory");
    }

    @Test
    void storedUnderRandom(@TempDir Path reports) throws Exception {
        stored("random", false, reports);
    }

    @Test
    void storedUnderRandomInDebugMode(@TempDir Path reports) throws Exception {
        stored("random", true, reports);
    }

    @Test
    void storedUnderPct(@TempDir Path reports) throws Exception {
        stored("pct", false, reports);
    }

    @Test
    void storedUnderTrust(@TempDir Path reports) throws Exception {
        stored("trust", false, reports);
    }

    @Test
    void storedUnderTrustInDebugMode(@TempDir Path reports) throws Exception {
        stored("trust", true, reports);
    }

    @Test
    void aReplayUnderTrustReadsItThere(@TempDir Path reports) throws Exception {
        String strategy = "trust";
        assertThrows(JmcCheckerException.class, () -> new JmcModelChecker(configuration(strategy, reports, false))
                .check(new JmcFunctionalTestTarget("stored", () -> otherThreadFirst(new AtomicInteger()))));
        Files.deleteIfExists(DEFAULT);
        AtomicInteger failures = new AtomicInteger();
        new JmcModelChecker(configuration(strategy, reports, false))
                .replay(new JmcFunctionalTestTarget("stored", () -> otherThreadFirst(failures)));
        assertEquals(1, failures.get(), "the replay does not fail as the check did");
    }
}
