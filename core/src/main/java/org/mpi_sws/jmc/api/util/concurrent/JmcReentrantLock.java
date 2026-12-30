package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;

/**
 * A reentrant lock that can be used to synchronize access to shared resources. Replacement for
 * {@link java.util.concurrent.locks.ReentrantLock}
 *
 * <p>Yields control to the runtime for lock and unlock.
 *
 * <p>A program can also use the lock as a {@link Lock}. Waiting for the lock with a time limit is
 * not modelled and ends the check. A lock that is fair is treated as one that is not: every order of
 * the threads is possible.
 */
public class JmcReentrantLock implements Lock {

    /** Lock state modelled as a plain field ({@code 0} = free, {@code 1} = held) whose reads/writes are reported. */
    private int token = 0;
    /** The monitor object this lock stands in for (for {@code synchronized} blocks), or {@code null} when it is a standalone lock. */
    private final Object lockObj;

    /** What {@link #isFair()} answers. */
    private final boolean fair;

    /**
     * Who holds the lock, or {@code null}. In an execution only the thread that has control reads and
     * writes it; outside a check it is guarded by {@link #OUTSIDE}.
     */
    private Hold hold;

    /**
     * The last execution in which a thread took the lock while another one held it, or -1. Only a
     * replay under trust does that, after the end of its trace: it does not track locks there. No
     * thread can then be told that it does not hold the lock.
     */
    private long takenOverIn = -1;

    /**
     * A thread that holds a lock. Not a task: one worker of a pool runs several, and keeps its locks.
     *
     * @param generation the execution: a lock can outlive the one in which it was taken
     * @param thread the thread
     * @param times how many more times it has taken the lock than released it
     */
    private record Hold(long generation, Thread thread, int times) {}

    /**
     * Guards the locks, and the table of the monitors, for code outside a check. There no scheduler
     * keeps threads apart, so a lock is a real one.
     */
    public static final Object OUTSIDE = new Object();

