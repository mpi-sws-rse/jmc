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
}
