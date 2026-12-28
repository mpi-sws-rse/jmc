package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;

/**
 * The name of a thread in one execution: of a {@link JmcThread}, of main, or of a thread of a pool
 * (see {@link JmcPoolNames}).
 *
 * <p>Reading and setting a name is no event, so no strategy explores the two orders of such calls.
 * An event only for the calls after the first {@code setName} would not do: in the other order the
 * call that reads comes before that {@code setName} and would have no event. What a check does not
 * cover because of this is noted when the program reads or sets the name.
 */
final class JmcThreadName {

    /** What a check does not cover that reads the name of an unnamed thread that main has not made. */
    static final String NUMBER_LIMIT =
            "Thread.getName(): in the JDK the number in the name Thread-N of an unnamed thread depends"
                    + " on the order in which tasks create threads. Here a thread that is not created"
                    + " by main has the same number in every execution; behaviour that needs another"
                    + " one is not covered.";

    /** What a check does not cover that reads the name of a pool's thread. */
    static final String POOL_LIMIT =
            "Thread.getName() in a pool: in the JDK the numbers in the name pool-N-thread-M depend on"
                    + " the order in which tasks create pools and submit to them, and on which free"
                    + " thread takes a task. Behaviour that needs other numbers is not covered, and M"
                    + " can differ when a strategy repeats an execution.";

    /** What a check has to be read with that reads such a name in a pool with a factory. */
    static final String FACTORY_LIMIT =
            "Thread.getName() in a pool with a ThreadFactory: JMC does not call the factory. The name"
                    + " is of the form pool-N-thread-M and not the one that the factory gives.";

    /** What a check does not cover in which one task sets a name that another one uses. */
    static final String SET_LIMIT =
            "Thread.setName() on a started thread whose name another task reads or sets: these calls"
                    + " are no events, so behaviour that needs another order of them can be missed.";

    private static JmcThreadName main;
    private static long generation = -1;

    /** The thread that has the name now; null for main, whose thread is the checker's. */
    private Thread thread;

    /** The name while there is no thread. */
    private String name;

    /** The name that the program has not given, to which the limit belongs. */
    private final String given;

    private String limit;
    private boolean read;

    /** The last task that has used the name since the thread was started, or null. */
    private Long user;

    private boolean usedByOthers;
    private boolean set;

    /**
     * Creates the name that a thread has now.
     *
     * @param thread the thread
     * @param limit what a check does not cover that reads this name, or null
     */
    JmcThreadName(Thread thread, String limit) {
        this(thread.getName());
        this.thread = thread;
        this.limit = limit;
    }

    /** Creates a name without a thread. */
    JmcThreadName(String name) {
        this.name = name;
        this.given = name;
    }

    /** The name of main in this execution. */
    static synchronized JmcThreadName ofMain() {
        if (generation != Generation.current()) {
            generation = Generation.current();
            main = new JmcThreadName("main");
        }
        return main;
    }

    /** The name, for JMC itself. */
    String current() {
        return thread == null ? name : thread.getName();
    }

    /** The name, for the program. */
    String get() {
        String current = current();
        if (current.equals(given)) {
            read = true;
            noteIfRead();
        }
        use(false);
        return current;
    }

    /** Sets the name, for the program. */
    void set(String name) {
        this.name = name;
        if (thread != null) {
            thread.setName(name);
        }
        use(true);
    }

    private void use(boolean sets) {
        boolean started = !(thread instanceof JmcThread) || thread.getState() != Thread.State.NEW;
        if (!started || !JmcRefusal.inACheck()) {
            return;
        }
        Long task;
        try {
            task = JmcRuntime.currentTask();
        } catch (HaltExecutionException e) {
            return; // no task runs, for example in a handler of uncaught exceptions
        }
        usedByOthers |= user != null && !user.equals(task);
        user = task;
        set |= sets;
        if (usedByOthers && set) {
            CheckLimits.note(SET_LIMIT);
        }
    }

    /** Gives the name to a worker that starts a task. */
    void attach(Thread worker, String limit) {
        worker.setName(name);
        thread = worker;
        read = false;
        this.limit = limit;
    }

    /** Takes the name from the worker, which keeps no name of its own. */
    void detach() {
        name = thread.getName();
        thread = null;
    }

    /** Replaces the limit; the current task can have read the name already. */
    void limit(String limit) {
        this.limit = limit;
        noteIfRead();
    }

    private void noteIfRead() {
        if (read && limit != null) {
            CheckLimits.note(limit);
        }
    }
}
