package org.mpi_sws.jmc.test.stress;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

/**
 * A deterministic test strategy that returns a block-execution choice at a fixed decision index in
 * every {@code every}-th iteration and otherwise delegates to another strategy. In an iteration
 * {@code i} with {@code i % every == 0}, the {@code k}-th call of {@code nextTask} (counting from 1)
 * with {@code k = first + ((i / every) % spread)} returns {@code blockExecution()} without calling
 * the delegate; every other call, and every other method, is delegated. With a seeded delegate the
 * choices of a run are a function of the seed, so the scheduler's "stop all" path can be compared
 * exactly between two builds.
 *
 * <p>The checker does not count an iteration ended by a block-execution choice and runs one more
 * iteration instead. Blocking only in a strict subset of the iterations ({@code every >= 2}) keeps
 * the run finite: a budget of {@code n} counted iterations ends after about {@code n * every /
 * (every - 1)} iterations, of which about {@code n / (every - 1)} end by block-execution (an
 * iteration with fewer than {@code k} decisions is not blocked).
 */
@JmcIgnoreInstrumentation
public final class BlockAtIndexStrategy implements SchedulingStrategy {

    /** The strategy that makes every other decision. */
    private final SchedulingStrategy delegate;

    /** The decision index of the block-execution choice in iteration 0. */
    private final int first;

    /** The number of different indices, cycled through by the blocked iterations. */
    private final int spread;

    /** Every {@code every}-th iteration (from iteration 0) is blocked; at least 2. */
    private final int every;

    /** The current iteration. */
    private int iteration;

    /** The calls of {@code nextTask} in the current iteration. */
    private int calls;

    /**
     * Creates the strategy.
     *
     * @param delegate the strategy that makes every other decision
     * @param first the decision index (from 1) of the block-execution choice in iteration 0
     * @param spread how many consecutive indices are cycled through by the blocked iterations (at
     *     least 1)
     * @param every every {@code every}-th iteration is blocked (at least 2, so that the run ends)
     */
    public BlockAtIndexStrategy(SchedulingStrategy delegate, int first, int spread, int every) {
        this.delegate = delegate;
        this.first = first;
        this.spread = Math.max(1, spread);
        this.every = Math.max(2, every);
    }

    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report)
            throws HaltCheckerException {
        this.iteration = iteration;
        this.calls = 0;
        delegate.initIteration(iteration, report);
    }

    @Override
    public boolean joinReturnsBeforeStart() {
        return delegate.joinReturnsBeforeStart();
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event)
            throws HaltTaskException, HaltExecutionException {
        delegate.updateEvent(event);
    }

    @Override
    public boolean runsTasksAfterMain() {
        return delegate.runsTasksAfterMain();
    }

    @Override
    public boolean needsAnEventInEachStep() {
        return delegate.needsAnEventInEachStep();
    }

    @Override
    public SchedulingChoice<?> nextTask() {
        calls++;
        if (iteration % every == 0 && calls == first + ((iteration / every) % spread)) {
            return SchedulingChoice.blockExecution();
        }
        return delegate.nextTask();
    }

    @Override
    public void resetIteration(int iteration) {
        delegate.resetIteration(iteration);
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        delegate.teardown(report);
    }
}
