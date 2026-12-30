package org.mpi_sws.jmc.mp.symbolic;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Objects;

/**
 * A linear integer term over named variables: a constant, a variable, a sum, a difference, a negation, or a constant
 * multiple. The integers are mathematical ones, without overflow. A product of two terms that both contain variables
 * is refused, and there is no division and no remainder.
 *
 * <p><b>Folding.</b> An operator applied to constants only gives a constant; nothing else is simplified. So a term
 * without variables is always a constant, while {@code x + 0} and {@code 0*x} stay as they were built.
 *
 * <p><b>Equality is structural.</b> {@link #equals} compares terms, not values: {@code x + 1} and {@code 1 + x} are
 * different, and two different variables that have the same value are different. A program that wants to know whether
 * two values are equal must evaluate {@link #eq}; to branch on {@code a.equals(b)} is an error of the program.
 *
 * <p>Immutable. Not a record, so that code which takes records apart (thread ids in payloads) leaves a term whole.
 */
public final class SymInt {

    /** The length after which {@link #toString} cuts. */
    static final int BRIEF = 200;

    /** The bit length up to which {@link #toString} formats a number; formatting takes more than linear time. */
    private static final int BRIEF_BITS = 4096;

    /** The form of a term. */
    public enum Kind {
        /** {@link #value()}. */
        CONSTANT,
        /** The variable {@link #name()}. */
        VARIABLE,
        /** {@link #left()} plus {@link #right()}. */
        SUM,
        /** {@link #left()} minus {@link #right()}. */
        DIFFERENCE,
        /** The negation of {@link #left()}. */
        NEGATION,
        /** {@link #value()} times {@link #left()}. */
        MULTIPLE
    }

    private final Kind kind;
    private final BigInteger value;
    private final String name;
    private final SymInt left;
    private final SymInt right;
    private final int hash;

    private SymInt(Kind kind, BigInteger value, String name, SymInt left, SymInt right) {
        this.kind = kind;
        this.value = value;
        this.name = name;
        this.left = left;
        this.right = right;
        // Not the hash code of the enum constant, which differs between runs.
        this.hash = Objects.hash(kind.name(), value, name, left, right);
    }

    /**
     * A constant.
     *
     * @param value the value
     * @return the term
     */
    public static SymInt of(long value) {
        return of(BigInteger.valueOf(value));
    }

    /**
     * A constant.
     *
     * @param value the value
     * @return the term
     */
    public static SymInt of(BigInteger value) {
        return new SymInt(Kind.CONSTANT, own(Objects.requireNonNull(value, "value")), null, null, null);
    }

    /** The number, copied if its class is one of the program: a term calls no method of the program after this. */
    private static BigInteger own(BigInteger number) {
        return number.getClass() == BigInteger.class ? number : new BigInteger(number.toByteArray());
    }

    /**
     * A variable. Equal names mean the same variable.
     *
     * @param name its name, not empty
     * @return the term
     * @throws IllegalArgumentException if the name is empty
     */
    public static SymInt variable(String name) {
        if (Objects.requireNonNull(name, "name").isEmpty()) {
            throw new IllegalArgumentException("a symbolic variable needs a name");
        }
        return new SymInt(Kind.VARIABLE, null, name, null, null);
    }

    /**
     * The sum.
     *
     * @param other the second summand
     * @return this plus {@code other}
     */
    public SymInt plus(SymInt other) {
        Objects.requireNonNull(other, "other");
        return isConstant() && other.isConstant() ? of(value.add(other.value))
                : new SymInt(Kind.SUM, null, null, this, other);
    }

    /**
     * The sum with a constant.
     *
     * @param other the second summand
     * @return this plus {@code other}
     */
    public SymInt plus(long other) {
        return plus(of(other));
    }

    /**
     * The difference.
     *
     * @param other the subtrahend
     * @return this minus {@code other}
     */
    public SymInt minus(SymInt other) {
        Objects.requireNonNull(other, "other");
        return isConstant() && other.isConstant() ? of(value.subtract(other.value))
                : new SymInt(Kind.DIFFERENCE, null, null, this, other);
    }

    /**
     * The difference with a constant.
     *
     * @param other the subtrahend
     * @return this minus {@code other}
     */
    public SymInt minus(long other) {
        return minus(of(other));
    }

    /**
     * The negation.
     *
     * @return minus this
     */
    public SymInt negate() {
        return isConstant() ? of(value.negate()) : new SymInt(Kind.NEGATION, null, null, this, null);
    }

    /**
     * A constant multiple.
     *
     * @param factor the factor
     * @return {@code factor} times this
     */
    public SymInt times(BigInteger factor) {
        Objects.requireNonNull(factor, "factor");
        return isConstant() ? of(value.multiply(own(factor)))
                : new SymInt(Kind.MULTIPLE, own(factor), null, this, null);
    }

