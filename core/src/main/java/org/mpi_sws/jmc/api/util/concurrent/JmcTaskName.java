package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * A name of a task that is the same in every execution. For JMC's replacements only; it is not part
 * of the API for programs, and no strategy may depend on it.
 *
 * <p>The number of a task ({@link JmcRuntime#currentTask()}) counts the thread objects in the order
 * in which they are made, so it differs between executions in which two threads make threads in
 * different orders. The name of a task is the name of the task that made its thread object, with
 * the number of thread objects that this one had made in the execution before, also of those that
 * are never started. A task that does the same steps in two executions gives the same names. A
 * strategy that repeats a part of an execution repeats the steps of its tasks, so the names in that
 * part are the same.
 *
 * <p>A task of a thread pool is named after the task that submits it; the worker that runs it plays
 * no part. If two tasks submit to one pool, the names do not depend on the order of the two.
 *
 * <p>A static initializer runs in the task that uses its class first, or, if an earlier execution
 * has used the class, in main before the program; that of an interface or an enum can run only once.
 * So while it runs, the calling task has the name of the initializer, which is made of the class, and
 * the threads made there are numbered on their own.
 *
 * <p>The pools of JMC make their workers without a thread factory, so no thread object is made for
 * a worker. If a pool called a factory, the first task that submits would make one object more than
 * in an execution in which another task is first, and its later names would differ.
 *
 * <p>Making and reading a name is no event and no scheduling point.
 *
 * @param maker the name of the task that made the thread object; null for main and an initializer
 * @param number the number of the thread object among those of its maker, from 1
 * @param initialized the class that a static initializer belongs to; null for a task
 */
public record JmcTaskName(JmcTaskName maker, int number, String initialized) {

    private static final JmcTaskName MAIN = new JmcTaskName(null, 1, null);

    /**
     * The methods with the code of a static initializer: the agent moves that of a class into the
     * first, or into the second if it manages static initialization; that of an interface or an enum
     * can stay in the third.
     */
    private static final Set<String> INITIALIZERS =
            Set.of("$staticInitBody", JmcClassMetadata.STATIC_INIT_BODY_NAME, "<clinit>");

    /**
     * The names of one execution, by the task's number in it, and how many objects each task made.
     */
    private static final Map<Long, JmcTaskName> NAMES = new HashMap<>();

    private static final Map<JmcTaskName, Integer> MADE = new HashMap<>();

    /** How many pools each task made. */
    private static final Map<JmcTaskName, Integer> POOLS = new HashMap<>();

    private static long generation = -1;

    /** The name of the static initializer that the calling thread runs, or null. */
    private static JmcTaskName initializer() {
        return StackWalker.getInstance()
                .walk(
                        frames ->
                                frames.filter(f -> INITIALIZERS.contains(f.getMethodName()))
                                        .findFirst()
                                        .map(f -> new JmcTaskName(null, 1, f.getClassName()))
                                        .orElse(null));
    }

    /** Forgets the names of an earlier execution. */
    private static void renew() {
        long now = Generation.current();
        if (generation != now) {
            generation = now;
            NAMES.clear();
            MADE.clear();
            POOLS.clear();
            NAMES.put(1L, MAIN);
        }
    }

    /**
     * Names a task. Called where its thread object is made, by the task that makes it.
     *
     * @param task the number of the new task
     * @param maker the number of the calling task
     * @param execution the generation in which the calling thread makes the task; the call does
     *     nothing if that execution is over
     */
    public static void made(Long task, Long maker, long execution) {
        JmcTaskName initializer = initializer();
        synchronized (JmcTaskName.class) {
            renew();
            if (execution != generation) {
                return;
            }
            JmcTaskName of = initializer != null ? initializer : NAMES.get(maker);
            if (task != null && of != null && !NAMES.containsKey(task)) {
                NAMES.put(task, new JmcTaskName(of, MADE.merge(of, 1, Integer::sum), null));
            }
        }
    }

    /**
     * Returns the name of the calling task. Ends a thread left over from an earlier execution, and
     * the check if the task was not made as a thread, a pool's task or a process.
     *
     * @return the name
     */
    static JmcTaskName ofCaller() {
        Long task = JmcRuntime.currentTask();
        JmcTaskName initializer = initializer();
        if (initializer != null) {
            return initializer;
        }
        synchronized (JmcTaskName.class) {
            renew();
            JmcTaskName name = NAMES.get(task);
            if (name != null) {
                return name;
            }
        }
        String use = "a read-write lock or ThreadLocalRandom in a task that JMC cannot name";
        JmcRefusal.refuse(use);
        throw new UnsupportedOperationException(use);
    }

    /** Whether no thread, pool's task or process has been made in the current execution. */
    static synchronized boolean onlyMain() {
        renew();
        return NAMES.size() == 1;
    }

    /** The name of a task of the current execution, or null if it has none. */
    static synchronized JmcTaskName of(Long task) {
        renew();
        return NAMES.get(task);
    }

    /**
     * Names a new pool after the calling task, as a thread object; pools are counted on their own.
     *
     * @return the name, or null outside a check
     */
    static JmcTaskName ofNewPool() {
        if (!JmcRefusal.inACheck()) {
            return null;
        }
        Long task;
        try {
            task = JmcRuntime.currentTask();
        } catch (HaltExecutionException e) {
            return null; // the checker is between two executions
        }
        JmcTaskName initializer = initializer();
        synchronized (JmcTaskName.class) {
            JmcTaskName maker = initializer != null ? initializer : of(task);
            return maker == null
                    ? null
                    : new JmcTaskName(maker, POOLS.merge(maker, 1, Integer::sum), null);
        }
    }

    /**
     * The name as a decimal number, for a name such as {@code Thread-2}. Main's objects are counted;
     * the number of another task's object is that of the task, followed by the object's own with three
     * digits: {@code 2001} is the first of the task 2. Two objects have different numbers if no task
     * makes 1000 of them.
     *
     * @param first the number of main's first object: 2 for a thread, as main is task 1
     */
    String digits(int first) {
        if (MAIN.equals(maker)) {
            return String.valueOf(first + number - 1);
        }
        String own = (number < 10 ? "00" : number < 100 ? "0" : "") + number;
        return (maker.initialized == null
                        ? maker.digits(2)
                        : 1_000_000 + Math.floorMod(maker.initialized.hashCode(), 1_000_000))
                + own;
    }

    /** Main has the number 1 and the k-th thread object of main k + 1; 0 for all others. */
    int numberIfOfMain() {
        return equals(MAIN) ? 1 : MAIN.equals(maker) ? number + 1 : 0;
    }
}
