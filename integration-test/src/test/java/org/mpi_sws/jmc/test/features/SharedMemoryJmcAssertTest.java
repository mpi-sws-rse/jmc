package org.mpi_sws.jmc.test.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * {@link JmcAssert#check(boolean, String)} in a shared-memory program, with plain threads and no message-passing
 * process. {@code JmcAssert.check} also hands a failure to the message-passing runtime, which does nothing outside a
 * message-passing run; these tests pin that a failed check still reaches the checker as that same
 * {@link AssertionError} (type and message), and that a check that holds leaves the run unchanged.
 *
 * <p>The program: two threads each perform an unsynchronised read-then-write increment of a shared counter, and main
 * joins them. Some interleavings lose an update (counter 1), others do not (counter 2).
 */
public class SharedMemoryJmcAssertTest {

    static final String LOST = "lost update";

    /** A cap that trust's exploration of these programs never reaches. */
    static final int EXHAUSTIVE = 100_000;

    /** The shared counter; its field accesses are instrumented. */
    static final class Counter {
        int value;
    }

    private static Counter raceTwoIncrements() throws InterruptedException {
        Counter c = new Counter();
        Runnable inc = () -> {
            int v = c.value;
            c.value = v + 1;
        };
        Thread t1 = new Thread(inc);
        Thread t2 = new Thread(inc);
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return c;
    }

    /**
     * The configuration of a run.
     *
     * @param iterations the cap on explored executions; when nothing fails, trust ends once every interleaving is
     *     explored, far below {@link #EXHAUSTIVE}
     */
    private static JmcCheckerConfiguration config(String strategy, int iterations) throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType(strategy)
                .numIterations(iterations)
                .seed(7L)
                .reportPath(Files.createTempDirectory("jmc-shm-assert").toString())
                .debug(false)
                .build();
    }

    /** Runs {@code body} and returns the AssertionError in the cause chain of the checker's failure. */
    private static AssertionError failure(String strategy, int iterations, JmcFunctionalTestTarget.Target body)
            throws Exception {
        JmcModelChecker checker = new JmcModelChecker(config(strategy, iterations));
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> checker.check(new JmcFunctionalTestTarget("shm-assert", body)),
                strategy + ": a failed JmcAssert.check must fail the run");
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof AssertionError a) {
                return a;
            }
        }
        throw new AssertionError(strategy + ": no AssertionError in the cause chain of " + e, e);
    }

    private static void assertIsTheCheck(AssertionError a) {
        assertEquals(AssertionError.class, a.getClass(), "the check's own error type");
        assertEquals(LOST, a.getMessage(), "the check's own message");
        assertEquals(JmcAssert.class.getName(), a.getStackTrace()[0].getClassName(), "thrown by JmcAssert.check");
    }

    private static void checkInMain() {
        try {
            Counter c = raceTwoIncrements();
            JmcAssert.check(c.value == 2, LOST);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    /** Fails on every schedule: error preservation independently of which interleaving is explored. */
    @Test
    void unconditionalFailedCheck_isReportedAsItself_underTrust() throws Exception {
        assertIsTheCheck(failure("trust", 1, () -> JmcAssert.check(false, LOST)));
    }

    /** Trust's exploration reaches the lost update before the cap and stops there. */
    @Test
    void lostUpdate_isReportedAsTheCheck_underTrust() throws Exception {
        assertIsTheCheck(failure("trust", EXHAUSTIVE, SharedMemoryJmcAssertTest::checkInMain));
    }

    /** Random with seed 7: a reproducible sample that reaches the lost update within 1,000 executions. */
    @Test
    void lostUpdate_isReportedAsTheCheck_underRandom() throws Exception {
        assertIsTheCheck(failure("random", 1000, SharedMemoryJmcAssertTest::checkInMain));
    }

    /**
     * A failed check in a plain worker thread throws the check's own error in that thread, on every explored
     * schedule. The worker records it and main inspects it after the join; how the checker treats an uncaught error
     * in a worker is not asserted here.
     */
    @Test
    void failedCheckInAWorker_throwsTheCheck_inThatWorker() throws Exception {
        int[] runs = {0};
        JmcModelChecker checker = new JmcModelChecker(config("trust", EXHAUSTIVE));
        JmcModelCheckerReport report = checker.check(new JmcFunctionalTestTarget("shm-assert-worker", () -> {
            try {
                Counter c = new Counter();
                AtomicReference<Throwable> seen = new AtomicReference<>();
                Thread incrementer = new Thread(() -> c.value = c.value + 1);
                Thread failing = new Thread(() -> {
                    try {
                        JmcAssert.check(false, LOST);
                    } catch (Throwable t) {
                        seen.set(t);
                    }
                });
                incrementer.start();
                failing.start();
                incrementer.join();
                failing.join();
                Throwable t = seen.get();
                assertTrue(t instanceof AssertionError, "the worker caught the check's error, was " + t);
                assertIsTheCheck((AssertionError) t);
                runs[0]++;
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }));
        assertTrue(runs[0] >= 1, "at least one execution explored");
        assertTrue(report.getTotalIterations() < EXHAUSTIVE, "trust ended by exhaustion, not at the cap");
        assertEquals(runs[0], report.getTotalIterations(), "every explored execution completed");
    }

    /** A check that holds: both outcomes occur, and every explored execution completes. */
    @Test
    void checkThatHolds_completesTheRun_underTrust() throws Exception {
        int[] runs = {0};
        Set<Integer> outcomes = new TreeSet<>();
        JmcModelChecker checker = new JmcModelChecker(config("trust", EXHAUSTIVE));
        JmcModelCheckerReport report = checker.check(new JmcFunctionalTestTarget("shm-assert-holds", () -> {
            try {
                Counter c = raceTwoIncrements();
                JmcAssert.check(c.value == 1 || c.value == 2, "counter out of range");
                outcomes.add(c.value);
                runs[0]++;
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }));
        assertEquals(Set.of(1, 2), outcomes, "both the lost and the kept update are explored");
        assertTrue(report.getTotalIterations() < EXHAUSTIVE, "trust ended by exhaustion, not at the cap");
        assertEquals(runs[0], report.getTotalIterations(), "every explored execution completed");
    }
}
