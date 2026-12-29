package org.mpi_sws.jmcoutside;

/** A helper of a class loader. It uses no static field of any class. */
public class LoaderHelper {

    private LoaderHelper() {}

    /**
     * Counts on.
     *
     * @param number a number
     * @return the number after it
     */
    public static int next(int number) {
        return number + 1;
    }
}
