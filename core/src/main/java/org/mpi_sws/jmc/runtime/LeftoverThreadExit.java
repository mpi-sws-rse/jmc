package org.mpi_sws.jmc.runtime;

/**
 * Thrown at a runtime entry on a thread whose work belongs to an earlier iteration or check (a
 * leftover thread, see {@link Generation}). It unwinds the leftover thread; the harness ends of
 * {@code JmcThread} and of the executor workers catch it, and nothing is reported.
 *
 * <p>It is an {@link Error} so that the program's {@code catch (Exception)} blocks and the runtime's
 * own handlers let it pass. A new instance is made at every raise, so that a {@code
 * try}-with-resources block of the leftover thread can attach a second exit as suppressed. It has no
 * stack trace: {@link #fillInStackTrace()} does nothing and takes no monitor, because the exit can be
 * raised inside the runtime's locks. An exit that is not caught by a harness end (for example one that
 * program code catches and rethrows on a thread without a harness end) therefore shows no frames.
 *
 * <p>It is a {@link ThreadExit}, like the message-passing harness's own exit.
 *
 * <p>Making the exit can itself fail with {@link OutOfMemoryError}. That error is thrown in its place
 * and is not caught by the harness ends; as for any allocation on these paths, no runtime state is
 * changed by it.
 */
public final class LeftoverThreadExit extends Error implements ThreadExit {

    private static final long serialVersionUID = 1L;

    /** The message of every instance. */
    static final String MESSAGE = "thread of an earlier iteration or check ends";

    /** Constructs an exit, and counts it for the calling thread; only {@link Generation} does so. */
    LeftoverThreadExit() {
        super(MESSAGE);
        StartedThreads.noteExit();
    }

    /**
     * Records no stack trace.
     *
     * @return this exit
     */
    @Override
    public Throwable fillInStackTrace() {
        return this;
    }
}
