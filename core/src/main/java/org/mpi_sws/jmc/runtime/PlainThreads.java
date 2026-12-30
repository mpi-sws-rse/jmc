package org.mpi_sws.jmc.runtime;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.PlatformManagedObject;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.mpi_sws.jmc.api.mp.MpThread;

/**
 * The threads that JMC does not control and that can still run code of the program when a check ends. JMC refuses
 * a call of such a thread that comes during the check. One that comes later is not seen, although in Java it
 * belongs to the program: the thread is only slow. So a check does not pass while such a thread is left, whoever
 * has started it and when.
 *
 * <p>Left out are the threads of the JVM, of the test engine and of JMC ({@link #leaveOut}). A thread at rest does not
 * count either: one that waits without a time limit, and a worker of a pool that waits for its next task. Only another
 * thread can make it go on, and that one counts. A thread that was just woken still looks as if it were at rest, so
 * each has to be at rest at two looks, {@link #REST_NANOS} apart.
 *
 * <p>Limit: a woken thread that the operating system does not run between the two looks is not seen.
 */
final class PlainThreads {

    /** How long {@link #left} waits for the threads to end or to come to rest: 1 s. */
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(1);

    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(1);

    /** The time between the two looks at a thread at rest: 20 ms. */
    private static final long REST_NANOS = TimeUnit.MILLISECONDS.toNanos(20);

    /** The packages of the test engines; their threads run other tests or none. */
    private static final List<String> ENGINES =
            List.of("org.junit.", "org.gradle.", "worker.org.gradle.", "org.apache.maven.", "com.intellij.");

    /** The thread with which JUnit watches its time limits; its stack does not show JUnit. */
    private static final String JUNIT_TIMER = "junit-jupiter-timeout-watcher";

    /** The threads of JMC that never run code of the program. */
    private static final List<WeakReference<Thread>> OWN = new CopyOnWriteArrayList<>();

    /** What a look at a thread, or at all, tells; the later one counts more. */
    private enum Look {
        LEFT_OUT,
        AT_REST,
        GOES_ON
    }

    private PlainThreads() {}

    /** Leaves out one thread of JMC. What that thread starts is not left out. */
    static void leaveOut(Thread t) {
        OWN.removeIf(r -> r.get() == null);
        OWN.add(new WeakReference<>(t));
    }

