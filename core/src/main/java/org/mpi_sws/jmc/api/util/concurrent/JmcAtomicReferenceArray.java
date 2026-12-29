package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * A redefinition of the {@link java.util.concurrent.atomic.AtomicReferenceArray} class. This class
 * provides an array of references that can be atomically updated. It uses a {@link
 * JmcReentrantLock} to ensure thread safety.
 * TODO: Currently, this implementation does not communicate with the JMC runtime.
 * TODO : FIX THIS CLASS
 *
 * @param <V> the type of elements in this array
 */
public class JmcAtomicReferenceArray<V> {

    /** Backing array of references, guarded by {@link #lock}. */
    private final V[] array;
    /** Internal lock serializing element accesses. */
    private final JmcReentrantLock lock;

    /**
     * Creates an atomic reference array of the given length.
     *
     * <p>Note: unlike the other atomics, this class does not (yet) report read/write events for the
     * elements — accesses are only serialized by the internal lock (see the class {@code TODO}).
     *
     * @param length the array length
     */
    public JmcAtomicReferenceArray(int length) {
        refuse();
        // TODO: No initial write here.
        array = (V[]) new Object[length];
        lock = new JmcReentrantLock();
    }

    /**
     * Atomically sets the element at {@code index} and returns the previous value, under the internal
     * lock.
     *
     * @param index the element index
     * @param newValue the new value
     * @return the previous value at that index
     * @throws ArrayIndexOutOfBoundsException if {@code index} is out of range
     */
    public V getAndSet(int index, V newValue) {
        refuse();
        lock.lock();
        try {
            if (index < 0 || index >= array.length) {
                throw new ArrayIndexOutOfBoundsException(index);
            } else {
                V oldValue = array[index];
                array[index] = newValue;
                return oldValue;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Sets the element at {@code index}, under the internal lock.
     *
     * @param index the element index
     * @param newValue the new value
     * @throws ArrayIndexOutOfBoundsException if {@code index} is out of range
     */
    public void set(int index, V newValue) {
        refuse();
        lock.lock();
        try {
            if (index < 0 || index >= array.length) {
                throw new ArrayIndexOutOfBoundsException(index);
            } else {
                array[index] = newValue;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the element at {@code index}, under the internal lock.
     *
     * @param index the element index
     * @return the value at that index
     * @throws ArrayIndexOutOfBoundsException if {@code index} is out of range
     */
    public V get(int index) {
        refuse();
        lock.lock();
        try {
            if (index < 0 || index >= array.length) {
                throw new ArrayIndexOutOfBoundsException(index);
            } else {
                return array[index];
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the array length.
     *
     * @return the number of elements
     */
    public int length() {
        return array.length;
    }

    /**
     * Refuses the class to a strategy that supplies values. The operations ask too: the object can be
     * made before the check, or in one with another strategy.
     */
    private static void refuse() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            // With this option the strategy supplies the value of every read and needs the
            // elements as volatile locations. This class only serializes its operations by a
            // lock, which orders more operations than an atomic array does.
            // A refusal also counts in a thread whose own exceptions do not fail the check.
            JmcRefusal.refuse(
                    "java.util.concurrent.atomic.AtomicReferenceArray with the agent option readValues");
            throw new UnsupportedOperationException(
                    "JmcAtomicReferenceArray is not supported with the agent option readValues");
        }
    }
}
