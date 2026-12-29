package org.mpi_sws.jmc.mp.obligation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A program in state-machine form: named processes, each with its initial state and its code. No message is in flight
 * at the start. The order of the processes is the order in which they are created and so the order in which the
 * scheduler prefers them. It does not change a proof, but a run can be refused in one order and not in another: put a
 * process that answers requests after those that make them.
 */
public final class StateMachineProgram {

    /** The name of the environment, which sends the messages that are in flight in a template. */
    static final String ENVIRONMENT = "env";

    /** A process. */
    record Process(String name, State initial, StateMachine machine) {}

    private final List<Process> processes;

    private StateMachineProgram(List<Process> processes) {
        this.processes = List.copyOf(processes);
    }

    List<Process> processes() {
        return processes;
    }

    /** The index of a process, or -1. */
    int indexOf(String name) {
        for (int t = 0; t < processes.size(); t++) {
            if (processes.get(t).name().equals(name)) {
                return t;
            }
        }
        return -1;
    }

    /**
     * Starts a program.
     *
     * @return the builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /** Collects the processes of a program. */
    public static final class Builder {
        private final List<Process> processes = new ArrayList<>();

        private Builder() {}

        /**
         * Adds a process after those added before.
         *
         * @param name its name; not {@code "env"}
         * @param initial its initial state
         * @param machine its code
         * @return this builder
         */
        public Builder process(String name, State initial, StateMachine machine) {
            if (Objects.requireNonNull(name, "name").isEmpty() || name.equals(ENVIRONMENT)) {
                throw new IllegalArgumentException("a process needs a name other than " + ENVIRONMENT);
            }
            if (processes.stream().anyMatch(p -> p.name().equals(name))) {
                throw new IllegalArgumentException("two processes named " + name);
            }
            processes.add(new Process(name, Objects.requireNonNull(initial, "initial"),
                    Objects.requireNonNull(machine, "machine")));
            return this;
        }

        /**
         * The program.
         *
         * @return the program
         */
        public StateMachineProgram build() {
            if (processes.isEmpty()) {
                throw new IllegalArgumentException("a program needs a process");
            }
            return new StateMachineProgram(processes);
        }
    }
}
