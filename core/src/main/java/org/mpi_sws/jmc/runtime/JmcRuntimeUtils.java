package org.mpi_sws.jmc.runtime;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.ReadValue;
import org.mpi_sws.jmc.strategies.mp.MpAwareStrategy;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;


import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import static org.mpi_sws.jmc.api.JmcObject.handleHashCode;


/**
 * Utility class for JMC runtime operations.
 *
 * <p>This class provides methods to create and manage JMC runtime events, synchronize method
 * execution, and handle thread join operations. It is primarily used for bytecode instrumentation
 * and is not intended for direct use within the codebase.
 *
 * <p>On a leftover thread (see {@link Generation}) the lock entries of the synchronized-method and
 * -block store, {@link #getSyncLock(Object)} and the static-initializer and static-executor
 * registrations throw a {@link LeftoverThreadExit} before they touch the store or the registry; the
 * unlock entries return without effect, so that the instrumented {@code synchronized} handlers rethrow
 * the exit instead of failing again.
 */
public class JmcRuntimeUtils {
    /** Logger used to trace utility operations (static-init invocation, executor registration). */
    private static final Logger LOGGER = LogManager.getLogger(JmcRuntimeUtils.class);

    /**
     * Store of {@link JmcReentrantLock}s backing instrumented {@code synchronized} methods and
     * blocks, keyed by the hash code of the locked instance or class name.
     */
    private static final JmcSyncLocksStore syncMethodLocksStore = new JmcSyncLocksStore();

    // TODO: check if we need to change the type of the list here
    /**
     * Instrumented classes with a non-empty static initializer, in registration order, without
     * those whose initialization is known to have failed.
     */
    private static final List<Class<?>> staticInitializedClassesList = new ArrayList<>();
    /** Names of the registered static-initialized classes, used to deduplicate registrations. */
    private static final Set<String> staticInitializedClasses = ConcurrentHashMap.newKeySet();

    /** Private constructor to prevent instantiation of this utility class. */
    private JmcRuntimeUtils() {
        // Private constructor to prevent instantiation
    }

    /**
     * Reports a symbolic boolean event and returns the concrete boolean decided by the strategy.
     *
     * <p>Emits a {@link JmcRuntimeEvent.Type#SYMBOLIC_EVENT} carrying the given boolean formula and
     * yields; the strategy resumes the task with a {@link PrimitiveValue}. Throws a {@link
     * JmcUnsupportedEventException} if the strategy gives no answer, and a {@link
     * ClassCastException} (from {@link PrimitiveValue#asBoolean()}) if it is not a boolean.
     *
     * @param formula the symbolic boolean formula to evaluate
     * @return the boolean value chosen by the strategy for this formula
     */
    public static boolean SymEvent(JmcBooleanFormula formula) {
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.SYMBOLIC_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("booleanFormula", formula)
                        .build();
        Object result = JmcRuntime.updateEventAndYield(event);
        // If result is not a PrimitiveValue, throw an exception
        if (!(result instanceof PrimitiveValue)) {
            // No answer came back: the strategy does not take this event.
            throw JmcRuntime.unanswered(
                    JmcRuntimeEvent.Type.SYMBOLIC_EVENT,
                    "the strategy (it gave no answer: " + result + ")");
        }
        PrimitiveValue pv = (PrimitiveValue) result;
        // If the PrimitiveValue is not a boolean, an exception will be thrown when calling asBoolean(),
        // which is the expected behavior
        return pv.asBoolean();
    }

