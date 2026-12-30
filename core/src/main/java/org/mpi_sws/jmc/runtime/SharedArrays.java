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
import java.util.LinkedHashMap;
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

    /** Whether it has found one in code that it sees. */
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
     * Accesses of a task to the elements from {@code from} to before {@code end}; {@code where} is the place if it is
     * one where JMC sees nothing else, such as a lock.
     */
    record Range(long task, boolean write, int from, int end, String where) {}

    /** A range and the number of events before its last access. */
    private record Access(Range range, long events) {}

    /** The accesses to an array. */
    static final class Accesses {
        /** The latest ones, the last one last. */
        private final Deque<Access> recent = new ArrayDeque<>(2);

        /** Older ones; one that is repeated takes no second place. Made when it is needed. */
        private Map<Range, Long> older;

        private final long firstTask;
        private boolean shared;

        Accesses(long firstTask) {
            this.firstTask = firstTask;
        }

        /**
         * Returns what the check says of an access, or {@code null}. A race in code that JMC sees comes first.
         *
         * @param last the last event of the task
         */
        String limit(Range access, long last) {
            shared |= firstTask != access.task;
            if (!shared) {
                return null;
            }
            String limit = null;
            for (Access earlier : recent) {
                limit = first(limit, limit(access, last, earlier.range, earlier.events));
            }
            if (older != null) {
                for (Map.Entry<Range, Long> earlier : older.entrySet()) {
                    limit = first(limit, limit(access, last, earlier.getKey(), earlier.getValue()));
                }
            }
            return limit;
        }

        private static String first(String one, String two) {
            return one == null || LIMIT.equals(two) ? two : one;
        }

        private static String limit(Range access, long last, Range earlier, long events) {
            if (earlier.task == access.task
                    || !access.write && !earlier.write
                    || last > events
                    || access.from >= earlier.end
                    || earlier.from >= access.end) {
                return null;
            }
            String where = access.where != null ? access.where : earlier.where;
            return where == null ? LIMIT : UNSEEN + where;
        }

        /**
         * Adds an access, as one range with those that it continues or repeats: a loop gives one range.
         *
         * @param events the number of events before it
         */
        void keep(Range access, long events) {
            int from = access.from;
            int end = access.end;
            for (Iterator<Access> all = recent.descendingIterator(); all.hasNext(); ) {
                Access earlier = all.next();
                Range range = earlier.range;
                if (range.task != access.task
                        || range.write != access.write
                        || !Objects.equals(range.where, access.where)) {
                    continue;
                }
                if (access.from <= range.from && range.end <= access.end) {
                    all.remove();
                } else if (earlier.events == events && range.from <= access.end && access.from <= range.end) {
                    all.remove();
                    from = Math.min(from, range.from);
                    end = Math.max(end, range.end);
                }
            }
            recent.addLast(new Access(new Range(access.task, access.write, from, end, access.where), events));
            if (recent.size() > RANGES_TO_JOIN) {
                Access oldest = recent.removeFirst();
                if (older == null) {
                    older = new LinkedHashMap<>();
                }
                older.remove(oldest.range);
                older.put(oldest.range, oldest.events);
                if (older.size() > MOST_RANGES - RANGES_TO_JOIN) {
                    older.remove(older.keySet().iterator().next());
                }
            }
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
        } else if (event.getType() == JmcRuntimeEvent.Type.WAIT_EVENT) {
            // The task gives up the monitor; no other event tells it.
            RELEASED.put(event.<Object>getParam("object"), events);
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
        String limit = task == null ? null : limit(array, new Range(task, write, from, end, where));
        if (limit != null) {
            CheckLimits.note(limit);
        }
    }

    /** Whether a note is still wanted: the caller can then do more for {@link #access}. */
    static boolean isLooking() {
        return looking && !found;
    }

    /** Keeps an access. Returns what the check says of it, or {@code null}. */
    private static synchronized String limit(Object array, Range access) {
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
        String limit = seen.limit(access, LAST_EVENT.getOrDefault(access.task, 0L));
        // One about code that JMC does not see can stand for a correct program: the search goes on.
        found |= LIMIT.equals(limit);
        seen.keep(access, events);
        return limit;
    }
}
