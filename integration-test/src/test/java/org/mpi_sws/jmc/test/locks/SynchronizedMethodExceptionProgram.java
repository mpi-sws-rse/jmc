package org.mpi_sws.jmc.test.locks;

/**
 * The program of {@link SynchronizedMethodExceptionTest} (instrumented: its {@code synchronized}
 * methods and its thread are rewritten by the agent). The {@code fail} methods throw {@link
 * SynchronizedMethodExceptionTest#thrown()}, an object of the (uninstrumented) driver; those with
 * parameters first check that the arguments arrived. No {@code static} field.
 */
public class SynchronizedMethodExceptionProgram {

    /** Throws; its only local is the receiver. */
    public synchronized void fail() {
        throw SynchronizedMethodExceptionTest.thrown();
    }

    /**
     * Throws; one parameter of one local slot.
     *
     * @param a must be 7
     */
    public synchronized void failInt(int a) {
        requireArguments(a == 7);
        throw SynchronizedMethodExceptionTest.thrown();
    }

    /**
     * Throws; two parameters of two local slots each.
     *
     * @param a must be {@code Long.MAX_VALUE}
     * @param b must be 0.5
     */
    public synchronized void failLongDouble(long a, double b) {
        requireArguments(a == Long.MAX_VALUE && b == 0.5);
        throw SynchronizedMethodExceptionTest.thrown();
    }

    /** Throws; no locals at all. */
    public static synchronized void failStatic() {
        throw SynchronizedMethodExceptionTest.thrown();
    }

    /**
     * Throws; one parameter of two local slots and no receiver.
     *
     * @param a must be {@code Long.MAX_VALUE}
     */
    public static synchronized void failStaticLong(long a) {
        requireArguments(a == Long.MAX_VALUE);
        throw SynchronizedMethodExceptionTest.thrown();
    }

    /**
     * Enters the monitor of the object and returns normally.
     *
     * @param entries {@code entries[0]} is incremented
     */
    public synchronized void enter(int[] entries) {
        entries[0]++;
    }

    /**
     * Enters the monitor of the class and returns normally.
     *
     * @param entries {@code entries[0]} is incremented
     */
    public static synchronized void enterStatic(int[] entries) {
        entries[0]++;
    }

    /**
     * Runs the action in a new thread and waits for the thread to end.
     *
     * @param action the action
     */
    public void runInThread(Runnable action) {
        Thread t = new Thread(action);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Fails with an exception other than the expected one if the arguments of a method are wrong.
     *
     * @param arrived whether the arguments have the values that the test passed
     */
    private static void requireArguments(boolean arrived) {
        if (!arrived) {
            throw new IllegalArgumentException("the arguments did not arrive unchanged");
        }
    }
}
