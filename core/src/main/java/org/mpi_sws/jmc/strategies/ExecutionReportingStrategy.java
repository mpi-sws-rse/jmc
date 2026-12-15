package org.mpi_sws.jmc.strategies;

/**
 * A scheduling strategy for which an iteration is not the same as an explored execution.
 *
 * <p>Such a strategy runs the program also to answer questions of its exploration, for example
 * whether an execution can be reached, and decides later which of the executions it has seen
 * are executions of the program under its model. The checker therefore lets the strategy decide
 * what an assertion failure in an iteration means, and takes the number of explored executions
 * from the strategy.
 */
public interface ExecutionReportingStrategy extends SchedulingStrategy {

    /**
     * Called when the current iteration ended with an assertion failure.
     *
     * @param failure the assertion failure
     * @return {@code true} if the strategy takes over the failure: the checker continues with
     *     the next iteration, and the strategy ends the checking with this failure from {@link
     *     #initIteration} if the execution of the iteration turns out to be an execution of
     *     the program; {@code false} if the checker should report the failure now
     */
    boolean deferFailure(Throwable failure);

    /**
     * The number of executions explored so far.
     *
     * @return the number of distinct executions of the program the strategy has reported
     */
    int exploredExecutions();
}
