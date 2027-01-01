package com.codahale.metrics;

import org.mpi_sws.jmctests.libraries.Program;
import org.mpi_sws.jmctests.libraries.Outcomes;

/**
 * dropwizard metrics issue 5501. Concurrent first updates of a reservoir; afterwards it must not hold more samples than
 * its size, and none may be missing while it is not full.
 */
public final class ReservoirHarness {
    private ReservoirHarness() {}

    /** Time stands still, so the reservoir is never rescaled. */
    static final class FixedClock extends Clock {
        public long getTick() {
            return 0;
        }

        public long getTime() {
            return 0;
        }
    }

    private static void run(int size, int threads) throws Exception {
        ExponentiallyDecayingReservoir r = new ExponentiallyDecayingReservoir(size, 0.015, new FixedClock());
        Thread[] ts = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            int n = i;
            // Different timestamps: the priorities of the samples differ even if the random numbers are equal.
            ts[i] = new Thread(() -> r.update(n, n));
        }
        for (Thread t : ts) {
            t.start();
        }
        for (Thread t : ts) {
            t.join();
        }
        int held = r.getSnapshot().size();
        Outcomes.add("held=" + held);
        if (held != Math.min(size, threads)) {
            throw new AssertionError("holds " + held + " samples, size " + size);
        }
    }

    /** Size 1, two updates. */
    public static final class TwoUpdates implements Program {
        public void run() throws Exception {
            ReservoirHarness.run(1, 2);
        }
    }

    /** Size 2, two updates: no sample may be lost. */
    public static final class Fill implements Program {
        public void run() throws Exception {
            ReservoirHarness.run(2, 2);
        }
    }
}