    /**
     * A constant multiple.
     *
     * @param factor the factor
     * @return {@code factor} times this
     */
    public SymInt times(long factor) {
        return times(BigInteger.valueOf(factor));
    }

    /**
     * The product with a term, one of the two being a constant.
     *
     * @param other the other factor
     * @return this times {@code other}
     * @throws IllegalArgumentException if neither is a constant
     */
    public SymInt times(SymInt other) {
        if (other.isConstant()) {
            return times(other.value);
        }
        if (isConstant()) {
            return other.times(value);
        }
        throw new IllegalArgumentException("a product of two symbolic terms is not linear and is not supported: "
                + this + " * " + other);
    }

    /**
     * The condition that this equals {@code other} in value.
     *
     * @param other the other term
     * @return the condition
     */
    public SymBool eq(SymInt other) {
        return SymBool.compare(SymBool.Kind.EQUAL, this, other);
    }

    /**
     * The condition that this equals {@code other} in value.
     *
     * @param other the constant
     * @return the condition
     */
    public SymBool eq(long other) {
        return eq(of(other));
    }

    /**
     * The condition that this differs from {@code other} in value: the negation of {@link #eq(SymInt)}.
     *
     * @param other the other term
     * @return the condition
     */
    public SymBool ne(SymInt other) {
        return eq(other).not();
    }

    /**
     * The condition that this differs from {@code other} in value.
     *
     * @param other the constant
     * @return the condition
     */
    public SymBool ne(long other) {
        return ne(of(other));
    }

    /**
     * The condition that this is less than {@code other}.
     *
     * @param other the other term
     * @return the condition
     */
    public SymBool lt(SymInt other) {
        return SymBool.compare(SymBool.Kind.LESS, this, other);
    }

    /**
     * The condition that this is less than {@code other}.
     *
     * @param other the constant
     * @return the condition
     */
    public SymBool lt(long other) {
        return lt(of(other));
    }

    /**
     * The condition that this is at most {@code other}.
     *
     * @param other the other term
     * @return the condition
     */
    public SymBool le(SymInt other) {
        return SymBool.compare(SymBool.Kind.LESS_EQUAL, this, other);
    }

    /**
     * The condition that this is at most {@code other}.
     *
     * @param other the constant
     * @return the condition
     */
    public SymBool le(long other) {
        return le(of(other));
    }

    /**
     * The condition that this is greater than {@code other}: {@code other < this}.
     *
     * @param other the other term
     * @return the condition
     */
    public SymBool gt(SymInt other) {
        return other.lt(this);
    }

    /**
     * The condition that this is greater than {@code other}.
     *
     * @param other the constant
     * @return the condition
     */
    public SymBool gt(long other) {
        return gt(of(other));
    }

    /**
     * The condition that this is at least {@code other}: {@code other <= this}.
     *
     * @param other the other term
     * @return the condition
     */
    public SymBool ge(SymInt other) {
        return other.le(this);
    }

    /**
     * The condition that this is at least {@code other}.
     *
     * @param other the constant
     * @return the condition
     */
    public SymBool ge(long other) {
        return ge(of(other));
    }

    /**
     * The form of this term.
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
     * The value of a constant, or the factor of a multiple.
     *
     * @return the number
     * @throws IllegalStateException for another kind
     */
    public BigInteger value() {
        return part(value, "value");
    }

    /**
     * The name of a variable.
     *
     * @return the name
     * @throws IllegalStateException for another kind
     */
    public String name() {
        return part(name, "name");
    }

    /**
     * The first operand, or the only one.
     *
     * @return the operand
     * @throws IllegalStateException for a constant or a variable
     */
    public SymInt left() {
        return part(left, "operand");
    }

    /**
     * The second operand of a sum or a difference.
     *
     * @return the operand
     * @throws IllegalStateException for another kind
     */
    public SymInt right() {
        return part(right, "second operand");
    }

    private <T> T part(T part, String what) {
        if (part == null) {
            throw new IllegalStateException("a term of kind " + kind + " has no " + what);
        }
        return part;
    }

