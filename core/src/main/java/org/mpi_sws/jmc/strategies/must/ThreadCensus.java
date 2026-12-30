package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.MpThread;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Finds plain threads that the program has started during a check of {@code must}: live threads that did not live when
 * the census was made, are not of the JVM, and are no {@link MpThread}, whose creation raises an event. To be made
 * after the check has started its own threads and before code of the program runs, that is, by main in the first
 * iteration.
 *
 * <p>Not seen: a thread that starts and ends between two looks, work given to a thread that lived before, and a virtual
 * thread. A thread that the JDK or a test runner starts meanwhile, for example for a pool, counts as one of the
 * program.
 */
public final class ThreadCensus {

    private final PlainThreads threads = new PlainThreads();
    /** The threads of the processes that may still live. */
    private final Set<Thread> processes = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Notes the calling thread as that of a process; only so that {@link #findQuickly} is quick. */
    public synchronized void process() {
        processes.add(Thread.currentThread());
    }

    /**
     * Looks for a plain thread by the ids of the live threads; for use after each iteration.
     *
     * @return the name of one, or {@code null} if there is none
     */
    public synchronized String findQuickly() {
        processes.removeIf(t -> !t.isAlive());
        Set<Long> ids = new HashSet<>();
        processes.forEach(t -> ids.add(t.getId()));
        return name(threads.findByIds(ids, t -> t instanceof MpThread));
    }

    /**
     * Looks for a plain thread among all live threads; for use at the end of a check.
     *
     * @return the name of one, or {@code null} if there is none
     */
    public synchronized String find() {
        return name(threads.find(t -> t instanceof MpThread));
    }

    private static String name(Thread t) {
        return t == null ? null : t.getName();
    }
}
