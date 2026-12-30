package org.mpi_sws.jmc.mp.events;

import org.mpi_sws.jmc.mp.symbolic.SymBool;

/**
 * The label {@code l ∈ Lab} of a Must execution-graph event (Definition 3.1): a send, a receive,
 * a nondeterministic choice, a block, or an error; with shared memory also a read or a write of a location; with
 * symbolic values also a constraint.
 *
 * <p>Labels are pure values. A receive label records its model and blocking attribute
 * {@code β ∈ {b, nb}} but not its predicate: the predicate is behaviour, not identity, and two
 * graphs are compared on {@code po} and {@code rf}, not on predicate objects
 * (see {@link Recv}).
 *
 * <p><b>Where the receive predicate lives.</b> Must's consistency predicates are stated over
 * {@code mval} ({@code val(s) ∈ vals(r)}), so a graph's consistency check and the revisits of a
 * Must exploration need each receive's predicate. The predicate is carried by the graph's receive
 * <em>event</em> as a non-identity attribute, not by this label; graph identity remains
 * {@code po} and {@code rf}.
 */
public sealed interface MpLabel {

    /**
     * Whether this event is marked invisible: a send or receive whose call passed
     * {@code Visibility.INVISIBLE}. A hidden event is not in any word of the summary; it still
     * orders events causally. Other labels are never hidden.
     *
     * @return {@code true} for an invisible send or receive
     */
    default boolean hidden() {
        return false;
    }

    /**
     * {@code S^M(t, v)}: a send of {@code value} to {@code dst} under {@code model}.
     *
     * @param model the communication model
     * @param dst the destination process
     * @param value the message
     * @param annotation the visibility the call gave the send ({@link Annotation#DEFAULT} for the
     *     plain {@code Channel.send})
     */
    record Send(CommunicationModel model, Tid dst, MpMessage value, Annotation annotation) implements MpLabel {

        /** Checks the annotation. */
        public Send {
            java.util.Objects.requireNonNull(annotation, "annotation");
        }

        /**
         * An unannotated send.
         *
         * @param model the communication model
         * @param dst the destination process
         * @param value the message
         */
        public Send(CommunicationModel model, Tid dst, MpMessage value) {
            this(model, dst, value, Annotation.DEFAULT);
        }

        @Override
        public boolean hidden() {
            return annotation == Annotation.INVISIBLE;
        }
    }

    /**
     * {@code R^{M,β}(vals)}: a receive under {@code model}; {@code blocking} is the attribute
     * {@code β} — {@code true} for {@code b}, {@code false} for {@code nb}. Only a non-blocking
     * receive may read {@code ⊥} (well-formedness, Definition 3.3).
     *
     * @param model the communication model
     * @param blocking whether the receive blocks when nothing is deliverable
     * @param annotation the visibility the call gave the receive, fixed before it reads
     */
    record Recv(CommunicationModel model, boolean blocking, Annotation annotation) implements MpLabel {

        /** Checks the annotation. */
        public Recv {
            java.util.Objects.requireNonNull(annotation, "annotation");
        }

        /**
         * An unannotated receive.
         *
         * @param model the communication model
         * @param blocking whether the receive blocks when nothing is deliverable
         */
        public Recv(CommunicationModel model, boolean blocking) {
            this(model, blocking, Annotation.DEFAULT);
        }

        @Override
        public boolean hidden() {
            return annotation == Annotation.INVISIBLE;
        }
    }

    /**
     * {@code ND^S(v)}: a nondeterministic choice among {@code optionCount} options, of which the
     * option at {@code chosen} (0-based, in the caller's list order, which is the order
     * {@code min(S)} refers to in Algorithm 1, line 19 of the Must paper) was taken.
     *
     * @param optionCount the size of {@code S}, at least 1
     * @param chosen the index of the value taken
     */
    record Nondet(int optionCount, int chosen) implements MpLabel {
        /**
         * Validates {@code 0 <= chosen < optionCount}.
         *
         * @param optionCount the size of {@code S}, at least 1
         * @param chosen the index of the value taken
         */
        public Nondet {
            if (optionCount < 1 || chosen < 0 || chosen >= optionCount) {
                throw new IllegalArgumentException(
                        "chosen " + chosen + " out of range for " + optionCount + " options");
            }
        }
    }

