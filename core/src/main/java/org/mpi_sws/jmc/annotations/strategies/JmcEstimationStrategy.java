package org.mpi_sws.jmc.annotations.strategies;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Meant to select an {@code estimation} strategy for a test.
 *
 * <p><strong>Note:</strong> at present this annotation selects <em>no</em> strategy: {@code
 * JmcDescriptorUtil} takes a strategy only from {@link JmcTrustStrategy}. Its one effect is that, in a
 * class with {@code @JmcCheckConfiguration}, it marks a method as a test, as the other JMC annotations
 * for tests do. Applicable to methods and types; retained at runtime.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface JmcEstimationStrategy {
    /**
     * The estimation strategy name.
     *
     * @return the strategy name (default {@code "estimation"})
     */
    String strategy() default "estimation";
}
