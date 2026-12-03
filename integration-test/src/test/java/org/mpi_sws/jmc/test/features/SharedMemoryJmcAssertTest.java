package org.mpi_sws.jmc.test.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * {@link JmcAssert#check(boolean, String)} in a shared-memory program, with plain threads and no message-passing
 * process: a failed check must be reported as that assertion under the shared-memory strategies, and a check that
 * holds must not disturb the run. {@code JmcAssert.check} also notifies the message-passing runtime of a failure; for
 * a thread that is not a message-passing process that notification does nothing, which these tests pin.
 *
 * <p>The program: two threads each perform an unsynchronised read-then-write increment of a shared counter, and main
 * joins them. Some interleavings lose an update (counter 1), others do not (counter 2).
 */
public class SharedMemoryJmcAssertTest {

    static final String LOST = "lost update";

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

    private static JmcCheckerConfiguration config(String strategy, int iterations) throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType(strategy)
                .numIterations(iterations)
                .seed(7L)
                .reportPath(Files.createTempDirectory("jmc-shm-assert").toString())
                .debug(false)
                .build();
    }

    private static String failureMessage(String strategy, JmcFunctionalTestTarget.Target body) throws Exception {
        JmcModelChecker checker = new JmcModelChecker(config(strategy, 1000));
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> checker.check(new JmcFunctionalTestTarget("shm-assert", body)),
                strategy + ": a failed JmcAssert.check must fail the run");
        return String.valueOf(e.getMessage());
    }

    private static void checkInMain() {
        try {
            Counter c = raceTwoIncrements();
            JmcAssert.check(c.value == 2, LOST);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void failedCheckInMain_isReported_underTrust() throws Exception {
        String m = failureMessage("trust", SharedMemoryJmcAssertTest::checkInMain);
        assertTrue(m.contains("Assertion error") && m.contains(LOST), m);
    }

    @Test
    void failedCheckInMain_isReported_underRandom() throws Exception {
        String m = failureMessage("random", SharedMemoryJmcAssertTest::checkInMain);
        assertTrue(m.contains("Assertion error") && m.contains(LOST), m);
    }

    @Test
    void checkThatHolds_completesTheRun_underTrust() throws Exception {
        int[] runs = {0};
        JmcModelChecker checker = new JmcModelChecker(config("trust", 1000));
        JmcModelCheckerReport report = checker.check(new JmcFunctionalTestTarget("shm-assert-holds", () -> {
            try {
                Counter c = raceTwoIncrements();
                JmcAssert.check(c.value == 1 || c.value == 2, "counter out of range");
                runs[0]++;
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }));
        assertTrue(runs[0] > 1, "more than one interleaving explored, was " + runs[0]);
        assertEquals(runs[0], report.getTotalIterations(), "every explored execution completed");
    }
}
