package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;

/**
 * The task that has made an iterator, an enumeration or a spliterator of a concurrent map. If another
 * one uses it, the report names a limit: the fields of the replacement are fewer than those of the
 * JDK's, so some results of threads that share one are missing. For example:
 *
 * <ul>
 *   <li>Two keys of a hash map are in one bin, and two threads each call {@code tryAdvance} once on a
 *       new spliterator. In the JDK one thread can get the first entry while the other one sees the
 *       index after that bin and finds the end; the second entry is then never delivered.
 *   <li>{@code next} of an iterator of the values of a skip list reads the next value first and then
 *       the next entry. In the JDK two calls can give the same value and skip another one.
 *   <li>{@code next} of an iterator of the entries of a skip list reads the next entry first and then
 *       the next value. In the JDK a call can give a key with the value of another entry, or with
 *       null.
 * </ul>
 */
final class JmcIteratorMaker {

    /** What a check does not cover in which a task uses an iterator that another one has made. */
    static final String LIMIT =
            "Several threads share an iterator of a concurrent map: not every result that Java allows"
                    + " there is explored.";

    /** The id of a caller outside a check. */
    private static final long NO_TASK = 0;

    /** For an iterator that was not made in this execution, the first task that uses it there. */
    private long task = JmcRuntime.currentTask();

    /** The generation of the runtime, which moves on after each execution, to which the task belongs. */
    private long generation = Generation.current();

    /** Called before each use of the iterator. This is no event. */
    void noteUse() {
        long user = JmcRuntime.currentTask();
        if (task == NO_TASK || generation != Generation.current()) {
            task = user;
            generation = Generation.current();
        } else if (user != task && user != NO_TASK) {
            CheckLimits.note(LIMIT);
        }
    }
}
