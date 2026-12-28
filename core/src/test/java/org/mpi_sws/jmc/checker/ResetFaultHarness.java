package org.mpi_sws.jmc.checker;

import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * A checker whose strategy's reset can be made to fail, for the tests of the end of an iteration.
 * The state is static and must be cleared with {@link #clear()} before each use.
 */
final class ResetFaultHarness {

    /** Not instantiable. */
    private ResetFaultHarness() {}

    /** What the reset does after the strategy's own reset; {@code null} for nothing. */
    static volatile IntConsumer fault;

    /** Iterations reset so far. */
    static final List<Integer> RESETS = new ArrayList<>();

    /** An {@code Error} that is not a {@code RuntimeException}, thrown by the reset. */
    static final class ResetError extends Error {
        /**
         * Creates it.
         *
         * @param m the message
         */
        ResetError(String m) {
            super(m);
        }
    }

    /** A random strategy whose reset runs {@link #fault} after its own work. */
    static final class FaultyResetStrategy extends RandomSchedulingStrategy {
        /**
         * Creates it.
         *
         * @param seed the seed
         * @param reportPath the report path
         */
        FaultyResetStrategy(Long seed, String reportPath) {
            super(seed, reportPath);
        }

        /** {@inheritDoc} */
        @Override
        public void resetIteration(int iteration) {
            super.resetIteration(iteration);
            synchronized (RESETS) {
                RESETS.add(iteration);
            }
            IntConsumer f = fault;
            if (f != null) {
                f.accept(iteration);
            }
        }
    }

    /** Clears the fault and the reset log. */
    static void clear() {
        fault = null;
        synchronized (RESETS) {
            RESETS.clear();
        }
    }

    /**
     * Runs a check of the program with the faulty strategy and returns what it threw.
     *
     * @param program the program
     * @param iterations the iteration budget
     * @return the throwable, or {@code null} if the check returned
     * @throws Exception if the configuration fails
     */
    static Throwable run(JmcFunctionalTestTarget.Target program, int iterations) throws Exception {
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                .strategyType("random")
                .numIterations(iterations)
                .seed(1L)
                .reportPath(Files.createTempDirectory("jmc-reset-fault").toString())
                .strategyConstructor(c -> new FaultyResetStrategy(c.getSeed(), c.getReportPath()))
                .build();
        try {
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget("reset-fault", program));
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    /** The name of a made-up class. */
    static final String NOT_INSTRUMENTED = "org.example.NotInstrumented";

    /** Records the made-up class as not instrumented, which refuses every check of this JVM. */
    static void recordNotInstrumented() {
        JmcRefusal.classNotInstrumented(NOT_INSTRUMENTED);
    }
}
