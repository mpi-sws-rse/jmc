package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Variables and substitution in terms and conditions. */
final class Terms {

    private Terms() {}

    /** Adds the variables of a term. */
    static void variables(SymInt term, Set<String> to) {
        variables(term, to, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    /** Adds the variables of a condition. */
    static void variables(SymBool condition, Set<String> to) {
        variables(condition, to, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static void variables(SymInt a, Set<String> to, Set<Object> seen) {
        if (!seen.add(a)) {
            return;
        }
        switch (a.kind()) {
            case CONSTANT -> { }
            case VARIABLE -> to.add(a.name());
            case NEGATION, MULTIPLE -> variables(a.left(), to, seen);
            case SUM, DIFFERENCE -> {
                variables(a.left(), to, seen);
                variables(a.right(), to, seen);
            }
            default -> throw new IllegalStateException("term of kind " + a.kind());
        }
    }

    private static void variables(SymBool f, Set<String> to, Set<Object> seen) {
        if (!seen.add(f)) {
            return;
        }
        switch (f.kind()) {
            case CONSTANT -> { }
            case EQUAL, LESS, LESS_EQUAL -> {
                variables(f.leftTerm(), to, seen);
                variables(f.rightTerm(), to, seen);
            }
            case NOT -> variables(f.left(), to, seen);
            case AND, OR -> {
                variables(f.left(), to, seen);
                variables(f.right(), to, seen);
            }
            default -> throw new IllegalStateException("condition of kind " + f.kind());
        }
    }

    /** The text of a shape with its data. */
    static String text(String shape, List<SymInt> data) {
        if (data.isEmpty()) {
            return shape;
        }
        StringBuilder out = new StringBuilder(shape).append('(');
        for (int i = 0; i < data.size(); i++) {
            out.append(i == 0 ? "" : ", ").append(data.get(i));
        }
        return out.append(')').toString();
    }

    /**
     * Replaces all variables at once. A variable without a term stays. Constant parts are folded, so the result has no
     * variables, and is a constant, if all terms are constants. Shared parts are done once for each object.
     */
    static final class Substitution {
        private final Map<String, SymInt> values;
        private final Map<Object, Object> done = new IdentityHashMap<>();

        Substitution(Map<String, SymInt> values) {
            this.values = Map.copyOf(values);
        }

        State in(State s) {
            return s.data().isEmpty() ? s : State.of(s.control(), s.data().stream().map(this::in).toList());
        }

        Value in(Value v) {
            return v.data().isEmpty() ? v : Value.of(v.kind(), v.data().stream().map(this::in).toList());
        }

        InFlight in(InFlight m) {
            return new InFlight(m.to(), in(m.value()));
        }

        SymInt in(SymInt a) {
            SymInt known = (SymInt) done.get(a);
            if (known != null) {
                return known;
            }
            SymInt b = switch (a.kind()) {
                case CONSTANT -> a;
                case VARIABLE -> values.getOrDefault(a.name(), a);
                case SUM -> in(a.left()).plus(in(a.right()));
                case DIFFERENCE -> in(a.left()).minus(in(a.right()));
                case NEGATION -> in(a.left()).negate();
                case MULTIPLE -> in(a.left()).times(a.value());
            };
            done.put(a, b);
            return b;
        }

        SymBool in(SymBool f) {
            SymBool known = (SymBool) done.get(f);
            if (known != null) {
                return known;
            }
            SymBool g = switch (f.kind()) {
                case CONSTANT -> f;
                case EQUAL -> in(f.leftTerm()).eq(in(f.rightTerm()));
                case LESS -> in(f.leftTerm()).lt(in(f.rightTerm()));
                case LESS_EQUAL -> in(f.leftTerm()).le(in(f.rightTerm()));
                case NOT -> in(f.left()).not();
                case AND -> in(f.left()).and(in(f.right()));
                case OR -> in(f.left()).or(in(f.right()));
            };
            done.put(f, g);
            return g;
        }
    }
}
