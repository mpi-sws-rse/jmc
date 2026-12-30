package org.mpi_sws.jmc.runtime;

import java.security.CodeSource;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.mpi_sws.jmc.api.mp.MpThread;

/**
 * The threads that JMC does not control and that can still run code of the program when a check ends. JMC refuses
 * a call of such a thread that comes during the check. One that comes later is not seen, although in Java it
 * belongs to the program: the thread is only slow. So a check does not pass while such a thread is left.
 *
 * <p>A thread counts if it was made since the check began. An older one counts only if it is in code of the program,
 * that is, neither of the JDK nor of JMC nor of the test engine, and not in a native method: a server that was started
 * before the check waits in one.
 *
 * <p>A thread that cannot go on by itself does not count: one that waits without a time limit, and a worker of a pool
 * that waits for its next task.
 *
 * <p>Limits. Not seen are virtual threads, an older thread that is in no code of the program yet, such as a timer, and
 * what such a thread wakes; and a task that was given to a {@code ThreadPoolExecutor} whose worker has not woken up
 * for it.
 */
final class PlainThreads {

    /** How long {@link #left} waits for the threads to end or to come to rest: 1 s. */
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(1);

    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(1);

    /** The packages of the test engines; their threads run other tests. */
    private static final List<String> ENGINES =
            List.of("org.junit.", "org.gradle.", "worker.org.gradle.", "org.apache.maven.", "com.intellij.");

    /** The threads that lived when the check began, by identity. */
    private final Set<Thread> older = Collections.newSetFromMap(new IdentityHashMap<>());

    PlainThreads() {
        Collections.addAll(older, living());
    }

    /**
     * Waits until no thread is left that counts, for at most 1 s.
     *
     * @return one that is left, or {@code null}
     */
    Thread left() {
        long end = System.nanoTime() + WAIT_NANOS;
        boolean interrupted = false;
        try {
            while (true) {
                Thread found = find();
                if (found == null || System.nanoTime() - end >= 0) {
                    return found;
                }
                LockSupport.parkNanos(POLL_NANOS);
                interrupted |= Thread.interrupted();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private Thread find() {
        for (Thread t : living()) {
            if (t != null && counts(t, older.contains(t))) {
                return t;
            }
        }
        return null;
    }

    private static boolean counts(Thread t, boolean isOlder) {
        if (t == Thread.currentThread() || t instanceof GenerationCarrier || t instanceof MpThread) {
            return false;
        }
        ThreadGroup group = t.getThreadGroup();
        if (group == null || group.getParent() == null) {
            // Ended, or a thread of the JVM itself.
            return false;
        }
        Thread.State state = t.getState();
        if (state == Thread.State.NEW || state == Thread.State.TERMINATED || state == Thread.State.WAITING) {
            return false;
        }
        if (t instanceof ForkJoinWorkerThread) {
            ForkJoinPool pool = ((ForkJoinWorkerThread) t).getPool();
            if (pool.isQuiescent() && !pool.hasQueuedSubmissions()) {
                return false;
            }
        }
        StackTraceElement[] stack = t.getStackTrace();
        if (stack.length == 0 || isIdleWorker(stack)) {
            return false;
        }
        boolean ofTheProgram = false;
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (ENGINES.stream().anyMatch(name::startsWith)) {
                return false;
            }
            ofTheProgram |= isOlder && !ofTheProgram && isOfTheProgram(frame, t);
        }
        // A thread that sleeps or waits with a time limit is in a native method too, but not RUNNABLE.
        return !isOlder || ofTheProgram && !(state == Thread.State.RUNNABLE && stack[0].isNativeMethod());
    }

    /** Whether the worker of a pool waits for a task; one that waits for the time of a delayed task does not. */
    private static boolean isIdleWorker(StackTraceElement[] stack) {
        boolean waits = false;
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (name.startsWith("java.util.concurrent.ScheduledThreadPoolExecutor$DelayedWorkQueue")) {
                return false;
            }
            waits |=
                    name.equals("java.util.concurrent.ThreadPoolExecutor")
                            && frame.getMethodName().equals("getTask");
        }
        return waits;
    }

    private static boolean isOfTheProgram(StackTraceElement frame, Thread t) {
        String module = frame.getModuleName();
        if (module != null && (module.startsWith("java.") || module.startsWith("jdk."))) {
            return false;
        }
        CodeSource own = PlainThreads.class.getProtectionDomain().getCodeSource();
        for (ClassLoader loader : new ClassLoader[] {t.getContextClassLoader(), PlainThreads.class.getClassLoader()}) {
            try {
                Class<?> c = Class.forName(frame.getClassName(), false, loader);
                CodeSource source = c.getProtectionDomain().getCodeSource();
                return own == null || source == null || !own.getLocation().equals(source.getLocation());
            } catch (ClassNotFoundException | LinkageError e) {
                // The next loader; a hidden class is found by none.
            }
        }
        // The class of a lambda, for example; the frame of its body tells.
        return false;
    }

    /** The threads that live; the array can end with {@code null}. */
    private static Thread[] living() {
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        Thread[] threads = new Thread[root.activeCount() + 16];
        int found = root.enumerate(threads);
        while (found == threads.length) {
            threads = new Thread[2 * threads.length];
            found = root.enumerate(threads);
        }
        return threads;
    }
}
