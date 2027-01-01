package org.mpi_sws.jmc.runtime;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

import java.lang.invoke.MethodType;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.Stack;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Ends a check whose program reaches a call that JMC does not model.
 *
 * <p>The same holds for an event that the strategy cannot handle, for example a message under the
 * strategy trust: see {@link #recorded}.
 *
 * <p>A call that is not modelled would run without the scheduling strategy, and the check would miss
 * executions or report failures that do not exist. The agent puts a call to {@link #refuse} before
 * it. The refusal is recorded and thrown: the exception ends the task, and the record ends the check,
 * because the program can catch the exception, or a future can keep it. The checker asks for the
 * record at the end of every iteration.
 *
 * <p>Outside a check no call is refused here; what needs the scheduler is refused there by {@link
 * JmcRuntime#refuseOutside}. A thread left over from an earlier iteration is ended.
 *
 * <p>A class that the agent could not instrument is loaded as the compiler wrote it, and its code
 * runs without the scheduling strategy as well. The agent reports it with {@link
 * #classNotInstrumented}, and from then on every check and replay of this JVM is refused, whether
 * the class was loaded before the check or during it, and whichever program is checked: the record
 * does not say which programs use the class. A class that the agent leaves out on purpose (out of
 * its packages, an enum, a class with a finalizer, a class marked to be ignored) is not reported.
 * The record is in this class as the checker loads it: a second copy of this class in another
 * class loader has its own record.
 *
 * <p>The same holds for a class outside the agent's packages that uses a static field of a class
 * inside them while the agent manages static initialization: its access has no call that runs the
 * initializer, so it can read the field before the initializer has run in an execution. The agent
 * reports it with {@link #outsideClassUsesStatic}. A class outside the packages that extends a
 * class inside them with static state has no call that initializes that superclass either; the
 * agent reports it with {@link #outsideSubclassOfStatics} or {@link #outsideSubclassOfUnread}.
 *
 * <p>Limits. As the runtime, this serves one check at a time. The check ends with the iteration, so
 * not at all if the program catches the exception and then runs for ever. A class whose static
 * initialiser is refused stays unusable in this JVM, also for a later check.
 * A thread of the program whose event is still being delivered after the limit of the reset (1 s) is
 * left over: a refusal of that event is not recorded, and the runtime logs that the wait has ended.
 */
public final class JmcRefusal {

    private static final Logger LOGGER = LogManager.getLogger(JmcRefusal.class);

    /**
     * A refusal. It has no exception that the program can reach and change.
     *
     * @param message the text the check ends with
     * @param event the type of the refused event, or {@code null} for a call
     * @param by who has refused the event, or {@code null} for a call
     */
    private record Refusal(String message, JmcRuntimeEvent.Type event, String by) {}

    /** One check or replay and its first refusal. */
    private static final class Run {
        final AtomicReference<Refusal> refused = new AtomicReference<>();
        /** The thread of the check; it runs the main task of the program. */
        final Thread checker = Thread.currentThread();
        /** Since when code that JMC does not control goes on as plain Java, or null. */
        final AtomicReference<Long> plainSince = new AtomicReference<>();
        /** Whether other threads can still run refused code when main has ended. */
        volatile boolean leavesWork;
        /** Stands for every lock in code that goes on as plain Java. */
        final ReentrantLock plain = new ReentrantLock();
        /** The generation in which the check began; its executions have this one or a later one. */
        final long began = Generation.current();
    }

    /** The running check, or null. */
    private static volatile Run run;

    /** The first class of this JVM that the agent could not instrument, or null. */
    private static final AtomicReference<String> NOT_INSTRUMENTED = new AtomicReference<>();

    /**
     * The message for the first class outside the agent's packages that uses a managed static
     * field, that extends a class inside them with static state, or that was loaded without
     * being shown to the agent, or null.
     */
    private static final AtomicReference<String> OUTSIDE_USE = new AtomicReference<>();

    /** A class inside the agent's packages that was loaded without being shown to it, or null. */
    private static volatile String notShown;

    private JmcRefusal() {}

    /** Called by the checker when a check or a replay starts. */
    public static void begin() {
        run = new Run();
    }

    /**
     * Called by the checker when a check or a replay has ended. Waits for refused work in the common pool,
     * for at most 1 s: the next check would refuse it again.
     *
     * @return the text of the refusal of that check, or {@code null}; it can have come after {@link #refused}
     */
    public static String end() {
        Run last = run;
        run = null;
        awaitRefusedWork(last);
        return refused(last);
    }

    private static void awaitRefusedWork(Run last) {
        if (last == null || !last.leavesWork || Thread.currentThread() instanceof ForkJoinWorkerThread) {
            return;
        }
        // Not awaitQuiescence, which runs tasks of the pool on this thread.
        for (int i = 0; i < 1000 && !ForkJoinPool.commonPool().isQuiescent(); i++) {
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * The one place where a refusal enters the record of a check. The first one stays. A cutoff run is told before
     * another thread can see the record.
     *
     * @return whether it is the first
     */
    private static boolean enter(Run check, Refusal refusal) {
        if (check == run) {
            org.mpi_sws.jmc.strategies.mp.ApiCallers.noteRefusal(refusal.message());
        }
        return check.refused.compareAndSet(null, refusal);
    }

    /**
     * Tells a cutoff run that JMC cannot answer the calling task, which gets an exception that the program can catch.
     * Nothing is told for a task past its end or a thread of an earlier check. Never throws.
     */
    static void tellTheRun(String message) {
        if (run != null && !Generation.isLeftover() && !JmcRuntime.isPastItsEnd()) {
            org.mpi_sws.jmc.strategies.mp.ApiCallers.noteRefusal(message);
        }
    }

    /**
     * Records that a class is loaded without instrumentation. Called by the agent, on any thread,
     * inside or outside a check; nothing is thrown, because the JVM ignores what a class
     * transformer throws.
     *
     * @param className the name of the class, with dots
     */
    public static void classNotInstrumented(String className) {
        synchronized (NOT_INSTRUMENTED) {
            NOT_INSTRUMENTED.compareAndSet(null, className);
        }
    }

    /**
     * Records that a class inside the agent's packages was loaded without being shown to the
     * agent, so without instrumentation. Called by the agent, on any thread, inside or outside a
     * check; nothing is thrown.
     *
     * @param className the name of the class, with dots
     */
    public static void insideClassLoadedUnseen(String className) {
        synchronized (NOT_INSTRUMENTED) {
            if (NOT_INSTRUMENTED.get() == null) {
                // Before the name: a reader that sees the name sees this as well.
                notShown = className;
                NOT_INSTRUMENTED.set(className);
            }
        }
    }

    /**
     * Records that a class outside the agent's packages extends a class inside them that has
     * a static initializer or a static field that is no constant, while the agent manages
     * static initialization. Where code that is not instrumented makes the first use of such
     * a class in an execution, code of the class can run before the superclass is
     * initialized, or without initializing it. Called by the agent when it scans the class,
     * on any thread, inside or outside a check; nothing is thrown.
     *
     * @param className the name of the class, with dots
     * @param superName the name of the nearest superclass inside the packages that has static
     *     state, with dots
     */
    public static void outsideSubclassOfStatics(String className, String superName) {
        outsideSubclass(className, superName, ", which has a static initializer or static fields");
    }

    /**
     * Records that a class outside the agent's packages extends a class whose class file could
     * not be read, inside the packages or above more superclasses than are followed, while
     * the agent manages static initialization: static state of that superclass cannot be
     * excluded. Called as {@link #outsideSubclassOfStatics}.
     *
     * @param className the name of the class, with dots
     * @param superName the name of the superclass that could not be read, with dots
     */
    public static void outsideSubclassOfUnread(String className, String superName) {
        outsideSubclass(
                className,
                superName,
                ", whose class file could not be read and which may have a static initializer"
                        + " or static fields");
    }

    private static void outsideSubclass(String className, String superName, String what) {
        OUTSIDE_USE.compareAndSet(
                null,
                "not supported: class "
                        + className
                        + ", which is outside the instrumented packages, extends class "
                        + superName
                        + what
                        + "; a use of class "
                        + className
                        + " by code that is not instrumented may run before class "
                        + superName
                        + " is initialized, or without initializing it; this check and every"
                        + " later one in this JVM end without a result, also if they do not"
                        + " use class "
                        + className
                        + "; have class "
                        + className
                        + " instrumented too (instrumentingPackages, and not in"
                        + " excludedPackages)");
    }

    /**
     * Records that a class outside the agent's packages uses a static field of a class inside
     * them, while the agent manages static initialization. Called by the agent when it sees the
     * class, on any thread, inside or outside a check; nothing is thrown.
     *
     * @param className the name of the class that uses the field, with dots
     * @param field the field, as the name of its class, a dot and its name; {@code null} if the
     *     class file could not be read, so that a use cannot be excluded
     */
    public static void outsideClassUsesStatic(String className, String field) {
        String start =
                "not supported: class "
                        + className
                        + ", which is outside the instrumented packages, ";
        OUTSIDE_USE.compareAndSet(
                null,
                field == null
                        ? start
                                + "has a class file that could not be read; it may use a static"
                                + " field that is initialized at its first use in instrumented"
                                + " code only"
                        : start
                                + "uses the static field "
                                + field
                                + ", which is initialized at its first use in instrumented code"
                                + " only; have class "
                                + className
                                + " instrumented too (instrumentingPackages, and not in"
                                + " excludedPackages)");
    }

    /**
     * Records that a class outside the agent's packages was loaded without being shown to the
     * agent, while the agent manages static initialization: what it uses is not known. Called by
     * the agent, on any thread, inside or outside a check; nothing is thrown.
     *
     * @param className the name of the class, with dots
     */
    public static void outsideClassLoadedUnseen(String className) {
        OUTSIDE_USE.compareAndSet(
                null,
                "not supported: class "
                        + className
                        + ", which is outside the instrumented packages, was loaded without being"
                        + " shown to the agent; it may use a static field that is initialized at"
                        + " its first use in instrumented code only. Have the class loaded before"
                        + " the check starts, for example with Class.forName");
    }

    /**
     * Returns the first class of this JVM that the agent could not instrument.
     *
     * @return its name, or {@code null} if there is none
     */
    public static String notInstrumented() {
        return NOT_INSTRUMENTED.get();
    }

    /**
     * The check or replay that is running, as an object that stands for it.
     *
     * @return the object, or {@code null} outside a check
     */
    static Object current() {
        return run;
    }

    /**
     * Whether a generation is one of a check.
     *
     * @param check the check, from {@link #current}
     * @param generation the generation
     * @return whether the check had begun in that generation
     */
    static boolean includes(Object check, long generation) {
        return generation >= ((Run) check).began;
    }

    /**
     * Records that a class outside the agent's packages uses a field of an interface inside them
     * that is not a constant. The JVM initializes such a field once, and the runtime cannot set
     * it again in every execution, whoever reads it.
     *
     * @param className the class outside the packages
     * @param field the field, as the name of its interface, a dot and its name
     */
    public static void outsideClassUsesInterfaceField(String className, String field) {
        OUTSIDE_USE.compareAndSet(
                null,
                "not supported: class "
                        + className
                        + ", which is outside the instrumented packages, uses the static field "
                        + field
                        + " of an interface, which is not a constant and is not set again in"
                        + " every execution; declare the field in a class");
    }

    /**
     * Whether a check or a replay is running.
     *
     * @return {@code true} between {@link #begin} and {@link #end}
     */
    public static boolean inACheck() {
        return run != null;
    }

    /**
     * Refuses a call. For a task that is past its end ({@link JmcRuntime#isPastItsEnd()}) nothing is recorded,
     * and what has stopped it is thrown again.
     * It is recorded after a failed assumption of the task itself: the other tasks go on, and can see that the
     * task does not do what it does in Java after the call.
     *
     * @param name the name of what is not supported
     * @throws JmcUnsupportedFeatureException if a check is running
     */
    public static void refuse(String name) {
        // Read before the test for a thread of an earlier check: the thread then cannot record its
        // refusal in a later check that starts after the test.
        Run current = run;
        if (current == null) {
            return;
        }
        Generation.exitIfLeftover();
        String message = "not supported: " + name;
        if (JmcRuntime.isPastItsEnd()) {
            // Java does not come here. An exception for the call would take the place of what stops the task,
            // and the check would report it.
            JmcRuntime.rethrowIfCutShort();
        } else if (!Generation.isOfAnEarlierOne()) {
            enter(current, new Refusal(message, null, null));
        }
        throw new JmcUnsupportedFeatureException(message);
    }

    /**
     * Whether a thread that JMC does not control can still run code of the program ({@link PlainThreads}). To be
     * asked when the last execution of the check or replay is over and before its result is given; waits up to 1 s
     * for such a thread. A call that it makes in that time is refused as during the check if {@link #end} was not
     * called yet.
     *
     * @return the text of the refusal, or {@code null} if there is no such thread
     */
    public static String plainThreadLeft() {
        String left = PlainThreads.left();
        return left == null
                ? null
                : "not supported: a thread that JMC does not control still runs at the end of the check ("
                        + left
                        + "); what it does later in the program is not seen";
    }

    /**
     * Leaves a thread of JMC out of {@link #plainThreadLeft}. Only for a thread that never runs code of the program.
     *
     * @param t the thread, before its start; what it starts itself is not left out
     * @return the thread
     */
    public static Thread ownThread(Thread t) {
        PlainThreads.leaveOut(t);
        return t;
    }

    /** Ends what {@link #supervise} has begun. */
    public interface Supervision extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Leaves the calling thread out of {@link #plainThreadLeft} until the result is closed: a thread of JMC that waits
     * with a time limit for a check on another thread. It must not run code of the program in that time. If the
     * result is never closed, a thread that is used again later, such as one of a pool, stays left out.
     *
     * @return ends this
     */
    public static Supervision supervise() {
        return PlainThreads.leaveOut(Thread.currentThread())::run;
    }

    /**
     * Refuses an access that a replacement cannot answer outside a check either.
     *
     * @param name the name of what is not supported
     * @throws JmcUnsupportedFeatureException if a check is running
     * @throws UnsupportedOperationException if no check is running
     */
    public static void refuseAlways(String name) {
        refuse(name);
        throw new UnsupportedOperationException(name);
    }

    /** Whether the calling thread runs the check or a task of it; refuses nothing. */
    static boolean isOfTheCheck() {
        Run current = run;
        return current != null && (Thread.currentThread() == current.checker || Generation.isKnownThread());
    }

    /**
     * Refuses a call of the runtime by a thread that runs no task, for example a thread of the JDK or of
     * a library that calls a function of the program. The runtime would take it for the task whose turn
     * it is, and the check would miss executions or report failures that do not exist.
     *
     * <p>The refusal is recorded and logged, but not thrown: the thread goes on as plain Java, as outside a
     * check, so that the program gets what it waits for and the check can end. An exception would leave it
     * waiting for ever in some cases: the JDK's {@code Arrays.parallelSort} does not return if the
     * comparator throws on a thread of the pool. From {@link #MOST_PLAIN_NANOS} after the first such call in the
     * check on, it is thrown.
     *
     * <p>Always recorded, also while the scheduler stops the tasks: the thread is none of them.
     *
     * <p>Limits. The check ends with the refusal only if the thread comes here before the check has
     * ended; for one that comes later see {@link #plainThreadLeft}. The check does not end if the thread waits for ever without an event, or the program for a thread
     * that got the exception. If a library shares work between the calling thread and its own, and
     * the calling thread does all of it, nothing is refused here; for parallel streams see {@link
     * #refuseDividedWork}. A thread that an earlier check has left behind is refused in this one.
     *
     * @return {@code true} if a check is running and the calling thread runs no task, or if the thread is {@linkplain
     *     Generation#isFinishingAnInitializer finishing an initializer}
     * @throws JmcUnsupportedFeatureException if such a thread goes on for too long
     */
    static boolean isUnknownThread() {
        if (Generation.isFinishingAnInitializer()) {
            // Such a thread goes on in the same way, and there is nothing to refuse.
            return true;
        }
        Run current = run;
        Thread caller = Thread.currentThread();
        if (current == null || caller == current.checker || Generation.isKnownThread()) {
            return false;
        }
        String message =
                "not supported: code of the program on a thread that JMC does not control ("
                        + caller.getClass().getName()
                        + " \""
                        + caller.getName()
                        + "\")";
        if (enter(current, new Refusal(message, null, null))) {
            sayNow(message);
        }
        goOnPlainly(current, message);
        return true;
    }

    /** How long code that JMC does not control may go on as plain Java after a refusal: 10 s. */
    private static final long MOST_PLAIN_NANOS = 10_000_000_000L;

    private static void goOnPlainly(Run current, String message) {
        current.leavesWork = true;
        long now = System.nanoTime();
        Long since = current.plainSince.compareAndExchange(null, now);
        if (since != null && now - since > MOST_PLAIN_NANOS) {
            throw new JmcUnsupportedFeatureException(message);
        }
    }

    /**
     * Takes the lock of code that goes on as plain Java, for at most the time that such code has. The wait ends with
     * the check: a thread that the check has stopped may hold the lock for ever.
     *
     * @return the lock
     * @throws JmcUnsupportedFeatureException if the time is up or the check is over
     */
    public static ReentrantLock lockForPlainCode() {
        Run asked = run;
        // The check can have ended since the caller was refused; then nobody shares the lock.
        ReentrantLock lock = asked == null ? new ReentrantLock() : asked.plain;
        long end = System.nanoTime() + MOST_PLAIN_NANOS;
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (lock.tryLock(10, TimeUnit.MILLISECONDS)) {
                        return lock;
                    }
                    if (run != asked) {
                        throw new JmcUnsupportedFeatureException(
                                "not supported: a lock in code that JMC does not control was not free before the check"
                                        + " ended");
                    }
                    if (System.nanoTime() - end < 0) {
                        continue;
                    }
                    throw new JmcUnsupportedFeatureException(
                            "not supported: a lock in code that JMC does not control was not free for "
                                    + TimeUnit.NANOSECONDS.toSeconds(MOST_PLAIN_NANOS)
                                    + " s");
                } catch (InterruptedException e) {
                    // As in Java, an interrupt does not end the wait for a lock.
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * As {@link #lockForPlainCode}, without waiting.
     *
     * @return the lock, or {@code null} if another thread has it
     */
    public static ReentrantLock tryLockForPlainCode() {
        ReentrantLock lock = plainLock();
        return lock.tryLock() ? lock : null;
    }

    private static ReentrantLock plainLock() {
        Run current = run;
        // The check can have ended since the caller was refused; then nobody shares the lock.
        return current == null ? new ReentrantLock() : current.plain;
    }

    /** Logs a refusal when it happens: the program can still wait for ever, and then the check does not end. */
    private static void sayNow(String message) {
        LOGGER.error("{}. The check ends with this refusal once the running execution has ended.", message);
    }

    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** Read at the first event, not before: the program can set the property until it uses the pool. */
    private static final class CommonPool {
        /**
         * Whether the common pool can be without threads for good, because its parallelism is 0: by its
         * property, or by default on one processor. {@code getCommonPoolParallelism} says 1 then.
         */
        static final boolean MAY_HAVE_NO_THREADS =
                Integer.getInteger("java.util.concurrent.ForkJoinPool.common.parallelism", 1) <= 0
                        || Runtime.getRuntime().availableProcessors() == 1;
    }

    /**
     * Refuses an event of a task that runs a part of a parallel stream, or of other work divided by {@link
     * ForkJoinTask}, itself. The thread that starts a parallel stream takes part in the work, and it can
     * happen to do all of it, so that {@link #isUnknownThread} never sees a thread of the pool. The
     * order of the parts then looks fixed, and the check would miss the other ones.
     *
     * <p>The stack of the calling thread is read only if the common pool has threads, or never has any, or
     * if the caller is a thread of such a pool itself, which gives the parts to its own pool. Work that was
     * divided has given a part to the pool before the caller does the first one, and this starts or wakes a
     * thread of that pool, except if the program sets a thread factory that makes none. Work
     * that is too small to be divided stays with the caller in Java too; it is refused only if the pool has
     * threads from other work.
     *
     * <p>The task gets an exception where it runs the first part itself, because it comes back to the caller
     * from there. Later it helps with other parts while it waits, and an exception can get lost there, as
     * for an {@linkplain #isUnknownThread unknown thread}; so it then goes on as plain Java.
     *
     * @param plain whether the task can go on without the event
     * @return {@code true} if the task goes on without the event
     * @throws JmcUnsupportedFeatureException if a check is running and the calling task does such work
     */
    static boolean refuseDividedWork(boolean plain) {
        Run current = run;
        Part part = current == null ? Part.NONE : part();
        if (part == Part.NONE) {
            return false;
        }
        Generation.exitIfLeftover();
        current.leavesWork = true;
        if (!JmcRuntime.isPastItsEnd()
                && enter(current, new Refusal(DIVIDED, null, null))) {
            sayNow(DIVIDED);
        }
        if (part == Part.HELPS && plain) {
            goOnPlainly(current, DIVIDED);
            return true;
        }
        if (JmcRuntime.isPastItsEnd()) {
            // The refusal must not take the place of what stops the task.
            JmcRuntime.rethrowIfCutShort();
        }
        throw new JmcUnsupportedFeatureException(DIVIDED);
    }

    /**
     * Whether the calling task helps with divided work after a refusal, and goes on as plain Java. Before a
     * refusal the stack is not read here.
     */
    static boolean helpsAfterARefusal() {
        Run current = run;
        if (current == null || current.refused.get() == null || part() != Part.HELPS) {
            return false;
        }
        goOnPlainly(current, DIVIDED);
        return true;
    }

    private static final String DIVIDED =
            "not supported: code of the program in a parallel stream or another ForkJoinTask";

    /** What a task does in divided work. */
    private enum Part {
        NONE,
        /** It runs the part that it has begun with. */
        BEGINS,
        /** It waits for the other parts and runs some of them. */
        HELPS
    }

    private static Part part() {
        if (!CommonPool.MAY_HAVE_NO_THREADS
                && ForkJoinPool.commonPool().getPoolSize() == 0
                && !(Thread.currentThread() instanceof ForkJoinWorkerThread)) {
            return Part.NONE;
        }
        // Below the checker, the stack is that of the caller of the check, such as a test in parallel mode.
        return STACK.walk(
                frames -> {
                    boolean divided = false;
                    boolean byPool = false;
                    for (Iterator<StackWalker.StackFrame> all = frames.iterator(); all.hasNext(); ) {
                        Class<?> type = all.next().getDeclaringClass();
                        if (type == JmcModelChecker.class) {
                            break;
                        }
                        divided |= type == ForkJoinTask.class;
                        byPool |= type == ForkJoinPool.class || type.getEnclosingClass() == ForkJoinPool.class;
                    }
                    return !divided ? Part.NONE : byPool ? Part.HELPS : Part.BEGINS;
                });
    }

    /**
     * Records that a strategy refuses an event of the program that it cannot handle. The strategy
     * throws the exception; the record ends the check also if the program catches it. Nothing is
     * recorded for a task that is past its end. A task that a failed assumption has halted counts, as in
     * {@link #refuse}, and so does the next task of its worker: in Java a free worker of the pool could run
     * it. Limit: if the pool has no other worker, that task never runs in Java, and its refusal is reported
     * too.
     *
     * @param refusal the exception that the strategy throws
     * @return {@code refusal}
     */
    public static JmcUnsupportedEventException recorded(JmcUnsupportedEventException refusal) {
        Run current = run;
        if (current != null && !JmcRuntime.isPastItsEnd()) {
            Generation.exitIfLeftover();
            if (!Generation.isOfAnEarlierOne()) {
                enter(current, new Refusal(refusal.getMessage(), refusal.type(), refusal.by()));
            }
        }
        return refusal;
    }

    /**
     * Records a refusal without an exception: the check ends with it after this iteration, whatever
     * else ends the iteration. For a strategy that finds in a scheduling step that it cannot go on. A
     * thread left over from an earlier iteration is ended while a check runs, and nothing is recorded.
     *
     * @param name the name of what is not supported
     */
    public static void record(String name) {
        recordMessage("not supported: " + name);
    }

    /** The number of static initializers of enums that the calling thread is running. */
    private static final ThreadLocal<int[]> ENUM_INITIALIZERS =
            ThreadLocal.withInitial(() -> new int[1]);

    /**
     * Called when the static initializer of an enum begins: what it does to its constants,
     * also through the methods it calls, is done once for the JVM and is not a use of state
     * by an execution.
     */
    public static void enumInitializerBegins() {
        ENUM_INITIALIZERS.get()[0]++;
    }

    /**
     * Called when the static initializer of an enum ends, also with a throwable. Code that
     * follows the first call can throw into the handler that calls this again: the second call
     * changes nothing if no other initializer of an enum runs around this one, and else ends
     * that one early, so that an access made in its rest is reported.
     */
    public static void enumInitializerEnds() {
        int[] depth = ENUM_INITIALIZERS.get();
        if (depth[0] > 0) {
            depth[0]--;
        }
    }

    /**
     * Called before an access to a field of an enum constant that can change, inside the
     * instrumented packages: the check ends as not supported. An enum constant is one object
     * for the whole JVM, so what one execution writes there the next one reads. Not for an
     * access that the static initializer of an enum makes in the calling thread, and not in a
     * task that is past its end.
     *
     * @param type the name of the enum that declares the field
     * @param field the name of the field
     */
    public static void enumStateUsed(String type, String field) {
        enumState(type, field, "it is not final");
    }

    /**
     * Called after the read of a final field of an enum constant, inside the instrumented
     * packages, with the object that was read: the check ends as not supported if the object
     * can change. These cannot: no object, a {@code String}, an object of a class that wraps a
     * primitive type, an enum constant, a {@code Class}, an object of exactly one of some
     * classes of the JDK such as {@code BigDecimal} and {@code Duration}, a lambda without
     * captured variables, and an unmodifiable collection or map of the JDK that holds only
     * such objects.
     *
     * @param value the object that was read
     * @param type the name of the enum that declares the field
     * @param field the name of the field
     */
    public static void enumStateRead(Object value, String type, String field) {
        String why = whyState(value);
        if (why != null) {
            enumState(type, field, why);
        }
    }

    /**
     * To be called after a field was read by reflection, with the value that was read. Like
     * every refusal, it ends a thread that an earlier execution left behind with that thread's
     * exit, and else throws nothing. The
     * check ends as not supported if the field is state of an enum that can change. The field
     * counts if an enum, or the class of an enum constant, that the bootstrap loader did not
     * load declares it, and it is neither a constant nor added by a compiler. One that is not
     * final is such state; a final one if the value is an object that can change.
     *
     * @param field the field that was read
     * @param value the value that was read, a primitive one in its wrapper
     */
    public static void enumFieldRead(java.lang.reflect.Field field, Object value) {
        if (!isOfEnum(field)) {
            return;
        }
        boolean ofClass = java.lang.reflect.Modifier.isStatic(field.getModifiers());
        String type = field.getDeclaringClass().getName();
        if (!java.lang.reflect.Modifier.isFinal(field.getModifiers())) {
            enumState(type, field.getName(), "it is not final", ofClass);
            return;
        }
        String why = whyState(value);
        if (why != null) {
            enumState(type, field.getName(), why, ofClass);
        }
    }

    /**
     * To be called for a field that is written by reflection: the check ends as not supported
     * if an enum, or the class of an enum constant, that the bootstrap loader did not load
     * declares the field, and it is neither a constant nor added by a compiler. A caller that
     * calls it before the write refuses a write that then fails too; one that calls it after
     * the write refuses nothing if the write throws.
     *
     * @param field the field that is written
     */
    public static void enumFieldWritten(java.lang.reflect.Field field) {
        if (isOfEnum(field)) {
            boolean isFinal = java.lang.reflect.Modifier.isFinal(field.getModifiers());
            enumState(
                    field.getDeclaringClass().getName(),
                    field.getName(),
                    isFinal ? "it is written by reflection" : "it is not final",
                    java.lang.reflect.Modifier.isStatic(field.getModifiers()));
        }
    }

    private static boolean isOfEnum(java.lang.reflect.Field field) {
        Class<?> declaring = field.getDeclaringClass();
        return Enum.class.isAssignableFrom(declaring)
                && declaring != Enum.class
                && declaring.getClassLoader() != null
                && !field.isEnumConstant()
                && !field.isSynthetic();
    }

    /** Why an object in a final field is state, or {@code null} if it is none or nothing counts. */
    private static String whyState(Object value) {
        Run current = run;
        if (current == null
                || current.refused.get() != null
                || ENUM_INITIALIZERS.get()[0] != 0
                || isValue(value, 0)) {
            return null;
        }
        // The class of a lambda has a number and an address after its name that differ
        // from one JVM to the next.
        String name = value.getClass().getTypeName();
        int lambda = name.indexOf("$$Lambda");
        int cut = lambda >= 0 ? lambda : name.indexOf('/');
        return "it holds "
                + (lambda >= 0 ? "a lambda of class " : "an object of class ")
                + (cut < 0 ? name : name.substring(0, cut))
                + ", which can change";
    }

    /**
     * Called before an access to a final field of an enum constant whose type is one of the
     * JDK's for threads, locks, atomic values, executors or concurrent collections, or its
     * vector or stack, inside the instrumented packages: the check ends as not supported.
     *
     * @param type the name of the enum that declares the field
     * @param field the name of the field
     * @param fieldType the name of the type of the field
     */
    public static void enumStateOfType(String type, String field, String fieldType) {
        enumState(type, field, "its type " + fieldType + " can be changed");
    }

    /** Classes of the JDK whose objects cannot change; an object of a subclass can. */
    private static final java.util.Set<String> IMMUTABLE =
            java.util.Set.of(
                    "java.math.BigInteger",
                    "java.math.BigDecimal",
                    "java.time.Duration",
                    "java.time.Instant",
                    "java.time.LocalDate",
                    "java.time.LocalTime",
                    "java.time.LocalDateTime",
                    "java.time.Period",
                    "java.time.ZoneOffset",
                    "java.util.regex.Pattern",
                    "java.util.UUID",
                    "java.util.Locale",
                    "java.net.URI");

    /**
     * Whether an object of a class has nothing that can change: a logger, or a class that
     * declares no instance field and inherits none, and that has no class of the JDK above it
     * but {@code Object}. An {@code Object} serves as a lock or a mark and counts as state.
     */
    private static final ClassValue<Boolean> WITHOUT_STATE =
            new ClassValue<>() {
                @Override
                protected Boolean computeValue(Class<?> type) {
                    if (type == Object.class || type.isArray()) {
                        return false;
                    }
                    if (OutsideStatics.isLogger(type)) {
                        return true;
                    }
                    try {
                        for (Class<?> c = type; c != Object.class; c = c.getSuperclass()) {
                            // A class of the JDK can hide its fields from this question.
                            if (c.getClassLoader() == null) {
                                return false;
                            }
                            for (java.lang.reflect.Field field : c.getDeclaredFields()) {
                                if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                                    return false;
                                }
                            }
                        }
                        return true;
                    } catch (LinkageError | RuntimeException e) {
                        // The type of a field is missing, for example: taken as state.
                        return false;
                    }
                }
            };

    private static boolean isValue(Object value, int depth) {
        if (value == null
                || value instanceof String
                || value instanceof Number && value.getClass().getName().startsWith("java.lang.")
                || value instanceof Boolean
                || value instanceof Character
                || value instanceof Enum
                || value instanceof Class) {
            return true;
        }
        Class<?> c = value.getClass();
        if (IMMUTABLE.contains(c.getName()) && c.getClassLoader() == null) {
            return true;
        }
        if (c.isHidden() && c.isSynthetic() && c.getDeclaredFields().length == 0) {
            return true;
        }
        if (WITHOUT_STATE.get(c)) {
            return true;
        }
        if (depth >= 4 || !c.getName().startsWith("java.util.ImmutableCollections$")) {
            return false;
        }
        if (value instanceof java.util.Map) {
            // Only here is an entry looked into: elsewhere an entry can be changed itself.
            for (java.util.Map.Entry<?, ?> entry : ((java.util.Map<?, ?>) value).entrySet()) {
                if (!isValue(entry.getKey(), depth + 1)
                        || !isValue(entry.getValue(), depth + 1)) {
                    return false;
                }
            }
            return true;
        }
        if (value instanceof java.util.Collection) {
            for (Object part : (java.util.Collection<?>) value) {
                if (!isValue(part, depth + 1)) {
                    return false;
                }
            }
            return true;
        }
        // An iterator of such a collection, for example, has a position.
        return false;
    }

    private static void enumState(String type, String field, String why) {
        enumState(type, field, why, false);
    }

    private static void enumState(String type, String field, String why, boolean ofClass) {
        Run current = run;
        if (current != null
                && current.refused.get() == null
                && ENUM_INITIALIZERS.get()[0] == 0
                && !JmcRuntime.isPastItsEnd()) {
            record(
                    "enum "
                            + type
                            + (ofClass ? " has the static field " : " has the field ")
                            + field
                            + " that can change ("
                            + why
                            + (ofClass
                                    ? "): a static field of an enum is not set again"
                                    : "): an enum constant is not created again")
                            + " in every execution, so a change in one execution is seen by the"
                            + " next");
        }
    }

    /**
     * Called before an access to a static field of an enum that is not final, inside the
     * instrumented packages: the check ends as not supported.
     *
     * @param type the name of the enum that declares the field
     * @param field the name of the field
     */
    public static void enumStaticUsed(String type, String field) {
        enumState(type, field, "it is not final", true);
    }

    /**
     * Called before an access to a final static field of an enum whose type is one of the JDK's
     * for threads, locks, atomic values, executors or concurrent collections, or its vector or
     * stack.
     *
     * @param type the name of the enum that declares the field
     * @param field the name of the field
     * @param fieldType the name of the type of the field
     */
    public static void enumStaticOfType(String type, String field, String fieldType) {
        enumState(type, field, "its type " + fieldType + " can be changed", true);
    }

    /**
     * Called after the read of a final static field of an enum, with the object that was read:
     * the check ends as not supported if the object can change, as for a field of a constant.
     *
     * @param value the object that was read
     * @param type the name of the enum that declares the field
     * @param field the name of the field
     */
    public static void enumStaticRead(Object value, String type, String field) {
        String why = whyState(value);
        if (why != null) {
            enumState(type, field, why, true);
        }
    }

    /**
     * Like {@link #record}, for a check that cannot go on for another reason than an operation that
     * is not supported.
     *
     * @param message the whole message
     */
    public static void recordMessage(String message) {
        // Read before the test for a thread of an earlier check, as in refuse.
        Run current = run;
        if (current != null) {
            Generation.exitIfLeftover();
            if (!Generation.isOfAnEarlierOne()) {
                enter(current, new Refusal(message, null, null));
            }
        }
    }

    /**
     * Refuses a wait with a time limit; a limit of 0 is none.
     *
     * @param millis the limit
     * @param name the name of the call
     * @throws JmcUnsupportedFeatureException if there is a limit and a check is running
     */
    public static void refuseIfTimed(long millis, String name) {
        if (millis != 0) {
            refuse(name);
        }
    }

    /**
     * Refuses a call if one of its arguments asks for what JMC does not model.
     *
     * @param asked the argument
     * @param name the name of the call
     */
    public static void refuseIf(boolean asked, String name) {
        if (asked) {
            refuse(name);
        }
    }

    /**
     * Refuses a call to an interface of {@code java.util.concurrent}, or to a list, map, read-write lock or
     * thread pool that a library may have made, unless it runs code of the program, or of one of JMC's
     * replacements that model the method. A class of the program can inherit the method from a class of
     * {@code java.util.concurrent}; the call is refused then.
     *
     * @param object the object of the call; {@code null} is left to the call
     * @param modelled whether the replacements model the method
     * @param method the name of the method
     * @param descriptor the descriptor of the method
     * @param name the name of the call
     * @throws JmcUnsupportedFeatureException if the call is refused and a check is running
     */
    public static void refuseUnlessOfProgram(
            Object object, boolean modelled, String method, String descriptor, String name) {
        if (run == null || object == null) {
            return;
        }
        Class<?> type = object.getClass();
        Origin origin = ORIGIN.get(type);
        if ((origin == Origin.JDK || origin == Origin.REPLACEMENT && !modelled)
                && !isDeclaredByProgram(type, method, descriptor)) {
            refuse(name);
        }
    }

    /**
     * Refuses to wrap a collection that JMC replaces in a synchronized one of the JDK. The wrapper
     * calls the collection while it holds a monitor that JMC does not see. JMC can switch the thread
     * in that call, and the next thread that waits for the monitor would stop the check for ever.
     *
     * @param object the collection
     * @param name the name of the call
     * @throws JmcUnsupportedFeatureException if JMC, or a class of the program that extends one of
     *     JMC's, implements the collection and a check is running
     */
    public static void refuseReplacement(Object object, String name) {
        if (run != null && object != null && ORIGIN.get(object.getClass()) == Origin.REPLACEMENT) {
            refuse(name + " of a collection that JMC replaces");
        }
    }

    /**
     * Refuses an object of a class that JMC replaces, if a library made it. The program would use it
     * as one of the replacement and fail with a {@code ClassCastException}, which only ends the thread.
     *
     * @param object the object, or {@code null}
     * @param replacement JMC's class
     * @param replaced the class that it replaces
     * @param source where the object comes from
     * @return the object
     * @throws JmcUnsupportedFeatureException if the object is of the replaced class only and a check
     *     is running
     */
    public static Object refuseUnlessReplacement(
            Object object, Class<?> replacement, Class<?> replaced, String source) {
        if (replaced.isInstance(object) && !replacement.isInstance(object)) {
            refuse("a " + replaced.getTypeName() + " that JMC did not make, from " + source);
        }
        return object;
    }

    /**
     * The classes of the JDK that JMC replaces, that can be extended, and whose objects a call can reach
     * through an interface or a class of {@code java.util.concurrent}, or as a vector. A subclass whose
     * superclass is not JMC's runs the JDK's code, on threads or locks that JMC does not control.
     */
    private static final Set<Class<?>> EXTENSIBLE =
            Set.of(
                    ThreadPoolExecutor.class,
                    ScheduledThreadPoolExecutor.class,
                    FutureTask.class,
                    ReentrantLock.class,
                    ReentrantReadWriteLock.class,
                    ReentrantReadWriteLock.ReadLock.class,
                    ReentrantReadWriteLock.WriteLock.class,
                    ConcurrentSkipListMap.class,
                    ConcurrentHashMap.class,
                    CopyOnWriteArrayList.class,
                    Vector.class,
                    Stack.class);

    /** The classes of the JDK that JMC replaces and whose objects a library can make. */
    private static final List<Class<?>> REPLACED =
            List.of(
                    Thread.class,
                    ReentrantLock.class,
                    AtomicBoolean.class,
                    AtomicInteger.class,
                    AtomicLong.class,
                    AtomicReference.class,
                    AtomicReferenceArray.class,
                    AtomicStampedReference.class,
                    ExecutorService.class,
                    CopyOnWriteArrayList.class,
                    ConcurrentSkipListMap.class,
                    ReentrantReadWriteLock.class,
                    ConcurrentHashMap.class,
                    Future.class);

    /**
     * Refuses a store of an object that JMC did not make in an array of the replacement. The
     * exception of the JVM would only end the thread.
     *
     * @param e the exception of the store
     * @param source where the program made the store or the call that made it
     * @return {@code e}, if the program would get it without JMC too, or if no check is running
     * @throws JmcUnsupportedFeatureException if JMC is the reason for the exception
     */
    public static ArrayStoreException refuseStore(ArrayStoreException e, String source) {
        String message = e.getMessage();
        if (message == null) {
            // Compiled code that has thrown often throws an exception without a message.
            refuse("an ArrayStoreException without a message in " + source);
            return e;
        }
        String object = foreignObjectOf(message);
        if (object != null) {
            refuse(object + " that JMC did not make, stored in an array in " + source);
        }
        return e;
    }

    /**
     * The JVM's message is the class of the object, or, for a copy of an array, a sentence that ends
     * with the class of the elements of the target. The sentence does not name the object, so a copy
     * into an array of a replacement is always refused, also if Java throws there too.
     */
    private static String foreignObjectOf(String message) {
        String last = message.substring(message.lastIndexOf(' ') + 1);
        if (!last.equals(message)) {
            // An array in the target is named as by Class.getName: [Lpackage.Name; or [I
            int dimensions = last.lastIndexOf('[') + 1;
            if (dimensions > 0 && !last.endsWith(";")) {
                return null;
            }
            String element =
                    dimensions == 0 ? last : last.substring(dimensions + 1, last.length() - 1);
            for (Class<?> replaced : REPLACED) {
                if (element.equals(REPLACEMENTS + replaced.getSimpleName())) {
                    return "a " + replaced.getName() + "[]".repeat(dimensions);
                }
            }
            return null;
        }
        Class<?> stored = classOf(message);
        if (stored == null) {
            return "an object of the unknown class " + message;
        }
        String dimensions = "";
        for (; stored.isArray(); stored = stored.getComponentType()) {
            dimensions += "[]";
        }
        for (Class<?> c = stored; c != null; c = c.getSuperclass()) {
            if (c.getName().startsWith(REPLACEMENTS)) {
                return null;
            }
        }
        for (Class<?> replaced : REPLACED) {
            if (replaced.isAssignableFrom(stored)) {
                return "a " + replaced.getName() + dimensions;
            }
        }
        return null;
    }

    private static Class<?> classOf(String name) {
        ClassLoader[] loaders = {
            Thread.currentThread().getContextClassLoader(), ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader loader : loaders) {
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // the next one
            }
        }
        return null;
    }

    private static final String REPLACEMENTS = "org.mpi_sws.jmc.api.util.concurrent.Jmc";

    /** Whether the method that an object of the class runs is written in the program. */
    private static boolean isDeclaredByProgram(Class<?> type, String method, String descriptor) {
        if (declaredIn(type) != Origin.PROGRAM || extendsUncontrolled(type)) {
            return false;
        }
        try {
            Class<?>[] parameters =
                    MethodType.fromMethodDescriptorString(descriptor, type.getClassLoader())
                            .parameterArray();
            return declaredIn(type.getMethod(method, parameters).getDeclaringClass())
                    == Origin.PROGRAM;
        } catch (NoSuchMethodException | LinkageError | TypeNotPresentException e) {
            // also if a class named in the declaration of some method does not exist
            return false;
        }
    }

    /**
     * Whether a class extends one that JMC replaces, and not the replacement, such as a class of a
     * library. What it declares itself may still use what it inherits.
     */
    private static boolean extendsUncontrolled(Class<?> type) {
        Class<?> c = type;
        while (c != null && declaredIn(c) == Origin.PROGRAM) {
            c = c.getSuperclass();
        }
        return EXTENSIBLE.contains(c);
    }

    private enum Origin {
        PROGRAM,
        REPLACEMENT,
        JDK
    }

    /** Where the methods come from that a class declares itself. */
    private static Origin declaredIn(Class<?> type) {
        if (type.getName().startsWith("org.mpi_sws.jmc.api.")) {
            return Origin.REPLACEMENT;
        }
        ClassLoader loader = type.getClassLoader();
        return loader == null || loader == ClassLoader.getPlatformClassLoader()
                ? Origin.JDK
                : Origin.PROGRAM;
    }

    /** Where the code of a class comes from: its own, or that of a superclass which it can inherit. */
    private static final ClassValue<Origin> ORIGIN =
            new ClassValue<>() {
                @Override
                protected Origin computeValue(Class<?> type) {
                    Origin own = declaredIn(type);
                    if (own != Origin.PROGRAM) {
                        return own;
                    }
                    Class<?> up = type.getSuperclass();
                    boolean ends =
                            up == null
                                    || up.getClassLoader() == null
                                            && !up.getName().startsWith("java.util.concurrent.")
                                            && !EXTENSIBLE.contains(up);
                    return ends ? Origin.PROGRAM : ORIGIN.get(up);
                }
            };

    /** What runs before the JVM-wide records are read, or {@code null}. */
    private static volatile Runnable beforeRead;

    /**
     * Sets what runs each time before the JVM-wide records are read: a last look of the agent
     * for a class that it has to record. It has to be quick when there is nothing new. The
     * records are read at the end of every execution, also of one that has failed. What the
     * look throws is dropped, and the records are read as they are.
     *
     * @param look what runs
     */
    public static void beforeTheRecordIsRead(Runnable look) {
        beforeRead = look;
    }

    /**
     * The message for a class that is not instrumented, else for a class outside the agent's
     * packages that uses a managed static field, extends a class inside them with static state
     * or was loaded without being shown to the agent, or {@code null} if there is neither.
     */
    private static String notInstrumentedMessage() {
        Runnable first = beforeRead;
        if (first != null) {
            try {
                first.run();
            } catch (Throwable e) {
                // The look is code of the agent; a failure there must not replace the result.
            }
        }
        String className = NOT_INSTRUMENTED.get();
        if (className == null) {
            return OUTSIDE_USE.get();
        }
        return className.equals(notShown)
                ? "not supported: class "
                        + className
                        + " was loaded without being shown to the agent and is not instrumented"
                : "not supported: class " + className + " could not be instrumented";
    }

    /**
     * Returns the refusal of the running check: a class that could not be instrumented, a class
     * outside the agent's packages that uses a managed static field or extends a class inside
     * them with static state, or else the first refused call. The class comes first because
     * code that runs without the strategy can be the cause of anything else the check sees.
     *
     * @return its message, or {@code null} if there is none
     */
    public static String refused() {
        return refused(run);
    }

    private static String refused(Run current) {
        if (current == null) {
            return null;
        }
        String notInstrumented = notInstrumentedMessage();
        if (notInstrumented != null) {
            return notInstrumented;
        }
        Refusal first = current.refused.get();
        return first == null ? null : first.message();
    }

    /**
     * Throws the refusal of the running check, if there is one.
     *
     * @throws JmcUnsupportedFeatureException the refusal
     */
    public static void throwIfRefused() {
        Run current = run;
        if (current == null) {
            return;
        }
        String notInstrumented = notInstrumentedMessage();
        if (notInstrumented != null) {
            throw new JmcUnsupportedFeatureException(notInstrumented);
        }
        Refusal first = current.refused.get();
        if (first == null) {
            return;
        }
        if (first.event() == null) {
            throw new JmcUnsupportedFeatureException(first.message());
        }
        throw new JmcUnsupportedFeatureException(
                first.message(), new JmcUnsupportedEventException(first.event(), first.by()));
    }
}