    /**
     * Waits until no thread can go on, for at most 1 s.
     *
     * @return the class and the name of one that still can, or {@code null}
     */
    static String left() {
        long end = System.nanoTime() + WAIT_NANOS;
        long restSince = -1;
        boolean interrupted = false;
        try {
            while (true) {
                String[] goesOn = new String[1];
                Look look = lookAtAll(goesOn);
                long now = System.nanoTime();
                if (look == Look.LEFT_OUT) {
                    return null;
                }
                if (look == Look.GOES_ON) {
                    restSince = -1;
                    if (now - end >= 0) {
                        return goesOn[0];
                    }
                } else if (restSince == -1) {
                    restSince = now;
                } else if (now - restSince >= REST_NANOS) {
                    return null;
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

    private static Look lookAtAll(String[] goesOn) {
        Look all = Look.LEFT_OUT;
        boolean virtual = false;
        for (Thread t : living()) {
            if (t == null) {
                break;
            }
            // Both exist only if the JVM has begun to run a virtual thread.
            virtual |=
                    t.getClass().getName().equals("jdk.internal.misc.CarrierThread")
                            || t.getName().equals("VirtualThread-unparker");
            Look look = lookAt(t);
            if (look == Look.GOES_ON) {
                goesOn[0] = t.getClass().getName() + " \"" + t.getName() + "\"";
                return look;
            }
            if (look == Look.AT_REST) {
                all = look;
            }
        }
        if (virtual) {
            Look look = VirtualThreads.look(goesOn);
            return look == Look.LEFT_OUT ? all : look;
        }
        return all;
    }

    private static Look lookAt(Thread t) {
        if (t == Thread.currentThread()
                || t instanceof GenerationCarrier
                || t instanceof MpThread
                || t.getName().equals(JUNIT_TIMER)) {
            return Look.LEFT_OUT;
        }
        for (WeakReference<Thread> own : OWN) {
            if (own.get() == t) {
                return Look.LEFT_OUT;
            }
        }
        ThreadGroup group = t.getThreadGroup();
        if (group == null
                || group.getParent() == null
                || group.getParent().getParent() == null
                        && (group.getName().equals("InnocuousThreadGroup")
                                || group.getName().equals("CarrierThreads"))) {
            // Ended, or a thread of the JVM.
            return Look.LEFT_OUT;
        }
        Thread.State state = t.getState();
        StackTraceElement[] stack = t.getStackTrace();
        for (StackTraceElement frame : stack) {
            if (ENGINES.stream().anyMatch(frame.getClassName()::startsWith)) {
                return Look.LEFT_OUT;
            }
        }
        if (!t.isAlive()) {
            return Look.LEFT_OUT;
        }
        if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING && isIdleWorker(stack)) {
            return Look.AT_REST;
        }
        if (t instanceof ForkJoinWorkerThread) {
            ForkJoinPool pool = ((ForkJoinWorkerThread) t).getPool();
            if (pool.isQuiescent() && !pool.hasQueuedSubmissions()) {
                return Look.AT_REST;
            }
        }
        return Look.GOES_ON;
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

    /** The threads that live, without the virtual ones; the array can end with {@code null}. */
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

    /** The virtual threads, which only a dump of all threads shows. Reflective: Java 17 has neither. */
    private static final class VirtualThreads {

        private static Look look(String[] goesOn) {
            String dump;
            try {
                dump = dump();
            } catch (ReflectiveOperationException | IOException | RuntimeException e) {
                goesOn[0] = "a virtual thread cannot be excluded: " + cause(e);
                return Look.GOES_ON;
            }
            Look all = Look.LEFT_OUT;
            // Each thread begins with a line such as: #22 "name" virtual
            for (String thread : dump.split("\\R(?=#\\d+ \")")) {
                String[] lines = thread.split("\\R", 2);
                if (!lines[0].startsWith("#") || !lines[0].endsWith(" virtual") || lines.length == 1) {
                    continue;
                }
                String stack = lines[1];
                if (stack.isBlank() || stack.contains("org.mpi_sws.jmc.api.mp.MpThread.run(")) {
                    continue;
                }
                if (stack.contains("java.lang.VirtualThread.park(")) {
                    all = Look.AT_REST;
                } else {
                    goesOn[0] = "virtual thread " + lines[0].substring(0, lines[0].length() - " virtual".length());
                    return Look.GOES_ON;
                }
            }
            return all;
        }

        private static String cause(Exception e) {
            return String.valueOf(e instanceof InvocationTargetException ? e.getCause() : e);
        }

        private static String dump() throws ReflectiveOperationException, IOException {
            Class<? extends PlatformManagedObject> type =
                    Class.forName("com.sun.management.HotSpotDiagnosticMXBean")
                            .asSubclass(PlatformManagedObject.class);
            Class<?> format =
                    Class.forName("com.sun.management.HotSpotDiagnosticMXBean$ThreadDumpFormat");
            Method dumpThreads = type.getMethod("dumpThreads", String.class, format);
            Path directory = Files.createTempDirectory("jmc-threads");
            Path file = directory.resolve("threads.txt").toAbsolutePath();
            try {
                dumpThreads.invoke(
                        ManagementFactory.getPlatformMXBean(type),
                        file.toString(),
                        format.getField("TEXT_PLAIN").get(null));
                return Files.readString(file);
            } finally {
                Files.deleteIfExists(file);
                Files.deleteIfExists(directory);
            }
        }
    }
}
