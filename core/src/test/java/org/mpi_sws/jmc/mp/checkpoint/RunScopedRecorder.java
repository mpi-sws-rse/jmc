package org.mpi_sws.jmc.mp.checkpoint;

import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/** A {@link CheckpointRecorder} that uses checkpoints, with a hook between its installation and its first iteration. */
public class RunScopedRecorder extends CheckpointRecorder {

    /**
     * Creates the strategy.
     *
     * @param seed the seed
     * @param reportPath the report path
     */
    public RunScopedRecorder(long seed, String reportPath) {
        super(true, seed, reportPath);
    }

    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report) {
        if (iteration == 0) {
            beforeFirstIteration();
        }
        super.initIteration(iteration, report);
    }

    /** Called when the runtime has installed the strategy and its first iteration has not begun. */
    protected void beforeFirstIteration() {
    }
}
