package org.mpi_sws.jmc.mp.symbolic;

import java.util.Objects;

/**
 * A condition over linear integer terms: a constant, a comparison ({@code =}, {@code <}, {@code <=}) of two
 * {@link SymInt}s, or a negation, conjunction or disjunction of conditions.
 *
 * <p><b>Folding.</b> An operator applied to constants only gives a constant; nothing else is simplified. So a condition
 * without variables is always a constant, while {@code x < x} and {@code true && f} stay as they were built.
 *
 * <p>Immutable, and compared by structure, as {@link SymInt}. The comparisons are made by the methods of
 * {@link SymInt}.
 */
public final class SymBool {

    /** The form of a condition. */
    public enum Kind {
        /** {@link #constantValue()}. */
        CONSTANT,
        /** {@link #leftTerm()} equals {@link #rightTerm()}. */
        EQUAL,
        /** {@link #leftTerm()} is less than {@link #rightTerm()}. */
        LESS,
        /** {@link #leftTerm()} is at most {@link #rightTerm()}. */
        LESS_EQUAL,
        /** Not {@link #left()}. */
        NOT,
        /** {@link #left()} and {@link #right()}. */
        AND,
        /** {@link #left()} or {@link #right()}. */
        OR
    }

    private static final SymBool TRUE = new SymBool(Kind.CONSTANT, true, null, null, null, null);
    private static final SymBool FALSE = new SymBool(Kind.CONSTANT, false, null, null, null, null);

    private final Kind kind;
    /** The value of a constant; {@code false} for every other kind. */
    private final boolean constant;
    private final SymInt leftTerm;
    private final SymInt rightTerm;
    private final SymBool left;
    private final SymBool right;
    private final int hash;

    private SymBool(Kind kind, boolean constant, SymInt leftTerm, SymInt rightTerm, SymBool left, SymBool right) {
        this.kind = kind;
        this.constant = constant;
        this.leftTerm = leftTerm;
        this.rightTerm = rightTerm;
        this.left = left;
        this.right = right;
        // Not the hash code of the enum constant, which differs between runs.
        this.hash = Objects.hash(kind.name(), constant, leftTerm, rightTerm, left, right);
    }

    /**
     * A constant.
     *
     * @param value the value
     * @return the condition
     */
    public static SymBool of(boolean value) {
        return value ? TRUE : FALSE;
    }

    /** The comparison {@code kind} of two terms. */
    static SymBool compare(Kind kind, SymInt a, SymInt b) {
        Objects.requireNonNull(b, "other");
        if (!a.isConstant() || !b.isConstant()) {
            return new SymBool(kind, false, a, b, null, null);
        }
        int c = a.value().compareTo(b.value());
        return of(kind == Kind.EQUAL ? c == 0 : kind == Kind.LESS ? c < 0 : c <= 0);
    }

    /**
     * The negation.
     *
     * @return not this
     */
    public SymBool not() {
        return isConstant() ? of(!constant) : new SymBool(Kind.NOT, false, null, null, this, null);
    }

    /**
     * The conjunction.
     *
     * @param other the second conjunct
     * @return this and {@code other}
     */
    public SymBool and(SymBool other) {
        Objects.requireNonNull(other, "other");
        return isConstant() && other.isConstant() ? of(constant && other.constant)
                : new SymBool(Kind.AND, false, null, null, this, other);
    }

    /**
     * The disjunction.
     *
     * @param other the second disjunct
     * @return this or {@code other}
     */
    public SymBool or(SymBool other) {
        Objects.requireNonNull(other, "other");
        return isConstant() && other.isConstant() ? of(constant || other.constant)
                : new SymBool(Kind.OR, false, null, null, this, other);
    }

    /**
     * The form of this condition.
     *
     * @return the kind
     */
    public Kind kind() {
        return kind;
    }

    /**
     * Whether this is a constant, that is, contains no variable.
     *
     * @return {@code true} for a constant
     */
    public boolean isConstant() {
        return kind == Kind.CONSTANT;
    }

    /**
     * The value of a constant.
     *
     * @return the value
     * @throws IllegalStateException for another kind
     */
    public boolean constantValue() {
        if (!isConstant()) {
            throw new IllegalStateException("a condition of kind " + kind + " has no constant value");
        }
        return constant;
    }

    /**
     * The first term of a comparison.
     *
     * @return the term
     * @throws IllegalStateException for another kind
     */
    public SymInt leftTerm() {
        return part(leftTerm, "term");
    }

    /**
     * The second term of a comparison.
     *
     * @return the term
     * @throws IllegalStateException for another kind
     */
    public SymInt rightTerm() {
        return part(rightTerm, "term");
    }

    /**
     * The first operand of a conjunction or disjunction, or the operand of a negation.
     *
     * @return the operand
     * @throws IllegalStateException for another kind
     */
    public SymBool left() {
        return part(left, "operand");
    }

    /**
     * The second operand of a conjunction or disjunction.
     *
     * @return the operand
     * @throws IllegalStateException for another kind
     */
    public SymBool right() {
        return part(right, "second operand");
    }

    private <T> T part(T part, String what) {
        if (part == null) {
            throw new IllegalStateException("a condition of kind " + kind + " has no " + what);
        }
        return part;
    }

    /**
     * Whether the conditions are built in the same way; not whether they are equivalent. The cost is that of {@link
     * SymInt#equals}, over the conditions and their terms together.
     */
    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof SymBool b && sameNode(b)
                && (isConstant() || new SymInt.Comparison().equal(this, b));
    }

    /** Whether the conditions are equal if their operands are. Conditions with different hash codes are not. */
    boolean sameNode(SymBool b) {
        return hash == b.hash && kind == b.kind && constant == b.constant;
    }

    /** Adds the pairs of operands of this and a condition of the same kind; a missing one is {@code null} in both. */
    void addOperands(SymBool b, SymInt.Comparison comparison) {
        comparison.add(leftTerm, b.leftTerm);
        comparison.add(rightTerm, b.rightTerm);
        comparison.add(left, b.left);
        comparison.add(right, b.right);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    /**
     * The whole condition. As {@link SymInt#text}, it can be exponentially longer than the condition is in memory if
     * operands are shared, and it overflows the stack for a deep condition or term.
     *
     * @return the complete text
     */
    public String text() {
        StringBuilder out = new StringBuilder();
        write(out, Integer.MAX_VALUE);
        return out.toString();
    }

    /**
     * The text of {@link #text}, cut as by {@link SymInt#toString}, with the same bounds.
     */
    @Override
    public String toString() {
        StringBuilder out = new StringBuilder();
        write(out, SymInt.BRIEF + 1);
        return SymInt.cut(out);
    }

    /**
     * The same as {@link #toString}.
     *
     * @return the bounded text
     */
    public String brief() {
        return toString();
    }

    /** As {@link SymInt#write}. */
    private void write(StringBuilder out, int limit) {
        if (out.length() >= limit) {
            return;
        }
        // No switch over the kind, as in SymInt.
        if (kind == Kind.CONSTANT) {
            out.append(constant);
        } else if (kind == Kind.NOT) {
            out.append('!');
            left.write(out, limit);
        } else if (kind == Kind.AND || kind == Kind.OR) {
            out.append('(');
            left.write(out, limit);
            out.append(kind == Kind.AND ? " && " : " || ");
            right.write(out, limit);
            out.append(')');
        } else {
            out.append('(');
            leftTerm.write(out, limit);
            out.append(kind == Kind.EQUAL ? " = " : kind == Kind.LESS ? " < " : " <= ");
            rightTerm.write(out, limit);
            out.append(')');
        }
    }
}
