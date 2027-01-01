package org.mpi_sws.jmc.strategies.mp;

/**
 * A strategy that decides itself whether the failure of a process is a failure of the program, or was caused by JMC.
 * Under it a process runs in a harness of its own ({@code api.mp.MpThread}), the operations of {@code api.mp} report
 * their faults here, and every answer of a scheduling operation is confirmed.
 *
 * <p>No method can give a verdict: {@link #toolFault}, and {@link #confirm} when it refuses, can only make the run
 * inconclusive, the others report on state.
 * They are public because the callers are in another package; they are not for programs.
 */
public interface TrustedFailures extends CheckpointAware {

    /** What went wrong on JMC's side. */
    enum Fault {
        /** A scheduling operation returned with an answer that the strategy did not give to this request. */
        DELIVERY,
        /** The process harness itself failed. */
        HARNESS,
        /** The program used a class of JMC's runtime directly. */
        DIRECT_ENTRY,
        /** A process ended as a thread of an iteration that is over, but the iteration is not over. */
        LEFTOVER,
        /** The calling process is not the one the runtime runs now. */
        CALLER,
        /** Main calls an operation in the initialiser after one that failed there. */
        FAILED_CALL
    }

    /**
     * Whether a run of this strategy is active now; visible to every thread.
     *
     * @return {@code true} exactly while one is
     */
    boolean active();

    /**
     * The current iteration, which a process records when it is created.
     *
     * @return the iteration, at least 1 while one runs
     */
    long iteration();

    /**
     * The marks of main, if the calling thread is main and runs the program's initialiser now. Main has no process
     * object, so its marks are kept by the strategy, which must not give a verdict if a call failed there, also if the
     * initialiser swallowed the exception.
     *
     * @return the marks; {@code null} on every other thread, at any other time, and for a strategy that keeps none
     */
    default CallMarks mainMarks() {
        return null;
    }

    /**
     * Confirms the answer with which a scheduling operation of the calling process returned. True exactly once for each
     * answer the strategy has given: the caller is the process it chose last, and {@code answer} is the same object as
     * the one it gave to the last request of that process ({@code null} for none).
     *
     * @param answer the answer received
     * @return whether it is confirmed
     */
    boolean confirm(Object answer);

    /**
     * Whether the strategy has decided the end of an iteration, or a later one has begun. The strategy sets this
     * before main can wake, so a thread of that iteration that finds it false is no leftover.
     *
     * @param iteration the iteration, as {@link #iteration()} gave it
     * @return whether it is over
     */
    boolean iterationEnded(long iteration);

    /**
     * The calling thread begins an operation of {@code api.mp} or a {@code JmcAssert.check}; it may be one that raises
     * no event. The run cannot end with a conclusive verdict if that thread is neither a process nor main in the
     * initialiser, unless one was reached before. Returns normally in every case, and does nothing for a call in a
     * computation that the strategy makes with code of the program: such a call is refused, or allowed, elsewhere.
     * Does nothing by default.
     */
    default void noteCaller() {}

    /**
     * The runtime refuses an operation of the program and does not give it to the strategy. The program can go on: it
     * gets an exception, which it can catch, or none. The run cannot end with a conclusive verdict, unless one was
     * reached before. Returns normally in every case. Does nothing by default.
     *
     * @param refusal the text of the refusal
     */
    default void noteRefusal(String refusal) {}

    /**
     * Records a fault: the run cannot end with a conclusive verdict, unless one was reached before.
     *
     * @param fault the fault
     */
    void toolFault(Fault fault);
}
