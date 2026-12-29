package org.mpi_sws.jmcoutside;

import java.util.function.IntSupplier;

/** Makes a lambda, whose class the JVM generates and hides at the first call. */
public class LambdaMaker {

    private LambdaMaker() {}

    /**
     * Makes the lambda.
     *
     * @param value the value that it gives
     * @return the lambda
     */
    public static IntSupplier make(int value) {
        return () -> value;
    }
}
