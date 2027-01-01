package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** The clean-up code of a stopped thread joins a thread that is not stopped yet: the check reports the deadlock. */
@JmcIgnoreInstrumentation
public class JmtCleanUpThatWaitsTest {
    @TempDir Path reports;
    private final AtomicInteger begun = new AtomicInteger();
    private final AtomicInteger ended = new AtomicInteger();

    @Test
    void joinOfAThreadCreatedEarlier() {
        deadlockIsReported(1);
        assertEquals(0, ended.get(), "the join returned although its thread had not ended");
    }

    /** The other thread has been stopped first, so it has ended and the join returns. */
    @Test
    void joinOfAThreadCreatedLater() {
        deadlockIsReported(0);
    }

    private void deadlockIsReported(int waits) {
        JmcCheckerConfiguration.Builder config = new JmcCheckerConfiguration.Builder()
                .strategyType("jmt").numIterations(20).seed(1L).reportPath(reports.toString());
        String message = assertTimeoutPreemptively(Duration.ofSeconds(60), () -> assertThrows(
                JmcCheckerException.class,
                () -> new JmcModelChecker(config.build())
                        .check(new JmcFunctionalTestTarget("cleanUpThatWaits", () -> twoThreads(waits)))))
                .getMessage();
        assertTrue(message.startsWith("Deadlock"), message);
        assertTrue(begun.get() > 0, "no clean-up has run");
    }

    private void twoThreads(int waits) {
        JmcReentrantLock lock = new JmcReentrantLock();
        lock.lock();
        JmcThread[] threads = new JmcThread[2];
        for (int i = 0; i < 2; i++) {
            int me = i;
            threads[i] = new JmcThread(() -> {
                try {
                    lock.lock();
                } finally {
                    if (me == waits) {
                        begun.incrementAndGet();
                        join(threads[1 - me]);
                        ended.incrementAndGet();
                    }
                }
            });
        }
        threads[0].start();
        threads[1].start();
        join(threads[0]);
        join(threads[1]);
    }

    private static void join(JmcThread thread) {
        try {
            thread.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
