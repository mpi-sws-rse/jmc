package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.function.Supplier;

/**
 * The name of a thread in one execution: of a {@link JmcThread}, of main, or of a thread of a pool
 * (see {@link JmcPoolNames}).
 *
 * <p>Reading and setting a name is no event, so no strategy explores the two orders of such calls.
 * An event only for the calls after the first {@code setName} would not do: in the other order the
 * call that reads comes before that {@code setName} and would have no event. What a check does not
 * cover because of this is noted when the program uses the name.
 *
 * <p>The methods are synchronized: a worker of a pool takes its name before its task has the turn.
 */
final class JmcThreadName {

    /** What a check does not cover that reads a name that the program has not given. */
    static final String NUMBER_LIMIT =
            "Thread.getName() of a thread that the program has not named, or of a pool's thread: the"
                    + " name has the JDK's form, Thread-N or pool-N-thread-M, but its numbers can"
                    + " differ from the JDK's, and other numbers are not explored. This holds also for"
                    + " a pool with a ThreadFactory, which JMC does not call. If a pool has several"
                    + " threads, M can differ when a strategy repeats an execution.";

    /** What a check does not cover in which one task sets a name that another one uses. */
    static final String SET_LIMIT =
            "Thread.setName() on a thread whose name another task reads or sets: these calls are no"
                    + " events, so behaviour that needs another order of them can be missed.";

    private static JmcThreadName main;
    private static long generation = -1;

    /** The thread that has the name now; null for main, whose thread is the checker's. */
    private Thread thread;

    /** What {@code Thread.currentThread()} gives in main or in a thread of a pool; null before the first call. */
    private JmcThread object;

    /** The name while there is no thread. */
    private String name;

    /** The name if the program has not given one; null for main, whose name is always the same. */
    private final String generated;

    /** The task that has created the thread; null if that is not known, and for main and a pool's thread. */
    private final Long creator;

    /** The task that runs the thread; null for main and for a pool's thread. */
    private final Long own;

    private boolean started;

    /** The last task that has used the name, or null. */
    private Long user;

    private boolean usedByTwo;
    private boolean set;

    /**
     * Whether a use is not ordered with those of the creator before the start: any use by a third task,
     * and a set after the start.
     */
    private boolean unordered;

    /** Creates the name of a new thread, which it has now. */
    JmcThreadName(Thread thread, Long creator, Long own) {
        this.thread = thread;
        this.generated = thread.getName();
        this.creator = creator;
        this.own = own;
    }

    /** Creates the name of a running thread, which has been generated. */
    JmcThreadName(String name) {
        this(name, name);
    }

    private JmcThreadName(String name, String generated) {
        this.name = name;
        this.generated = generated;
        this.creator = null;
        this.own = null;
        this.started = true;
    }

    /**
     * The name of a thread that JMC has not created. Each call makes a new object, so who else has used the
     * name is not known, and every set is noted.
     */
    static JmcThreadName ofUnknown(Thread thread) {
        JmcThreadName name = new JmcThreadName(thread, null, null);
        name.usedByTwo = true;
        name.unordered = true;
        return name;
    }

    /** The name of main in this execution. */
    static synchronized JmcThreadName ofMain() {
        if (generation != Generation.current()) {
            generation = Generation.current();
            main = new JmcThreadName("main", (String) null);
        }
        return main;
    }

    /** The object by which the program knows main or a thread of a pool, made at the first call. */
    synchronized JmcThread object(Supplier<JmcThread> maker) {
        if (object == null) {
            object = maker.get();
        }
        return object;
    }

    /** The name, for JMC itself. */
    synchronized String current() {
        return thread == null ? name : thread.getName();
    }

    /** The name, for the program. */
    synchronized String get() {
        String current = current();
        if (current.equals(generated)) {
            CheckLimits.note(NUMBER_LIMIT);
        }
        use(false);
        return current;
    }

    /** Sets the name, for the program. */
    synchronized void set(String name) {
        this.name = name;
        if (thread != null) {
            thread.setName(name);
        }
        use(true);
    }

    /**
     * Called before the thread starts, or is given to a pool. A start by another task than the
     * creator can come before what the creator does here.
     */
    synchronized void started(Long by) {
        started = true;
        unordered |= !by.equals(creator);
    }

    /**
     * Notes the limit if two tasks use the name and one of them sets it, in whatever order. It is not
     * noted if the creator sets the name and then starts the thread, and after that only these two read
     * it. A third task can have the thread object before the name is set.
     */
    private void use(boolean sets) {
        if (!JmcRefusal.inACheck()) {
            return;
        }
        Long task;
        try {
            task = JmcRuntime.currentTask();
        } catch (HaltExecutionException e) {
            return; // no task runs, for example in a handler of uncaught exceptions
        }
        unordered |= started && sets || !task.equals(creator) && !task.equals(own);
        usedByTwo |= user != null && !user.equals(task);
        user = task;
        set |= sets;
        if (set && usedByTwo && unordered) {
            CheckLimits.note(SET_LIMIT);
        }
    }

    /** Gives the name to a worker that starts a task. */
    synchronized void attach(Thread worker) {
        worker.setName(name);
        thread = worker;
    }

    /** Takes the name from the worker, which keeps no name of its own. */
    synchronized void detach() {
        name = thread.getName();
        thread = null;
    }
}
