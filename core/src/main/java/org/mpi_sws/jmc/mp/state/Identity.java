package org.mpi_sws.jmc.mp.state;

/**
 * How much of a message's identity a state key keeps.
 *
 * <p>Under {@link #VALUE} a message is its value: which send of its sender produced it is left out, and so
 * is the sender where the delivery rules do not depend on it. The destination, the order of messages where
 * it matters, and the clocks are kept, so equal values are interchangeable only in the same place. A
 * declared state ({@link TraceEvent.Kind#CHECKPOINT}) replaces the trace before it. Under {@link #FINE} a
 * message is its value together with the send that produced it (sender and send index), no declared state is
 * honoured, and distinct keys are distinct concrete configurations. {@code FINE} never merges two
 * configurations that {@code VALUE} keeps apart.
 */
public enum Identity {
    /** Messages are compared by value; declared states are honoured. */
    VALUE,
    /** Messages are compared by value and by the send that produced them; declared states are not honoured. */
    FINE
}
