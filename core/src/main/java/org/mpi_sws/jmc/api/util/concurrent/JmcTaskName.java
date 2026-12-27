package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.HashMap;
import java.util.Map;

/**
 * A name of a task that is the same in every execution. For JMC's replacements only; it is not part of
 * the API for programs, and no strategy may depend on it.
 *
 * <p>The number of a task ({@link JmcRuntime#currentTask()}) counts the thread objects in the order in
 * which they are made, so it differs between executions in which two threads make threads in different
 * orders. The name of a task is the name of the task that made its thread object, with the number of
 * thread objects that this one had made in the execution before, also of those that are never started.
 * A task that does the same steps in two executions gives the same names. A strategy that repeats a
 * part of an execution repeats the steps of its tasks, so the names in that part are the same.
 *
 * <p>A task of a thread pool is named after the task that submits it; the worker that runs it plays no
 * part. If two tasks submit to one pool, the names do not depend on the order of the two.
 *
 * <p>Making and reading a name is no event and no scheduling point.
 *
 * @param maker the name of the task that made the thread object; null for main
 * @param number the number of the thread object among those of its maker, from 1
 */
public record JmcTaskName(JmcTaskName maker, int number) {

    private static final JmcTaskName MAIN = new JmcTaskName(null, 1);

    /** The names of one execution, by the task's number in it, and how many objects each task made. */
    private static final Map<Long, JmcTaskName> NAMES = new HashMap<>();

    private static final Map<Long, Integer> MADE = new HashMap<>();
    private static long generation = -1;

    /** Forgets the names of an earlier execution. */
    private static void renew() {
        long now = Generation.current();
        if (generation != now) {
            generation = now;
            NAMES.clear();
            MADE.clear();
            NAMES.put(1L, MAIN);
        }
    }

    /**
     * Names a task. Called where its thread object is made, by the task that makes it.
     *
     * @param task the number of the new task
     * @param maker the number of the calling task
     */
    public static synchronized void made(Long task, Long maker) {
        renew();
        JmcTaskName of = NAMES.get(maker);
        if (task != null && of != null && !NAMES.containsKey(task)) {
            NAMES.put(task, new JmcTaskName(of, MADE.merge(maker, 1, Integer::sum)));
        }
    }

    /**
     * Returns the name of the calling task. Ends a thread left over from an earlier execution.
     *
     * @return the name
     * @throws IllegalStateException if the task was not made as a thread or process of the program
     */
    static JmcTaskName ofCaller() {
        Long task = JmcRuntime.currentTask();
        synchronized (JmcTaskName.class) {
            renew();
            JmcTaskName name = NAMES.get(task);
            if (name == null) {
                throw new IllegalStateException("task " + task + " has no name");
            }
            return name;
        }
    }

    /** Main has the number 1 and the k-th thread object of main k + 1; 0 for all others. */
    int numberIfOfMain() {
        return maker == null ? 1 : maker.maker() == null ? number + 1 : 0;
    }
}
