package org.mpi_sws.jmc.test.statics.closed;

import java.util.function.Supplier;

/** Counts in the array of an interface. Java gives 1 in every execution. */
public class CountsInArray implements Supplier<Integer> {
    @Override
    public Integer get() {
        return ++WithArray.N[0];
    }
}
