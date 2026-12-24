package org.mpi_sws.jmc.runtime;

/**
 * The generation of the runtime: a JVM-wide counter that moves on at the end of every iteration and
 * at the tear-down of every check, and is never reset.
 *
 * <p>A thread that runs program code for an iteration (a {@code JmcThread}, an executor worker while
 * it runs a task) is a {@link GenerationCarrier}: it carries the generation its work was created in.
 * When an iteration ends while such a thread is still running or parked, the thread is <em>left
 * over</em>: its task id may already belong to a task of the next iteration or check. From then on
 * every runtime entry it makes throws a {@link LeftoverThreadExit} before it changes any runtime state
 * (release entries return without effect instead), so the thread ends without posting events, taking
 * ids or waking tasks of the current iteration. Nothing is logged or counted for it.
 *
 * <p>Limits:
 *
 * <ul>
 *   <li>The thread that calls the model checker is assumed not to be a carrier. If a check were run on
 *       a {@code JmcThread}, that thread would be left over after the check's first iteration.
 *   <li>A leftover thread runs program code between two runtime entries as before; under the {@code
 *       sync_points_only} instrumentation level plain field accesses are no entries, so it runs
 *       further before it ends. Program state it writes there is not undone.
 *   <li>Program code may catch the exit ({@code catch (Throwable)}, {@code finally}) and go on. A loop
 *       that catches it and calls the runtime again keeps running and uses a processor; such a loop in
 *       an executor task keeps that task from ending, and the executor's shutdown at the next reset
 *       waits for it.
 *   <li>If a leftover thread is the first to initialise a class, the exit leaves the class's
 *       initialiser and the class stays failed for the life of the JVM: later uses of it throw {@link
 *       NoClassDefFoundError}.
 *   <li>A {@link java.util.concurrent.CompletableFuture} stage completed by a leftover thread can hold
 *       the exit; a current thread that reads that stage sees it as the cause of a failure.
 *   <li>A thread that is no carrier can still carry a generation for the work it runs now ({@link #carry}):
 *       the message-passing harness does so for the duration of a process, on whatever thread runs it (a
 *       platform or a virtual thread, or a thread that runs the process directly). A carrier's own generation
 *       comes first: a carrier that runs a process directly is judged by its own work.
 * </ul>
 */
public final class Generation {

    /** The current generation; written only by the thread that runs the model checker. */
    private static volatile long current = 0L;

    /**
     * The generation carried by a thread that is no {@link GenerationCarrier}, while it runs work of an iteration
     * ({@link #carry}); unset otherwise. Read only when the calling thread is no carrier, so that a carrier's
     * check is as before.
     */
    private static final ThreadLocal<Long> CARRIED = new ThreadLocal<>();

    private Generation() {}

    /**
     * Loads and initialises what the exit path uses, so that a check made inside a runtime lock never
     * loads or initialises a class. (The first check on a carrier may still resolve references to
     * these loaded classes; no Java code runs for that.) Called from the static initialisers of {@link
     * TaskManager} and {@link JmcRuntime}, before any of their locks exists.
     */
    static void init() {
        new LeftoverThreadExit();
        isLeftover();
        // The branch for threads that are no carrier, whatever thread runs this.
        CARRIED.get();
    }

    /**
     * Moves the generation on. Called as the first statement of the iteration reset and of the
     * tear-down, by the thread that runs the model checker.
     */
    static void advance() {
        current = current + 1;
    }

    /**
     * Returns the current generation.
     *
     * @return the current generation
     */
    public static long current() {
        return current;
    }

    /**
     * Tells whether the calling thread is a leftover thread: a carrier, or a thread carrying a generation ({@link
     * #carry}), whose work belongs to an earlier generation.
     *
     * @return {@code true} if the calling thread is left over
     */
    public static boolean isLeftover() {
        Thread t = Thread.currentThread();
        if (t instanceof GenerationCarrier) {
            long g = ((GenerationCarrier) t).carriedGeneration();
            return g != GenerationCarrier.NONE && g != current;
        }
        Long g = CARRIED.get();
        return g != null && g != current;
    }

    /**
     * Makes the calling thread carry a generation until {@link #restore} is called with the returned value: from
     * then on, if it is no {@link GenerationCarrier}, it counts as left over once the generation has moved past
     * {@code g}. Used by JMC's message-passing harness around the run of a process; not meant for programs.
     *
     * @param g the generation of the work the thread runs from now on
     * @return what the thread carried before, to be passed to {@link #restore}: a generation, or {@link
     *     GenerationCarrier#NONE} if it carried none
     */
    public static long carry(long g) {
        Long before = CARRIED.get();
        CARRIED.set(g);
        return before == null ? GenerationCarrier.NONE : before;
    }

    /**
     * Restores what the calling thread carried before a {@link #carry} call.
     *
     * @param before the value that call returned
     */
    public static void restore(long before) {
        if (before == GenerationCarrier.NONE) {
            CARRIED.remove();
        } else {
            CARRIED.set(before);
        }
    }

    /**
     * Throws a new {@link LeftoverThreadExit} if the calling thread is left over; returns otherwise.
     *
     * @throws LeftoverThreadExit if the calling thread is left over
     */
    public static void exitIfLeftover() {
        if (isLeftover()) {
            throw new LeftoverThreadExit();
        }
    }
}
