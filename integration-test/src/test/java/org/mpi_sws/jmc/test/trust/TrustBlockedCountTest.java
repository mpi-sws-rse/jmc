package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltTaskException;

import java.util.concurrent.atomic.AtomicInteger;

/** An execution with a failed assumption is counted as blocked, whatever its task does after that. */
class TrustBlockedCountTest {

    private static void check(int blocked, int executions, Runnable program) throws Exception {
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType("trust")
                                        .numIterations(20)
                                        .reportPath("build/test-results/trust-blocked-count")
                                        .build())
                        .check(new JmcFunctionalTestTarget("blocked", program::run));
        assertEquals(
                blocked + " of " + executions,
                report.getBlockedIterations() + " of " + report.getTotalIterations());
    }

    private static void assumeWithCleanUp(boolean condition, int writes) {
        try {
            JmcAssume.assume(condition);
        } finally {
            for (int i = 0; i < writes; i++) {
                new AtomicInteger().set(1);
            }
        }
    }

    private static Thread start(Runnable body) {
        Thread worker = new Thread(body);
        worker.start();
        return worker;
    }

    private static void join(Thread worker) {
        try {
            worker.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void aStoppedMain(int writes) throws Exception {
        check(1, 1, () -> assumeWithCleanUp(false, writes));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void aStoppedWorker(int writes) throws Exception {
        check(1, 1, () -> join(start(() -> assumeWithCleanUp(false, writes))));
    }

    /** Main reads 0 or 1; the assumption fails for 0, and is not in the graph of the other execution. */
    @Test
    void onlyTheExecutionWhoseAssumptionFails() throws Exception {
        check(
                1,
                2,
                () -> {
                    AtomicInteger x = new AtomicInteger();
                    Thread worker = start(() -> x.set(1));
                    assumeWithCleanUp(x.get() == 1, 2);
                    join(worker);
                });
    }

    /** What a program does after it has caught the stop belongs to no execution either. */
    @Test
    void aProgramThatCatchesTheStop() throws Exception {
        check(
                1,
                1,
                () -> {
                    try {
                        JmcAssume.assume(false);
                    } catch (HaltTaskException e) {
                        new AtomicInteger().set(1);
                        new AtomicInteger().set(1);
                    }
                });
    }
}
