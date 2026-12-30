package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.MpThread;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Finds the plain threads of the program in a cutoff run: threads that are neither processes nor of the tool. A cutoff
 * run has no agent, so the start of such a thread raises no event. It is seen by comparing the live threads with those
 * that lived when the run began.
 *
 * <p>{@link #find} is to be called when every process thread has ended, so whatever then lives and was not there before
 * is of the tool ({@link #ofTheTool}), of the JVM, or a plain thread of the program.
 *
 * <p><b>Not seen:</b> a thread that starts and ends between two calls of {@link #find}; work given to a thread that
 * lived before the run, for example of a pool made earlier; a virtual thread, unless it brought the first carrier
 * thread of this JVM and the processes are no virtual threads; a thread that the program puts into the JVM's own thread
 * group. The first two are seen by {@link RunControl} if they call JMC before the verdict is decided.
 *
 * <p>A pool that lived before the run and adds a thread during it counts as a plain thread of the program: the run is
 * then inconclusive, never wrong. So do threads of the JDK in other groups than the JVM's own that begin during the run:
 * those of RMI and JMX when a monitoring tool connects, the delay thread of {@code CompletableFuture} (a time limit such
 * as {@code orTimeout}), the common pool of {@code ForkJoinPool}, and a pool of a test runner that grows.
 */
final class PlainThreads {

    private final ThreadMXBean bean = ManagementFactory.getThreadMXBean();
    /** The threads that are not of the program, or lived before the run; the check thread and the caller of the run. */
    private final Set<Thread> known = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Long> knownIds = new HashSet<>();

    /** Notes the threads that live now. */
    PlainThreads() {
        Thread.getAllStackTraces().keySet().forEach(this::ofTheTool);
    }

    /** Notes a thread of the tool; to be called before the thread is started. */
    synchronized void ofTheTool(Thread t) {
        known.add(t);
        knownIds.add(t.getId());
    }

    /**
     * Looks for a plain thread by the ids of the live threads, which needs no stop of the JVM; for use after each
     * iteration. A subclass of {@code Thread} that gives itself the id of another thread is not seen here, but by
     * {@link #find}.
     *
     * @return a live plain thread of the program, or {@code null} if there is none
     */
    synchronized Thread findByIds() {
        return findByIds(Set.of(), t -> false);
    }

    /** As {@link #findByIds()}, without the threads of the {@code ids} and those that are {@code excepted}. */
    synchronized Thread findByIds(Set<Long> ids, Predicate<Thread> excepted) {
        for (long id : bean.getAllThreadIds()) {
            if (!knownIds.contains(id) && !ids.contains(id)) {
                return find(excepted);
            }
        }
        return null;
    }

    /**
     * Looks for a plain thread among all live threads. The threads are read once: one that a plain thread starts after
     * that is not seen, if the latter has ended when it is looked at.
     *
     * @return a live plain thread of the program, or {@code null} if there is none
     */
    synchronized Thread find() {
        return find(t -> false);
    }

    /** As {@link #find()}, without the threads that are {@code excepted}. */
    synchronized Thread find(Predicate<Thread> excepted) {
        // Not by the thread groups: their monitors can be held by the program for ever.
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (known.contains(t) || excepted.test(t)) {
                continue;
            }
            if (ofTheJvm(t)) {
                ofTheTool(t);
            } else if (t.isAlive()) {
                return t;
            }
        }
        return null;
    }

    /**
     * Whether a thread that began during the run is one of the JVM: it is in the system group, as the thread of an
     * attached tool, or of a class internal to the JDK, as the cleaner and the threads that carry virtual ones.
     */
    private static boolean ofTheJvm(Thread t) {
        String name = t.getClass().getName();
        if (name.equals("jdk.internal.misc.CarrierThread")) {
            return Boolean.getBoolean(MpThread.VIRTUAL_THREADS_PROPERTY);
        }
        if (t.getClass().getClassLoader() == null && name.startsWith("jdk.internal.")) {
            return true;
        }
        ThreadGroup group = t.getThreadGroup();
        // null: the thread has ended
        return group != null && group.getParent() == null;
    }
}