    /**
     * {@code C(φ)}: a branch on the symbolic condition {@code formula}, with the outcome taken in this execution. The
     * path constraint of a graph is the conjunction of its constraints, {@code φ} or {@code ¬φ} by the outcome. Two
     * labels are equal if their formulas are equal as terms ({@link SymBool}), not if they are equivalent.
     *
     * @param formula the condition
     * @param taken whether the execution takes the side on which it holds
     */
    record Constraint(SymBool formula, boolean taken) implements MpLabel {

        /** Checks the formula. */
        public Constraint {
            java.util.Objects.requireNonNull(formula, "formula");
        }

        /** The label for a message or a log, with a long formula cut ({@link SymBool#brief}). Not an identity. */
        @Override
        public String toString() {
            return "Constraint[formula=" + formula.brief() + ", taken=" + taken + "]";
        }
    }

    /**
     * {@code B}: the process is blocked on a receive with nothing to read (Must paper,
     * Section 2.3 and the discussion of blocking and rescheduling).
     */
    record Block() implements MpLabel {}

    /**
     * {@code error}: an assertion failure or other erroneous event.
     *
     * @param message the failure message
     */
    record Error(String message) implements MpLabel {}

    /**
     * {@code R(x)}: a read of the shared location {@code x}. Its source (the initial value or a write of
     * {@code x}) is part of the graph, not of the label.
     *
     * @param location the location's name
     * @param exclusive whether it is the read of an atomic read-modify-write operation, also of one that then does
     *     not write (a failed compare-and-set)
     */
    record Read(String location, boolean exclusive) implements MpLabel {
        public Read {
            java.util.Objects.requireNonNull(location, "location");
        }

        /**
         * A plain read.
         *
         * @param location the location's name
         */
        public Read(String location) {
            this(location, false);
        }
    }

    /**
     * {@code W(x, v)}: a write of {@code v} to the shared location {@code x}.
     *
     * <p>The value is kept as a rendering, so that the label stays a pure value: a boxed primitive, a string, an
     * enum constant or {@code null} by its value ({@link #render}), any other object by its class only. Two writes
     * of different objects of one class to one location have equal labels.
     *
     * @param location the location's name
     * @param value the rendering of the written value
     * @param exclusive whether it is the write of an atomic read-modify-write operation; it then directly follows
     *     that operation's exclusive read of the same location in its thread
     */
    record Write(String location, String value, boolean exclusive) implements MpLabel {
        public Write {
            java.util.Objects.requireNonNull(location, "location");
            java.util.Objects.requireNonNull(value, "value");
        }

        /**
         * A plain write.
         *
         * @param location the location's name
         * @param value the rendering of the written value
         */
        public Write(String location, String value) {
            this(location, value, false);
        }

        /**
         * The rendering of a written value: {@code N} for {@code null}; a type letter, a colon and the value for a
         * boxed primitive ({@code Z B C S I J F D}), a string ({@code T}) or an enum constant ({@code E}, with its
         * class); {@code O:} and the class name for any other object.
         *
         * @param v the value, boxed if primitive
         * @return its rendering
         */
        public static String render(Object v) {
            if (v == null) {
                return "N";
            }
            if (v instanceof Boolean) {
                return "Z:" + v;
            }
            if (v instanceof Byte) {
                return "B:" + v;
            }
            if (v instanceof Character) {
                return "C:" + (int) (Character) v;
            }
            if (v instanceof Short) {
                return "S:" + v;
            }
            if (v instanceof Integer) {
                return "I:" + v;
            }
            if (v instanceof Long) {
                return "J:" + v;
            }
            if (v instanceof Float) {
                return "F:" + Float.floatToRawIntBits((Float) v);
            }
            if (v instanceof Double) {
                return "D:" + Double.doubleToRawLongBits((Double) v);
            }
            if (v instanceof String str) {
                return "T:" + str;
            }
            if (v instanceof Enum<?> e) {
                return "E:" + e.getDeclaringClass().getName() + "." + e.name();
            }
            return "O:" + v.getClass().getName();
        }
    }
}
