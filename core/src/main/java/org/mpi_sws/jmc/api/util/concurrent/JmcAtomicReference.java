package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.util.function.BinaryOperator;
import java.util.function.UnaryOperator;

/**
 * A redefinition of {@link java.util.concurrent.atomic.AtomicReference} to support JMC model
 * checking. This class provides atomic operations on a reference variable, ensuring thread safety
 * through the use of a reentrant lock.
 * TODO : FIX THIS CLASS
 *
 * @param <V> the type of the reference held by this atomic reference
 */
public class JmcAtomicReference<V> {

    /** The held reference; every access is reported to the runtime as a read/write event. */
    private V value;

    /** Internal lock making the compound {@code compareAndSet}/{@code getAndSet} atomic w.r.t. the schedule. */
    private final JmcReentrantLock lock;

    /**
     * Constructs a new JmcAtomicReference with a null initial value.
     */
    // Added because of iceberg error: java.util.concurrent.ExecutionException:
    //* java.lang.NoSuchMethodError: org.mpi_sws.jmc.api.util.concurrent.JmcAtomicReference:
    //method void <init>() not found */
    public JmcAtomicReference() {
        this(null);
    }

    /**
     * Constructs a new JmcAtomicReference with the specified initial value.
     *
     * @param initialValue the initial value of the atomic reference
     */
    public JmcAtomicReference(V initialValue) {
        JmcRuntimeUtils.created(this);
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                initialValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                "value",
                "Ljava/lang/Object;");
        value = initialValue;
        JmcRuntime.yield();
        JmcReentrantLock lock = new JmcReentrantLock();
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                lock,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                "lock",
                "Lorg/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock;");
        this.lock = lock;
        JmcRuntime.yield();
    }

    /**
     * Atomically sets the reference to {@code newReference} if it currently {@code ==}
     * {@code expectedReference} (reporting the read, and the write on success, under the internal
     * lock).
     *
     * @param expectedReference the expected current reference
     * @param newReference the new reference to set if the expectation holds
     * @return {@code true} if the reference was updated, {@code false} otherwise
     */
    public boolean compareAndSet(V expectedReference, V newReference) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return compareAndSetValue(expectedReference, newReference);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                    "value",
                    "Ljava/lang/Object;");
            V readValue = value;
            JmcRuntime.yield();
            if (readValue == expectedReference) {
                JmcRuntimeUtils.writeEventWithoutYield(
                        this,
                        newReference,
                        "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                        "value",
                        "Ljava/lang/Object;");
                value = newReference;
                JmcRuntime.yield();
                return true;
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the current reference (reporting a read event and yielding).
     *
     * @return the current reference
     */
    public V get() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return readValue();
        }
        JmcRuntimeUtils.readEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                "value",
                "Ljava/lang/Object;");
        V result = value;
        JmcRuntime.yield();
        return result;
    }

    /**
     * Sets the reference (reporting a write event and yielding).
     *
     * @param newValue the new reference
     */
    public void set(V newValue) {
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
    private void write(V newValue) {
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                newValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                "value",
                "Ljava/lang/Object;");
        value = newValue;
        JmcRuntime.yield();
    }

    /**
     * Atomically sets the reference and returns the previous one (reporting a read then a write
     * event, under the internal lock).
     *
     * @param newValue the new reference
     * @return the previous reference
     */
    public V getAndSet(V newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return exchange(newValue);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                    "value",
                    "Ljava/lang/Object;");
            V result = value;
            JmcRuntime.yield();

            JmcRuntimeUtils.writeEventWithoutYield(
                    this,
                    newValue,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                    "value",
                    "Ljava/lang/Object;");
            value = newValue;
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
    public V getAndUpdate(UnaryOperator<V> function) {
        V old = get();
        V next = function.apply(old);
        while (!compareAndSet(old, next)) {
            V current = get();
            if (current != old) {
                old = current;
                next = function.apply(old);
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
    public V updateAndGet(UnaryOperator<V> function) {
        V old = get();
        V next = function.apply(old);
        while (!compareAndSet(old, next)) {
            V current = get();
            if (current != old) {
                old = current;
                next = function.apply(old);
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
    public V getAndAccumulate(V x, BinaryOperator<V> function) {
        V old = get();
        V next = function.apply(old, x);
        while (!compareAndSet(old, next)) {
            V current = get();
            if (current != old) {
                old = current;
                next = function.apply(old, x);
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
    public V accumulateAndGet(V x, BinaryOperator<V> function) {
        V old = get();
        V next = function.apply(old, x);
        while (!compareAndSet(old, next)) {
            V current = get();
            if (current != old) {
                old = current;
                next = function.apply(old, x);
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
    @SuppressWarnings("unchecked")
    public V compareAndExchange(V expectedValue, V newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            JmcRuntimeUtils.updateEventWithoutYield(
                    this,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                    "value",
                    "Ljava/lang/Object;",
                    v -> v == expectedValue,
                    v -> newValue);
            V old = (V) JmcRuntimeUtils.yieldRead(value);
            if (old == expectedValue) {
                value = newValue;
            }
            return old;
        }
        lock.lock();
        try {
            V old = get();
            if (old == expectedValue) {
                write(newValue);
            }
            return old;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads the value. The read takes the value the scheduling strategy supplies when it
     * resumes the task, or the value in memory if it supplies none.
     */
    @SuppressWarnings("unchecked")
    private V readValue() {
        JmcRuntimeUtils.readEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                "value",
                "Ljava/lang/Object;");
        return (V) JmcRuntimeUtils.yieldRead(value);
    }

    /**
     * Compare-and-set as one action: it reads the value and, if that is the expected one,
     * writes the new one.
     */
    @SuppressWarnings("unchecked")
    private boolean compareAndSetValue(V expected, V newValue) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                "value",
                "Ljava/lang/Object;",
                v -> v == expected,
                v -> newValue);
        if ((V) JmcRuntimeUtils.yieldRead(value) != expected) {
            return false;
        }
        value = newValue;
        return true;
    }

    /**
     * Reads the value and writes the given one, as one action.
     *
     * @return the value read
     */
    @SuppressWarnings("unchecked")
    private V exchange(V newValue) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicReference",
                "value",
                "Ljava/lang/Object;",
                v -> true,
                v -> newValue);
        V old = (V) JmcRuntimeUtils.yieldRead(value);
        value = newValue;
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
