package org.mpi_sws.jmc.mp.obligation;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** What a process does in a state: one event of the program, or nothing any more. */
public sealed interface Operation {

    /**
     * Sends a message.
     *
     * @param to the name of the destination
     * @param value the message
     */
    record Send(String to, Value value) implements Operation {
        /** Checks the parts. */
        public Send {
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(value, "value");
        }
    }

    /**
     * Receives a message of one of the given kinds.
     *
     * @param kinds the kinds that can be received
     * @param blocking whether the process waits for such a message; if not, it can also receive nothing, whether or not
     *     there is one
     */
    record Receive(Set<String> kinds, boolean blocking) implements Operation {
        /** Copies the kinds. */
        public Receive {
            kinds = Set.copyOf(kinds);
        }
    }

    /**
     * Chooses a value.
     *
     * @param options the choice set: at least two different values with constant data
     */
    record Choose(List<Value> options) implements Operation {
        /** Copies the options. */
        public Choose {
            options = List.copyOf(options);
        }
    }

    /** The process has ended. */
    record Stop() implements Operation {}

    /**
     * A send; the answer is {@link Value#BOTTOM}.
     *
     * @param to the name of the destination
     * @param value the message
     * @return the operation
     */
    static Operation send(String to, Value value) {
        return new Send(to, value);
    }

    /**
     * A blocking receive; the answer is the message.
     *
     * @param kinds the kinds that can be received
     * @return the operation
     */
    static Operation receive(String... kinds) {
        return new Receive(Set.copyOf(List.of(kinds)), true);
    }

    /**
     * A non-blocking receive; the answer is a message or {@link Value#BOTTOM}.
     *
     * @param kinds the kinds that can be received
     * @return the operation
     */
    static Operation tryReceive(String... kinds) {
        return new Receive(Set.copyOf(List.of(kinds)), false);
    }

    /**
     * A choice; the answer is one of the options. A choice from one value is not supported: do its computation in the
     * preceding {@link StateMachine#next}.
     *
     * @param options the choice set
     * @return the operation
     */
    static Operation choose(Value... options) {
        return new Choose(List.of(options));
    }

    /**
     * No operation: the process has ended, normally or at a failed assume.
     *
     * @return the operation
     */
    static Operation stop() {
        return new Stop();
    }
}