    /**
     * Creates a read event for the specified instance, owner, name, and descriptor.
     *
     * <p>This method updates the JMC runtime event and yields control to the scheduler.
     *
     * @param owner the owner of the field
     * @param name the name of the field
     * @param descriptor the descriptor of the field
     * @param instance the instance on which the field is accessed
     */
    public static void readEvent(String owner, String name, String descriptor, Object instance) {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.READ_EVENT).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> var2 = new HashMap<>();
        var2.put("newValue", null);
        var2.put("owner", owner);
        var2.put("name", name);
        var2.put("descriptor", descriptor);
        JmcRuntime.updateEventAndYield(builder.params(var2).param("instance", instance).build());
    }

    /**
     * Whether the agent runs with its {@code readValues} option. Then the scheduling strategy
     * may supply the value of a read, and code that reports reads itself has to take the value
     * from {@link #yieldRead}, and an atomic update is one event ({@link #updateEventWithoutYield}).
     * A strategy that does not know this event gets a read and a write under a lock, as without the
     * option (see {@link SchedulingStrategy#knowsUpdateEvents}). Outside a check there is no strategy
     * that supplies a value.
     *
     * @return whether the option is enabled, an execution is under way, and the strategy knows the event
     *     of an update
     */
    public static boolean readValuesEnabled() {
        if (!Boolean.getBoolean("jmc.agent.readValues") || JmcRuntime.isOutside()) {
            return false;
        }
        SchedulingStrategy strategy = JmcRuntime.strategy();
        return strategy == null || strategy.knowsUpdateEvents();
    }

    /**
     * Creates the event of an operation that reads a field and, depending on the value read,
     * writes it, as one action, without yielding. The event is a read event with two more
     * parameters: {@code updateWrites} tells for the value read whether the operation writes,
     * and {@code updateValue} gives the value it writes. The caller yields with {@link
     * #yieldRead} and performs the write in memory itself, without a write event.
     *
     * @param instance the instance on which the field is accessed
     * @param owner the owner of the field
     * @param name the name of the field
     * @param descriptor the descriptor of the field
     * @param writes whether the operation writes the field when it reads the given value
     * @param newValue the value the operation writes when it reads the given value
     */
    public static void updateEventWithoutYield(
            Object instance,
            String owner,
            String name,
            String descriptor,
            Predicate<Object> writes,
            UnaryOperator<Object> newValue) {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.READ_EVENT).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> params = new HashMap<>();
        params.put("owner", owner);
        params.put("name", name);
        params.put("descriptor", descriptor);
        params.put("instance", instance);
        params.put("updateWrites", writes);
        params.put("updateValue", newValue);
        JmcRuntime.updateEvent(builder.params(params).build());
    }

    /**
     * Yields after a field read and returns the value the read takes.
     *
     * <p>The agent emits this call after a field read when its {@code readValues} option is
     * enabled. If the scheduling strategy resumes the task with a {@link ReadValue}, the read
     * takes the value it carries, which may be {@code null}. Otherwise the read takes the value
     * that was in memory.
     *
     * @param actual the value read from memory, boxed if primitive
     * @return the value the read takes, boxed if primitive
     */
    public static Object yieldRead(Object actual) {
        Object supplied = JmcRuntime.yield();
        if (supplied instanceof ReadValue) {
            return ((ReadValue) supplied).asObject();
        }
        return actual;
    }

    /**
     * Creates a read event for the specified instance, owner, name, and descriptor without
     * yielding.
     *
     * <p>This method updates the JMC runtime event without yielding control to the scheduler.
     *
     * @param instance the instance on which the field is accessed
     * @param owner the owner of the field
     * @param name the name of the field
     * @param descriptor the descriptor of the field
     */
    public static void readEventWithoutYield(
            Object instance, String owner, String name, String descriptor) {
        if (instance == null) {
            StaticInitOrder.used(owner, name, descriptor, false);
            if (descriptor.length() == 1) {
                OutsideStatics.readPrimitive(owner, name);
            }
        }
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.READ_EVENT).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> var2 = new HashMap<>();
        var2.put("owner", owner);
        var2.put("name", name);
        var2.put("descriptor", descriptor);
        var2.put("instance", instance);
        JmcRuntime.updateEvent(builder.params(var2).build());
    }

    /**
     * Creates a write event for the specified value, owner, name, descriptor, and instance without
     * yielding.
     *
     * @param value the new value being written
     * @param owner the owner of the field
     * @param name the name of the field
     * @param descriptor the descriptor of the field
     * @param instance the instance on which the field is accessed
     */
    public static void writeEventWithoutYield(
            Object instance, Object value, String owner, String name, String descriptor) {
        if (instance == null) {
            StaticInitOrder.used(owner, name, descriptor, true);
            OutsideStatics.written(owner, name);
        }
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.WRITE_EVENT).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> var2 = new HashMap<>();
        var2.put("newValue", value);
        var2.put("owner", owner);
        var2.put("name", name);
        var2.put("descriptor", descriptor);
        var2.put("instance", instance);
        JmcRuntime.updateEvent(builder.params(var2).build());
    }

    /**
     * Creates a write event for the specified value, owner, name, descriptor, and instance.
     *
     * <p>This method updates the JMC runtime event and yields control to the scheduler.
     *
     * @param value the new value being written
     * @param owner the owner of the field
     * @param name the name of the field
     * @param descriptor the descriptor of the field
     * @param instance the instance on which the field is accessed
     */
    public static void writeEvent(
            Object value, String owner, String name, String descriptor, Object instance) {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.WRITE_EVENT).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> var2 = new HashMap<>();
        var2.put("newValue", value);
        var2.put("owner", owner);
        var2.put("name", name);
        var2.put("descriptor", descriptor);
        JmcRuntime.updateEventAndYield(builder.params(var2).param("instance", instance).build());
    }

    private static Object helperLockRelatedEvent(
            String owner, String name, Object value, String descriptor,
            Object instance, JmcRuntimeEvent.Type eventType) {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(eventType).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> var2 = new HashMap<>();
        var2.put("owner", owner);
        var2.put("name", name);
        var2.put("value", value);
        var2.put("descriptor", descriptor);
        var2.put("instance", instance);

        return JmcRuntime.updateEventAndYield(builder.params(var2).build());
    }

    /**
     * Creates a lock acquire event for the specified owner, name, value, descriptor, and instance.
     *
     * <p>This method updates the JMC runtime event and yields control to the scheduler.
     *
     * @param owner the owner of the lock
     * @param name the name of the lock
     * @param value the value of the lock
     * @param descriptor the descriptor of the lock
     * @param instance the instance on which the lock is acquired
     */
    public static void fairBlockingLockAcquireEvent(
            String owner, String name, Object value, String descriptor, Object instance) {
        helperLockRelatedEvent(owner, name, value, descriptor,
                instance, JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT);
    }

    /**
     * Reports an attempt to take a lock without waiting and without regard to waiting tasks.
     *
     * <p>Updates the JMC runtime event and yields control to the scheduler; the strategy's
     * answer is the result.
     *
     * @param owner the owner of the lock
     * @param name the name of the lock
     * @param value the value of the lock
     * @param descriptor the descriptor of the lock
     * @param instance the instance of the lock
     * @return whether the lock was taken, as the strategy answered
     * @throws JmcUnsupportedEventException if the strategy gives no answer: it does not take
     *     this event
     */
    public static boolean unfairNonblockingLockAcquireEvent(
            String owner, String name, Object value, String descriptor, Object instance) {

        Object result = helperLockRelatedEvent(owner, name, value, descriptor,
                instance, JmcRuntimeEvent.Type.UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT);
        // If result is not a PrimitiveValue, throw an exception
        if (!(result instanceof PrimitiveValue)) {
            // No answer came back: the strategy does not take this event.
            throw JmcRuntime.unanswered(
                    JmcRuntimeEvent.Type.UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT,
                    "the strategy (it gave no answer: " + result + ")");
        }
        PrimitiveValue pv = (PrimitiveValue) result;
        // If the PrimitiveValue is not a boolean, an exception will be thrown when calling asBoolean(),
        // which is the expected behavior
        return pv.asBoolean();
    }

    /**
     * Reports an attempt to take a fair lock without waiting.
     *
     * <p>Updates the JMC runtime event and yields control to the scheduler; the strategy's
     * answer is the result.
     *
     * @param owner the owner of the lock
     * @param name the name of the lock
     * @param value the value of the lock
     * @param descriptor the descriptor of the lock
     * @param instance the instance of the lock
     * @return whether the lock was taken, as the strategy answered
     * @throws JmcUnsupportedEventException if the strategy gives no answer: it does not take
     *     this event
     */
    public static boolean fairNonblockingLockAcquireEvent(
            String owner, String name, Object value, String descriptor, Object instance) {

        Object result = helperLockRelatedEvent(owner, name, value, descriptor,
                instance, JmcRuntimeEvent.Type.FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT);
        // If result is not a PrimitiveValue, throw an exception
        if (!(result instanceof PrimitiveValue)) {
            // No answer came back: the strategy does not take this event.
            throw JmcRuntime.unanswered(
                    JmcRuntimeEvent.Type.FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT,
                    "the strategy (it gave no answer: " + result + ")");
        }
        PrimitiveValue pv = (PrimitiveValue) result;
        // If the PrimitiveValue is not a boolean, an exception will be thrown when calling asBoolean(),
        // which is the expected behavior
        return pv.asBoolean();
    }

    /**
     * Asks the strategy whether a lock is held by any task.
     *
     * <p>Updates the JMC runtime event and yields control to the scheduler; the strategy's
     * answer is the result.
     *
     * @param owner the owner of the lock
     * @param name the name of the lock
     * @param value the value of the lock
     * @param descriptor the descriptor of the lock
     * @param instance the instance of the lock
     * @return whether the lock is held, as the strategy answered
     * @throws JmcUnsupportedEventException if the strategy gives no answer: it does not take
     *     this event
     */
    public static boolean isLockedEvent(
            String owner, String name, Object value, String descriptor, Object instance) {

        Object result = helperLockRelatedEvent(owner, name, value, descriptor,
                instance, JmcRuntimeEvent.Type.IS_LOCKED_EVENT);
        // If result is not a PrimitiveValue, throw an exception
        if (!(result instanceof PrimitiveValue)) {
            // No answer came back: the strategy does not take this event.
            throw JmcRuntime.unanswered(
                    JmcRuntimeEvent.Type.IS_LOCKED_EVENT,
                    "the strategy (it gave no answer: " + result + ")");
        }
        PrimitiveValue pv = (PrimitiveValue) result;
        // If the PrimitiveValue is not a boolean, an exception will be thrown when calling asBoolean(),
        // which is the expected behavior
        return pv.asBoolean();
    }

    /**
     * Asks the strategy whether the calling task holds a lock.
     *
     * <p>Updates the JMC runtime event and yields control to the scheduler; the strategy's
     * answer is the result.
     *
     * @param owner the owner of the lock
     * @param name the name of the lock
     * @param value the value of the lock
     * @param descriptor the descriptor of the lock
     * @param instance the instance of the lock
     * @return whether the calling task holds the lock, as the strategy answered
     * @throws JmcUnsupportedEventException if the strategy gives no answer: it does not take
     *     this event
     */
    public static boolean isLockOwnerEvent(
            String owner, String name, Object value, String descriptor, Object instance) {

        Object result = helperLockRelatedEvent(owner, name, value, descriptor,
                instance, JmcRuntimeEvent.Type.IS_LOCK_OWNER_EVENT);
        // If result is not a PrimitiveValue, throw an exception
        if (!(result instanceof PrimitiveValue)) {
            // No answer came back: the strategy does not take this event.
            throw JmcRuntime.unanswered(
                    JmcRuntimeEvent.Type.IS_LOCK_OWNER_EVENT,
                    "the strategy (it gave no answer: " + result + ")");
        }
        PrimitiveValue pv = (PrimitiveValue) result;
        // If the PrimitiveValue is not a boolean, an exception will be thrown when calling asBoolean(),
        // which is the expected behavior
        return pv.asBoolean();
    }

    /**
     * Creates a lock acquired event for the specified instance, owner, name, value, descriptor, and
     * new value without yielding.
     *
     * <p>This method updates the JMC runtime event without yielding control to the scheduler.
     *
     * @param instance the instance on which the lock is acquired
     * @param owner the owner of the lock
     * @param name the name of the lock
     * @param value the value of the lock
     * @param descriptor the descriptor of the lock
     * @param newValue the new value after acquiring the lock
     */
    public static void lockAcquiredEventWithoutYield(
            Object instance,
            String owner,
            String name,
            Object value,
            String descriptor,
            Object newValue) {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> var2 = new HashMap<>();
        var2.put("owner", owner);
        var2.put("name", name);
        var2.put("value", value);
        var2.put("newValue", newValue);
        var2.put("descriptor", descriptor);
        JmcRuntime.updateEvent(builder.params(var2).param("instance", instance).build());
    }

    /**
     * Creates a lock release event for the specified instance, owner, name, value, descriptor, and
     * new value.
     *
     * <p>This method updates the JMC runtime event and yields control to the scheduler.
     *
     * @param instance the instance on which the lock is released
     * @param owner the owner of the lock
     * @param name the name of the lock
     * @param value the value of the lock
     * @param descriptor the descriptor of the lock
     * @param newValue the new value after releasing the lock
     */
    public static void lockReleaseEvent(
            Object instance,
            String owner,
            String name,
            Object value,
            String descriptor,
            Object newValue) {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT).taskId(JmcRuntime.currentTask());

        HashMap<String, Object> var2 = new HashMap<>();
        var2.put("owner", owner);
        var2.put("name", name);
        var2.put("value", value);
        var2.put("newValue", newValue);
        var2.put("descriptor", descriptor);
        JmcRuntime.updateEventAndYield(builder.params(var2).param("instance", instance).build());
    }

    /**
     * Joins the specified thread, waiting indefinitely for it to finish.
     *
     * <p>This method updates the JMC runtime event and yields control to the scheduler.
     *
     * <p>Join calls used by the instrumentation to replace existing join calls. Why do these exist?
     * While bytecode instrumentation allows us to change base class, we cannot control the order in
     * which the classes are loaded. So blindly replacing calls to join join1 doesn't work and hence
     * we need to do it at runtime. These calls are added instead of thread.join calls at runtime.
     *
     * @param t the thread to join
     * @throws InterruptedException if the current thread is interrupted while waiting
     */
    public static void join(Thread t) throws InterruptedException {
        join(t, 0L);
    }

    /**
     * Joins the specified thread, waiting for it to finish for a specified time.
     *
     * <p>A time of 0 waits without a limit, as in Java. Another time is refused: JMC has no execution in
     * which it runs out.
     *
     * @param t the thread to join
     * @param millis the maximum time to wait in milliseconds
     * @throws IllegalArgumentException if the time is negative
     * @throws InterruptedException if the current thread is interrupted while waiting
     */
    public static void join(Thread t, long millis) throws InterruptedException {
        JmcThread jmcThread = (JmcThread) t;
        jmcThread.join1(millis);
    }

    /**
     * Joins the specified thread, waiting for it to finish for a specified time and nanoseconds; see
     * {@link #join(Thread, long)}.
     *
     * @param t the thread to join
     * @param millis the maximum time to wait in milliseconds
     * @param nanos additional nanoseconds to wait
     * @throws InterruptedException if the current thread is interrupted while waiting
     * @throws IllegalArgumentException if a time is out of range
     */
    public static void join(Thread t, long millis, int nanos) throws InterruptedException {
        if (millis < 0) {
            throw new IllegalArgumentException("timeout value is negative");
        }
        if (nanos < 0 || nanos > 999999) {
            throw new IllegalArgumentException("nanosecond timeout value out of range");
        }
        if (nanos > 0 && millis < Long.MAX_VALUE) {
            millis++;
        }
        join(t, millis);
    }

    /**
     * Joins the specified thread, waiting for it to finish for a duration. It is refused in a check,
     * for every duration: one that is not positive only asks whether the thread has ended. This holds
     * for a thread that is not started too, because the strategy does not know that the answer depends
     * on the order of the join and the start.
     *
     * @param t the thread to join
     * @param duration the maximum time to wait
     * @return whether the thread has ended
     * @throws InterruptedException if the current thread is interrupted while waiting
     */
    public static boolean join(Thread t, java.time.Duration duration) throws InterruptedException {
        java.util.Objects.requireNonNull(duration);
        JmcRefusal.refuse("java.lang.Thread.join with a time limit");
        if (t.getState() == Thread.State.NEW) {
            throw new IllegalThreadStateException("Thread not started");
        }
        if (duration.compareTo(java.time.Duration.ZERO) > 0) {
            // Rounded up, and the largest long for a duration that does not fit.
            long millis = java.util.concurrent.TimeUnit.MILLISECONDS.convert(duration);
            if (millis < Long.MAX_VALUE && java.time.Duration.ofMillis(millis).compareTo(duration) < 0) {
                millis++;
            }
            ((JmcThread) t).join1(millis);
        }
        return t.getState() == Thread.State.TERMINATED;
    }

    /** The two arguments of {@code join(long, int)} as one, for the instrumented code. */
    public static Object packJoinTime(long millis, int nanos) {
        return new long[] {millis, nanos};
    }

    /** The first argument of {@link #packJoinTime}. */
    public static long joinMillis(Object time) {
        return ((long[]) time)[0];
    }

    /** The second argument of {@link #packJoinTime}. */
    public static int joinNanos(Object time) {
        return (int) ((long[]) time)[1];
    }

    /**
     * Checks if the given object is an instance of {@link JmcThread} and should be instrumented for
     * thread calls.
     *
     * @param t the object to check
     * @return true if the object is an instance of {@link JmcThread}, false otherwise
     */
    public static boolean shouldInstrumentThreadCall(Object t) {
        return JmcThread.class.isAssignableFrom(t.getClass());
    }

    /**
     * Whether the accesses to a final field that another thread can read before it is written are
     * reported. Not outside a check, and not to a strategy that explores messages only: the guard of a
     * receive reads final fields while the runtime handles the event. {@code must} with shared memory explores
     * the accesses to fields and gets them; a guard must not read such a field then, as any other shared one.
     *
     * @return whether they are
     */
    public static boolean reportsFinalFields() {
        if (!JmcRefusal.inACheck()) {
            return false;
        }
        SchedulingStrategy strategy = JmcRuntime.strategy();
        if (strategy instanceof MeasureGraphCoverageStrategy coverage) {
            strategy = coverage.measured();
        }
        if (strategy instanceof TrustedFailures) {
            // It judges the failures of processes that share no memory.
            return false;
        }
        if (strategy instanceof MustStrategy must) {
            return must.exploresFields();
        }
        return strategy != null && !(strategy instanceof MpAwareStrategy);
    }

    /**
     * Refuses a generated method of a record whose constructor gives the object to others before it writes
     * the components: JMC does not see that the method reads them.
     *
     * @param method the name of the method
     */
    public static void refuseEarlyRecord(String method) {
        if (reportsFinalFields()) {
            JmcRefusal.refuse(
                    method
                            + ", generated for a record whose constructor gives the object to others before it"
                            + " writes the components");
        }
    }

    private static final String UNSEEN_WRITES =
            "JMC does not see a write of a field by deserialization: that another thread reads the"
                    + " field before such a write is not covered.";

    /** Called before the program writes fields by deserialization. */
    public static void noteUnseenWrites() {
        if (JmcRefusal.inACheck()) {
            CheckLimits.note(UNSEEN_WRITES);
        }
    }

    // Synchronized method and blocks calls are replaced with calls to
    // These methods which maintains state in a static global instance
    // of `JmcSyncLockStore`.

    // For synchronized methods,
    // 1. Each method start is replaced with a
    //      `try {lock() ... } finally {unlock()}
    // 2. The lock is done using `syncMethodLock`
    // 3. The unlock is done using `syncMethodUnLock`
    // 4. An instance method passes the object, a static one the
    //      Class object, as a block `synchronized (C.class)` does.
    // The lock of a monitor is made when it is first used.

    // For synchronized blocks
    // 1. The block is seen in the bytecode as a try catch with
    //      `MONITORENTER` and `MONITOREXIT`
    // 2. We just replace the enter and exit with lock() and unlock()

    /**
     * Locks the corresponding lock of the given instance.
     *
     * <p>This method acquires a lock on the monitor of the instance.
     *
     * @param instance the instance to lock
     */
    public static void syncMethodLock(Object instance) {
        Generation.exitIfLeftover();
        lockMonitor(instance);
    }

    /**
     * Unlocks the corresponding lock of the given instance.
     *
     * <p>This method releases a lock on the monitor of the instance.
     *
     * @param instance the instance to unlock
     */
    public static void syncMethodUnLock(Object instance) {
        if (JmcReentrantLock.unlockUncontrolled() || Generation.isLeftover()) {
            return;
        }
        leaveMonitor(instance);
    }

    /**
     * Locks the block for the given instance.
     *
     * <p>This method acquires a lock on the monitor of the instance for synchronized blocks.
     *
     * @param instance the instance to lock
     */
    public static void syncBlockLock(Object instance) {
        Generation.exitIfLeftover();
        if (instance == null) {
            JmcRuntime.countStep();
            throw new NullPointerException();
        }
        lockMonitor(instance);
    }

    private static void lockMonitor(Object instance) {
        if (JmcReentrantLock.lockUncontrolled()) {
            return;
        }
        if (JmcRuntime.isBetweenExecutions()) {
            // A wait for the lock gives OUTSIDE up.
            synchronized (JmcReentrantLock.OUTSIDE) {
                syncMethodLocksStore.getWithRegister(instance).lock();
            }
            return;
        }
        syncMethodLocksStore.getWithRegister(instance).lock();
    }

    /**
     * Leaves a monitor. A thread that does not hold it gets here only while it is stopped, for
     * example in a wait that has given the monitor up, and must not free it for another one.
     */
    private static void leaveMonitor(Object instance) {
        if (JmcReentrantLock.unlockUncontrolled()) {
            return;
        }
        if (JmcRuntime.isOutside()) {
            synchronized (JmcReentrantLock.OUTSIDE) {
                JmcReentrantLock lock = syncMethodLocksStore.getWithRegister(instance);
                lock.unlock();
                if (lock.isUnusedOutside()) {
                    syncMethodLocksStore.remove(instance);
                }
            }
            return;
        }
        JmcReentrantLock lock = syncMethodLocksStore.getWithRegister(instance);
        if (lock.isHeldByCaller()) {
            lock.unlock();
        }
    }

    /**
     * Unlocks the block for the given instance.
     *
     * <p>This method releases a lock on the monitor of the instance for synchronized blocks.
     *
     * @param instance the instance to unlock
     */
    public static void syncBlockUnLock(Object instance) {
        if (JmcReentrantLock.unlockUncontrolled() || Generation.isLeftover()) {
            return;
        }
        leaveMonitor(instance);
    }

    /**
     * Retrieves the synchronization lock for the given instance.
     *
     * <p>This method returns the lock of the instance's monitor, null if none
     * exists.
     *
     * @param instance the instance to get the lock for
     * @return the JmcReentrantLock associated with the instance
     */
    public static JmcReentrantLock getSyncLock(Object instance) {
        if (JmcRuntime.isOutside()) {
            synchronized (JmcReentrantLock.OUTSIDE) {
                return syncMethodLocksStore.getLock(instance);
            }
        }
        Generation.exitIfLeftover();
        return syncMethodLocksStore.getLock(instance);
    }

    /**
     * The object whose monitor the events of a lock stand for.
     *
     * @param instance the {@code instance} of an event of a lock, or the {@code object} of one of {@code wait} and
     *     {@code notify}
     * @return the object; {@code instance} itself for a lock that is no monitor
     */
    public static Object objectOfMonitor(Object instance) {
        Object object = instance instanceof Integer number ? syncMethodLocksStore.numbers.get(number) : null;
        return object == null ? instance : object;
    }

    /**
     * Called when a class has created an object or an array, with the agent option {@code readValues} and not
     * with {@code instrumentationLevel=sync_points_only}. An object comes
     * once for each constructor of an instrumented class that it runs, the superclass first, and once more after
     * {@code new}. JMC's own classes with a state that events describe call it before the first of these events.
     *
     * @param object the object
     */
    public static void created(Object object) {
        if (object != null) {
            JmcRuntime.created(object);
        }
    }

    /**
     * Called when a constructor begins that writes a final field and can let its object out later, before it ends, with
     * the agent option {@code readValues}. Java guarantees the field only from the end of the constructor on.
     *
     * @param type the name of the class
     */
    public static void handsOutBeforeItsEnd(String type) {
        JmcRuntime.handsOutBeforeItsEnd(type);
    }

    /**
     * As {@link #created} for a new array of several dimensions, whose inner arrays are new too and come after it.
     *
     * @param array the array
     */
    public static void createdWithInner(Object[] array) {
        created(array);
        for (Object inner : array) {
            if (inner instanceof Object[] deeper) {
                createdWithInner(deeper);
            } else {
                created(inner);
            }
        }
    }

    /**
     * Clears all synchronization locks.
     *
     * <p>This method clears the internal store of synchronization locks.
     */
    public static void clearSyncLocks() {
        synchronized (JmcReentrantLock.OUTSIDE) {
            syncMethodLocksStore.clear();
        }
    }

    /**
     * Internal testing support, not part of JMC's user API: the number of locks in the store of
     * synchronized methods and blocks. No production code reads it.
     *
     * @return the number of locks in the store
     */
    static int syncLockStoreSizeForTest() {
        return syncMethodLocksStore.locks.size();
    }

    /**
     * Internal testing support, not part of JMC's user API: whether a class is registered as a class
     * with a static initializer. No production code reads it.
     *
     * @param clazz the class
     * @return {@code true} if the class is registered
     */
    static boolean isStaticInitRegisteredForTest(Class<?> clazz) {
        return staticInitializedClasses.contains(clazz.getName());
    }

    /**
     * The locks of the monitors that tasks have used in this execution.
     *
     * <p>An object is found by its identity, not by its {@code hashCode()}, which can be the same for
     * two objects and can change while the monitor is held. The events of a lock carry a number for
     * the object: its identity hash code or, if another monitor has that, the next free one.
     */
    private static class JmcSyncLocksStore {
        private final Map<Object, JmcReentrantLock> locks = new IdentityHashMap<>();
        private final Map<Integer, Object> numbers = new HashMap<>();

        /** Removes all locks. */
        public void clear() {
            locks.clear();
            numbers.clear();
        }

        /**
         * Returns the lock of a monitor. If it does not exist, it is made.
         *
         * <p>Note: the lock created does not call the initial write.
         *
         * @param object the object that has the monitor
         * @return its lock
         */
        public JmcReentrantLock getWithRegister(Object object) {
            JmcReentrantLock lock = locks.get(object);
            if (lock == null) {
                int number = System.identityHashCode(object);
                while (numbers.putIfAbsent(number, object) != null) {
                    number++;
                }
                lock = new JmcReentrantLock(number);
                locks.put(object, lock);
            }
            return lock;
        }

        /** Forgets the lock of a monitor. */
        void remove(Object object) {
            numbers.remove(locks.remove(object).getInstance());
        }

        /**
         * Returns the lock of a monitor.
         *
         * @param object the object that has the monitor
         * @return its lock, or null if no task has used the monitor
         */
        public JmcReentrantLock getLock(Object object) {
            return locks.get(object);
        }
    }

    /**
     * Whether a class is, at this moment, registered as one with a static initializer. This is
     * membership in the registry and nothing more; a class without a static initializer, an enum
     * and a class that is not instrumented are never registered.
     *
     * <p>What the runtime does with a registered class: it runs the class's initializer again at
     * the start of every later iteration, those of later checks of the same JVM and replays
     * included. A class whose initializer throws does not register, and no program can
     * use it any more (an interface, and a class of an agent that does not instrument field
     * accesses, register before their initializers run and stay registered).
     *
     * <p>Neither answer says whether a given static field has its initial value. The run of a
     * class's own initializer assigns what that initializer assigns: a field that the class
     * declares without an initial value and does not assign there keeps its value, as does an
     * object that the initializer does not create anew; the run for an interface assigns
     * nothing. In the other direction, the initializer of another class can assign a field of
     * this class or change such an object, whether or not this class is registered.
     *
     * <p>The answer is a snapshot: {@code false} becomes {@code true} when the class registers,
     * which is the last step of its own initialisation and never undone; a class whose
     * initializer throws does not register. An access to a static field can come before that:
     * every access that the initializer itself makes does. While a superclass is initialised it
     * can use a field of a subclass whose initialisation has not begun; and for an inherited field the name is the
     * class named at the access, which the access does not initialise and which need not be the
     * class that declares the field. So {@code false} must not be remembered.
     *
     * <p>The name is the owner that a read or write event of a static field carries.
     *
     * @param owner the name of the class, with slashes or dots
     * @return {@code true} if the class is registered
     */
    public static boolean isRegisteredWithStaticInitializer(String owner) {
        return staticInitializedClasses.contains(owner.replace('/', '.'));
    }

    /**
     * Registers an instrumented class that has a static initializer.
     *
     * <p>Registration is idempotent (deduplicated by class name). Registered classes have their
     * synthetic static initializer re-invoked, in the order of registration, at the start of the
     * iterations that follow, those of later checks included, by {@link
     * #invokeStaticInitializedClasses(int)}. A class registers itself when its initializer has
     * finished, so it comes after the classes that the JVM initialized inside its initializer;
     * {@link StaticInitOrder} says when that order is wrong. An interface, and a class of an
     * agent that does not instrument field accesses, register before their initializers run.
     * A class that code after the end of a task or an execution was the first to use registers at its first use in an
     * execution ({@link StaticInitOrder#firstUse(Class)}).
     * No class registers when the agent manages static initialization.
     *
     * @param clazz the instrumented class to register
     */
    public static void registerStaticInitializedClass(Class<?> clazz) {
        if (StaticInitOrder.waitsForItsFirstUse(clazz)) {
            return;
        }
        register(clazz, null);
    }

    /**
     * Registers a class.
     *
     * @param clazz the class
     * @param before the registered class whose initializer has to run after that of the class, or {@code null}
     */
    static void register(Class<?> clazz, Class<?> before) {
        // Also by a thread that is left over: it ends at its next call, and not here, inside the initializer.
        // Outside a check, threads can initialize classes at the same time.
        synchronized (staticInitializedClassesList) {
            if (staticInitializedClasses.add(clazz.getName())) {
                LOGGER.debug("Static classes registered are : {}", clazz.getName());
                int at = before == null ? -1 : staticInitializedClassesList.indexOf(before);
                staticInitializedClassesList.add(at < 0 ? staticInitializedClassesList.size() : at, clazz);
                if (clazz.isInterface()) {
                    StaticInitOrder.interfaceWithInitializer(clazz);
                }
            }
        }
    }

    /**
     * Forgets a registered class: its initializer is not run again. For tests that must not change the results of
     * later checks in the JVM.
     *
     * @param clazz the class
     */
    public static void forgetStaticInitializedClassForTest(Class<?> clazz) {
        synchronized (staticInitializedClassesList) {
            staticInitializedClasses.remove(clazz.getName());
            staticInitializedClassesList.remove(clazz);
        }
    }

    /**
     * Rewrites a compiled-class URL to point at the corresponding instrumented class location.
     *
     * <p>Maps {@code build/classes/java/{main,test}/} paths to {@code build/generated/instrumented/}.
     * On any failure the original URL is returned. Used only by the (currently disabled)
     * class-reloading path.
     *
     * @param url the original class URL
     * @return the rewritten URL, or the original URL if rewriting fails
     */
    private static URL renameClassURL(URL url) {
        String urlString = url.toString();
        urlString = urlString.replace("build/classes/java/main/", "build/generated/instrumented/");
        urlString = urlString.replace("build/classes/java/test/", "build/generated/instrumented/");
        try {
            return new URL(urlString);
        } catch (Exception e) {
            LOGGER.error("Error renaming class URL: {}", urlString, e);
            return url; // Fallback to original URL in case of error
        }
    }

    // Relic from a different method to deal with static initialized classes
    // Would reload the classes and trigger static initializers.
    //    private static void reloadStaticInitializedClasses() {
    //        if (staticInitializedClasses.isEmpty()) {
    //            LOGGER.info("No static initialized classes to reload.");
    //            return;
    //        }
    //        URL[] urls = new URL[staticInitializedClassesList.size()];
    //        for (Class<?> clazz : staticInitializedClassesList) {
    //            URL url = clazz.getResource(clazz.getSimpleName() + ".class");
    //            urls[staticInitializedClassesList.indexOf(clazz)] = renameClassURL(url);
    //        }
    //
    //        try (ReloadingClassLoader classLoader = new ReloadingClassLoader(urls)) {
    //            // This will load the classes and trigger static initializers
    //            for (Class<?> clazz : staticInitializedClassesList) {
    //                try {
    //                    classLoader.reloadClass(clazz.getCanonicalName());
    //                } catch (ClassNotFoundException e) {
    //                    LOGGER.error("Could not reload class: {}", clazz.getCanonicalName(), e);
    //                }
    //            }
    //        } catch (Exception e) {
    //            LOGGER.error("Error initializing the custom class loader", e);
    //        }
    //    }

    /**
     * Invokes the synthetic {@code $staticInitExplicit} method on every registered static-initialized
     * class.
     *
     * <p>Iterates over a snapshot of the registered classes and reflectively calls the generated
     * static-init method on each, logging (but not propagating) reflective invocation failures. A
     * class whose initialization has failed in the JVM is left out.
     * Called by {@link #invokeStaticInitializedClasses(int)}.
     */
    private static void invokeInstrumentedStaticMethod() {
        StaticInitOrder.beforeRunningAgain();
        if (staticInitializedClasses.isEmpty()) {
            LOGGER.debug("No static initialized classes to invoke.");
            return;
        }
        List<Class<?>> snapshot;
        synchronized (staticInitializedClassesList) {
            snapshot = new ArrayList<>(staticInitializedClassesList);
        }

        // Determine which method to call based on iteration
        String methodName = "$staticInitExplicit";

        for (Class<?> clazz : snapshot) {
            try {
                Method m = clazz.getDeclaredMethod(methodName);
                m.setAccessible(true);
                StaticInitOrder.runningAgain(clazz);
                try {
                    m.invoke(null);
                } catch (NoClassDefFoundError e) {
                    // Not from the method, whose errors come as an InvocationTargetException: the
                    // initialization of the class has failed, and no program can use it any more.
                    synchronized (staticInitializedClassesList) {
                        staticInitializedClassesList.remove(clazz);
                    }
                    LOGGER.warn(
                            "The initialization of {} has failed in this JVM: its static fields"
                                    + " are not set again",
                            clazz.getName());
                    continue;
                } finally {
                    StaticInitOrder.runningAgain(null);
                }
                LOGGER.debug("Invoked {} in class: {}", methodName, clazz.getName());
            } catch (InvocationTargetException ite) {
                StaticInitOrder.failedAgain(clazz, ite.getCause());
                ite.getCause().printStackTrace();
                LOGGER.error("Error invoking {} in {}", methodName, clazz.getName(), ite.getCause());
            } catch (IllegalAccessException e) {
                LOGGER.error("Error invoking {} in {}", methodName, clazz.getName(), e.getCause());
            } catch (NoSuchMethodException e) {
                throw new RuntimeException(e);
            }
        }
    }



    /**
     * Invokes the static initializers of all registered instrumented classes.
     *
     * <p>The instrumentation introduces a synthetic {@code $staticInitExplicit} method for each class
     * that has a non-empty static initializer; this method invokes it on every registered class (via
     * {@link #invokeInstrumentedStaticMethod()}) so static state is re-established deterministically
     * at the start of every iteration. In the first one these are the classes that the JVM has
     * initialized before the check.
     *
     * @param iteration the current iteration number
     */
    public static void invokeStaticInitializedClasses(int iteration) {
        // reloadStaticInitializedClasses();
        invokeInstrumentedStaticMethod();
    }

    /**
     * Class loader used by the (currently disabled) approach to reload instrumented classes and
     * re-trigger their static initializers. Retained for reference; not used by the active code
     * path.
     */
    private static class ReloadingClassLoader extends URLClassLoader {
        /**
         * Creates a reloading class loader over the given URLs with no parent.
         *
         * @param urls the URLs to load classes from
         */
        public ReloadingClassLoader(URL[] urls) {
            super(urls, null);
        }

        /**
         * Loads (reloads) the class with the given name through this loader.
         *
         * @param className the fully qualified class name to reload
         * @throws ClassNotFoundException if the class cannot be found
         */
        public void reloadClass(String className) throws ClassNotFoundException {
            // TODO: this is not working. Need to figure out why?
            // This method is used to reload a class by its name
            Class<?> clazz = loadClass(className, true);
            if (clazz != null) {
                LOGGER.info("Reloaded class: {}", className);
            } else {
                throw new ClassNotFoundException("Class not found: " + className);
            }
        }
    }

    /**
     * Creates a start static init event without yielding.
     * This marks the beginning of static initialization for a class.
     */
    public static void startStaticInitEventWithoutYield() {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT)
                .taskId(JmcRuntime.currentTask());
        JmcRuntime.updateEvent(builder.build());
    }

    /**
     * Creates an end static init event without yielding.
     * This marks the end of static initialization for a class.
     */
    public static void endStaticInitEventWithoutYield() {
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT)
                .taskId(JmcRuntime.currentTask());
        JmcRuntime.updateEvent(builder.build());
    }

    /**
     * Registers a static ExecutorService field for tracking.
     * Uses reflection to avoid triggering field read instrumentation.
     *
     * @param className the fully qualified class name
     * @param fieldName the name of the static ExecutorService field
     */
    public static void registerStaticExecutorField(String className, String fieldName) {
        if (Generation.isLeftover() || JmcRefusal.inACheck() && JmcRuntime.isPastItsEnd()) {
            // The thread must not end here, inside the initializer. The next execution runs it again and makes a new one.
            return;
        }
        try {
            Class<?> clazz = Class.forName(className);
            java.lang.reflect.Field field = clazz.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object executorService = field.get(null);

            if (executorService instanceof java.util.concurrent.ExecutorService) {
                registerExecutor((java.util.concurrent.ExecutorService) executorService);
            }
        } catch (Exception e) {
            LOGGER.error("Failed to register static executor field: {}.{}", className, fieldName, e);
        }
    }

    /**
     * Registers an ExecutorService for tracking and automatic shutdown.
     *
     * @param executor the ExecutorService to register
     */
    public static void registerExecutor(java.util.concurrent.ExecutorService executor) {
        // This will be called by TrackExecutors
        JmcRuntimeEvent.Builder builder = new JmcRuntimeEvent.Builder();
        builder.type(JmcRuntimeEvent.Type.EXECUTOR_SHUTDOWN_EVENT)
                .taskId(JmcRuntime.currentTask())
                .param("executor", executor)
                .param("action", "register");
        JmcRuntime.updateEvent(builder.build());
    }

}