    /**
     * Whether the terms are built in the same way; see the class text. Not recursive, and almost linear in the number
     * of different term objects of the two terms, however often they share operands ({@link Comparison}).
     */
    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof SymInt t && sameNode(t) && (left == null || new Comparison().equal(this, t));
    }

    /** Whether the terms are equal if their operands are. Terms with different hash codes are not. */
    private boolean sameNode(SymInt t) {
        return hash == t.hash && kind == t.kind && Objects.equals(value, t.value) && Objects.equals(name, t.name);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    /**
     * The whole term. A shared operand is written each time it occurs, so the text can be exponentially longer than the
     * term is in memory; it is written recursively, one call per level, so a deep term (a long chain of
     * additions, for example) overflows the stack. For messages and logs use {@link #toString}.
     *
     * @return the complete text
     */
    public String text() {
        StringBuilder out = new StringBuilder();
        write(out, Integer.MAX_VALUE);
        return out.toString();
    }

    /**
     * The text of {@link #text}, cut after 200 characters; then it ends with {@code ...[cut]}. A number
     * whose {@link BigInteger#bitLength} n is above 4096 is written {@code <n-bit integer>}, with a minus sign before
     * it if it is negative. The output is bounded. The time is linear in the machine words of each constant printed,
     * and at most as many constants are printed as the cut text has characters.
     */
    @Override
    public String toString() {
        StringBuilder out = new StringBuilder();
        write(out, BRIEF + 1);
        return cut(out);
    }

    /**
     * The same as {@link #toString}.
     *
     * @return the bounded text
     */
    public String brief() {
        return toString();
    }

    /** The text written with the limit {@code BRIEF + 1}, shortened and marked if it is longer than {@code BRIEF}. */
    static String cut(StringBuilder out) {
        if (out.length() > BRIEF) {
            out.setLength(BRIEF);
            out.append("...[cut]");
        }
        return out.toString();
    }

    /**
     * Appends the text, and stops once {@code out} has {@code limit} characters. Every term with operands writes a
     * character before its operands, so there are at most {@code limit} calls inside one another.
     */
    void write(StringBuilder out, int limit) {
        if (out.length() >= limit) {
            return;
        }
        // No switch over the kind: the compiler would make a further class for it, loaded only by the first call.
        if (kind == Kind.CONSTANT) {
            writeNumber(out, limit);
        } else if (kind == Kind.VARIABLE) {
            out.append(name, 0, Math.min(name.length(), limit - out.length()));
        } else if (kind == Kind.NEGATION) {
            out.append("-(");
            left.write(out, limit);
            out.append(')');
        } else if (kind == Kind.MULTIPLE) {
            writeNumber(out, limit);
            out.append("*(");
            left.write(out, limit);
            out.append(')');
        } else {
            out.append('(');
            left.write(out, limit);
            out.append(kind == Kind.SUM ? " + " : " - ");
            right.write(out, limit);
            out.append(')');
        }
    }

    private void writeNumber(StringBuilder out, int limit) {
        if (limit == Integer.MAX_VALUE || value.bitLength() <= BRIEF_BITS) {
            out.append(value);
        } else {
            out.append(value.signum() < 0 ? "-<" : "<").append(value.bitLength()).append("-bit integer>");
        }
    }

    /**
     * One comparison of two terms or two conditions. It walks both in step. Two nodes that were met together are taken
     * as equal from then on, in classes (union-find): if they are not, the walk finds the difference below them, where
     * it went at the first meeting. Each step that goes on to operands joins two classes, so there are fewer such steps
     * than nodes. All state belongs to the one comparison.
     */
    static final class Comparison {
        /** The parent of a node in its class; a node without one represents its class. */
        private final IdentityHashMap<Object, Object> parent = new IdentityHashMap<>();
        /** Pairs still to be compared, one after the other. */
        private final ArrayDeque<Object> open = new ArrayDeque<>();

        /** Whether two terms, or two conditions, are equal. */
        boolean equal(Object first, Object second) {
            add(first, second);
            while (!open.isEmpty()) {
                Object b = open.pop();
                Object a = open.pop();
                if (a instanceof SymInt x) {
                    SymInt y = (SymInt) b;
                    if (!x.sameNode(y)) {
                        return false;
                    }
                    if (x.left != null && join(x, y)) {
                        add(x.left, y.left);
                        add(x.right, y.right);
                    }
                } else {
                    SymBool x = (SymBool) a;
                    SymBool y = (SymBool) b;
                    if (!x.sameNode(y)) {
                        return false;
                    }
                    if (join(x, y)) {
                        x.addOperands(y, this);
                    }
                }
            }
            return true;
        }

        /** Adds a pair, unless it is the same object. Nodes of the same kind have the same operands missing. */
        void add(Object a, Object b) {
            if (a != b) {
                open.push(a);
                open.push(b);
            }
        }

        /** Joins the classes of two nodes; {@code false} if they are in one class already. */
        private boolean join(Object a, Object b) {
            Object x = root(a);
            Object y = root(b);
            if (x == y) {
                return false;
            }
            parent.put(x, y);
            return true;
        }

        private Object root(Object node) {
            Object at = node;
            Object up = parent.get(at);
            while (up != null) {
                Object next = parent.get(up);
                if (next != null) {
                    // shortens the way for the next time
                    parent.put(at, next);
                }
                at = up;
                up = next;
            }
            return at;
        }
    }
}
