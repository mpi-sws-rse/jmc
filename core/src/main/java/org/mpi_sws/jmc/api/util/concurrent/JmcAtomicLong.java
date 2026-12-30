package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.util.function.LongBinaryOperator;
import java.util.function.LongUnaryOperator;

/**
 * A redefinition of {@link java.util.concurrent.atomic.AtomicLong} for JMC model checking.
 *
 * <p>Holds a {@code long} value plus an internal {@link JmcReentrantLock}. Simple {@code get}/{@code
 * set} report a single read/write event and yield; compound read-modify-write operations take the
 * lock, report their constituent read/write events (each followed by a yield), and release it — so
 * the update is atomic w.r.t. the schedule while its memory events stay observable.
 */
public class JmcAtomicLong {

    /** The held long value; every access is reported to the runtime as a read/write event. */
    private long value;
    /** Internal lock making the compound read-modify-write operations atomic w.r.t. the schedule. */
    private final JmcReentrantLock lock;

    /**
     * Constructs a new atomic long with the given initial value, reporting the initial writes of
     * {@code value} and {@code lock}.
     *
     * @param initialValue the initial value
     */
    public JmcAtomicLong(long initialValue) {
        JmcRuntimeUtils.created(this);
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                initialValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                "value",
                "J"
        );
        value = initialValue;
        JmcRuntime.yield();
        JmcReentrantLock lock = new JmcReentrantLock();
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                lock,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                "lock",
                "Lorg/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock;"
        );
        this.lock = lock;
        JmcRuntime.yield();
    }

    /** Constructs a new atomic long with an initial value of 0. */
    public JmcAtomicLong() {
        this(0L);
    }

    /**
     * Returns the current value (reporting a read event and yielding).
     *
     * @return the current value
     */
    public long get() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return readValue();
        }
        JmcRuntimeUtils.readEventWithoutYield(
                this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
        long out = value;
        JmcRuntime.yield();
        return out;
    }

    /**
     * Sets the value (reporting a write event and yielding).
     *
     * @param newValue the new value
     */
    public void set(long newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            write(newValue);
            return;
        }
        // An update is a read and a write under the lock; no other write may come between them.
        lock.lock();
        try {
            write(newValue);
        } finally {
            lock.unlock();
        }
    }

    /** Writes the value: one write event. */
    private void write(long newValue) {
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                newValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                "value",
                "J");
        value = newValue;
        JmcRuntime.yield();
    }

    /**
     * Atomically sets the value to {@code update} if it currently equals {@code expect} (reporting the
     * read, and the write on success, under the internal lock).
     *
     * @param expect the expected current value
     * @param update the new value to set if the expectation holds
     * @return {@code true} if the value was updated, {@code false} otherwise
     */
    public boolean compareAndSet(long expect, long update) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return compareAndSetValue(expect, update);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long currentValue = value;
            JmcRuntime.yield();
            if (currentValue == expect) {
                JmcRuntimeUtils.writeEventWithoutYield(
                        this,
                        update,
                        "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                        "value",
                        "J");
                value = update;
                JmcRuntime.yield();
                return true;
            } else {
                return false;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically increments the value by 1 and returns the previous value.
     *
     * @return the previous value
     */
    public long getAndIncrement() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + 1);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long result = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    result + 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J");
            value = result + 1;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically sets the value and returns the previous value.
     *
     * @param newValue the new value
     * @return the previous value
     */
    public long getAndSet(long newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> newValue);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long oldValue = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    newValue,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J");
            value = newValue;
            JmcRuntime.yield();
            return oldValue;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically adds the given delta and returns the updated value.
     *
     * @param delta the value to add
     * @return the updated value
     */
    public long addAndGet(long delta) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + delta) + delta;
        }
        lock.lock();
        try {
            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    value + delta,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J");
            value = value + delta;
            JmcRuntime.yield();

            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long result = value;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically adds the given delta and returns the previous value.
     *
     * @param delta the value to add
     * @return the previous value
     */
    public long getAndAdd(long delta) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + delta);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long result = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    result + delta,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J");
            value = result + delta;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically increments the value by 1 and returns the updated value.
     *
     * @return the updated value
     */
    public long incrementAndGet() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + 1) + 1L;
        }
        lock.lock();
        try {
            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    value + 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J");
            value = value + 1;
            JmcRuntime.yield();

            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long result = value;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically decrements the value by 1 and returns the previous value.
     *
     * @return the previous value
     */
    public long getAndDecrement() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v - 1);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long result = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    result - 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J");
            value = result - 1;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically decrements the value by 1 and returns the updated value.
     *
     * @return the updated value
     */
    public long decrementAndGet() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v - 1) - 1L;
        }
        lock.lock();
        try {
            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    value - 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J");
            value = value - 1;
            JmcRuntime.yield();

            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong", "value", "J");
            long result = value;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Replaces the value by the result of the function for it and returns the value before. As
     * in the JDK, the function runs outside the update. When the update fails, the value is read
     * again, and the function runs again only if that value differs from the one before.
     *
     * @param function the function
     * @return the value before the update
     */
    public long getAndUpdate(LongUnaryOperator function) {
        long old = get();
        long next = function.applyAsLong(old);
        while (!compareAndSet(old, next)) {
            long current = get();
            if (current != old) {
                old = current;
                next = function.applyAsLong(old);
            }
        }
        return old;
    }

    /**
     * Replaces the value by the result of the function for it and returns that result. As in the
     * JDK, the function runs outside the update. When the update fails, the value is read again,
     * and the function runs again only if that value differs from the one before.
     *
     * @param function the function
     * @return the value after the update
     */
    public long updateAndGet(LongUnaryOperator function) {
        long old = get();
        long next = function.applyAsLong(old);
        while (!compareAndSet(old, next)) {
            long current = get();
            if (current != old) {
                old = current;
                next = function.applyAsLong(old);
            }
        }
        return next;
    }

    /**
     * Replaces the value by the result of the function for it and {@code x} and returns the
     * value before. As in the JDK, the function runs outside the update. When the update fails,
     * the value is read again, and the function runs again only if that value differs from the
     * one before.
     *
     * @param x the second argument of the function
     * @param function the function
     * @return the value before the update
     */
    public long getAndAccumulate(long x, LongBinaryOperator function) {
        long old = get();
        long next = function.applyAsLong(old, x);
        while (!compareAndSet(old, next)) {
            long current = get();
            if (current != old) {
                old = current;
                next = function.applyAsLong(old, x);
            }
        }
        return old;
    }

    /**
     * Replaces the value by the result of the function for it and {@code x} and returns that
     * result. As in the JDK, the function runs outside the update. When the update fails, the
     * value is read again, and the function runs again only if that value differs from the one
     * before.
     *
     * @param x the second argument of the function
     * @param function the function
     * @return the value after the update
     */
    public long accumulateAndGet(long x, LongBinaryOperator function) {
        long old = get();
        long next = function.applyAsLong(old, x);
        while (!compareAndSet(old, next)) {
            long current = get();
            if (current != old) {
                old = current;
                next = function.applyAsLong(old, x);
            }
        }
        return next;
    }

    /**
     * Sets the value to the new one if it is the expected one. The call is one update.
     *
     * @param expectedValue the expected value
     * @param newValue the new value
     * @return the value before the call, which is the expected one if the value was set
     */
    public long compareAndExchange(long expectedValue, long newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            JmcRuntimeUtils.updateEventWithoutYield(
                    this,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                    "value",
                    "J",
                    v -> (Long) v == expectedValue,
                    v -> newValue);
            long old = (Long) JmcRuntimeUtils.yieldRead(value);
            if (old == expectedValue) {
                value = newValue;
            }
            return old;
        }
        lock.lock();
        try {
            long old = get();
            if (old == expectedValue) {
                write(newValue);
            }
            return old;
        } finally {
            lock.unlock();
        }
    }

    /** The value as an int, read as {@link #get()} does. */
    public int intValue() {
        return (int) get();
    }

    /** The value as a long, read as {@link #get()} does. */
    public long longValue() {
        return get();
    }

    /** The value as a float, read as {@link #get()} does. */
    public float floatValue() {
        return get();
    }

    /** The value as a double, read as {@link #get()} does. */
    public double doubleValue() {
        return get();
    }

    /**
     * Reads the value. The read takes the value the scheduling strategy supplies when it
     * resumes the task, or the value in memory if it supplies none.
     */
    private long readValue() {
        JmcRuntimeUtils.readEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                "value",
                "J");
        return (Long) JmcRuntimeUtils.yieldRead(value);
    }

    /**
     * Compare-and-set as one action: it reads the value and, if that is the expected one,
     * writes the new one.
     */
    private boolean compareAndSetValue(long expected, long newValue) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                "value",
                "J",
                v -> (Long) v == expected,
                v -> newValue);
        if ((Long) JmcRuntimeUtils.yieldRead(value) != expected) {
            return false;
        }
        value = newValue;
        return true;
    }

    /**
     * Reads the value and writes the result of the function for it, as one action.
     *
     * @return the value read
     */
    private long update(LongUnaryOperator function) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicLong",
                "value",
                "J",
                v -> true,
                v -> function.applyAsLong((Long) v));
        long old = (Long) JmcRuntimeUtils.yieldRead(value);
        value = function.applyAsLong(old);
        return old;
    }
}
