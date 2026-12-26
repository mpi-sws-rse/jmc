package org.mpi_sws.jmc.api.util.concurrent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/** A pool class of the program that extends the JMC pool, kept for all iterations. */
class PoolSubclassTest {

    /** Has a method with the name of an internal one, and counts the calls of the termination hook. */
    private static final class OwnPool extends JmcExecutorService {
        private final AtomicInteger terminated = new AtomicInteger();
        private final AtomicInteger stopped = new AtomicInteger();

        OwnPool() {
            super(1);
        }

        public void stopWorkers() {
            stopped.incrementAndGet();
        }

        @Override
        protected void terminated() {
            terminated.incrementAndGet();
        }
    }

    private static void check(int iterations, Runnable program) throws Exception {
        String path = "build/test-results/pool-subclass";
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random")
                .numIterations(iterations).seed(1L).reportPath(path).build())
                .check(new JmcFunctionalTestTarget("pool", program::run));
    }

    @Test
    @Timeout(120)
    void resetStopsTheWorkersAndNotTheMethodOfTheProgram() throws Exception {
        AtomicReference<OwnPool> pool = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        check(5, () -> {
            if (pool.get() == null) {
                pool.set(new OwnPool());
            }
            try {
                assertEquals(1, pool.get().submit(() -> 1).get());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            runs.incrementAndGet();
        });
        assertEquals(5, runs.get());
        assertEquals(0, pool.get().stopped.get());
        assertEquals(0, pool.get().terminated.get());
    }

    @Test
    @Timeout(120)
    void shutdownNowDoesNotCallTheTerminationHook() throws Exception {
        AtomicInteger calls = new AtomicInteger(-1);
        check(1, () -> {
            OwnPool pool = new OwnPool();
            pool.submit(() -> 1);
            pool.shutdownNow();
            calls.set(pool.terminated.get());
        });
        assertEquals(0, calls.get());
    }
}
