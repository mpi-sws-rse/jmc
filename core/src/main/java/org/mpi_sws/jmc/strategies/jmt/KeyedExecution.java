package org.mpi_sws.jmc.strategies.jmt;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A complete execution with every component stated on {@link ActionKey keys}, so that it can be
 * compared with other executions of the same program: its actions, the write each read reads,
 * the values written and read, happens-before, the synchronization order of the accesses to
 * volatile fields, and the synchronizes-with edges (JLS §17.4.4, §17.4.5).
 *
 * <p>Instances are immutable, except for the failure of the run that produced the execution.
 */
final class KeyedExecution {

    /** All actions, including {@link ActionKey#INIT}. */
    final Set<ActionKey> actions;

    final Set<ActionKey> reads;

    /** The writes, including {@link ActionKey#INIT}. */
    final Set<ActionKey> writes;

    /** For each read, the write it reads. */
    final Map<ActionKey, ActionKey> source;

    /** For each write other than the initialization, the value written. */
    final Map<ActionKey, Object> valueWritten;

    /** For each read, the value read. */
    final Map<ActionKey, Object> valueRead;

    /**
     * For each read and each write other than the initialization, a name of the value read or
     * written. Objects are created anew in every run; the name of a value is the same in
     * every run.
     */
    final Map<ActionKey, String> valueName;

    /** For each action, the actions that happen before it. */
    final Map<ActionKey, Set<ActionKey>> before;

    /** For each access to a volatile field, its position in the synchronization order. */
    final Map<ActionKey, Integer> position;

    /** The synchronizes-with edges. */
    final Set<ActionKey.Edge> synchronizesWith;

    /**
     * The sufficient synchronization edges (JLS §17.4.8): the synchronizes-with edges that are
     * not implied by other happens-before edges and do not connect actions of one thread.
     */
    final Set<ActionKey.Edge> sufficient;

    /** The reads whose source does not happen before them. */
    final Set<ActionKey> unjustified;

    /** A text that identifies the execution among the executions of the program. */
    final String signature;

    /** The assertion failure of the run that produced this execution, or {@code null}. */
    private volatile Throwable failure;

    KeyedExecution(
            Set<ActionKey> actions,
            Map<ActionKey, ActionKey> source,
            Map<ActionKey, Object> valueWritten,
            Map<ActionKey, Object> valueRead,
            Map<ActionKey, Set<ActionKey>> before,
            List<ActionKey> order,
            Set<ActionKey.Edge> synchronizesWith,
            Set<ActionKey.Edge> sufficient,
            Map<ActionKey, String> valueNames) {
        this.actions = Collections.unmodifiableSet(new TreeSet<>(actions));
        Set<ActionKey> rs = new TreeSet<>();
        Set<ActionKey> ws = new TreeSet<>();
        for (ActionKey k : actions) {
            if (k.isRead()) {
                rs.add(k);
            }
            if (k.isWrite()) {
                ws.add(k);
            }
        }
        this.reads = Collections.unmodifiableSet(rs);
        this.writes = Collections.unmodifiableSet(ws);
        this.source = Collections.unmodifiableMap(new TreeMap<>(source));
        this.valueWritten = Collections.unmodifiableMap(new HashMap<>(valueWritten));
        this.valueRead = Collections.unmodifiableMap(new HashMap<>(valueRead));
        this.valueName = Collections.unmodifiableMap(new HashMap<>(valueNames));
        this.before = before;
        Map<ActionKey, Integer> pos = new HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            pos.put(order.get(i), i);
        }
        this.position = pos;
        this.synchronizesWith = Collections.unmodifiableSet(new TreeSet<>(synchronizesWith));
        this.sufficient = Collections.unmodifiableSet(new TreeSet<>(sufficient));
        Set<ActionKey> unj = new TreeSet<>();
        for (ActionKey r : rs) {
            if (!happensBefore(source.get(r), r)) {
                unj.add(r);
            }
        }
        this.unjustified = Collections.unmodifiableSet(unj);
        StringBuilder sb = new StringBuilder();
        for (ActionKey k : this.actions) {
            sb.append(k).append('<').append(source.get(k)).append('=').append(valueNames.get(k));
            sb.append('@').append(pos.get(k)).append('^');
            sb.append(new TreeSet<>(before.getOrDefault(k, Set.of()))).append('\n');
        }
        this.signature = sb.toString();
    }

    /** Whether {@code a} happens before {@code b}; the initialization precedes all others. */
    boolean happensBefore(ActionKey a, ActionKey b) {
        if (a.equals(ActionKey.INIT)) {
            return !b.equals(ActionKey.INIT);
        }
        return before.getOrDefault(b, Set.of()).contains(a);
    }

    /** Whether both are accesses to volatile fields and {@code a} comes first. */
    boolean synchronizedBefore(ActionKey a, ActionKey b) {
        Integer i = position.get(a);
        Integer j = position.get(b);
        return i != null && j != null && i < j;
    }

    /**
     * The edges frozen by a set of committed actions: the sufficient synchronization edges
     * whose target is committed or happens before a committed action.
     */
    Set<ActionKey.Edge> frozen(Set<ActionKey> commit) {
        Set<ActionKey.Edge> out = new TreeSet<>();
        for (ActionKey.Edge edge : sufficient) {
            boolean reaches = commit.contains(edge.to);
            for (ActionKey z : commit) {
                reaches = reaches || happensBefore(edge.to, z);
            }
            if (reaches) {
                out.add(edge);
            }
        }
        return out;
    }

    /** The least superset of a set of actions that holds the source of each of its reads. */
    Set<ActionKey> closure(Set<ActionKey> set) {
        Set<ActionKey> out = new TreeSet<>(set);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (ActionKey k : new HashSet<>(out)) {
                ActionKey w = source.get(k);
                if (w != null && out.add(w)) {
                    changed = true;
                }
            }
        }
        return out;
    }

    /**
     * Whether two values written or read in one run are the same value. Only two plain values
     * are compared by their content: {@code equals} of any other object can be code of the
     * program.
     */
    static boolean sameValue(Object a, Object b) {
        return isPlainValue(a) && isPlainValue(b) ? Objects.equals(a, b) : a == b;
    }

    /**
     * Whether a value is {@code null}, a boxed primitive, a string, a {@code BigInteger} or a
     * {@code BigDecimal}: an immutable value of the JDK, which the strategy compares with
     * {@code equals} and names by its class and text, the same in every run. Every other object
     * is named by the run that mentions it.
     *
     * <p>The class of the value is exactly one of the classes named here, not a class that
     * extends {@code Number}, {@code BigInteger} or {@code BigDecimal}: for a class of the
     * program, {@code equals} and the text are code of the program, which can read fields and
     * take locks and must not run inside the strategy. A number of such a class is an object
     * like any other.
     *
     * <p>A program that tells two equal plain values apart with {@code ==} is not followed in
     * that: a read whose value the strategy chooses can be given an equal object of another
     * run.
     */
    static boolean isPlainValue(Object value) {
        if (value == null) {
            return true;
        }
        Class<?> type = value.getClass();
        return type == Integer.class
                || type == Long.class
                || type == Boolean.class
                || type == String.class
                || type == Character.class
                || type == Short.class
                || type == Byte.class
                || type == Double.class
                || type == Float.class
                || type == BigInteger.class
                || type == BigDecimal.class;
    }

    Throwable failure() {
        return failure;
    }

    void setFailure(Throwable failure) {
        this.failure = failure;
    }
}
