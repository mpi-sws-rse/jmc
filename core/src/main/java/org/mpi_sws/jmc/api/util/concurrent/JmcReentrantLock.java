package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;

/**
 * A reentrant lock that can be used to synchronize access to shared resources. Replacement for
 * {@link java.util.concurrent.locks.ReentrantLock}
 *
 * <p>Yields control to the runtime for lock and unlock.
 *
 * <p>A program can also use the lock as a {@link Lock}. What JMC does not model of that interface,
 * waiting with a time limit, interruptible locking and conditions, ends the check.
 */
public class JmcReentrantLock implements Lock {

    /** Lock state modelled as a plain field ({@code 0} = free, {@code 1} = held) whose reads/writes are reported. */
    private int token = 0;
    /** The monitor object this lock stands in for (for {@code synchronized} blocks), or {@code null} when it is a standalone lock. */
    private final Object lockObj;

    /**
     * Creates a standalone lock (the replacement for {@code new ReentrantLock()}). Reports the initial
     * write of {@code token} and yields.
     */
    public JmcReentrantLock() {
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
        this.lockObj = lockObj;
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
     */
    @Override
    public void lock() {
        JmcRuntimeUtils.fairBlockingLockAcquireEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                "token",
                token,
                "I",
                getInstance());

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
                "token",
                token,
                "I",
                1);
    }

    /**
     * Releases the lock (replacement for {@code ReentrantLock.unlock()}). Marks the lock free and
     * reports a {@code LOCK_RELEASE_EVENT}, which makes {@code TrackLocks} re-activate any tasks
     * waiting on it.
     *
     * <p>On a thread of an earlier iteration or check (see {@link Generation}) it only marks the lock
     * free and returns, so that the instrumented {@code synchronized} handlers and {@code finally}
     * blocks of that thread rethrow its exit instead of failing again. If a current thread holds the
     * same lock object at that moment, its next {@code lock()} of the object sees the lock free.
     */
    @Override
    public void unlock() {
        token = 0;
        if (Generation.isLeftover()) {
            return;
        }

        JmcRuntimeUtils.lockReleaseEvent(
                getInstance(),
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                "token",
                token,
                "I",
                0);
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
        SchedulingStrategy strategy = JmcRuntime.strategy();
        while (strategy instanceof MeasureGraphCoverageStrategy coverage) {
            strategy = coverage.measured();
        }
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
        refuseWithoutAnswer("tryLock()");
        boolean result = JmcRuntimeUtils.unfairNonblockingLockAcquireEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                "token",
                token,
                "I",
                getInstance());
        if (result) {
            token = 1;
            JmcRuntimeUtils.lockAcquiredEventWithoutYield(
                    getInstance(),
                    "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                    "token",
                    token,
                    "I",
                    1);
            return true;
        }
        return false;
    }

    @Override
    public void lockInterruptibly() {
        JmcRefusal.refuse("java.util.concurrent.locks.ReentrantLock.lockInterruptibly()");
        throw new UnsupportedOperationException("lockInterruptibly");
    }

    @Override
    public Condition newCondition() {
        JmcRefusal.refuse("java.util.concurrent.locks.ReentrantLock.newCondition()");
        throw new UnsupportedOperationException("newCondition");
    }

    /** Ends the check. Outside a check the time limit is ignored. */
    @Override
    public boolean tryLock(long timeout, TimeUnit unit) throws InterruptedException {
        JmcRefusal.refuse("java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)");
        // We simply ignore the timeout
        boolean res = JmcRuntimeUtils.fairNonblockingLockAcquireEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                "token",
                token,
                "I",
                getInstance());
        if (res) {
            token = 1;
            JmcRuntimeUtils.lockAcquiredEventWithoutYield(
                    getInstance(),
                    "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                    "token",
                    token,
                    "I",
                    1);
            return true;
        }
        return false;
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
        refuseWithoutAnswer("isLocked()");
        return JmcRuntimeUtils.isLockedEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                "token",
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
        refuseWithoutAnswer("isHeldByCurrentThread()");
        return JmcRuntimeUtils.isLockOwnerEvent(
                "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock",
                "token",
                token,
                "I",
                getInstance());
    }
}
