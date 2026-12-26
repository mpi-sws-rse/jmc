package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.strategies.SchedulingStrategy;

/**
 * The engine of a cutoff run that keeps an execution graph (DESIGN-A 4.8). What it must do as a strategy is described
 * at {@link RunControl}.
 */
interface CutoffEngine extends SchedulingStrategy {

    /**
     * Whether a process that has just failed stands where the engine's graph has it, so that its failure extends an
     * execution of the program (DESIGN-A 4.8 (8)). Called on the thread of the process, inside the gate, with nothing
     * latched just before, for a failure of a declared kind only, and before it becomes the verdict. No other event
     * tells the engine of the end of this process.
     *
     * <p>It must read recorded data only: no guard is tested, no message compared or formatted, no key computed.
     *
     * @param process the task id of the process
     * @return {@code true} if the failure may be reported; otherwise the run is inconclusive
     */
    boolean confirmFailure(long process);

    /**
     * In a declaration check only (DESIGN-A 4.6, steps 3 and 4): the failure that {@link #confirmFailure} has just
     * confirmed is published. The process has ended, no other event tells the engine, and the search goes on. Called
     * right after the confirmation, on the same thread, with nothing latched just before. May run code of the program,
     * by {@link RunControl#evaluate}. An engine that wraps another one must hand this on.
     *
     * @param process the task id of the process
     */
    default void failed(long process) {
        throw new UnsupportedOperationException("this engine makes no declaration check");
    }
}
