package org.mpi_sws.jmc.runtime;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

/**
 * Looks for races on elements of arrays, for a strategy that gets no events for them: it does not switch tasks
 * between a load and a store, so it can miss what a race does, and the check then names that limit.
 *
 * <p>Two accesses to an element count if they are of two tasks, one writes, and the second task had no event since
 * the first access. It then waited before its access while the other task made its own, so nothing has put the
 * two in order. The start of the task or a join would have been such an event. That a lock was acquired is one
 * only if the lock was released since: no other task runs between that event and what follows it.
 *
 * <p>A race shows up in this way only in executions that switch from the one task to the other just there. An
 * execution of {@code pct} has few switches, so a check with few executions can miss it. Only the last {@link
 * #MOST_RANGES} ranges of an array are kept.
 */
final class SharedArrays {

    /** What the check says, once. */
    static final String LIMIT =
            "Tasks share elements of an array, and this strategy does not switch tasks at the accesses to them: a"
                    + " race on an element can be missed. The strategy trust sees these accesses, and so do all"
                    + " strategies with the agent option readValues=true.";

    /** What it says for code in which the agent does not show the accesses; followed by the place. */
    static final String UNSEEN =
            "JMC does not see all accesses to arrays in some code, so a race on an element there is not covered: ";

    /** How many of the last ranges an access can become a part of. */
    private static final int RANGES_TO_JOIN = 8;

    /** How many ranges of accesses are kept for one array. */
    private static final int MOST_RANGES = 256;

    /** Whether the running check looks for races. */
    private static volatile boolean looking;

    /** Whether it has found one. */
    private static volatile boolean found;

    /** The accesses of the execution {@link #generation}. Guarded by the class, as all that follows. */
    private static final Map<Key, Accesses> SEEN = new HashMap<>();

    /** The arrays of {@link #SEEN} that nobody can reach any more: no other task can access them. */
    private static final ReferenceQueue<Object> GONE = new ReferenceQueue<>();

    /** The last event of each task, by its number in the execution. */
    private static final Map<Long, Long> LAST_EVENT = new HashMap<>();

    /** The last release of each lock, by the number of the event. */
    private static final Map<Object, Long> RELEASED = new IdentityHashMap<>();

    /** The number of events of the execution. */
    private static long events;

    private static long generation;

    private SharedArrays() {}

    /** An array, by its identity. */
    private static final class Key extends WeakReference<Object> {
        private final int hash;

        Key(Object array, ReferenceQueue<Object> queue) {
            super(array, queue);
            hash = System.identityHashCode(array);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof Key key && get() != null && get() == key.get();
        }
    }

    /**
     * The accesses of a task to the elements from {@code from} to before {@code end}, all after {@code events}
     * events; {@code where} is the place if it is one where JMC sees nothing else, such as a lock.
     */
    private record Access(long task, boolean write, int from, int end, long events, String where) {}

    /** The accesses to an array, the latest one last. */
    private static final class Accesses {
        private final Deque<Access> ranges = new ArrayDeque<>(2);
        private final long firstTask;
        private boolean shared;

        Accesses(long firstTask) {
            this.firstTask = firstTask;
        }
    }

    /** Called when a check begins or has ended. */
    static synchronized void look(boolean on) {
        looking = on;
        found = false;
        forget();
    }

    private static void forget() {
        SEEN.clear();
        while (GONE.poll() != null) {
            // The keys are gone already.
        }
        LAST_EVENT.clear();
        RELEASED.clear();
        events = 0;
    }

    private static void beginExecution() {
        if (generation != Generation.current()) {
            generation = Generation.current();
            forget();
        }
    }

    /** Called for each event of a task, before the strategy gets it. */
    static void event(JmcRuntimeEvent event) {
        if (looking && !found && event.getTaskId() != null) {
            count(event);
        }
    }

