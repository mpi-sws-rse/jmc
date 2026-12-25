package org.mpi_sws.jmc.mp.state;

/**
 * How much of a message's identity a state key keeps.
 *
 * <p>Under {@link #VALUE} a message is its value: two sends of equal values are interchangeable, and
 * a declared state replaces the trace before it. Under {@link #FINE} a message is the send that
 * produced it (sender and send index), no declared state is honoured, and distinct keys are distinct
 * concrete configurations. {@code FINE} never merges two configurations that {@code VALUE} keeps
 * apart.
 */
public enum Identity {
    /** Messages are compared by value; declared states are honoured. */
    VALUE,
    /** Messages are compared by the send that produced them; declared states are not honoured. */
    FINE
}
