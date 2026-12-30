package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * A redefinition of {@link java.util.concurrent.atomic.AtomicBoolean} that communicates with JMC
 * runtime to perform read, write, and compare-and-set operations.
 */
public class JmcAtomicBoolean {

    /** The held boolean value; every access is reported to the runtime as a read/write event. */
    private boolean value;
    /** Internal lock making the compound {@code compareAndSet} atomic w.r.t. the schedule. */
    private final JmcReentrantLock lock;

    /**
     * Constructs a new JmcAtomicBoolean with the specified initial value.
     *
     * @param initialValue the initial value of the atomic boolean
     */
    public JmcAtomicBoolean(boolean initialValue) {
        JmcRuntimeUtils.created(this);
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                initialValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                "value",
                "Z");
        this.value = initialValue;
        JmcRuntime.yield();
        JmcReentrantLock lock = new JmcReentrantLock();
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                lock,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                "lock",
                "Lorg/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock;");
        this.lock = lock;
        JmcRuntime.yield();
    }

    /**
     * Constructs a new JmcAtomicBoolean with an initial value of false.
     */
    public JmcAtomicBoolean() {
        this(false);
    }

    /**
     * Returns the current value of this atomic boolean. Invokes a read event to the JMC runtime.
     *
     * @return the current value
     */
    public boolean get() {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return readValue();
        }
        JmcRuntimeUtils.readEventWithoutYield(
                this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean", "value", "Z");
        boolean out = value;
        JmcRuntime.yield();
        return out;
    }

    /**
     * Sets the value of this atomic boolean to the given value. Invokes a write event to the JMC
     * runtime.
     *
     * @param newValue the new value to set
     */
    public void set(boolean newValue) {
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
    private void write(boolean newValue) {
        JmcRuntimeUtils.writeEventWithoutYield(
                this,
                newValue,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                "value",
                "Z");
        value = newValue;
        JmcRuntime.yield();
    }

    /**
     * Atomically sets the value to the given updated value if the current value is equal to the
     * expected value. Invokes a read event followed by a write event to the JMC runtime.
     *
     * @param expectedValue the expected value
     * @param newValue      the new value to set if the current value equals the expected value
     * @return true if successful, false otherwise
     */
    public boolean compareAndSet(boolean expectedValue, boolean newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            return compareAndSetValue(expectedValue, newValue);
        }
        lock.lock();
        try {
            JmcRuntimeUtils.readEventWithoutYield(
                    this, "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean", "value", "Z");
            if (value == expectedValue) {
                JmcRuntime.yield();

                JmcRuntimeUtils.writeEventWithoutYield(
                        this,
                        newValue,
                        "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                        "value",
                        "Z");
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
     * Sets the value and returns the value before. The call is one update.
     *
     * @param newValue the new value
     * @return the value before the call
     */
    public boolean getAndSet(boolean newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            JmcRuntimeUtils.updateEventWithoutYield(
                    this,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                    "value",
                    "Z",
                    v -> true,
                    v -> newValue);
            boolean old = (Boolean) JmcRuntimeUtils.yieldRead(value);
            value = newValue;
            return old;
        }
        lock.lock();
        try {
            boolean old = get();
            write(newValue);
            return old;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Sets the value to the new one if it is the expected one. The call is one update.
     *
     * @param expectedValue the expected value
     * @param newValue the new value
     * @return the value before the call, which is the expected one if the value was set
     */
    public boolean compareAndExchange(boolean expectedValue, boolean newValue) {
        if (JmcRuntimeUtils.readValuesEnabled()) {
            JmcRuntimeUtils.updateEventWithoutYield(
                    this,
                    "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                    "value",
                    "Z",
                    v -> (Boolean) v == expectedValue,
                    v -> newValue);
            boolean old = (Boolean) JmcRuntimeUtils.yieldRead(value);
            if (old == expectedValue) {
                value = newValue;
            }
            return old;
        }
        lock.lock();
        try {
            boolean old = get();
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
    private boolean readValue() {
        JmcRuntimeUtils.readEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                "value",
                "Z");
        return (Boolean) JmcRuntimeUtils.yieldRead(value);
    }

    /**
     * Compare-and-set as one action: it reads the value and, if that is the expected one,
     * writes the new one.
     */
    private boolean compareAndSetValue(boolean expected, boolean newValue) {
        JmcRuntimeUtils.updateEventWithoutYield(
                this,
                "org/mpi_sws/jmc/api/util/concurrent/JmcAtomicBoolean",
                "value",
                "Z",
                v -> (Boolean) v == expected,
                v -> newValue);
        if ((Boolean) JmcRuntimeUtils.yieldRead(value) != expected) {
            return false;
        }
        value = newValue;
        return true;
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
