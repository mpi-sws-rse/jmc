package org.mpi_sws.jmc.strategies.must;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Admits the runtime's callbacks to the state of a cutoff run (item R7 of DESIGN-A 10.4). One atomic word holds the
 * state (new, open, closed) and the number of callbacks inside, so that no callback can enter after the gate was
 * closed and found empty. A closed gate stays closed.
 */
final class CallbackGate {

    private static final long COUNT = 0xFFFF_FFFFL;
    private static final long OPEN = 1L << 32;
    private static final long CLOSED = 1L << 33;

    /** The state bits (none: new) and the count in the lower half. */
    private final AtomicLong word = new AtomicLong();

    /** Opens a new gate; does nothing to an open or a closed one. */
    void open() {
        word.compareAndSet(0, OPEN);
    }

    /** Closes the gate for ever. Callbacks inside stay counted until they leave. */
    void close() {
        word.getAndUpdate(w -> (w & COUNT) | CLOSED);
    }

    /** Enters if the gate is open. Each {@code true} is followed by one {@link #leave()}, in a {@code finally}. */
    boolean enter() {
        while (true) {
            long w = word.get();
            if ((w & OPEN) == 0) {
                return false;
            }
            if (word.compareAndSet(w, w + 1)) {
                return true;
            }
        }
    }

    void leave() {
        word.decrementAndGet();
    }

    boolean isOpen() {
        return (word.get() & OPEN) != 0;
    }

    /** Whether the gate is closed and no callback is inside, read at once. */
    boolean isClosedAndEmpty() {
        return word.get() == CLOSED;
    }

    long inside() {
        return word.get() & COUNT;
    }
}
