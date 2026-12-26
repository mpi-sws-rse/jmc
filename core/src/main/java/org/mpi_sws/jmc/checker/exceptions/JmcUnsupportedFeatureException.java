package org.mpi_sws.jmc.checker.exceptions;

/**
 * Exception for a concurrency feature JMC does not support.
 *
 * <p>Unlike the rest of this package, it extends {@link RuntimeException} (unchecked). It is raised by
 * {@link org.mpi_sws.jmc.runtime.JmcRefusal} in the thread that reaches a call JMC does not model. The
 * program may catch it; the check fails all the same.
 */
public class JmcUnsupportedFeatureException  extends RuntimeException{
    /**
     * Constructs a new JmcUnsupportedFeatureException with the specified detail message.
     *
     * @param message the detail message
     */
    public JmcUnsupportedFeatureException(String message) {
        super(message);
    }

    /**
     * Constructs a new JmcUnsupportedFeatureException with the specified detail message and cause.
     *
     * @param message the detail message
     * @param cause the cause of the exception
     */
    public JmcUnsupportedFeatureException(String message, Throwable cause) {
        super(message, cause);
    }
}
