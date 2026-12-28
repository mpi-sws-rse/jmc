package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The names of the threads of one pool, {@code pool-n-thread-m} as in the JDK.
 *
 * <p>The number of the pool is made as that of a thread (see {@link JmcTaskName#digits}): main's
 * first pool is {@code pool-1}.
 *
 * <p>Which worker of JMC takes a task is left to the JVM, so a worker has no name of its own; it gets
 * one with each task. A fixed pool of the JDK starts a new thread for each of its first tasks, so
 * these get the numbers from 1 in the order in which they are submitted. If one task submits them all,
 * or if the pool has one thread, the numbers are those of the JDK and the same in every repetition. A
 * later task gets the first number that is free, where the JDK can use any. The use of such a name is
 * noted as a limit of the check.
 */
final class JmcPoolNames {

    /** The name that the calling worker has now. */
    private static final ThreadLocal<JmcThreadName> OF_WORKER = new ThreadLocal<>();

    private final String prefix;
    private final int size;
    private final boolean fixed;
    private final boolean hasFactory;
    private final boolean madeByMain;

    /** The names of this execution, the thread m at m - 1. */
    private final List<JmcThreadName> names = new ArrayList<>();

    private final Set<JmcThreadName> used = new HashSet<>();
    private long generation = -1;
    private Long submitter;
    private boolean severalSubmit;

    /**
     * Names a new pool.
     *
     * @param size the number of threads
     * @param fixed whether the JDK's pool starts a new thread for each of the first {@code size} tasks
     * @param hasFactory whether the program gives the pool a thread factory
     */
    JmcPoolNames(int size, boolean fixed, boolean hasFactory) {
        JmcTaskName pool = JmcTaskName.ofNewPool();
        this.prefix = "pool-" + (pool == null ? "0" : pool.digits(1)) + "-thread-";
        this.madeByMain = pool != null && pool.isMadeByMain();
        this.size = size;
        this.fixed = fixed;
        this.hasFactory = hasFactory;
    }

    /** The name of the calling thread if it is a worker that runs a task, else null. */
    static JmcThreadName ofWorker() {
        return OF_WORKER.get();
    }

    /** Called by a task that submits one, before a worker can take it. */
    synchronized void submitted() {
        if (generation != Generation.current()) {
            generation = Generation.current();
            names.clear();
            used.clear();
            submitter = null;
            severalSubmit = false;
        }
        Long task = JmcRuntime.currentTask();
        if (submitter == null) {
            submitter = task;
        } else if (!severalSubmit && !submitter.equals(task)) {
            severalSubmit = true;
            names.forEach(name -> name.limit(limit(true)));
        }
    }

    private String limit(boolean first) {
        if (hasFactory) {
            return JmcThreadName.FACTORY_LIMIT;
        }
        boolean known = size == 1 || fixed && first && !severalSubmit;
        return madeByMain && known ? null : JmcThreadName.POOL_LIMIT;
    }

    /**
     * Names the calling worker, which starts a task.
     *
     * @param execution the generation of the task; one of an earlier execution gets no name
     */
    synchronized void start(long execution) {
        if (execution != generation) {
            return;
        }
        boolean first = names.size() < size;
        if (first) {
            names.add(new JmcThreadName(prefix + (names.size() + 1)));
        }
        JmcThreadName name =
                first
                        ? names.get(names.size() - 1)
                        : names.stream().filter(n -> !used.contains(n)).findFirst().orElseThrow();
        used.add(name);
        name.attach(Thread.currentThread(), limit(first));
        OF_WORKER.set(name);
    }

    /** Takes the name from the calling worker, whose task has ended. */
    synchronized void end() {
        JmcThreadName name = OF_WORKER.get();
        if (name != null) {
            OF_WORKER.remove();
            name.detach();
            used.remove(name);
        }
    }
}
