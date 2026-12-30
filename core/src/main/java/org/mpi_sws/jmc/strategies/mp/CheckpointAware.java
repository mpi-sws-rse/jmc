package org.mpi_sws.jmc.strategies.mp;

/**
 * A strategy that can use the states a program declares with
 * {@link org.mpi_sws.jmc.api.mp.MpProcess#checkpoint(Object)}. The declaration is reported, as
 * {@link org.mpi_sws.jmc.runtime.JmcRuntimeEvent.Type#MP_CHECKPOINT_EVENT}, only to a strategy that implements this
 * interface and answers {@code true} to {@link #usesCheckpoints()}, with the state in a {@link DeclaredState}; under
 * any other strategy the call has no effect.
 */
public interface CheckpointAware {

    /**
     * Whether a run of this strategy that uses checkpoints is active now. The runtime keeps the strategy after the
     * run's tear-down, so an implementation must answer {@code false} before the first iteration and from the end of
     * the run on. It is asked by any thread, also by one left over from an earlier iteration or run, so the answer must
     * be visible to all threads (e.g. a volatile field).
     *
     * @return {@code true} exactly while such a run is active
     */
    boolean usesCheckpoints();

    /**
     * Whether the calling thread is evaluating program code for this strategy: a receive guard, or {@code equals} or
     * {@code hashCode} during a key operation. If so, the refusal has been recorded when this method returns, and the
     * run cannot end with a success verdict, also if the program swallows the exception that follows. Must not use the
     * current task: there may be none, e.g. when a guard runs inside a scheduling step. Asked only while
     * {@link #usesCheckpoints()} is {@code true}.
     *
     * @return {@code true} if the call is refused
     */
    boolean refuseCallInEvaluation();
}
