package org.mpi_sws.jmc.strategies.jmt;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The execution built during one run of the program: its events with the happens-before order
 * of the Java memory model (JLS §17.4.5), and the writes of every location with their values.
 *
 * <p>Events are numbered in the order they are added. Happens-before is the transitive closure
 * of
 *
 * <ul>
 *   <li>the order of the events of one thread;
 *   <li>the edge from the start of a thread to its first action, and from its last action to a
 *       join of it;
 *   <li>the edge from a write of a volatile field to every later read of this field, where
 *       "later" refers to the order in which the volatile accesses are added (the
 *       synchronization order).
 * </ul>
 *
 * <p>Happens-before enters a thread only at its own events, so the predecessors of an event are
 * known when it is added.
 */
final class JmtExecution {

    /** A write of a location: its event and the value written. */
    static final class Write {
        final int event;
        final Object value;

        Write(int event, Object value) {
            this.event = event;
            this.value = value;
        }
    }

    /** What is known about one location in this run. */
    private static final class Cell {
        /** The value before the first write of the run. */
        Object initial;

        /** Whether {@link #initial} is known. */
        boolean initialKnown;

        /** The writes, in the order they were added. */
        final List<Write> writes = new ArrayList<>();

        /** For a volatile field: the writes added so far and their predecessors. */
        final BitSet synchronizedPast = new BitSet();
    }

    /** For each event, the events that happen before it. */
    private final List<BitSet> before = new ArrayList<>();

    /** For each task, its last event. */
    private final Map<Long, Integer> last = new HashMap<>();

    private final Map<FieldLocation, Cell> cells = new HashMap<>();

    /**
     * Adds an event of a task, after the task's earlier events.
     *
     * @return the new event
     */
    private int add(Long task) {
        BitSet past = past(task);
        int event = before.size();
        before.add(past);
        last.put(task, event);
        return event;
    }

    /** The events that happen before the next event of a task, as a new set. */
    private BitSet past(Long task) {
        BitSet past = new BitSet();
        Integer previous = last.get(task);
        if (previous != null) {
            past.or(before.get(previous));
            past.set(previous);
        }
        return past;
    }

    /** Adds an event to the predecessors of another, together with its own predecessors. */
    private void order(int earlier, int later) {
        before.get(later).or(before.get(earlier));
        before.get(later).set(earlier);
    }

    private Cell cell(FieldLocation location) {
        return cells.computeIfAbsent(location, l -> new Cell());
    }

    /**
     * Registers a location at its first access of the run.
     *
     * @param initialKnown whether memory still holds the value from before the run's first
     *     write of the location
     * @param value that value, if known
     */
    void register(FieldLocation location, boolean initialKnown, Object value) {
        Cell cell = cell(location);
        cell.initialKnown = initialKnown;
        cell.initial = value;
    }

    /** Whether the location has been registered in this run. */
    boolean isKnown(FieldLocation location) {
        return cells.containsKey(location);
    }

    /**
     * The start of a thread: an event of the starting task and the first action of the started
     * task, which happens after it.
     */
    void start(Long parent, Long child) {
        int start = add(parent);
        int first = add(child);
        order(start, first);
    }

    /**
     * The last action of a task.
     *
     * @return the event
     */
    int finish(Long task) {
        return add(task);
    }

    /** A join: an event of the joining task that happens after the last action of the other. */
    void join(Long task, int lastActionOfJoined) {
        int join = add(task);
        order(lastActionOfJoined, join);
    }

    /** Adds a write of a field that is not volatile. */
    void plainWrite(Long task, FieldLocation location, Object value) {
        cell(location).writes.add(new Write(add(task), value));
    }

    /**
     * Adds a write of a volatile field at the end of the synchronization order.
     */
    void volatileWrite(Long task, FieldLocation location, Object value) {
        Cell cell = cell(location);
        int event = add(task);
        cell.writes.add(new Write(event, value));
        cell.synchronizedPast.or(before.get(event));
        cell.synchronizedPast.set(event);
    }

    /**
     * Adds a read of a volatile field at the end of the synchronization order. It happens after
     * every write of the field added so far and reads the last of them.
     *
     * @return the value read
     * @throws IllegalStateException if the read reads the initial value and that is not known
     */
    Object volatileRead(Long task, FieldLocation location) {
        Cell cell = cell(location);
        int event = add(task);
        before.get(event).or(cell.synchronizedPast);
        if (cell.writes.isEmpty()) {
            return initial(location, cell);
        }
        return cell.writes.get(cell.writes.size() - 1).value;
    }

    /**
     * The writes a read of a field that is not volatile may read if it is added now for the
     * task: the writes of the field that happen before the read and are not followed, in
     * happens-before, by another such write. {@code null} stands for the initial value, which
     * is the only option if no write happens before the read.
     */
    List<Write> plainReadOptions(Long task, FieldLocation location) {
        Cell cell = cell(location);
        BitSet past = past(task);
        List<Write> earlier = new ArrayList<>();
        for (Write w : cell.writes) {
            if (past.get(w.event)) {
                earlier.add(w);
            }
        }
        List<Write> options = new ArrayList<>();
        for (Write w : earlier) {
            boolean maximal = true;
            for (Write other : earlier) {
                maximal &= !before.get(other.event).get(w.event);
            }
            if (maximal) {
                options.add(w);
            }
        }
        if (options.isEmpty()) {
            options.add(null);
        }
        return options;
    }

    /**
     * Adds a read of a field that is not volatile.
     *
     * @param source the write read, one of {@link #plainReadOptions}; {@code null} for the
     *     initial value
     * @return the value read
     * @throws IllegalStateException if the read reads the initial value and that is not known
     */
    Object plainRead(Long task, FieldLocation location, Write source) {
        add(task);
        return source == null ? initial(location, cell(location)) : source.value;
    }

    private Object initial(FieldLocation location, Cell cell) {
        if (!cell.initialKnown) {
            throw new IllegalStateException(
                    "the initial value of "
                            + location
                            + " is not known: the first access of the run is a write of a"
                            + " static field");
        }
        return cell.initial;
    }
}