    private static synchronized void count(JmcRuntimeEvent event) {
        beginExecution();
        events++;
        if (event.getType() == JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT) {
            LAST_EVENT.merge(event.getTaskId(), RELEASED.getOrDefault(event.<Object>getParam("instance"), 0L), Math::max);
            return;
        }
        if (event.getType() == JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT) {
            RELEASED.put(event.<Object>getParam("instance"), events);
        }
        LAST_EVENT.put(event.getTaskId(), events);
    }

    /** Called when the calling task has seen, without an event, that others have come to their end. */
    static void ordered() {
        Long task = looking && !found ? JmcRuntime.taskOfCaller() : null;
        if (task != null) {
            order(task);
        }
    }

    private static synchronized void order(long task) {
        beginExecution();
        LAST_EVENT.put(task, ++events);
    }

    /**
     * Names the limit for accesses that the agent does not show.
     *
     * @param where the class and the method, or a description
     */
    static void unseen(String where) {
        if (looking) {
            CheckLimits.note(UNSEEN + where);
        }
    }

    /**
     * Takes note of accesses to the elements from {@code from} to before {@code to}, as far as the array has them.
     *
     * @param array the array, or {@code null}
     */
    static void access(Object array, int from, int to, boolean write) {
        access(array, from, to, write, null);
    }

    /**
     * As {@link #access(Object, int, int, boolean)}, in code of which JMC sees no other event.
     *
     * @param where the class and the method
     */
    static void access(Object array, int from, int to, boolean write, String where) {
        if (!looking || found || array == null) {
            return;
        }
        int end = Math.min(to, Array.getLength(array));
        Long task = from < 0 || from >= end ? null : JmcRuntime.taskOfCaller();
        String limit = task == null ? null : limit(array, new Access(task, write, from, end, 0, where));
        if (limit != null) {
            CheckLimits.note(limit);
        }
    }

    /** Whether a note is still wanted: the caller can then do more for {@link #access}. */
    static boolean isLooking() {
        return looking && !found;
    }

    /** Keeps an access. Returns what the check says if it is in a race with an earlier one. */
    private static synchronized String limit(Object array, Access access) {
        if (Generation.isLeftover()) {
            return null;
        }
        beginExecution();
        for (Reference<?> gone = GONE.poll(); gone != null; gone = GONE.poll()) {
            SEEN.remove(gone);
        }
        Accesses seen = SEEN.get(new Key(array, null));
        if (seen == null) {
            seen = new Accesses(access.task);
            SEEN.put(new Key(array, GONE), seen);
        }
        seen.shared |= seen.firstTask != access.task;
        if (seen.shared) {
            long last = LAST_EVENT.getOrDefault(access.task, 0L);
            for (Access earlier : seen.ranges) {
                if (earlier.task != access.task
                        && (access.write || earlier.write)
                        && last <= earlier.events
                        && access.from < earlier.end
                        && earlier.from < access.end) {
                    found = true;
                    String where = access.where != null ? access.where : earlier.where;
                    return where == null ? LIMIT : UNSEEN + where;
                }
            }
        }
        keep(seen.ranges, access);
        return null;
    }

    /** Adds an access, as one range with those that it continues or repeats: a loop gives one range. */
    private static void keep(Deque<Access> ranges, Access access) {
        int from = access.from;
        int end = access.end;
        int joined = 0;
        for (Iterator<Access> all = ranges.descendingIterator(); all.hasNext() && joined < RANGES_TO_JOIN; joined++) {
            Access earlier = all.next();
            if (earlier.task != access.task
                    || earlier.write != access.write
                    || !Objects.equals(earlier.where, access.where)) {
                continue;
            }
            if (access.from <= earlier.from && earlier.end <= access.end) {
                all.remove();
            } else if (earlier.events == events && earlier.from <= access.end && access.from <= earlier.end) {
                all.remove();
                from = Math.min(from, earlier.from);
                end = Math.max(end, earlier.end);
            }
        }
        ranges.addLast(new Access(access.task, access.write, from, end, events, access.where));
        if (ranges.size() > MOST_RANGES) {
            ranges.removeFirst();
        }
    }
}