    /**
     * The locks that were taken outside a check and not released there. A thread that is not of the
     * check can take one between two executions; it is not held any more when the generation has moved.
     * Guarded by {@link #OUTSIDE}.
     */
    private static final Set<JmcReentrantLock> TAKEN_OUTSIDE =
            Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * A thread that holds a lock or a monitor that it has taken outside a check. The caller has {@link
     * #OUTSIDE}.
     *
     * @return one of them, or {@code null}
     */
    public static Thread holderOutside() {
        TAKEN_OUTSIDE.removeIf(lock -> !lock.isHeldOutside());
        return TAKEN_OUTSIDE.isEmpty() ? null : TAKEN_OUTSIDE.iterator().next().hold.thread();
    }

    /**
     * The lock that the calling thread has taken in code that JMC has refused and that goes on as plain Java
     * (see {@link JmcRuntime#refusesCaller}), or {@code null}. It stands for every lock and monitor there. The
     * check goes on around that code and clears its own locks. One lock for all excludes more than Java does,
     * but the result of that code is of no importance: the check fails.
     */
    private static final ThreadLocal<java.util.concurrent.locks.ReentrantLock> UNCONTROLLED = new ThreadLocal<>();

    /**
     * Takes the lock of refused code, if the calling thread runs such code or has taken it before. Asks this
     * before anything else, so that the code is refused here and not at the event of the lock.
     *
     * @return {@code false} if it does not
     * @throws org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException if the thread does not get
     *     the lock in the time that refused code has
     */
    public static boolean lockUncontrolled() {
        java.util.concurrent.locks.ReentrantLock held = UNCONTROLLED.get();
        if (held != null) {
            held.lock();
            return true;
        }
        if (!JmcRuntime.refusesCaller()) {
            return false;
        }
        UNCONTROLLED.set(JmcRefusal.lockForPlainCode());
        return true;
    }

    /** As {@link #lockUncontrolled}, but does not wait: {@code null} if the caller is not of refused code. */
    private static Boolean tryLockUncontrolled() {
        java.util.concurrent.locks.ReentrantLock held = UNCONTROLLED.get();
        if (held == null) {
            if (!JmcRuntime.refusesCaller()) {
                return null;
            }
            held = JmcRefusal.tryLockForPlainCode();
            if (held == null) {
                return false;
            }
            UNCONTROLLED.set(held);
            return true;
        }
        held.lock();
        return true;
    }

    /** Whether the calling thread holds the lock of refused code. */
    public static boolean holdsUncontrolled() {
        return UNCONTROLLED.get() != null;
    }

    /**
     * Releases the lock of refused code, if the calling thread holds it.
     *
     * @return {@code false} if it does not
     */
    public static boolean unlockUncontrolled() {
        java.util.concurrent.locks.ReentrantLock held = UNCONTROLLED.get();
        if (held == null) {
            return false;
        }
        if (held.getHoldCount() == 1) {
            UNCONTROLLED.remove();
        }
        held.unlock();
        return true;
    }

    /** The threads that wait for this lock outside a check. Guarded by {@link #OUTSIDE}. */
    private int waitingOutside;

    /** Whether a thread holds the lock, for code outside a check. The caller has {@link #OUTSIDE}. */
    private boolean isHeldOutside() {
        return hold != null && hold.generation() == Generation.current();
    }

    /**
     * Takes the lock outside a check.
     *
     * @param wait whether to wait for it; an interrupt does not end the wait, as in Java
     * @return whether the thread has the lock
     */
    private boolean acquireOutside(boolean wait) {
        boolean interrupted = false;
        try {
            synchronized (OUTSIDE) {
                while (isHeldOutside() && hold.thread() != Thread.currentThread()) {
                    if (!wait) {
                        return false;
                    }
                    waitingOutside++;
                    try {
                        OUTSIDE.wait();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    } finally {
                        waitingOutside--;
                    }
                }
                int times = isHeldOutside() ? hold.times() + 1 : 1;
                TAKEN_OUTSIDE.add(this);
                hold = new Hold(Generation.current(), Thread.currentThread(), times);
                token = 1;
                return true;
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void releaseOutside() {
        synchronized (OUTSIDE) {
            if (!isHeldOutside() || hold.thread() != Thread.currentThread()) {
                throw new IllegalMonitorStateException();
            }
            if (hold.times() > 1) {
                hold = new Hold(hold.generation(), hold.thread(), hold.times() - 1);
                return;
            }
            hold = null;
            token = 0;
            TAKEN_OUTSIDE.remove(this);
            OUTSIDE.notifyAll();
        }
    }

    /**
     * Whether no thread holds the lock or waits for it, for code outside a check. The caller has
     * {@link #OUTSIDE}.
     *
     * @return whether the lock can be forgotten
     */
    public boolean isUnusedOutside() {
        return !isHeldOutside() && waitingOutside == 0;
    }

    /**
     * Creates a standalone lock (the replacement for {@code new ReentrantLock()}). Reports the initial
     * write of {@code token} and yields.
     */
    public JmcReentrantLock() {
        this(false);
    }

    /**
     * Creates a standalone lock, as {@link #JmcReentrantLock()}.
     *
     * @param fair the answer of {@link #isFair()}; it has no other effect
     */
    public JmcReentrantLock(boolean fair) {
        this.fair = fair;
        JmcRuntimeUtils.created(this);
        JmcRuntimeUtils.writeEventWithoutYield(
                this, 0, "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock", "token", "I");
        token = 0;
        JmcRuntime.yield();
        this.lockObj = null;
    }

    /**
     * Creates a lock that stands in for an existing monitor object; used to back instrumented {@code
     * synchronized} blocks and {@code wait}/{@code notify} on {@code lockObj}.
     *
     * @param lockObj the monitor object this lock represents
     */
    public JmcReentrantLock(Object lockObj) {
        this.fair = false;
        this.lockObj = lockObj;
    }

    /** A lock of JMC itself, on a new object that its events name. */
    static JmcReentrantLock onNewObject() {
        Object object = new Object();
        JmcRuntimeUtils.created(object);
        return new JmcReentrantLock(object);
    }

    /**
     * The name of a monitor in the events of its lock. The events of a monitor and of the fields of
     * its object carry the same instance, so a monitor has a name that no field can have.
     */
    public static final String MONITOR = "[monitor]";

    /** The name of the lock in its events. */
    private String name() {
        return lockObj == null ? "token" : MONITOR;
    }

    /**
     * Returns the object used as the lock identity: the wrapped monitor object if any, otherwise this
     * lock. This is the value reported as the lock {@code instance} in lock events.
     *
     * @return the monitor object, or {@code this}
     */
    public Object getInstance() {
        return Objects.requireNonNullElse(lockObj, this);
    }

    /**
     * Acquires the lock (replacement for {@code ReentrantLock.lock()}).
     *
     * <p>Reports a {@code LOCK_ACQUIRE_EVENT} (which yields, letting {@code TrackLocks} decide whether
     * this task may proceed or must block), then marks the lock held and reports a {@code
     * LOCK_ACQUIRED_EVENT}. No real JVM lock is taken — ownership and blocking are managed by the
     * runtime, which is what lets the scheduler serialize contended locks.
     *
     * <p>If the task holds the lock already, it only takes it once more: nobody else can see that, so
     * nothing is reported.
     */
    @Override
    public void lock() {
        acquire();
    }

    /** What {@link #lock} does. A subclass can override that one, and not what the other methods do. */
    void acquire() {
        if (lockUncontrolled()) {
            return;
        }
        if (JmcRuntime.isBetweenExecutions()) {
            acquireOutside(true);
            return;
        }
        if (isHeldByCaller()) {
            hold = new Hold(hold.generation(), hold.thread(), hold.times() + 1);
            JmcRuntime.countStep();
            return;
        }
        try {
            JmcRuntimeUtils.fairBlockingLockAcquireEvent(
                    "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                    name(),
                    token,
                    "I",
                    getInstance());
        } catch (Throwable t) {
            // Also for an interrupt: in Java it does not end this wait.
            JmcRuntime.noteCutShort(t);
            throw t;
        }

        token = 1;
        // Removing call to an actual reentrant lock
        // lock.lock();
        // Since we use the same primitive for synchronized blocks with wait/notify,
        // we cannot do actual lock and unlock here and block.
        // Instead, we just yield to the runtime to handle the locking.
        // The runtime will manage which task has the lock and which are waiting.

        JmcRuntimeUtils.lockAcquiredEventWithoutYield(
                getInstance(),
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                name(),
                token,
                "I",
                1);
        taken();
    }

    /**
     * Releases the lock (replacement for {@code ReentrantLock.unlock()}). Marks the lock free and
     * reports a {@code LOCK_RELEASE_EVENT}, which makes {@code TrackLocks} re-activate any tasks
     * waiting on it. If the task has taken the lock several times, only its last release does that.
     *
     * <p>On a thread of an earlier iteration or check (see {@link Generation}) it only marks the lock
     * free and returns, so that the instrumented {@code synchronized} handlers and {@code finally}
     * blocks of that thread rethrow its exit instead of failing again.
     *
     * <p>If the thread does not hold the lock and JMC has ended an operation of the thread, such as
     * the {@link #lock} before, that is thrown again: in Java the thread would hold the lock.
     *
     * @throws IllegalMonitorStateException if the thread does not hold the lock
     */
    @Override
    public void unlock() {
        release();
    }

    /** What {@link #unlock} does; see {@link #acquire}. */
    void release() {
        if (unlockUncontrolled()) {
            return;
        }
        if (Generation.isLeftover()) {
            token = 0;
            return;
        }
        if (JmcRuntime.isOutside()) {
            releaseOutside();
            return;
        }
        if (!isHeldByCaller()) {
            JmcRuntime.countStep();
            if (isTakenOver()) {
                return;
            }
            JmcRuntime.rethrowIfCutShort();
            throw new IllegalMonitorStateException();
        }
        if (hold.times() > 1) {
            hold = new Hold(hold.generation(), hold.thread(), hold.times() - 1);
            return;
        }
        hold = null;
        token = 0;

        JmcRuntimeUtils.lockReleaseEvent(
                getInstance(),
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                name(),
                token,
                "I",
                0);
    }

    /** The strategy of the check, also when its coverage is measured. */
    private static SchedulingStrategy strategy() {
        SchedulingStrategy strategy = JmcRuntime.strategy();
        while (strategy instanceof MeasureGraphCoverageStrategy coverage) {
            strategy = coverage.measured();
        }
        return strategy;
    }

    /**
     * Ends the check if the strategy is trust or must, also when its coverage is measured,
     * however many times it is wrapped for that. A strategy built on trust (its estimators
     * and testor) is refused as trust, and the message names trust. Their graphs have no
     * event for an attempt or a query, so they give no answer; the exception for the missing
     * answer can be lost in a thread other than main, or be caught by the program, and the
     * check could pass.
     *
     * @param method the refused method, as the message names it
     */
    private static void refuseWithoutAnswer(String method) {
        SchedulingStrategy strategy = strategy();
        String name =
                strategy instanceof TrustStrategy
                        ? "trust"
                        : strategy instanceof MustStrategy ? "must" : null;
        if (name != null) {
            JmcRefusal.refuse(
                    "java.util.concurrent.locks.ReentrantLock." + method + " under " + name);
        }
    }

    /**
     * Acquires the lock if no thread holds it, without waiting.
     *
     * <p>Under the strategies trust and must the call is not supported: it records a refusal
     * that ends the check with "not supported: ...", and throws a {@link
     * org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException}. Catching that
     * exception does not take the refusal back.
     *
     * @return {@code true} if the lock was acquired
     */
    @Override
    public boolean tryLock() {
        Boolean uncontrolled = tryLockUncontrolled();
        if (uncontrolled != null) {
            return uncontrolled;
        }
        if (JmcRuntime.isBetweenExecutions()) {
            return acquireOutside(false);
        }
        refuseWithoutAnswer("tryLock()");
        if (isHeldByCaller()) {
            acquire();
            return true;
        }
        boolean result = JmcRuntimeUtils.unfairNonblockingLockAcquireEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                name(),
                token,
                "I",
                getInstance());
        if (result) {
            token = 1;
            JmcRuntimeUtils.lockAcquiredEventWithoutYield(
                    getInstance(),
                    "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                    name(),
                    token,
                    "I",
                    1);
            taken();
            return true;
        }
        return false;
    }

    /**
     * Acquires the lock, unless the calling thread is interrupted before it asks for it. An
     * interrupt while it waits for the lock is not modelled; the report of the check names this.
     */
    @Override
    public void lockInterruptibly() throws InterruptedException {
        CheckLimits.note(JmcCondition.INTERRUPT_LIMIT);
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        acquire();
    }

    @Override
    public Condition newCondition() {
        return new JmcCondition(this);
    }

    public final boolean isFair() {
        return fair;
    }

    /**
     * Whether a thread waits at a condition of this lock.
     *
     * @param condition a condition of this lock
     * @return whether a thread waits at it
     */
    public boolean hasWaiters(Condition condition) {
        return getWaitQueueLength(condition) > 0;
    }

    /**
     * The number of threads that wait at a condition of this lock.
     *
     * @param condition a condition of this lock
     * @return the number of threads
     */
    public int getWaitQueueLength(Condition condition) {
        return ownCondition(condition).waiters();
    }

    /**
     * The threads that wait at a condition of this lock, the longest wait first. For subclasses, as
     * in the JDK. A thread that a signal has woken is not among them. For main and the threads of a
     * pool the object is not {@code equal} to what {@code Thread.currentThread()} gives there, since
     * each of the two makes a new one.
     *
     * @param condition a condition of this lock
     * @return the threads, in a collection of the caller's own
     */
    protected Collection<Thread> getWaitingThreads(Condition condition) {
        return ownCondition(condition).waitingThreads();
    }

    /** The condition, if it is one of this lock and the calling thread holds the lock. */
    private JmcCondition ownCondition(Condition condition) {
        Objects.requireNonNull(condition);
        if (!(condition instanceof JmcCondition own) || !own.isOf(this)) {
            throw new IllegalArgumentException("not owner");
        }
        if (!isHeldByCaller() && !holdsUncontrolled()) {
            throw new IllegalMonitorStateException();
        }
        return own;
    }

    /** How often the calling thread holds this lock. */
    int holdsOfCaller() {
        return isHeldByCaller() ? hold.times() : 0;
    }

    /** Not supported: ends the check, and is refused outside a check too. */
    @Override
    public boolean tryLock(long timeout, TimeUnit unit) throws InterruptedException {
        JmcRuntime.refuseOutside("java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)");
        JmcRefusal.refuse("java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)");
        if (isHeldByCaller()) {
            acquire();
            return true;
        }
        // We simply ignore the timeout
        boolean res = JmcRuntimeUtils.fairNonblockingLockAcquireEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                name(),
                token,
                "I",
                getInstance());
        if (res) {
            token = 1;
            JmcRuntimeUtils.lockAcquiredEventWithoutYield(
                    getInstance(),
                    "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                    name(),
                    token,
                    "I",
                    1);
            taken();
            return true;
        }
        return false;
    }

    private void taken() {
        if (hold != null
                && hold.generation() == Generation.current()
                && hold.thread() != Thread.currentThread()
                && strategy() instanceof TrustStrategy trust
                && trust.isReplay()) {
            takenOverIn = Generation.current();
        }
        hold = new Hold(Generation.current(), Thread.currentThread(), 1);
    }

    /**
     * Whether the calling thread holds the lock. Asks no strategy and is no event: whether a thread holds
     * a lock itself does not depend on the others.
     *
     * @return {@code true} if it does
     */
    public boolean isHeldByCaller() {
        // First: it ends a thread that is left over from an earlier execution.
        Generation.exitIfLeftover();
        return hold != null
                && hold.thread() == Thread.currentThread()
                && hold.generation() == Generation.current();
    }

    /** Whether a thread has taken the lock in this execution while another one held it; see {@link #takenOverIn}. */
    public boolean isTakenOver() {
        return takenOverIn == Generation.current();
    }

    /**
     * Gives the lock up for {@code Object.wait}, however many times it was taken. The caller reports
     * the event.
     *
     * @return the state for {@link #returnAfterWait}
     */
    public Object leaveForWait() {
        Hold left = hold;
        hold = null;
        return left;
    }

    /**
     * Gives the task back what it has given up for {@code Object.wait}. Also called when the wait
     * ends by an exception: in Java the task holds the monitor again then too.
     *
     * @param left what {@link #leaveForWait} gave
     */
    public void returnAfterWait(Object left) {
        Hold before = (Hold) left;
        if (before != null && (hold == null || hold.thread() == before.thread())) {
            hold = before;
        }
    }

    /**
     * Whether any thread holds the lock.
     *
     * <p>Under the strategies trust and must the call is not supported: it records a refusal
     * that ends the check with "not supported: ...", and throws a {@link
     * org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException}. Catching that
     * exception does not take the refusal back.
     *
     * @return {@code true} if the lock is held
     */
    public boolean isLocked() {
        if (JmcRuntime.isOutside()) {
            synchronized (OUTSIDE) {
                return isHeldOutside();
            }
        }
        refuseWithoutAnswer("isLocked()");
        return JmcRuntimeUtils.isLockedEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                name(),
                token,
                "I",
                getInstance());
    }

    /**
     * Whether the calling thread holds the lock.
     *
     * <p>Under the strategies trust and must the call is not supported: it records a refusal
     * that ends the check with "not supported: ...", and throws a {@link
     * org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException}. Catching that
     * exception does not take the refusal back.
     *
     * @return {@code true} if the calling thread holds the lock
     */
    public boolean isHeldByCurrentThread() {
        if (holdsUncontrolled()) {
            return true;
        }
        refuseWithoutAnswer("isHeldByCurrentThread()");
        JmcRuntime.countStep();
        return isHeldByCaller();
    }
}
