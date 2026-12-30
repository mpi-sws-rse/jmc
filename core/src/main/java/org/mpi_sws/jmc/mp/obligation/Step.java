package org.mpi_sws.jmc.mp.obligation;

/**
 * An event of an execution, as the theory sees it: without conditions, blocks and main.
 *
 * @param process the name of the process, {@code "env"} for the environment, which sends the messages of the template
 * @param index the number of the event in its process, from 0
 * @param kind what it is
 * @param value the message sent or received, or the value chosen; {@link Value#BOTTOM} for a receive that reads nothing
 * @param partner the destination of a send, the sender of what a receive reads; otherwise {@code null}
 * @param partnerIndex the number of the send that a receive reads, in its process; otherwise -1
 */
public record Step(String process, int index, Kind kind, Value value, String partner, int partnerIndex) {

    /** The kinds of events. */
    public enum Kind {
        /** A send. */
        SEND,
        /** A receive, blocking or not. */
        RECEIVE,
        /** A choice. */
        CHOOSE
    }

    /** The same event with other terms. */
    Step with(Terms.Substitution values) {
        return new Step(process, index, kind, values.in(value), partner, partnerIndex);
    }

    @Override
    public String toString() {
        String at = process + "#" + index + " ";
        return at + switch (kind) {
            case SEND -> "sends " + value + " to " + partner;
            case RECEIVE -> value.isBottom() ? "receives nothing"
                    : "receives " + value + " from " + partner + "#" + partnerIndex;
            case CHOOSE -> "chooses " + value;
        };
    }
}
