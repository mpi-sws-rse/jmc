package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/** Under jmt too, {@code Thread.currentThread()} is one object for main, whose monitor two threads can use. */
class JmtCurrentThreadTest {

    @Test
    void mainIsOneObject() throws Exception {
        JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("jmt")
                .numIterations(100).reportPath("build/test-results/jmt-current-thread").build())
                .check(new JmcFunctionalTestTarget("jmt-current-thread", () -> {
                    Thread main = Thread.currentThread();
                    int[] count = new int[1];
                    Thread other = new Thread(() -> {
                        synchronized (main) {
                            count[0]++;
                        }
                    });
                    other.start();
                    synchronized (Thread.currentThread()) {
                        count[0]++;
                    }
                    try {
                        other.join();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    if (main != Thread.currentThread() || count[0] != 2) {
                        throw new AssertionError("count " + count[0]);
                    }
                }));
        assertNull(report.getErrorMessage());
    }
}
