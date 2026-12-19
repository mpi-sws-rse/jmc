package org.mpi_sws.jmc.strategies.jmt;

import java.util.Objects;

/**
 * The identity of an action across the executions of one program (JLS §17.4.8 compares the
 * actions of different executions).
 *
 * <p>A key is the initialization of memory, or the tuple of the task, the kind of the action,
 * a location, and the number of earlier actions of the task with the same kind and location.
 * For a field access the location names the field; for the start or join of a thread it names
 * the other thread; for the lock or unlock of a monitor it names the monitor; the first and
 * last action of a started thread have none. The key does not
 * depend on the control flow that leads to the action.
 */
final class ActionKey implements Comparable<ActionKey> {

    enum Kind {
        INIT,
        READ,
        WRITE,
        START,
        JOIN,
        BEGIN,
        END,
        LOCK,
        UNLOCK,
        /** An action that reads a location and writes it. */
        UPDATE,
        /** A lock attempt that fails because another task holds the monitor. */
        FAIL,
        /** A notification of one task that waits on a monitor. */
        NOTIFY,
        /** A notification of all tasks that wait on a monitor. */
        NOTIFY_ALL
    }

    /** The key of the initialization of memory. */
    static final ActionKey INIT = new ActionKey(Kind.INIT, 0L, "", 0);

    final Kind kind;
    final long task;
    final String location;
    final int rank;

    /** The textual form; keys are ordered by it. */
    private final String text;

    ActionKey(Kind kind, long task, String location, int rank) {
        this.kind = kind;
        this.task = task;
        this.location = location;
        this.rank = rank;
        this.text =
                kind == Kind.INIT
                        ? "init"
                        : String.format("%04d:%s:%s:%04d", task, kind, location, rank);
    }

    boolean isRead() {
        return kind == Kind.READ || kind == Kind.UPDATE;
    }

    /** Whether the action writes a location; the initialization writes every location. */
    boolean isWrite() {
        return kind == Kind.WRITE || kind == Kind.UPDATE || kind == Kind.INIT;
    }

    @Override
    public int compareTo(ActionKey other) {
        return text.compareTo(other.text);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ActionKey && text.equals(((ActionKey) o).text);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(text);
    }

    @Override
    public String toString() {
        return text;
    }

    /** An ordered pair of keys: an edge of a relation on actions. */
    static final class Edge implements Comparable<Edge> {
        final ActionKey from;
        final ActionKey to;

        Edge(ActionKey from, ActionKey to) {
            this.from = from;
            this.to = to;
        }

        @Override
        public int compareTo(Edge other) {
            int c = from.compareTo(other.from);
            return c != 0 ? c : to.compareTo(other.to);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Edge && from.equals(((Edge) o).from) && to.equals(((Edge) o).to);
        }

        @Override
        public int hashCode() {
            return 31 * from.hashCode() + to.hashCode();
        }

        @Override
        public String toString() {
            return from + " -> " + to;
        }
    }
}
