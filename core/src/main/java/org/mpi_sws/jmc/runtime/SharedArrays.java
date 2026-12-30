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

    /** How many ranges of accesses are kept for one array. */
    private static final int MOST_RANGES = 256;

    /** Whether the running check looks for races. */
    private static volatile boolean looking;

    /** Whether it has found one. */
    private static volatile boolean found;

    /** The accesses of the execution {@link #generation}. Guarded by the class, as all that follows. */
    private static final Map<Key, Deque<Access>> SEEN = new HashMap<>();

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

    /** The accesses of a task to the elements from {@code from} to before {@code end}, all after {@code events} events. */
    private record Access(long task, boolean write, int from, int end, long events) {}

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
        if (!looking || found || array == null) {
            return;
        }
        int end = Math.min(to, Array.getLength(array));
        Long task = from < 0 || from >= end ? null : JmcRuntime.taskOfCaller();
        if (task != null && isRace(array, from, end, write, task)) {
            CheckLimits.note(LIMIT);
        }
    }

    /** Whether a note is still wanted: the caller can then do more for {@link #access}. */
    static boolean isLooking() {
        return looking && !found;
    }

    private static synchronized boolean isRace(Object array, int from, int end, boolean write, long task) {
        if (Generation.isLeftover()) {
            return false;
        }
        beginExecution();
        for (Reference<?> gone = GONE.poll(); gone != null; gone = GONE.poll()) {
            SEEN.remove(gone);
        }
        Deque<Access> seen = SEEN.get(new Key(array, null));
        if (seen == null) {
            seen = new ArrayDeque<>(2);
            SEEN.put(new Key(array, GONE), seen);
        }
        long last = LAST_EVENT.getOrDefault(task, 0L);
        for (Iterator<Access> all = seen.iterator(); all.hasNext(); ) {
            Access earlier = all.next();
            if (earlier.task != task) {
                if ((write || earlier.write)
                        && last <= earlier.events
                        && from < earlier.end
                        && earlier.from < end) {
                    found = true;
                    return true;
                }
            } else if (earlier.write == write && from <= earlier.from && earlier.end <= end) {
                all.remove();
            }
        }
        Access before = seen.peekLast();
        if (before != null
                && before.task == task
                && before.write == write
                && before.events == events
                && before.from <= from
                && from <= before.end) {
            // A loop over the elements gives one range.
            seen.removeLast();
            seen.addLast(new Access(task, write, before.from, Math.max(end, before.end), events));
        } else {
            seen.addLast(new Access(task, write, from, end, events));
            if (seen.size() > MOST_RANGES) {
                seen.removeFirst();
            }
        }
        return false;
    }
}
