package org.mpi_sws.jmc.runtime;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.PlatformManagedObject;
import java.lang.management.ThreadInfo;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.management.JMException;
import javax.management.ObjectName;
import org.mpi_sws.jmc.api.mp.MpThread;

/**
 * The threads that JMC does not control and that can still run code of the program when a check ends. JMC refuses
 * a call of such a thread that comes during the check. One that comes later is not seen, although in Java it
 * belongs to the program: the thread is only slow. So a check does not pass while such a thread is left, whoever
 * has started it and when.
 *
 * <p>Left out are the threads of the JVM while they run no code of others, those of the test engine and of JMC ({@link
 * #leaveOut}), and those that the user vouches for ({@link #VOUCHED}). A thread at rest does not count either: one that
 * waits without a time limit, and a worker of a pool that waits for its next task. Only another thread can make it go on,
 * and that one counts; a worker whose time ends without a task runs no code of the program. Three waits are no rest,
 * because no thread that counts ends them: the one for the end of a process, the one for a {@code ReferenceQueue}, and
 * that of a virtual thread for a socket.
 *
 * <p>All threads have to be at rest at one time, not one after the other: threads that wake each other in turn could be
 * met waiting each time. So there are several looks, and between the first and the last one each thread has to stay in one
 * and the same wait; the JVM counts the waits of each. No thread may be started in that time either. What is left is a
 * woken thread that sleeps again at once for a lock inside the JVM, in every look.
 *
 * <p>A thread that was woken and has no processor yet still looks to Java as if it waited. On Linux the kernel tells the
 * two apart ({@link Sleepers}), whatever the load is. Elsewhere there is only the time of the looks, {@link #REST_NANOS}.
 *
 * <p>Limits. Not seen are: elsewhere than on Linux, a woken thread that the operating system does not run for {@link
 * #REST_NANOS}; and what waits for the garbage collector on a thread of the JVM, that is a finalizer or the action of a
 * {@code Cleaner} that has not begun yet: no interface of the JVM lists them.
 */
final class PlainThreads {

    /** How long {@link #left} waits for the threads to end or to come to rest: 1 s. */
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(1);

    /** The time between two looks: 1 ms, and 5 ms if there can be virtual threads, which need a dump. */
    private static final long POLL_NANOS =
            TimeUnit.MILLISECONDS.toNanos(Runtime.version().feature() < 21 ? 1 : 5);

    /**
     * A system property with the names of threads that the user vouches for, separated by commas: what they still do has
     * nothing to do with the program. A name can end with {@code *}. Each use is a limit of the result.
     */
    static final String VOUCHED = "jmc.threads.vouched";

