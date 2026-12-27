package org.mpi_sws.jmc.util;

import java.lang.reflect.InvocationTargetException;

/**
 * Utility class for exception handling.
 *
 * <p>This class provides methods to check if a given Throwable is an AssertionError or contains an
 * AssertionError in its cause chain.
 */
public class ExceptionUtil {

    /**
     * Checks if the given Throwable is an AssertionError or contains an AssertionError in its cause
     * chain.
     *
     * @param t the Throwable to check
     * @return true if the Throwable is an AssertionError or contains one in its cause chain, false
     *     otherwise
     */
    public static boolean isAssertionError(Throwable t) {
        if (t instanceof AssertionError) {
            return true;
        }
        if (t instanceof RuntimeException) {
            Throwable firstCause = t.getCause();
            if (firstCause != null) {
                return firstCause.getCause() instanceof AssertionError;
            }
        }
        return false;
    }

    /**
     * Returns what was thrown behind the wrappers of a reflective call. Only the platform's own
     * wrappers are opened: the {@code getCause} of a subclass is code of the program.
     *
     * @param thrown a {@code Throwable}, wrapped or not
     * @return the {@code Throwable} without such wrappers
     */
    public static Throwable withoutReflection(Throwable thrown) {
        if (thrown.getClass() == InvocationTargetException.class && thrown.getCause() != null) {
            return thrown.getCause();
        }
        if (thrown.getClass() == RuntimeException.class
                && thrown.getCause() != null
                && thrown.getCause().getClass() == InvocationTargetException.class) {
            return withoutReflection(thrown.getCause());
        }
        return thrown;
    }
}
