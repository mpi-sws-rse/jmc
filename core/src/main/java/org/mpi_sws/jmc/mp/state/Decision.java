package org.mpi_sws.jmc.mp.state;

/**
 * One choice the search makes at a stable configuration: which task moves, and how.
 *
 * <p>Decisions are totally ordered (by task, then kind, then the two numbers), and the search tries
 * the decisions of a configuration in that order. The order is part of what makes a re-execution
 * follow the recorded path.
 *
 * @param task the task that moves
 * @param kind what it does
 * @param a for {@link Kind#DELIVER} the sending task; for {@link Kind#CHOOSE} the chosen index;
 *     otherwise 0
 * @param b for {@link Kind#DELIVER} the send index of the message; otherwise 0
 */
public record Decision(long task, Kind kind, long a, long b) implements Comparable<Decision> {

    /** The kinds of decision. */
    public enum Kind {
        /**
         * The task runs until it next hands control back to the scheduler (used only when every step is a
         * decision).
         */
        RUN,
        /** A waiting receive reads the message {@code (a, b)}. */
        DELIVER,
        /** A waiting non-blocking receive reads nothing. */
        BOTTOM,
        /** A waiting nondeterministic choice takes index {@code a}. */
        CHOOSE,
        /** A send whose emission was deferred is emitted. */
        EMIT,
        /** Main's final request is answered. */
        DRAIN
    }

    /**
     * The task runs until it next hands control back to the scheduler.
     *
     * @param task the task
     * @return the decision
     */
    public static Decision run(long task) {
        return new Decision(task, Kind.RUN, 0, 0);
    }

    /**
     * A receive of {@code task} reads the message with the given identity.
     *
     * @param task the receiving task
     * @param src the sending task
     * @param sendIndex the message's index among its sender's sends
     * @return the decision
     */
    public static Decision deliver(long task, long src, long sendIndex) {
        return new Decision(task, Kind.DELIVER, src, sendIndex);
    }

    /**
     * A non-blocking receive of {@code task} reads nothing.
     *
     * @param task the receiving task
     * @return the decision
     */
    public static Decision bottom(long task) {
        return new Decision(task, Kind.BOTTOM, 0, 0);
    }

    /**
     * A nondeterministic choice of {@code task} takes {@code index}.
     *
     * @param task the choosing task
     * @param index the index chosen
     * @return the decision
     */
    public static Decision choose(long task, int index) {
        return new Decision(task, Kind.CHOOSE, index, 0);
    }

    /**
     * The deferred send of {@code task} is emitted.
     *
     * @param task the sending task
     * @return the decision
     */
    public static Decision emit(long task) {
        return new Decision(task, Kind.EMIT, 0, 0);
    }

    /**
     * Main's final request is answered.
     *
     * @param task main
     * @return the decision
     */
    public static Decision drain(long task) {
        return new Decision(task, Kind.DRAIN, 0, 0);
    }

    /**
     * Orders decisions by task, then by the declaration order of {@link Kind}, then by {@code a}, then by
     * {@code b}.
     *
     * <p>All four components take part, so the order is consistent with {@code equals}: the result is 0 only
     * for equal decisions.
     *
     * @param o the decision to compare with
     * @return a negative number, zero or a positive number if this decision comes before, equals or comes
     *     after {@code o}
     */
    @Override
    public int compareTo(Decision o) {
        int c = Long.compare(task, o.task);
        if (c == 0) {
            c = kind.compareTo(o.kind);
        }
        if (c == 0) {
            c = Long.compare(a, o.a);
        }
        if (c == 0) {
            c = Long.compare(b, o.b);
        }
        return c;
    }
}
