package org.mpi_sws.jmc.runtime;

import java.lang.reflect.Array;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Looks for elements of arrays that two tasks use, for a strategy that gets no events for them: it does not
 * switch tasks between a load and a store, so it can miss a race there, and the check then names that limit.
 *
 * <p>An element counts if in one execution two tasks access it, one of them writes, and neither the start of the
 * second nor the end of the first task lies between. So an array that main fills before it starts the others, or
 * reads when they have ended, does not count. An array that is always used under a lock does: this class does
 * not know the locks.
 */
final class SharedArrays {

    /** What the check says, once. */
    static final String LIMIT =
            "Tasks share elements of an array, and this strategy does not switch tasks at the accesses to them: a"
                    + " race on an element can be missed. The strategy trust sees these accesses, and so do all"
                    + " strategies with the agent option readValues=true.";

    /** The most groups of elements that are told apart in one array; a large array has several in a group. */
    private static final int MOST_GROUPS = 1024;

    /** Whether the running check looks for them and has found none yet. */
    private static volatile boolean looking;

    /** The accesses of the execution {@link #generation}, by the identity of the array. Guarded by the class. */
    private static final Map<Object, Accesses> SEEN = new IdentityHashMap<>();

    private static long generation;

    private SharedArrays() {}

    /** The last access of a group: its task, and how many tasks there were. */
    private record Access(long task, int tasks) {}

    private static final class Accesses {
        final Access[] reads;
        final Access[] writes;
        final int groupSize;

        Accesses(int length) {
            groupSize = (length - 1) / MOST_GROUPS + 1;
            reads = new Access[(length - 1) / groupSize + 1];
            writes = new Access[reads.length];
        }
    }

    /** Called when a check begins or has ended. */
    static synchronized void look(boolean on) {
        looking = on;
        SEEN.clear();
    }

    /** Names the limit without a look at the array, for code in which the agent does not show it. */
    static void note() {
        if (looking) {
            CheckLimits.note(LIMIT);
            if (CheckLimits.noted().contains(LIMIT)) {
                // Not if the execution of this thread has ended meanwhile.
                look(false);
            }
        }
    }

    /**
     * Takes note of accesses to the elements from {@code from} to before {@code to}, as far as the array has them.
     *
     * @param array the array, or {@code null}
     */
    static void access(Object array, int from, int to, boolean write) {
        if (!looking || array == null) {
            return;
        }
        int end = Math.min(to, Array.getLength(array));
        Long task = from < 0 || from >= end ? null : JmcRuntime.taskOfCaller();
        if (task != null && isShared(array, from, end, write, task)) {
            note();
        }
    }

    private static synchronized boolean isShared(Object array, int from, int end, boolean write, long task) {
        if (generation != Generation.current()) {
            generation = Generation.current();
            SEEN.clear();
        }
        Accesses seen = SEEN.computeIfAbsent(array, a -> new Accesses(Array.getLength(a)));
        Access access = new Access(task, JmcRuntime.taskCount());
        for (int i = from / seen.groupSize; i <= (end - 1) / seen.groupSize; i++) {
            if (conflicts(seen.writes[i], task) || write && conflicts(seen.reads[i], task)) {
                return true;
            }
            (write ? seen.writes : seen.reads)[i] = access;
        }
        return false;
    }

    /** Whether the calling task was there at the earlier access, and the task of that access still is. */
    private static boolean conflicts(Access earlier, long task) {
        return earlier != null
                && earlier.task != task
                && task <= earlier.tasks
                && !JmcRuntime.hasEnded(earlier.task);
    }
}
