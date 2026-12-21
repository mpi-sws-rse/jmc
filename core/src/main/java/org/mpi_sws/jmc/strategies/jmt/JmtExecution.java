package org.mpi_sws.jmc.strategies.jmt;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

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
 * known when it is added. The exception is a <em>pinned</em> read, whose source is named by a
 * key and may be added later; {@link #complete} resolves these sources.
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
        /** The name of the location in keys. */
        String name;

        /** The value before the first write of the run. */
        Object initial;

        /** Whether {@link #initial} is known. */
        boolean initialKnown;

        /** The writes, in the order they were added. */
        final List<Write> writes = new ArrayList<>();

        /** For a volatile field: the reads and writes in the synchronization order. */
        final List<Integer> accesses = new ArrayList<>();

        /** For a volatile field: the writes added so far and their predecessors. */
        final BitSet synchronizedPast = new BitSet();
    }

    /** The source of a read of the initial value. */
    private static final int INITIAL = -1;

    /** The source of an event that is not a read. */
    private static final int NONE = -2;

    /** The source of a pinned read before it is resolved. */
    private static final int PINNED = -3;

    private final List<ActionKey> keys = new ArrayList<>();
    private final List<Long> tasks = new ArrayList<>();
    private final List<Cell> cellOf = new ArrayList<>();
    private final List<Integer> sources = new ArrayList<>();
    private final List<Object> values = new ArrayList<>();
    private final List<RunRequest.Pin> pinOf = new ArrayList<>();

    /** For each event, the events that happen before it. */
    private final List<BitSet> before = new ArrayList<>();

    /**
     * For each event, the events that come before it in every total order of the events that
     * contains the order of each thread, the start and join edges and the synchronization
     * order, and in which the periods in which a monitor is held do not overlap and a failed
     * attempt to lock a monitor lies in its period.
     */
    private final List<BitSet> preceding = new ArrayList<>();

    /** A period in which a task holds a monitor. */
    private static final class Block {
        final Long task;
        final int lock;

        /** The event that ends the period, or -1. */
        int unlock = -1;

        /** How often the task has locked the monitor again. */
        int depth;

        /** The failed attempts in this period, while it has no end. */
        final List<Integer> failures = new ArrayList<>();

        Block(Long task, int lock) {
            this.task = task;
            this.lock = lock;
        }
    }

    /** For each monitor, the periods in which it is held, in their order. */
    private final Map<String, List<Block>> blocks = new HashMap<>();

    /** For each task, its last event. */
    private final Map<Long, Integer> last = new HashMap<>();

    /** For each task, kind and location, the number of events added. */
    private final Map<String, Integer> ranks = new HashMap<>();

    private final Map<ActionKey, Integer> eventOf = new HashMap<>();

    private final Map<FieldLocation, Cell> cells = new HashMap<>();

    /** The names of the objects whose fields are accessed. */
    private final Map<Object, String> objectNames = new IdentityHashMap<>();

    /** For each task, the number of objects it was the first to access. */
    private final Map<Long, Integer> objectCounts = new HashMap<>();

    /** The accesses to volatile fields and the locks of monitors, in the synchronization order. */
    private final List<Integer> order = new ArrayList<>();

    /** The edges from a start to a first action and from a last action to a join. */
    private final List<int[]> threadEdges = new ArrayList<>();

    /** The names of the monitors. */
    private final Map<Object, String> monitorNames = new IdentityHashMap<>();

    /** For each monitor, its unlock events so far. */
    private final Map<String, List<Integer>> unlocks = new HashMap<>();

    /** The edges from an unlock of a monitor to the later locks of the same monitor. */
    private final List<int[]> monitorEdges = new ArrayList<>();

    /** For each update: the value it reads (its value among the events is the one it writes). */
    private final Map<Integer, Object> readByUpdate = new HashMap<>();

    /** The key the next event of this task, kind and location would get. */
    ActionKey nextKey(Long task, ActionKey.Kind kind, String location) {
        return new ActionKey(
                kind, task, location, ranks.getOrDefault(task + ":" + kind + ":" + location, 0));
    }

    /**
     * Adds an event of a task, after the task's earlier events.
     *
     * @return the new event
     */
    private int add(Long task, ActionKey.Kind kind, String location, Cell cell) {
        ActionKey key = nextKey(task, kind, location);
        ranks.merge(task + ":" + kind + ":" + location, 1, Integer::sum);
        int event = keys.size();
        keys.add(key);
        tasks.add(task);
        cellOf.add(cell);
        sources.add(NONE);
        values.add(null);
        pinOf.add(null);
        before.add(past(task));
        BitSet earlier = new BitSet();
        Integer previous = last.get(task);
        if (previous != null) {
            earlier.or(preceding.get(previous));
            earlier.set(previous);
        }
        preceding.add(earlier);
        eventOf.put(key, event);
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

    /**
     * Registers a location at its first access of the run. The location is named after its
     * object: the task that accesses the object first, the number of objects this task was
     * the first to access before, and the class.
     *
     * @param task the task of the first access
     * @param instance the object, or {@code null} for a static field
     * @param initialKnown whether memory still holds the value from before the run's first
     *     write of the location
     * @param value that value, if known
     */
    void register(
            FieldLocation location, Long task, Object instance, boolean initialKnown, Object value) {
        Cell cell = new Cell();
        cell.name = objectName(instance, task) + "." + location.fieldName();
        cell.initialKnown = initialKnown;
        cell.initial = value;
        cells.put(location, cell);
    }

    /** Gives an object that a task writes to a field its name, if it has none yet. */
    private void nameValue(Object value, Long task) {
        if (!KeyedExecution.isPlainValue(value)) {
            objectName(value, task);
        }
    }

    private String objectName(Object instance, Long task) {
        if (instance == null) {
            return "static";
        }
        return objectNames.computeIfAbsent(
                instance,
                o ->
                        o.getClass().getName()
                                + "#"
                                + task
                                + "."
                                + objectCounts.merge(task, 1, Integer::sum));
    }

    /** Whether the location has been registered in this run. */
    boolean isKnown(FieldLocation location) {
        return cells.containsKey(location);
    }

    /** The name of a registered location in keys. */
    String name(FieldLocation location) {
        return cells.get(location).name;
    }

    /**
     * The start of a thread: an event of the starting task and the first action of the started
     * task, which happens after it.
     */
    void start(Long parent, Long child) {
        int start = add(parent, ActionKey.Kind.START, Long.toString(child), null);
        int first = add(child, ActionKey.Kind.BEGIN, "", null);
        order(start, first);
        follow(start, first);
        threadEdges.add(new int[] {start, first});
    }

    /**
     * The last action of a task.
     *
     * @return the event
     */
    int finish(Long task) {
        return add(task, ActionKey.Kind.END, "", null);
    }

    /** A join: an event of the joining task that happens after the last action of the other. */
    void join(Long task, Long joined, int lastActionOfJoined) {
        int join = add(task, ActionKey.Kind.JOIN, Long.toString(joined), null);
        order(lastActionOfJoined, join);
        follow(lastActionOfJoined, join);
        threadEdges.add(new int[] {lastActionOfJoined, join});
    }

    /**
     * The name of a monitor in keys: the number of monitors named before it in this run. The
     * name is given at the first call for the monitor. It does not depend on the task, since
     * which task locks a shared monitor first differs between runs.
     */
    String monitorName(Object monitor) {
        return monitorNames.computeIfAbsent(monitor, m -> "monitor#" + (monitorNames.size() + 1));
    }

    /**
     * Adds the lock of a monitor at the end of the synchronization order. It happens after
     * every earlier unlock of the monitor.
     */
    void lock(Long task, String monitor) {
        int event = addLock(task, monitor);
        List<Block> earlier = blocks.computeIfAbsent(monitor, m -> new ArrayList<>());
        if (!earlier.isEmpty()) {
            follow(earlier.get(earlier.size() - 1).unlock, event);
        }
        earlier.add(new Block(task, event));
        ordered(event);
    }

    /**
     * Adds the lock of a monitor by the task that holds it. It happens after every earlier
     * unlock of the monitor and has no place in the synchronization order.
     */
    void lockAgain(Long task, String monitor) {
        addLock(task, monitor);
        List<Block> all = blocks.get(monitor);
        all.get(all.size() - 1).depth++;
    }

    private int addLock(Long task, String monitor) {
        int event = add(task, ActionKey.Kind.LOCK, monitor, null);
        List<Integer> earlier = unlocks.computeIfAbsent(monitor, m -> new ArrayList<>());
        for (int unlock : earlier) {
            order(unlock, event);
            monitorEdges.add(new int[] {unlock, event});
        }
        return event;
    }

    /**
     * The periods in which another task holds a monitor and in which the next event of a task
     * can lie: the period has begun, and its end, if it has been added, does not have to
     * precede the next event of the task. The end of a period is added as soon as its task
     * reaches it, so an event added later can still lie in the period.
     *
     * @return the periods, as arguments of {@link #fail}
     */
    List<Integer> periodsAround(Long task, String monitor) {
        List<Integer> out = new ArrayList<>();
        List<Block> all = blocks.getOrDefault(monitor, List.of());
        Integer previous = last.get(task);
        for (int i = 0; i < all.size(); i++) {
            Block b = all.get(i);
            if (!b.task.equals(task)
                    && (b.unlock < 0
                            || previous == null
                            || (previous != b.unlock && !preceding.get(previous).get(b.unlock)))) {
                out.add(i);
            }
        }
        return out;
    }

    /**
     * Adds an attempt to lock a monitor that fails because another task holds the monitor in
     * the given period. The attempt lies between the lock and the unlock of the period. It
     * adds no happens-before edge, and it has no place in the
     * synchronization order: executions that differ only in the position of such an attempt
     * are the same execution.
     */
    void fail(Long task, String monitor, int period) {
        Block b = blocks.get(monitor).get(period);
        int event = add(task, ActionKey.Kind.FAIL, monitor, null);
        follow(b.lock, event);
        if (b.unlock < 0) {
            b.failures.add(event);
        } else {
            follow(event, b.unlock);
        }
    }

    /**
     * Adds a notification of the tasks that wait on a monitor, by the task that holds it. It
     * adds no happens-before edge and has no place in the synchronization order.
     */
    void notification(Long task, String monitor, boolean all) {
        add(task, all ? ActionKey.Kind.NOTIFY_ALL : ActionKey.Kind.NOTIFY, monitor, null);
    }

    /** Adds the unlock of a monitor. It has no place in the synchronization order. */
    void unlock(Long task, String monitor) {
        int event = add(task, ActionKey.Kind.UNLOCK, monitor, null);
        unlocks.get(monitor).add(event);
        List<Block> all = blocks.get(monitor);
        Block b = all.get(all.size() - 1);
        if (b.depth > 0) {
            b.depth--;
            return;
        }
        b.unlock = event;
        for (int failure : b.failures) {
            follow(failure, event);
        }
    }

    /** Adds an event at the end of the synchronization order. */
    private void ordered(int event) {
        if (!order.isEmpty()) {
            follow(order.get(order.size() - 1), event);
        }
        order.add(event);
    }

    /**
     * Records that an event has to come before another in every order of the events that
     * agrees with this run, also for the events that come after the later one.
     */
    private void follow(int earlier, int later) {
        BitSet more = (BitSet) preceding.get(earlier).clone();
        more.set(earlier);
        for (int x = 0; x < preceding.size(); x++) {
            if (x == later || preceding.get(x).get(later)) {
                preceding.get(x).or(more);
            }
        }
    }

    /**
     * Adds a write of a field that is not volatile.
     *
     * @return the key of the write
     */
    ActionKey plainWrite(Long task, FieldLocation location, Object value) {
        Cell cell = cells.get(location);
        int event = add(task, ActionKey.Kind.WRITE, cell.name, cell);
        values.set(event, value);
        nameValue(value, task);
        cell.writes.add(new Write(event, value));
        return keys.get(event);
    }

    /**
     * Adds a write of a volatile field at the end of the synchronization order.
     *
     * @return the key of the write
     */
    ActionKey volatileWrite(Long task, FieldLocation location, Object value) {
        Cell cell = cells.get(location);
        int event = add(task, ActionKey.Kind.WRITE, cell.name, cell);
        values.set(event, value);
        nameValue(value, task);
        cell.writes.add(new Write(event, value));
        cell.accesses.add(event);
        cell.synchronizedPast.or(before.get(event));
        cell.synchronizedPast.set(event);
        ordered(event);
        return keys.get(event);
    }

    /**
     * The value a read of a volatile field reads if it is added now: the value of the last
     * write of the field in the synchronization order.
     *
     * @throws IllegalStateException if that is the initial value and it is not known
     */
    Object volatileValue(FieldLocation location) {
        Cell cell = cells.get(location);
        return cell.writes.isEmpty()
                ? initial(location, cell)
                : cell.writes.get(cell.writes.size() - 1).value;
    }

    /**
     * Adds an update of a volatile field at the end of the synchronization order: one action
     * that reads the field as {@link #volatileRead} does and writes it.
     *
     * @return the key of the update
     */
    ActionKey volatileUpdate(Long task, FieldLocation location, Object value) {
        Cell cell = cells.get(location);
        Object old = volatileValue(location);
        int event = add(task, ActionKey.Kind.UPDATE, cell.name, cell);
        before.get(event).or(cell.synchronizedPast);
        sources.set(
                event,
                cell.writes.isEmpty() ? INITIAL : cell.writes.get(cell.writes.size() - 1).event);
        readByUpdate.put(event, old);
        values.set(event, value);
        nameValue(value, task);
        cell.writes.add(new Write(event, value));
        cell.accesses.add(event);
        cell.synchronizedPast.or(before.get(event));
        cell.synchronizedPast.set(event);
        ordered(event);
        return keys.get(event);
    }

    /**
     * Adds a read of a volatile field at the end of the synchronization order. It happens after
     * every write of the field added so far and reads the last of them.
     *
     * @return the value read
     * @throws IllegalStateException if the read reads the initial value and that is not known
     */
    Object volatileRead(Long task, FieldLocation location) {
        Cell cell = cells.get(location);
        int event = add(task, ActionKey.Kind.READ, cell.name, cell);
        before.get(event).or(cell.synchronizedPast);
        cell.accesses.add(event);
        ordered(event);
        Object value;
        if (cell.writes.isEmpty()) {
            sources.set(event, INITIAL);
            value = initial(location, cell);
        } else {
            Write w = cell.writes.get(cell.writes.size() - 1);
            sources.set(event, w.event);
            value = w.value;
        }
        values.set(event, value);
        return value;
    }

    /**
     * The writes a read of a field that is not volatile may read if it is added now for the
     * task and its source is to happen before it: the writes of the field that happen before
     * the read and are not followed, in happens-before, by another such write. {@code null}
     * stands for the initial value, which is the only option if no write happens before the
     * read.
     */
    List<Write> plainReadOptions(Long task, FieldLocation location) {
        Cell cell = cells.get(location);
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
        Cell cell = cells.get(location);
        int event = add(task, ActionKey.Kind.READ, cell.name, cell);
        sources.set(event, source == null ? INITIAL : source.event);
        Object value = source == null ? initial(location, cell) : source.value;
        values.set(event, value);
        return value;
    }

    /**
     * Adds a pinned read of a field that is not volatile: it reads the value of the pin, and
     * {@link #complete} checks that the write of the pin occurs with this value and is not
     * ordered with the read by happens-before.
     */
    void pinnedRead(Long task, FieldLocation location, RunRequest.Pin pin) {
        Cell cell = cells.get(location);
        int event = add(task, ActionKey.Kind.READ, cell.name, cell);
        sources.set(event, PINNED);
        values.set(event, pin.value);
        pinOf.set(event, pin);
    }

    /** The number of pinned reads. */
    int pinnedReads() {
        int n = 0;
        for (RunRequest.Pin pin : pinOf) {
            if (pin != null) {
                n++;
            }
        }
        return n;
    }

    /**
     * Whether the action with this key has been added and happens before the next event of the
     * task.
     */
    boolean precedesNext(Long task, ActionKey key) {
        Integer event = eventOf.get(key);
        return event != null && past(task).get(event);
    }

    /** Whether the action with this key has been added. */
    boolean has(ActionKey key) {
        return eventOf.containsKey(key);
    }

    /** The value the write with this key has in this run, if the write has been added. */
    Write writeOf(ActionKey key) {
        Integer event = eventOf.get(key);
        return event == null ? null : new Write(event, values.get(event));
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

    /** The name of a value read or written in this run. */
    String valueName(Object value) {
        if (KeyedExecution.isPlainValue(value)) {
            return value == null ? "null" : value.getClass().getSimpleName() + ":" + value;
        }
        String name = objectNames.get(value);
        return name != null ? name : value.getClass().getName();
    }

    /**
     * Resolves the sources of the pinned reads and returns the execution on keys.
     *
     * @return the execution, or {@code null} if a pin is not realized: its write does not
     *     occur, is not a write of the location of the read, writes another value, or is
     *     ordered with the read by happens-before
     */
    KeyedExecution complete() {
        int n = keys.size();
        for (int r = 0; r < n; r++) {
            RunRequest.Pin pin = pinOf.get(r);
            if (pin == null) {
                continue;
            }
            Integer w = eventOf.get(pin.source);
            if (w == null
                    || w == r
                    || keys.get(w).kind != ActionKey.Kind.WRITE
                    || cellOf.get(w) != cellOf.get(r)
                    || !KeyedExecution.sameValue(values.get(w), pin.value)
                    || before.get(w).get(r)
                    || before.get(r).get(w)) {
                return null;
            }
            sources.set(r, w);
        }
        Set<ActionKey> actions = new TreeSet<>(keys);
        actions.add(ActionKey.INIT);
        Map<ActionKey, ActionKey> source = new HashMap<>();
        Map<ActionKey, Object> written = new HashMap<>();
        Map<ActionKey, Object> read = new HashMap<>();
        Map<ActionKey, Set<ActionKey>> hb = new HashMap<>();
        Map<ActionKey, String> names = new HashMap<>();
        for (int e = 0; e < n; e++) {
            ActionKey key = keys.get(e);
            if (key.isRead()) {
                source.put(key, sources.get(e) == INITIAL ? ActionKey.INIT : keys.get(sources.get(e)));
                Object value = readByUpdate.containsKey(e) ? readByUpdate.get(e) : values.get(e);
                read.put(key, value);
                names.put(key, valueName(value));
            }
            if (key.isWrite()) {
                written.put(key, values.get(e));
                names.put(key, valueName(values.get(e)));
            }
            Set<ActionKey> earlier = new TreeSet<>();
            for (int x = before.get(e).nextSetBit(0); x >= 0; x = before.get(e).nextSetBit(x + 1)) {
                earlier.add(keys.get(x));
            }
            hb.put(key, earlier);
        }
        List<int[]> edges = new ArrayList<>(threadEdges);
        edges.addAll(monitorEdges);
        for (Cell cell : cells.values()) {
            for (int i = 0; i < cell.accesses.size(); i++) {
                for (int j = i + 1; j < cell.accesses.size(); j++) {
                    int w = cell.accesses.get(i);
                    int r = cell.accesses.get(j);
                    if (keys.get(w).isWrite() && keys.get(r).isRead()) {
                        edges.add(new int[] {w, r});
                    }
                }
            }
        }
        Set<ActionKey.Edge> sw = new TreeSet<>();
        Set<ActionKey.Edge> sufficient = new TreeSet<>();
        for (int[] edge : edges) {
            ActionKey.Edge keyed = new ActionKey.Edge(keys.get(edge[0]), keys.get(edge[1]));
            sw.add(keyed);
            // Immediate in happens-before: no event lies between the two.
            BitSet between = (BitSet) before.get(edge[1]).clone();
            boolean immediate = true;
            for (int z = between.nextSetBit(0); z >= 0; z = between.nextSetBit(z + 1)) {
                immediate &= !before.get(z).get(edge[0]);
            }
            if (immediate && !tasks.get(edge[0]).equals(tasks.get(edge[1]))) {
                sufficient.add(keyed);
            }
        }
        List<ActionKey> synchronizationOrder = new ArrayList<>();
        for (int e : order) {
            synchronizationOrder.add(keys.get(e));
        }
        return new KeyedExecution(
                actions, source, written, read, hb, synchronizationOrder, sw, sufficient, names);
    }
}
