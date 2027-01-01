package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;

/**
 * A redefinition of {@link java.util.concurrent.atomic.AtomicInteger} for JMC model checking. This
 * class provides atomic operations on an integer value, ensuring thread safety through the use of a
 * reentrant lock.
 */
public class JmcAtomicInteger {

    /** The held integer value; every access is reported to the runtime as a read/write event. */
    private int value;
    /** Internal lock making the compound read-modify-write operations atomic w.r.t. the schedule. */
    private final JmcReentrantLock lock;

    /**
     * Constructs a new JmcAtomicInteger with the specified initial value.
     *
     * @param initialValue the initial value of the atomic integer
     */
    public JmcAtomicInteger(int initialValue) {
        JmcRuntimeUtils.created(this);
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                initialValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                "value",
                "I");
        value = initialValue;
        JmcRuntime.yield();
        JmcReentrantLock lock = new JmcReentrantLock();
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                lock,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                "lock",
                "Lorg/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock;");
        this.lock = lock;
        JmcRuntime.yield();
    }

    /**
     * Constructs a new JmcAtomicInteger with an initial value of 0.
     */
    public JmcAtomicInteger() {
        this(0);
    }

    /**
     * Returns the current value of this atomic integer. Invokes a read event to the JMC runtime.
     *
     * @return the current value
     */
    public int get() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return readValue();
        }
        JmcRuntimeUtils.readEventWithoutYield(
                this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
        int out = value;
        JmcRuntime.yield();
        return out;
    }

    /**
     * Sets the value of this atomic integer to the given value. Invokes a write event to the JMC
     * runtime.
     *
     * @param newValue the new value to set
     */
    public void set(int newValue) {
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
    private void write(int newValue) {
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                newValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                "value",
                "I");
        value = newValue;
        JmcRuntime.yield();
    }

    /**
     * Atomically sets the value to the given updated value if the current value is equal to the
     * expected value. Invokes a read followed by a write event to the JMC runtime.
     *
     * @param expectedValue the expected value
     * @param newValue      the new value to set if the current value equals the expected value
     * @return true if successful, false otherwise
     */
    public boolean compareAndSet(int expectedValue, int newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return compareAndSetValue(expectedValue, newValue);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            if (value == expectedValue) {
                JmcRuntime.yield();

                JmcRuntimeUtils.writeEventWithoutYield(
                        this,
                        newValue,
                        "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                        "value",
                        "I");
                value = newValue;
                JmcRuntime.yield();
                return true;
            }
            JmcRuntime.yield();
            return false;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically increments the current value by 1 and returns the previous value. Invokes a read
     * followed by a write event to the JMC runtime.
     *
     * @return the previous value before incrementing
     */
    public int getAndIncrement() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + 1);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            int result = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    result + 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I");
            value = result + 1;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically sets the value to the given new value and returns the previous value. Invokes a
     * read followed by a write event to the JMC runtime.
     *
     * @param newValue the new value to set
     * @return the previous value before setting the new value
     */
    public int getAndSet(int newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> newValue);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            int oldValue = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    newValue,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I");
            value = newValue;
            JmcRuntime.yield();
            return oldValue;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically adds the given delta to the current value and returns the updated value. Invokes a
     * read followed by a write event to the JMC runtime.
     *
     * @param delta the value to add
     * @return the updated value after addition
     */
    public int addAndGet(int delta) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + delta) + delta;
        }
        lock.lock();
        try {
            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    value + delta,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I");
            value = value + delta;
            JmcRuntime.yield();

            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            int result = value;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically adds the given delta and returns the previous value (reporting a read then a write
     * event, under the internal lock).
     *
     * @param delta the value to add
     * @return the previous value
     */
    public int getAndAdd(int delta) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + delta);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            int result = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    result + delta,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I");
            value = result + delta;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically increments the current value by 1 and returns the previous value. Invokes a read
     * followed by a write event to the JMC runtime.
     *
     * @return the previous value before incrementing
     */
    public int incrementAndGet() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v + 1) + 1;
        }
        lock.lock();
        try {
            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    value + 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I");
            value = value + 1;
            JmcRuntime.yield();

            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            int result = value;
            JmcRuntime.yield();
            return result;

        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically decrements the value by 1 and returns the previous value (reporting a read then a
     * write event, under the internal lock).
     *
     * @return the previous value
     */
    public int getAndDecrement() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v - 1);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            int result = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    result - 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I");
            value = result - 1;
            JmcRuntime.yield();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically decrements the value by 1 and returns the updated value (reporting a write then a
     * read event, under the internal lock).
     *
     * @return the updated value
     */
    public int decrementAndGet() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return update(v -> v - 1) - 1;
        }
        lock.lock();
        try {
            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    value - 1,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I");
            value = value - 1;
            JmcRuntime.yield();

            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger", "value", "I");
            int result = value;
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
    public int getAndUpdate(IntUnaryOperator function) {
        int old = get();
        int next = function.applyAsInt(old);
        while (!compareAndSet(old, next)) {
            int current = get();
            if (current != old) {
                old = current;
                next = function.applyAsInt(old);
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
    public int updateAndGet(IntUnaryOperator function) {
        int old = get();
        int next = function.applyAsInt(old);
        while (!compareAndSet(old, next)) {
            int current = get();
            if (current != old) {
                old = current;
                next = function.applyAsInt(old);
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
    public int getAndAccumulate(int x, IntBinaryOperator function) {
        int old = get();
        int next = function.applyAsInt(old, x);
        while (!compareAndSet(old, next)) {
            int current = get();
            if (current != old) {
                old = current;
                next = function.applyAsInt(old, x);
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
    public int accumulateAndGet(int x, IntBinaryOperator function) {
        int old = get();
        int next = function.applyAsInt(old, x);
        while (!compareAndSet(old, next)) {
            int current = get();
            if (current != old) {
                old = current;
                next = function.applyAsInt(old, x);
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
    public int compareAndExchange(int expectedValue, int newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            JmcRuntimeUtils.updateEventWithoutYield(
                    this,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                    "value",
                    "I",
                    v -> (Integer) v == expectedValue,
                    v -> newValue);
            int old = (Integer) JmcRuntimeUtils.yieldRead(value);
            if (old == expectedValue) {
                value = newValue;
            }
            return old;
        }
        lock.lock();
        try {
            int old = get();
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
        return get();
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
    private int readValue() {
        JmcRuntimeUtils.readEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                "value",
                "I");
        return (Integer) JmcRuntimeUtils.yieldRead(value);
    }

    /**
     * Compare-and-set as one action: it reads the value and, if that is the expected one,
     * writes the new one.
     */
    private boolean compareAndSetValue(int expected, int newValue) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                "value",
                "I",
                v -> (Integer) v == expected,
                v -> newValue);
        if ((Integer) JmcRuntimeUtils.yieldRead(value) != expected) {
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
    private int update(IntUnaryOperator function) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicInteger",
                "value",
                "I",
                v -> true,
                v -> function.applyAsInt((Integer) v));
        int old = (Integer) JmcRuntimeUtils.yieldRead(value);
        value = function.applyAsInt(old);
        return old;
    }

    /**
     * Returns the default object string representation (the value is not read here).
     *
     * @return the identity-based string form
     */
    @Override
    public String toString() {
        return super.toString();
    }
}
