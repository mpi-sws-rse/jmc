package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;

/**
 * The Must search with shared memory, as the checker runs it ({@link MustStrategy#create}). Here an iteration can end
 * at a collision of two exclusive operations, and such an iteration is no execution of the program. The checker logs
 * one line more for a strategy of this kind, so a search without shared memory is a plain {@link MustStrategy}.
 */
final class MemoryMustStrategy extends MustStrategy implements ExecutionReportingStrategy {

    MemoryMustStrategy(Long seed, String reportPath) {
        super(seed, reportPath);
    }

    /**
     * Takes over an assertion failure of main in an iteration that ended at a collision, and drops it. Main was cut off
     * there, so a check in its {@code finally} code may fail although it holds in every execution. A check that fails
     * in an execution is reported in the iteration of that execution.
     */
    @Override
    public boolean deferFailure(Throwable failure) {
        return endedAtCollision();
    }

    /** The iterations that ran, those that ended at a collision included. */
    @Override
    public int exploredExecutions() {
        return iterations();
    }
}
