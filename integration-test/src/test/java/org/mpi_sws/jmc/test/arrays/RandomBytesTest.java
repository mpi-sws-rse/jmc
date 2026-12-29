package org.mpi_sws.jmc.test.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/** {@code JmcRandom.nextBytes} writes the array of the program: a strategy that needs array elements gets the writes. */
public class RandomBytesTest {

    /** Counts the writes of array elements. */
    @JmcIgnoreInstrumentation
    static final class Counting extends RandomSchedulingStrategy {
        private final AtomicInteger writes = new AtomicInteger();

        Counting() {
            super(1L, "build/test-results/random-bytes");
        }

        int count() {
            return writes.get();
        }

        @Override
        public boolean needsArrayElements() {
            return true;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException {
            if (event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT && "[".equals(event.getParam("owner"))) {
                writes.incrementAndGet();
            }
            super.updateEvent(event);
        }
    }

    private static int writes(Runnable program) throws Exception {
        Counting strategy = new Counting();
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyConstructor(c -> strategy)
                                .numIterations(1)
                                .reportPath("build/test-results/random-bytes")
                                .build())
                .check(new JmcFunctionalTestTarget("bytes", program::run));
        return strategy.count();
    }

    @Test
    void theWritesAreEvents() throws Exception {
        assertEquals(7, writes(() -> new JmcRandom().nextBytes(new byte[7])));
    }
}
