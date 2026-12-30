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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mpi_sws.jmc.api.mp.MpThread;

/**
 * The threads that JMC does not control and that can still run code of the program when a check ends. JMC refuses
 * a call of such a thread that comes during the check. One that comes later is not seen, although in Java it
 * belongs to the program: the thread is only slow. So a check does not pass while such a thread is left, whoever
 * has started it and when.
 *
 * <p>Left out are the threads of the JVM, of the test engine and of JMC ({@link #leaveOut}). A thread at rest does not
 * count either: one that waits without a time limit, and a worker of a pool that waits for its next task. Only another
 * thread can make it go on, and that one counts. Three waits are no rest, because no thread that counts ends them:
 * the one for the end of a process, the one for a {@code ReferenceQueue}, and that of a virtual thread for a socket. A
 * thread that was just woken still looks as if it were at rest, so each has to be at rest for {@link #REST_NANOS}, in
 * every look of that time.
 *
 * <p>A look counts only if no thread was started during it: otherwise one that ends could have handed its work to one
 * that the look does not contain.
 *
 * <p>Limits. Not seen are: a woken thread that the operating system does not run for {@link #REST_NANOS}; threads that
 * wake each other in turn, if each look meets all of them waiting; what the program has given to a thread of the JVM
 * (the action of a {@code Cleaner}, a finalizer, an action for the end of a process), and a thread that waits for such an
 * action, for example for {@code Process.onExit()}: nothing shows whose it is; and code of the program that the
 * test engine runs on a thread of its own ({@code assertTimeoutPreemptively}).
 */
final class PlainThreads {

    /** How long {@link #left} waits for the threads to end or to come to rest: 1 s. */
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(1);

    /** The time between two looks: 1 ms, and 5 ms if there can be virtual threads, which need a dump. */
    private static final long POLL_NANOS =
            TimeUnit.MILLISECONDS.toNanos(Runtime.version().feature() < 21 ? 1 : 5);

    /** How long a thread has to be at rest: 20 ms. */
    private static final long REST_NANOS = TimeUnit.MILLISECONDS.toNanos(20);

    /** The packages of the test engines; their threads run other tests or none. */
    private static final List<String> ENGINES =
            List.of("org.junit.", "org.gradle.", "worker.org.gradle.", "org.apache.maven.", "com.intellij.");

    /** The names of threads of the test engines (JUnit, Maven Surefire) that can have only frames of the JDK. */
    private static final List<String> ENGINE_NAMES = List.of("junit-jupiter-timeout-watcher", "surefire-forkedjvm-");

    /** The threads of JMC that never run code of the program, or not at present. */
    private static final List<WeakReference<Thread>> OWN = new CopyOnWriteArrayList<>();

    /** The class of the threads that run the virtual ones. */
    private static final String CARRIER = "jdk.internal.misc.CarrierThread";

    /** What a look at a thread, or at all, tells; the later one counts more. */
    enum Look {
        LEFT_OUT,
        AT_REST,
        GOES_ON
    }

    private PlainThreads() {}

    /**
     * Leaves out one thread of JMC. What that thread starts is not left out.
     *
     * @return ends this
     */
    static Runnable leaveOut(Thread t) {
        OWN.removeIf(r -> r.get() == null);
        WeakReference<Thread> mark = new WeakReference<>(t);
        OWN.add(mark);
        return () -> OWN.remove(mark);
    }

