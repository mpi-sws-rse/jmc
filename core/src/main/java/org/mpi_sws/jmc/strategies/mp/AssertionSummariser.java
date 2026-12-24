package org.mpi_sws.jmc.strategies.mp;

/**
 * A strategy that summarises a process's failed {@code JmcAssert.check} as that process's {@code err} status instead
 * of failing the run: the process stops at the check, the others run on, main's await of it returns, and the
 * execution is counted and exported.
 */
public interface AssertionSummariser {

    /**
     * Whether this strategy summarises failed assertions in this run.
     *
     * @return {@code true} if it does
     */
    boolean summarisesAssertions();

    /**
     * Whether the failed assertion of the process with runtime id {@code runtimeTask} is summarised in the current
     * iteration (so that its awaiter does not rethrow it).
     *
     * @param runtimeTask the process's runtime task id
     * @return {@code true} if its failed assertion is summarised
     */
    boolean assertionSummarised(long runtimeTask);

    /**
     * Whether a receive guard is being evaluated. A guard may run on any process's thread (the receiver's, or a
     * sender's whose message re-tests it); a failed {@code JmcAssert.check} inside it is the guard's fault, not that
     * process's failed assertion, so it is not reported as one. The answer is the strategy's own state, not the
     * calling thread's: it is meant for the thread evaluating the guard, the only one the scheduler lets run then.
     * A strategy that summarises assertions answers {@code true} during every guard evaluation.
     *
     * @return {@code true} while a receive guard is being evaluated
     */
    default boolean evaluatingGuard() {
        return false;
    }
}
