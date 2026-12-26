package org.mpi_sws.jmc.strategies;

import org.mpi_sws.jmc.runtime.HaltCheckerException;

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
     * Called by the checker on the main thread when the test method ended with an assertion
     * failure, before the iteration is reset. The call may block: the strategy can let the other
     * tasks of the iteration go on before it returns.
     *
     * <p>A checker may also offer the assertion failure of another task, after the main task has
     * ended and before the iteration is reset. The strategy must not block then.
     *
     * @param failure the assertion failure
     * @return {@code true} if the strategy takes over the failure: the checker continues with
     *     the next iteration, and the strategy ends the checking with this failure from {@link
     *     #initIteration} or {@link #reportLastIteration} if the execution of the iteration
     *     turns out to be an execution of the program, or the failure is not one of the
     *     execution and the strategy drops it; {@code false} if the checker should report the
     *     failure now
     */
    boolean deferFailure(Throwable failure);

    /**
     * As {@link #deferFailure}, for a throwable that left the test method and is not an
     * assertion failure: an exception of the program, for example. A strategy that does not
     * override this method is not asked, and the checker ends the checking with the throwable
     * as before. The checker does not offer the failure of a task other than main here.
     *
     * @param failure the throwable
     * @return {@code true} if the strategy takes over the throwable, as in {@link
     *     #deferFailure}; {@code false} if the checker should end the checking with it now
     */
    default boolean deferOtherFailure(Throwable failure) {
        return false;
    }

    /**
     * Called when the checker is about to end the checking after an iteration, because the
     * iteration budget or the timeout is reached. No iteration follows, so what the strategy
     * holds for the iteration that has just been reset, and would report from the next {@link
     * #initIteration}, has to be reported here. A strategy that holds nothing returns. The
     * strategy may need time to decide what it holds, as it may at the start of an iteration.
     *
     * <p>The checker calls this at most once, after {@link #resetIteration} of an iteration that
     * did not fail, and calls {@link #initIteration} no more afterwards.
     *
     * @throws HaltCheckerException an error, if what the strategy holds for the last iteration
     *     is a failure; it ends the checking in place of the budget or the timeout
     */
    default void reportLastIteration() throws HaltCheckerException {}

    /**
     * The number of executions explored so far.
     *
     * @return the number of distinct executions of the program the strategy has reported
     */
    int exploredExecutions();
}
