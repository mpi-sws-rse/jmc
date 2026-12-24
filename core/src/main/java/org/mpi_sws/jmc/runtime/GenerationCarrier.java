package org.mpi_sws.jmc.runtime;

/**
 * A thread that runs program code for one iteration of a check and that can therefore be left over
 * when that iteration ends.
 *
 * <p>The carrier reports the {@link Generation} its current work belongs to. {@link Generation}
 * compares it with the current generation at every runtime entry: a carrier whose work belongs to an
 * earlier generation is a leftover thread and is ended by a {@link LeftoverThreadExit}. A thread that
 * is not a carrier counts as current unless it carries a generation for the work it runs now ({@link
 * Generation#carry}), as a message-passing process thread does while it runs a process; the thread
 * running the model checker and any other thread count as current.
 *
 * <p>Implementers declare {@link #carriedGeneration()} {@code final}: it runs at every runtime entry,
 * also inside the runtime's locks, and program code must not be able to override it.
 */
public interface GenerationCarrier {

    /** The value of {@link #carriedGeneration()} while a carrier runs no work: it counts as current. */
    long NONE = -1L;

    /**
     * Returns the generation of the work this thread runs now.
     *
     * @return the generation, or {@link #NONE} if the thread runs no work of any iteration
     */
    long carriedGeneration();
}