    /** How long the threads have to be at rest: 20 ms. */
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
        Set<String> vouched = new TreeSet<>();
        String left = left(caller, vouched);
        if (left == null) {
            for (String thread : vouched) {
                CheckLimits.note(
                        "a thread that JMC does not control could still run at the end of the check (" + thread
                                + "); the system property " + VOUCHED + " says that this does not matter");
            }
        }
        return left;
    }

    private static String left(Thread caller, Set<String> vouched) {
        if (caller.getThreadGroup() == null || !caller.getThreadGroup().getName().equals("VirtualThreads")) {
            return new Search(caller, vouched).left();
        }
        // The caller must not run during a dump of the threads (see VirtualThreads).
        String[] left = new String[1];
        Thread looks =
                new Thread(
                        () -> {
                            try {
                                left[0] = new Search(caller, vouched).left();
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

    /** The looks of one call of {@link #left}. */
    private static final class Search {
        private final Thread caller;
        /** The threads that can go on and that the user vouches for. */
        private final Set<String> vouched;
        /** What can go on, after a look that found something. */
        private final String[] goesOn = new String[1];
        private boolean interrupted;

        private Search(Thread caller, Set<String> vouched) {
            this.caller = caller;
            this.vouched = vouched;
        }

        private String left() {
            long end = System.nanoTime() + WAIT_NANOS;
            try {
                while (true) {
                    if (areAtRest()) {
                        return null;
                    }
                    if (System.nanoTime() - end >= 0) {
                        return goesOn[0];
                    }
                    pause();
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void pause() {
            LockSupport.parkNanos(POLL_NANOS);
            interrupted |= Thread.interrupted();
        }

        /**
         * Whether all threads are at rest, in every look of {@link #REST_NANOS} if there are any. There are at least two
         * looks after the first one: the JVM counts a wait only after it has set the state of the thread, so the last look
         * can take a new wait for the old one.
         */
        private boolean areAtRest() {
            vouched.clear();
            long started = started();
            Map<Thread, Long> first = look(null);
            if (first == null) {
                return false;
            }
            long begin = System.nanoTime();
            for (int i = 0; !first.isEmpty() && (i < 2 || System.nanoTime() - begin < REST_NANOS); i++) {
                pause();
                if (look(first) == null) {
                    return false;
                }
            }
            // One dump is enough: a virtual thread needs a carrier, and the look after it tells whether one has run.
            if (Runtime.version().feature() >= 21
                    && (VirtualThreads.goOn(caller, vouched, goesOn) || look(first) == null)) {
                return false;
            }
            if (started() != started) {
                goesOn[0] = STARTED;
                return false;
            }
            return true;
        }

        /**
         * Looks at all threads but the virtual ones.
         *
         * @param before the result of an earlier look, or {@code null}
         * @return the threads at rest and the number of waits that each has begun, or {@code null} if a thread can go on
         *     or these are not the ones before
         */
        private Map<Thread, Long> look(Map<Thread, Long> before) {
            Map<Thread, Long> rest = new HashMap<>();
            for (Thread t : living()) {
                if (t == null) {
                    break;
                }
                Look look = lookAt(t);
                if (look == Look.LEFT_OUT) {
                    continue;
                }
                boolean carrier = t.getClass().getName().equals(CARRIER);
                if (!carrier && isVouched(t.getName())) {
                    // In no look, because it may wait in one and run in the next. For a virtual thread its own name counts.
                    if (look == Look.GOES_ON) {
                        vouched.add(describe(t));
                    }
                    continue;
                }
                if (look == Look.GOES_ON) {
                    goesOn[0] =
                            carrier
                                    ? "virtual thread on \"" + t.getName() + "\""
                                    : t.getThreadGroup() == null ? STARTED : describe(t);
                    return null;
                }
                // After the state: a wait that began in between counts.
                rest.put(t, waits(t));
            }
            if (before != null && !before.keySet().equals(rest.keySet())) {
                goesOn[0] = STARTED;
                return null;
            }
            for (Map.Entry<Thread, Long> thread : rest.entrySet()) {
                Thread t = thread.getKey();
                if (before != null && !thread.getValue().equals(before.get(t))) {
                    goesOn[0] = describe(t);
                    return null;
                }
                String awake = Sleepers.awake(t);
                if (awake != null) {
                    goesOn[0] = describe(t) + awake;
                    return null;
                }
            }
            return rest;
        }
    }

    /** How many waits the thread has begun, those with a time limit included; -1 if it has ended. */
    private static long waits(Thread t) {
        ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(t.getId());
        return info == null ? -1 : info.getWaitedCount();
    }

    static boolean isVouched(String name) {
        for (String entry : System.getProperty(VOUCHED, "").split(",")) {
            String vouched = entry.trim();
            if (vouched.endsWith("*")
                    ? vouched.length() > 1 && name.startsWith(vouched.substring(0, vouched.length() - 1))
                    : !vouched.isEmpty() && name.equals(vouched)) {
                return true;
            }
        }
        return false;
    }

    private static final String STARTED = "threads are started all the time";

    /** How many threads the JVM has started, without the virtual ones. */
    private static long started() {
        return ManagementFactory.getThreadMXBean().getTotalStartedThreadCount();
    }

    /** The class and the name of the thread, and the code that it was started with if that is not of the JDK. */
    private static String describe(Thread t) {
        StackTraceElement[] stack = t.getStackTrace();
        if (t.getName().startsWith("process reaper")) {
            return "a process that Java code has started or waits for still runs: \"" + t.getName() + "\"";
        }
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
                + (Arrays.stream(stack).anyMatch(PlainThreads::isWokenByTheJvm)
                        ? ", which waits for a process or for the garbage collector"
                        : "");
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
            if (t.getName().startsWith("VirtualThread-unparker")) {
                // It only wakes virtual threads, which a dump shows, and can wait for the time of one that has ended.
                return Look.LEFT_OUT;
            }
            Look look = lookAtOneOfTheJvm(t.getStackTrace());
            if (look != null) {
                return look;
            }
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
        if (stack.length == 0 && t.getName().equals("DestroyJavaVM")) {
            return Look.LEFT_OUT;
        }
        if (isOfTheEngine(t.getName(), stack) && !runsATest(t.getName(), stack)) {
            return Look.LEFT_OUT;
        }
        if (state == Thread.State.WAITING) {
            return Arrays.stream(stack).anyMatch(PlainThreads::isWokenByTheJvm) ? Look.GOES_ON : Look.AT_REST;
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
     * Looks at a thread in a group of the JVM. It can run code of others: a finalizer, or an action for an object, for
     * the end of a process, for a channel or for a file.
     *
     * @return {@code null} if it is a timer, for which the ordinary rules hold: the first user of one can be an action on
     *     such a thread, and the timer then gets the group of that
     */
    static Look lookAtOneOfTheJvm(StackTraceElement[] stack) {
        boolean timer = false;
        boolean channels = false;
        boolean poller = false;
        for (StackTraceElement frame : stack) {
            String type = frame.getClassName();
            if (!isOfTheJdk(frame)
                    || type.startsWith("java.lang.ProcessHandleImpl")
                    || type.startsWith("sun.nio.fs.")) {
                return Look.GOES_ON;
            }
            timer |= TIMERS.stream().anyMatch(type::startsWith);
            channels |= type.startsWith("sun.nio.ch.");
            // It wakes virtual threads, which a dump shows.
            poller |= type.equals("sun.nio.ch.Poller");
        }
        if (channels && !poller) {
            return Look.GOES_ON;
        }
        return timer ? null : Look.LEFT_OUT;
    }

    private static final List<String> TIMERS =
            List.of(
                    "java.util.TimerThread",
                    "java.util.concurrent.DelayScheduler",
                    "java.util.concurrent.ScheduledThreadPoolExecutor$DelayedWorkQueue");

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

    /** Whether the thread is one of JUnit for code with a time limit, and is in that code. */
    private static boolean runsATest(String name, StackTraceElement[] stack) {
        if (!name.startsWith("junit-timeout-thread-")) {
            return false;
        }
        for (StackTraceElement frame : stack) {
            if (!isOfTheJdk(frame)) {
                return ENGINES.stream().noneMatch(frame.getClassName()::startsWith);
            }
        }
        return false;
    }

    /** The classes in which a thread waits for the end of a process or for the garbage collector. */
    private static final List<String> OF_THE_JVM =
            List.of(
                    "java.lang.Process",
                    "java.lang.ProcessImpl",
                    "java.lang.ProcessHandleImpl",
                    "java.lang.ref.ReferenceQueue");

    private static boolean isWokenByTheJvm(StackTraceElement frame) {
        return OF_THE_JVM.contains(frame.getClassName());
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

    /**
     * What Linux says of a thread that waits: whether it sleeps, or was woken and is only without a processor. The number
     * that the kernel gives to a thread is only in a dump of the threads; it is kept, so there are few dumps.
     */
    static final class Sleepers {

        /**
         * The first line of a thread, or the last part of it: the name can have quotes and line breaks. From Java 21 on,
         * or so, the number is in brackets, and a thread that carries a virtual one has it only there.
         */
        private static final Pattern FIRST =
                Pattern.compile(
                        "^.*\" #(\\d+) (?:\\[(\\d+)\\] .*|.* nid=(0x[0-9a-f]+|\\d+)\\b.*)$", Pattern.MULTILINE);

        private static final ObjectName COMMANDS = commands();

        private static final Path TASKS = Path.of("/proc/self/task");

        /** The numbers of the kernel, by the id of the thread; no id is used twice. */
        private static final Map<Long, Long> NUMBERS = new ConcurrentHashMap<>();

        private Sleepers() {}

        /** What to add to the name of the thread if it is awake or that cannot be found out, or {@code null}. */
        private static String awake(Thread t) {
            if (!Files.isDirectory(TASKS) || !ManagementFactory.getPlatformMBeanServer().isRegistered(COMMANDS)) {
                // Not Linux, or a JVM without these dumps: only the time of the looks counts.
                return null;
            }
            Long number = NUMBERS.get(t.getId());
            if (number == null) {
                Map<Long, Long> all = numbers(dump());
                NUMBERS.keySet().retainAll(all.keySet());
                NUMBERS.putAll(all);
                number = all.get(t.getId());
            }
            if (number == null) {
                return UNKNOWN;
            }
            try {
                // The state is the first letter after the name, which is in parentheses and can have some itself.
                String stat = Files.readString(TASKS.resolve(number + "/stat"), StandardCharsets.ISO_8859_1);
                // Any other state than S counts as awake, for example D of a woken thread that waits for the disk.
                return stat.charAt(stat.lastIndexOf(')') + 2) == 'S' ? null : "";
            } catch (IOException | IndexOutOfBoundsException e) {
                // Ended, as the next look at the threads tells, or the numbers are not those of this directory.
                return UNKNOWN;
            }
        }

        private static final String UNKNOWN = ", of which the state in the kernel cannot be found out";

        static Map<Long, Long> numbers(String dump) {
            Map<Long, Long> numbers = new HashMap<>();
            Matcher thread = FIRST.matcher(dump);
            while (thread.find()) {
                String number = thread.group(2) != null ? thread.group(2) : thread.group(3);
                numbers.put(Long.parseLong(thread.group(1)), Long.decode(number));
            }
            return numbers;
        }

        /** A dump as of {@code jcmd Thread.print}; empty if there is none now. */
        private static String dump() {
            try {
                return (String)
                        ManagementFactory.getPlatformMBeanServer()
                                .invoke(
                                        COMMANDS,
                                        "threadPrint",
                                        new Object[] {new String[0]},
                                        new String[] {String[].class.getName()});
            } catch (JMException | RuntimeException e) {
                return "";
            }
        }

        private static ObjectName commands() {
            try {
                return new ObjectName("com.sun.management:type=DiagnosticCommand");
            } catch (JMException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The virtual threads, which only a dump of all threads shows. Reflective: Java 17 has neither. */
    static final class VirtualThreads {

        /** The first line of a thread; the state is there from Java 25 on, or so. */
        private static final Pattern FIRST =
                Pattern.compile("#(\\d+) \"(.*)\"( virtual)?(?: ([A-Z_]+) \\S+)?");

        private VirtualThreads() {}

        private static boolean goOn(Thread caller, Set<String> vouched, String[] goesOn) {
            if ("false".equalsIgnoreCase(System.getProperty("jdk.trackAllThreads"))) {
                goesOn[0] = "a virtual thread cannot be excluded with -Djdk.trackAllThreads=false";
                return true;
            }
            try {
                return goOn(dump(), caller.getId(), vouched, goesOn);
            } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError e) {
                Throwable cause = e instanceof InvocationTargetException ? e.getCause() : e;
                goesOn[0] = "a virtual thread cannot be excluded: " + cause;
                return true;
            }
        }

        /**
         * Looks at a dump. A thread begins with a line such as {@code #22 "name" virtual}, and its other lines are
         * indented. In a dump with any other line a virtual thread cannot be excluded.
         *
         * @param self the id of the thread that asks
         * @param vouched gets the names of the threads that the user vouches for
         */
        static boolean goOn(String dump, long self, Set<String> vouched, String[] goesOn) {
            int at = dump.indexOf("\n#") + 1;
            if (at == 0) {
                goesOn[0] = "a virtual thread cannot be excluded: the dump of the threads has none";
                return true;
            }
            Matcher first = null;
            StringBuilder stack = new StringBuilder();
            for (String line : (dump.substring(at) + "\n#").split("\\R")) {
                if (line.isBlank() || line.startsWith(" ")) {
                    stack.append(line).append('\n');
                    continue;
                }
                if (first != null) {
                    boolean goesOnNow = first.group(3) != null && goesOn(first, stack.toString(), self);
                    if (goesOnNow) {
                        String thread = "virtual thread #" + first.group(1) + " \"" + first.group(2) + "\"";
                        if (!isVouched(first.group(2))) {
                            goesOn[0] = thread;
                            return true;
                        }
                        vouched.add(thread);
                    }
                }
                if (line.equals("#")) {
                    break;
                }
                first = FIRST.matcher(line);
                stack.setLength(0);
                if (!first.matches()) {
                    goesOn[0] = "a virtual thread cannot be excluded: the dump of the threads has an unknown line: " + line;
                    return true;
                }
            }
            return false;
        }

        private static boolean goesOn(Matcher first, String stack, long self) {
            // The JVM polls sockets with a virtual thread of its own from Java 22 on, or so.
            if (Long.parseLong(first.group(1)) == self
                    || stack.contains("org.mpi_sws.jmc.api.mp.MpThread.run(")
                    || stack.contains("java.base/sun.nio.ch.Poller.subPollerLoop(")) {
                return false;
            }
            String state = first.group(4);
            boolean waits = state == null ? stack.contains("java.lang.VirtualThread.park(") : state.equals("WAITING");
            // The network, the end of a process or the garbage collector makes the last ones go on.
            return !waits
                    || stack.isBlank()
                    || stack.contains("sun.nio.ch.")
                    || OF_THE_JVM.stream().anyMatch(type -> stack.contains(type + "."));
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
