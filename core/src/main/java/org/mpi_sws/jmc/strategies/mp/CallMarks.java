package org.mpi_sws.jmc.strategies.mp;

/**
 * Whether an operation of {@code api.mp} failed on one task, a process or main (item R2 of DESIGN-A 10.4). Used only
 * under {@link TrustedFailures}, by the thread of that task alone; not for programs.
 *
 * <p>An operation begins with {@link #begin} and ends with {@link #end}, its last statement before a normal return.
 * There is no {@code finally} for it on purpose: whatever leaves the operation otherwise leaves it open, before a
 * handler of the program can run.
 */
public final class CallMarks {

    private boolean open;
    private boolean failed;

    /** An operation begins. If one is still open, it did not end normally, and this is remembered for ever. */
    public void begin() {
        if (open) {
            failed = true;
        }
        open = true;
    }

    /** The operation ends normally. */
    public void end() {
        open = false;
    }

    /** Whether an operation has begun and has not ended normally. */
    public boolean isOpen() {
        return open;
    }

    /** Whether an operation ever began while one was open. */
    public boolean hasFailed() {
        return failed;
    }
}