    /**
     * Waits until no thread can go on, for at most 1 s.
     *
     * @return what still can, or {@code null}
     */
    static String left() {
        Thread caller = Thread.currentThread();
        if (caller.getThreadGroup() == null || !caller.getThreadGroup().getName().equals("VirtualThreads")) {
            return left(caller);
        }
        // The caller must not run during a dump of the threads (see VirtualThreads).
        // Stays if the look ends with an exception or an error.
        String[] left = {"the look for such threads has failed"};
        Thread looks =
                new Thread(
                        () -> {
                            try {
                                left[0] = left(caller);
                            } catch (Throwable t) {
                                left[0] = "the look for such threads has failed: " + t;
                            }
                        },
                        "jmc-looks-for-threads");
        looks.setDaemon(true);
        looks.start();
        boolean interrupted = false;
        while (true) {
            try {
                looks.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            caller.interrupt();
        }
        return left[0];
    }

    private static String left(Thread caller) {
        long end = System.nanoTime() + WAIT_NANOS;
        long restSince = -1;
        int dumps = 0;
        boolean interrupted = false;
        try {
            while (true) {
                String[] goesOn = new String[1];
                Look look = lookAtAll(goesOn);
                long now = System.nanoTime();
                if (look == Look.GOES_ON) {
                    restSince = -1;
                    dumps = 0;
                } else {
                    if (restSince == -1) {
                        restSince = now;
                    }
                    if (look == Look.LEFT_OUT || now - restSince >= REST_NANOS) {
                        if (Runtime.version().feature() < 21) {
                            return null;
                        }
                        boolean mayBeVirtual = look == Look.AT_REST;
                        long started = started();
                        look = VirtualThreads.look(caller, goesOn);
                        dumps++;
                        if (look != Look.GOES_ON) {
                            Look after = lookAtAll(goesOn);
                            if (after == Look.GOES_ON) {
                                look = after;
                            } else if (started() != started) {
                                goesOn[0] = STARTED;
                                look = Look.GOES_ON;
                            } else if (dumps == 2 || !mayBeVirtual && after == Look.LEFT_OUT) {
                                // One dump can miss a virtual thread that another one starts during it.
                                return null;
                            }
                        }
                        if (look == Look.GOES_ON) {
                            restSince = -1;
                            dumps = 0;
                        }
                    }
                }
                if (look == Look.GOES_ON && now - end >= 0) {
                    return goesOn[0];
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

    private static final String STARTED = "threads are started all the time";

    /** How many threads the JVM has started, without the virtual ones. */
    private static long started() {
        return ManagementFactory.getThreadMXBean().getTotalStartedThreadCount();
    }

    /** Looks at all threads but the virtual ones. */
    private static Look lookAtAll(String[] goesOn) {
        long started = started();
        Look all = Look.LEFT_OUT;
        for (Thread t : living()) {
            if (t == null) {
                break;
            }
            Look look = lookAt(t);
            if (look == Look.GOES_ON) {
                goesOn[0] =
                        t.getClass().getName().equals(CARRIER)
                                ? "virtual thread on \"" + t.getName() + "\""
                                : t.getThreadGroup() == null ? STARTED : describe(t);
                return look;
            }
            if (look == Look.AT_REST) {
                all = look;
            }
        }
        if (started() != started) {
            goesOn[0] = STARTED;
            return Look.GOES_ON;
        }
        return all;
    }

    /** The class and the name of the thread, and the code that it was started with if that is not of the JDK. */
    private static String describe(Thread t) {
        StackTraceElement[] stack = t.getStackTrace();
        String code = "";
        for (int i = stack.length - 1; i >= 0 && code.isEmpty(); i--) {
            if (!isOfTheJdk(stack[i])) {
                String name = stack[i].getClassName();
                int lambda = name.indexOf("$$Lambda");
                code =
                        " in "
                                + (lambda >= 0
                                        ? name.substring(0, lambda)
                                        : name + "." + stack[i].getMethodName());
            }
        }
        return t.getClass().getName()
                + " \"" + t.getName() + "\"" + code
                + (isWokenByTheJvm(stack) ? ", which waits for a process or for the garbage collector" : "");
    }

    private static boolean isOfTheJdk(StackTraceElement frame) {
        String module = frame.getModuleName();
        return module != null && (module.startsWith("java.") || module.startsWith("jdk."));
    }

    private static Look lookAt(Thread t) {
        if (t == Thread.currentThread() || t instanceof GenerationCarrier || t instanceof MpThread) {
            return Look.LEFT_OUT;
        }
        for (WeakReference<Thread> own : OWN) {
            if (own.get() == t) {
                return Look.LEFT_OUT;
            }
        }
        ThreadGroup group = t.getThreadGroup();
        if (group == null) {
            // Ended since the array was made: the next look tells what it has started.
            return Look.GOES_ON;
        }
        if (group.getParent() == null
                || group.getParent().getParent() == null && group.getName().equals("InnocuousThreadGroup")) {
            // Of the JVM.
            return Look.LEFT_OUT;
        }
        if (t.getClass().getName().equals(CARRIER)) {
            // There is no dump while a virtual thread runs: the one of Java 25.0.1 can crash the JVM then.
            ForkJoinPool carriers = ((ForkJoinWorkerThread) t).getPool();
            return carriers.getActiveThreadCount() > 0 || carriers.hasQueuedSubmissions()
                    ? Look.GOES_ON
                    : Look.AT_REST;
        }
        Thread.State state = t.getState();
        StackTraceElement[] stack = t.getStackTrace();
        if (isOfTheEngine(t.getName(), stack) || stack.length == 0 && t.getName().equals("DestroyJavaVM")) {
            return Look.LEFT_OUT;
        }
        if (state == Thread.State.WAITING) {
            return isWokenByTheJvm(stack) ? Look.GOES_ON : Look.AT_REST;
        }
        if (state == Thread.State.TIMED_WAITING && isIdleWorker(stack)) {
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

    /**
     * Whether the thread belongs to a test engine: the code that it was started with does. A thread of a library that
     * is in a call of the engine at present does not.
     */
    private static boolean isOfTheEngine(String name, StackTraceElement[] stack) {
        for (int i = stack.length - 1; i >= 0; i--) {
            if (!isOfTheJdk(stack[i])) {
                return ENGINES.stream().anyMatch(stack[i].getClassName()::startsWith);
            }
        }
        return ENGINE_NAMES.stream().anyMatch(name::startsWith);
    }

    /** Whether the thread waits for the end of a process or for the garbage collector. */
    private static boolean isWokenByTheJvm(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            if (List.of("java.lang.ProcessImpl", "java.lang.Process", "java.lang.ref.ReferenceQueue")
                    .contains(frame.getClassName())) {
                return true;
            }
        }
        return false;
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
    static final class VirtualThreads {

        /** The first line of a thread; the state is there from Java 25 on, or so. */
        private static final Pattern FIRST =
                Pattern.compile("#(\\d+) \"(.*)\"( virtual)?(?: ([A-Z_]+) \\S+)?");

        private VirtualThreads() {}

        private static Look look(Thread caller, String[] goesOn) {
            if ("false".equalsIgnoreCase(System.getProperty("jdk.trackAllThreads"))) {
                goesOn[0] = "a virtual thread cannot be excluded with -Djdk.trackAllThreads=false";
                return Look.GOES_ON;
            }
            try {
                return look(dump(), caller.getId(), goesOn);
            } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError e) {
                Throwable cause = e instanceof InvocationTargetException ? e.getCause() : e;
                goesOn[0] = "a virtual thread cannot be excluded: " + cause;
                return Look.GOES_ON;
            }
        }

        /**
         * Looks at a dump. A thread begins with a line such as {@code #22 "name" virtual}, and its other lines are
         * indented. In a dump with any other line a virtual thread cannot be excluded.
         *
         * @param self the id of the thread that asks
         */
        static Look look(String dump, long self, String[] goesOn) {
            int at = dump.indexOf("\n#") + 1;
            if (at == 0) {
                goesOn[0] = "a virtual thread cannot be excluded: the dump of the threads has none";
                return Look.GOES_ON;
            }
            Look all = Look.LEFT_OUT;
            Matcher first = null;
            StringBuilder stack = new StringBuilder();
            for (String line : (dump.substring(at) + "\n#").split("\\R")) {
                if (line.isBlank() || line.startsWith(" ")) {
                    stack.append(line).append('\n');
                    continue;
                }
                if (first != null) {
                    Look look = first.group(3) == null ? Look.LEFT_OUT : lookAt(first, stack.toString(), self);
                    if (look == Look.GOES_ON) {
                        goesOn[0] = "virtual thread #" + first.group(1) + " \"" + first.group(2) + "\"";
                        return look;
                    }
                    if (look == Look.AT_REST) {
                        all = look;
                    }
                }
                if (line.equals("#")) {
                    break;
                }
                first = FIRST.matcher(line);
                stack.setLength(0);
                if (!first.matches()) {
                    goesOn[0] = "a virtual thread cannot be excluded: the dump of the threads has an unknown line: " + line;
                    return Look.GOES_ON;
                }
            }
            return all;
        }

        private static Look lookAt(Matcher first, String stack, long self) {
            // The JVM polls sockets with a virtual thread of its own from Java 22 on, or so.
            if (Long.parseLong(first.group(1)) == self
                    || stack.contains("org.mpi_sws.jmc.api.mp.MpThread.run(")
                    || stack.contains("java.base/sun.nio.ch.Poller.subPollerLoop(")) {
                return Look.LEFT_OUT;
            }
            String state = first.group(4);
            boolean waits = state == null ? stack.contains("java.lang.VirtualThread.park(") : state.equals("WAITING");
            // The network, the end of a process or the garbage collector makes the last ones go on.
            return waits
                            && !stack.isBlank()
                            && !stack.contains("sun.nio.ch.")
                            && !stack.contains("java.lang.Process.")
                            && !stack.contains("java.lang.ProcessImpl.")
                            && !stack.contains("java.lang.ref.ReferenceQueue.")
                    ? Look.AT_REST
                    : Look.GOES_ON;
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
