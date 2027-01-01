package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A set of configurations: a state of each process and the messages in flight, with terms over integer parameters as
 * data, and a constraint on the parameters. Its instances are the configurations for the values that satisfy the
 * constraint. The parameters are the variables that occur in it ({@link SymInt#variable}); they belong to this template
 * only. Each must be a whole component of a state or of a message ("component-anchored"), otherwise {@link
 * ObligationRunner} refuses the template.
 */
public final class Template {

    private final String name;
    private final Map<String, State> states;
    private final List<InFlight> pending;
    private final SymBool constraint;

    private Template(String name, Map<String, State> states, List<InFlight> pending, SymBool constraint) {
        this.name = name;
        this.states = Collections.unmodifiableMap(new LinkedHashMap<>(states));
        this.pending = List.copyOf(pending);
        this.constraint = constraint;
    }

    /**
     * Starts a template.
     *
     * @param name its name
     * @return the builder
     */
    public static Builder named(String name) {
        if (Objects.requireNonNull(name, "name").isEmpty()) {
            throw new IllegalArgumentException("a template needs a name");
        }
        return new Builder(name);
    }

    /**
     * The name.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * The states.
     *
     * @return the state of each process, by name
     */
    public Map<String, State> states() {
        return states;
    }

    /**
     * The messages in flight.
     *
     * @return the messages, equal ones as often as they occur
     */
    public List<InFlight> pending() {
        return pending;
    }

    /**
     * The constraint.
     *
     * @return the constraint on the parameters
     */
    public SymBool constraint() {
        return constraint;
    }

    /** The parameters: all variables that occur. */
    Set<String> parameters() {
        Set<String> all = new LinkedHashSet<>();
        states.values().forEach(s -> s.data().forEach(a -> Terms.variables(a, all)));
        pending.forEach(m -> m.value().data().forEach(a -> Terms.variables(a, all)));
        Terms.variables(constraint, all);
        return all;
    }

    /** The parameters that are a whole component. */
    Set<String> anchored() {
        List<SymInt> components = new ArrayList<>();
        states.values().forEach(s -> components.addAll(s.data()));
        pending.forEach(m -> components.addAll(m.value().data()));
        Set<String> whole = new LinkedHashSet<>();
        for (SymInt a : components) {
            if (a.kind() == SymInt.Kind.VARIABLE) {
                whole.add(a.name());
            }
        }
        return whole;
    }

    /** This template with terms for its parameters. */
    Template with(Terms.Substitution values) {
        Map<String, State> s = new LinkedHashMap<>();
        states.forEach((t, x) -> s.put(t, values.in(x)));
        return new Template(name, s, pending.stream().map(values::in).toList(), values.in(constraint));
    }

    @Override
    public String toString() {
        return name + ": " + states + ", in flight " + pending + ", where " + constraint;
    }

    /** Collects the parts of a template. */
    public static final class Builder {
        private final String name;
        private final Map<String, State> states = new LinkedHashMap<>();
        private final List<InFlight> pending = new ArrayList<>();
        private SymBool constraint;

        private Builder(String name) {
            this.name = name;
        }

        /**
         * Gives a process its state.
         *
         * @param process the name of the process
         * @param state its state, with terms as data
         * @return this builder
         */
        public Builder state(String process, State state) {
            Objects.requireNonNull(process, "process");
            if (states.putIfAbsent(process, Objects.requireNonNull(state, "state")) != null) {
                throw new IllegalArgumentException("template " + name + " has two states of process " + process);
            }
            return this;
        }

        /**
         * Adds a message in flight. The same message can be added more than once.
         *
         * @param to the name of the destination
         * @param value the message, with terms as data
         * @return this builder
         */
        public Builder pending(String to, Value value) {
            pending.add(new InFlight(to, value));
            return this;
        }

        /**
         * Adds a constraint on the parameters, in conjunction with those added before.
         *
         * @param condition the constraint
         * @return this builder
         */
        public Builder where(SymBool condition) {
            Objects.requireNonNull(condition, "condition");
            constraint = constraint == null ? condition : constraint.and(condition);
            return this;
        }

        /**
         * The template.
         *
         * @return the template
         */
        public Template build() {
            return new Template(name, states, pending, constraint == null ? SymBool.of(true) : constraint);
        }
    }
}
