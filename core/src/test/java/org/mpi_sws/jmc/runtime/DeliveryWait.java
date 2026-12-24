package org.mpi_sws.jmc.runtime;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Access to the bounded wait of the iteration reset ({@code Generation.awaitDeliveries}): its
 * limit and its count of expired waits.
 *
 * <p>The members are reached by reflection, so that the tests that use them also compile against
 * a runtime without the wait. There {@link #setLimit} and {@link #clearExpired} do nothing, and
 * {@link #takeExpired} fails with a message that says the wait is missing.
 */
final class DeliveryWait {

    /** The system property that sets the limit, as the tests expect it to be named. */
    static final String PROPERTY = "jmc.reset.deliveryWaitMillis";

    /**
     * A limit that no test reaches: the tests that use it release the delivery themselves, and
     * restore the previous limit before their clean-up tears the runtime down.
     */
    static final long LONG_MS = 600_000L;

    /** The largest limit: one hour, in milliseconds; larger settings count as this. */
    static final long CAP_MS = 3_600_000L;

    /**
     * Returns the exact warning the tear-down logs for {@code count} expired waits.
     *
     * @param count the number of expired waits in the run
     * @param limit the limit in milliseconds
     * @return the formatted message
     */
    static String warning(long count, long limit) {
        return count + " time(s) in this run the end of an iteration or of the run did not wait"
                + " out an event delivery in progress (limit " + limit + " ms, system property "
                + PROPERTY + "): the strategy may have received an event of an iteration after"
                + " that iteration's reset";
    }

    /** Not instantiated. */
    private DeliveryWait() {}

    /**
     * Returns the static method {@code name} of {@link Generation}, or {@code null} if there is
     * none.
     *
     * @param name the method name
     * @param params the parameter types
     * @return the method, accessible, or {@code null}
     */
    private static Method method(String name, Class<?>... params) {
        try {
            Method m = Generation.class.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * Calls a static method of {@link Generation}, unwrapping what it throws.
     *
     * @param m the method
     * @param args the arguments
     * @return the result
     */
    private static Object call(Method m, Object... args) {
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new IllegalStateException(cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Returns whether the runtime has the bounded wait.
     *
     * @return whether {@code Generation.setDeliveryWaitMillis} exists
     */
    static boolean present() {
        return method("setDeliveryWaitMillis", long.class) != null;
    }

    /**
     * Returns the current limit.
     *
     * @return the limit in milliseconds, or -1 if the runtime has no bounded wait
     */
    static long limit() {
        Method m = method("deliveryWaitMillis");
        return m == null ? -1L : (Long) call(m);
    }

    /**
     * Sets the limit, if the runtime has the bounded wait.
     *
     * @param millis the new limit in milliseconds
     * @return the previous limit, or -1 if the runtime has no bounded wait (nothing was set)
     */
    static long setLimit(long millis) {
        Method m = method("setDeliveryWaitMillis", long.class);
        if (m == null) {
            return -1L;
        }
        long previous = limit();
        call(m, millis);
        return previous;
    }

    /**
     * Restores a limit returned by {@link #setLimit}; does nothing for -1.
     *
     * @param previous the value {@link #setLimit} returned
     */
    static void restore(long previous) {
        if (previous >= 0) {
            setLimit(previous);
        }
    }

    /**
     * Returns the number of expired waits since the last take and sets it to zero.
     *
     * @return the number of expired waits
     * @throws AssertionError if the runtime has no bounded wait and so counts nothing
     */
    static long takeExpired() {
        Method m = method("takeExpiredWaits");
        if (m == null) {
            throw new AssertionError("Generation.takeExpiredWaits does not exist: the iteration"
                    + " reset has no bounded wait for deliveries and counts no expired wait");
        }
        return (Long) call(m);
    }

    /**
     * Calls {@code Generation.awaitDeliveries} on the calling thread.
     *
     * @return what it returned: {@code true} if no delivery was in progress at the end of the wait
     * @throws AssertionError if the runtime has no bounded wait
     */
    static boolean awaitDeliveries() {
        Method m = method("awaitDeliveries");
        if (m == null) {
            throw new AssertionError("Generation.awaitDeliveries does not exist: the iteration"
                    + " reset has no bounded wait for deliveries");
        }
        return (Boolean) call(m);
    }

    /** Sets the count of expired waits to zero, if the runtime has the bounded wait. */
    static void clearExpired() {
        Method m = method("takeExpiredWaits");
        if (m != null) {
            call(m);
        }
    }
}
