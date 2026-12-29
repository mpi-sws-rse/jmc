package org.mpi_sws.jmc.api.util.concurrent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The names of the threads of one pool, {@code pool-n-thread-m} as in the JDK. The number of the pool
 * is made as that of a thread (see {@link JmcTaskName#digits}): main's first pool is {@code pool-1}.
 *
 * <p>Which worker of JMC takes a task is left to the JVM, so a worker has no name of its own; it gets
 * one with each task. The first tasks get the numbers from 1, as in a fixed pool of the JDK; a later
 * one gets the first number that is free. So these numbers follow from the order in which tasks are
 * submitted and end, and can differ in a repetition only if that order does.
 */
final class JmcPoolNames {

    /** The name that the calling worker has now. */
    private static final ThreadLocal<JmcThreadName> OF_WORKER = new ThreadLocal<>();

    private final String prefix;
    private final int size;

    /** The names of this execution, the thread m at m - 1. */
    private final List<JmcThreadName> names = new ArrayList<>();

    private final Set<JmcThreadName> used = new HashSet<>();
    private long generation = -1;

    /**
     * Names a new pool.
     *
     * @param size the number of threads
     */
    JmcPoolNames(int size) {
        JmcTaskName pool = JmcTaskName.ofNewPool();
        this.prefix = "pool-" + (pool == null ? "0" : pool.digits(1)) + "-thread-";
        this.size = size;
    }

    /** The name of the calling thread if it is a worker that runs a task, else null. */
    static JmcThreadName ofWorker() {
        return OF_WORKER.get();
    }

    /**
     * Names the calling worker, which starts a task.
     *
     * @param execution the generation of the task; one of an earlier execution gets no name
     */
    synchronized void start(long execution) {
        if (execution < generation) {
            return;
        }
        if (execution > generation) {
            generation = execution;
            names.clear();
            used.clear();
        }
        JmcThreadName name;
        if (names.size() < size) {
            name = new JmcThreadName(prefix + (names.size() + 1));
            names.add(name);
        } else {
            name = names.stream().filter(n -> !used.contains(n)).findFirst().orElseThrow();
        }
        used.add(name);
        name.attach(Thread.currentThread());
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
